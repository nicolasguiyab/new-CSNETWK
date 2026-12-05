package network;

import ceremony.RingAssignment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import protocol.Message;
import protocol.MessageType;
import session.PeerSession;
import session.SessionManager;

public class DisconnectionManager {

    private static final long PING_TIMEOUT_MS = 5000; // 5 seconds

    private final int localPeerId;
    private final SessionManager sessionManager;
    private final ReliableUDPTransport transport;
    private final Timer timer;

    private RingAssignment ringAssignment;
    private Consumer<Integer> onPeerDisconnected;

    // Tracks active timeout checks and mesh votes per target manifestPeerId.
    private final Set<Integer> checkingPeers = new HashSet<>();
    private final Set<Integer> pongReceivedFrom = new HashSet<>();
    private final Set<Integer> votedForTarget = new HashSet<>();
    private final Map<Integer, Set<Integer>> deadVotes = new HashMap<>();
    private final Map<Integer, Set<Integer>> aliveVotes = new HashMap<>();

    public DisconnectionManager(
            int localPeerId,
            SessionManager sessionManager,
            ReliableUDPTransport transport) {

        this.localPeerId = localPeerId;
        this.sessionManager = sessionManager;
        this.transport = transport;
        this.timer = new Timer(true);
    }

    public void setRingAssignment(RingAssignment ringAssignment) {
        this.ringAssignment = ringAssignment;
    }

    public void setOnPeerDisconnected(Consumer<Integer> onPeerDisconnected) {
        this.onPeerDisconnected = onPeerDisconnected;
    }

    // Broadcasts a protocol ERROR message in RFC JSON format.
    public void sendError(String errorCode, int targetPeerId, String reason, String incidentId) {
        int offendingSeat = (ringAssignment != null)
                ? ringAssignment.getSeatForPeer(targetPeerId)
                : targetPeerId;
        String escapedReason = reason.replace("\\", "\\\\").replace("\"", "\\\"");

        String payload;
        if (incidentId != null && !incidentId.isBlank()) {
            payload = String.format(
                    Locale.ROOT,
                    "{\"code\":\"%s\",\"offending_peer\":%d,\"target_peer\":%d,\"detail\":\"%s\",\"incident_id\":\"%s\"}",
                    errorCode, offendingSeat, targetPeerId, escapedReason, incidentId
            );
        } else {
            payload = String.format(
                    Locale.ROOT,
                    "{\"code\":\"%s\",\"offending_peer\":%d,\"target_peer\":%d,\"detail\":\"%s\"}",
                    errorCode, offendingSeat, targetPeerId, escapedReason
            );
        }

        System.out.println("[ERROR SENT] " + payload);
        broadcastReliable(MessageType.ERROR, payload);
    }

    // Reports a timeout for a peer and starts mesh-wide PING/PONG verification.
    public void reportTimeout(int targetPeerId, String reason) {
        PeerSession target = sessionManager.getSession(String.valueOf(targetPeerId));
        if (target == null || target.isDisconnected()) {
            System.out.println("[DISCONNECT] Peer " + targetPeerId + " is not available.");
            return;
        }

        String incidentId = Long.toHexString(System.currentTimeMillis());
        System.out.println("[TIMEOUT REPORTED] Checking reachability of Peer " + targetPeerId);
        sendError("TIMEOUT", targetPeerId, reason, incidentId);

        // Start local PING check (5s timeout + 1 retry)
        startPingCheck(targetPeerId);
    }

    // Handles incoming ERROR, PING, PONG, and DISCONNECT messages.
    public boolean handleMessage(Message msg) {
        if (msg == null) {
            return false;
        }

        MessageType type = msg.getType();
        int senderPeerId = msg.getSenderPeerId();
        String payload = msg.getPayload();

        if (type == MessageType.ERROR) {
            handleError(senderPeerId, payload);
            return true;
        } else if (type == MessageType.PING) {
            handlePing(senderPeerId, payload);
            return true;
        } else if (type == MessageType.PONG) {
            handlePong(senderPeerId);
            return true;
        } else if (type == MessageType.DISCONNECT) {
            handleDisconnect(senderPeerId, payload);
            return true;
        }

        return false;
    }

    private void handleError(int reporterPeerId, String payload) {
        String code = extractStringField(payload, "code", "UNKNOWN");
        String detail = extractStringField(payload, "detail", payload);
        int targetPeerId = extractIntField(payload, "target_peer", -1);

        if (targetPeerId == -1 && ringAssignment != null) {
            int seat = extractIntField(payload, "offending_peer", -1);
            List<Integer> ring = ringAssignment.getRingOrder();
            if (seat >= 0 && seat < ring.size()) {
                targetPeerId = ring.get(seat);
            }
        }

        System.out.println("[ERROR RECEIVED] code=" + code
                + " from Peer " + reporterPeerId
                + (targetPeerId != -1 ? " target=Peer " + targetPeerId : "")
                + " detail=" + detail);

        // When another peer reports TIMEOUT, independently PING the suspected peer
        if ("TIMEOUT".equals(code) && targetPeerId != -1 && targetPeerId != localPeerId) {
            startPingCheck(targetPeerId);
        }
    }

    private void startPingCheck(int targetPeerId) {
        PeerSession target = sessionManager.getSession(String.valueOf(targetPeerId));
        if (target == null || target.isDisconnected()) {
            return;
        }

        if (checkingPeers.contains(targetPeerId)) {
            return; // Already pinging this peer
        }

        checkingPeers.add(targetPeerId);
        pongReceivedFrom.remove(targetPeerId);

        // Attempt 1
        sendPing(target);

        timer.schedule(new TimerTask() {
            @Override
            public void run() {
                onFirstPingTimeout(targetPeerId);
            }
        }, PING_TIMEOUT_MS);
    }

    private void onFirstPingTimeout(int targetPeerId) {
        if (!checkingPeers.contains(targetPeerId) || pongReceivedFrom.contains(targetPeerId)) {
            return;
        }

        PeerSession target = sessionManager.getSession(String.valueOf(targetPeerId));
        if (target == null || target.isDisconnected()) {
            return;
        }

        // Retry once after 5 seconds
        System.out.println("[PING RETRY] No PONG from Peer " + targetPeerId + ", retrying once...");
        sendPing(target);

        timer.schedule(new TimerTask() {
            @Override
            public void run() {
                onSecondPingTimeout(targetPeerId);
            }
        }, PING_TIMEOUT_MS);
    }

    private void onSecondPingTimeout(int targetPeerId) {
        if (!checkingPeers.contains(targetPeerId) || pongReceivedFrom.contains(targetPeerId)) {
            return;
        }

        System.out.println("[PING FAILED] Peer " + targetPeerId + " did not reply after retry.");
        castVote(targetPeerId, true); // Vote DEAD
    }

    private void sendPing(PeerSession target) {
        String payload = String.format(
                Locale.ROOT,
                "{\"target_peer\":%d,\"ts\":%d}",
                target.getManifestPeerId(),
                System.currentTimeMillis()
        );
        sendUnreliablePacket(MessageType.PING, target, payload);
        System.out.println("[PING SENT] -> Peer " + target.getManifestPeerId());
    }

    private void handlePing(int senderPeerId, String payload) {
        PeerSession sender = sessionManager.getSession(String.valueOf(senderPeerId));
        if (sender != null && !sender.isDisconnected()) {
            long ts = extractLongField(payload, "ts", System.currentTimeMillis());
            String pongPayload = String.format(
                    Locale.ROOT,
                    "{\"target_peer\":%d,\"ts\":%d}",
                    senderPeerId,
                    ts
            );
            sendUnreliablePacket(MessageType.PONG, sender, pongPayload);
        }
    }

    private void handlePong(int responderPeerId) {
        System.out.println("[PONG RECEIVED] <- Peer " + responderPeerId);
        pongReceivedFrom.add(responderPeerId);

        if (checkingPeers.contains(responderPeerId)) {
            castVote(responderPeerId, false); // Vote ALIVE
        }
    }

    private void castVote(int targetPeerId, boolean isDead) {
        if (votedForTarget.contains(targetPeerId)) {
            return; // Already voted for this target
        }
        votedForTarget.add(targetPeerId);

        String vote = isDead ? "DEAD" : "ALIVE";
        recordVote(targetPeerId, localPeerId, isDead);

        String payload = String.format(
                Locale.ROOT,
                "{\"action\":\"VOTE\",\"target_peer\":%d,\"voter\":%d,\"vote\":\"%s\"}",
                targetPeerId, localPeerId, vote
        );
        broadcastReliable(MessageType.DISCONNECT, payload);
        checkConsensus(targetPeerId);
    }

    private void handleDisconnect(int senderPeerId, String payload) {
        String action = extractStringField(payload, "action", "AGREED");
        int targetPeerId = extractIntField(payload, "target_peer", senderPeerId);

        if ("VOTE".equals(action)) {
            int voterId = extractIntField(payload, "voter", senderPeerId);
            String vote = extractStringField(payload, "vote", "DEAD");
            boolean isDead = "DEAD".equalsIgnoreCase(vote);
            recordVote(targetPeerId, voterId, isDead);
            checkConsensus(targetPeerId);
        } else if ("AGREED".equals(action)) {
            checkConsensus(targetPeerId);
        }
    }

    private void recordVote(int targetPeerId, int voterId, boolean isDead) {
        if (isDead) {
            deadVotes.computeIfAbsent(targetPeerId, k -> new HashSet<>()).add(voterId);
        } else {
            aliveVotes.computeIfAbsent(targetPeerId, k -> new HashSet<>()).add(voterId);
        }
    }

    private void checkConsensus(int targetPeerId) {
        PeerSession target = sessionManager.getSession(String.valueOf(targetPeerId));
        if (target == null || target.isDisconnected()) {
            cleanupIncident(targetPeerId);
            return;
        }

        // Count active peers (excluding the suspected target peer)
        int activeVoters = 0;
        List<PeerSession> sessions = new ArrayList<>(sessionManager.getAllSessions());
        for (PeerSession s : sessions) {
            if (!s.isDisconnected() && s.getManifestPeerId() != targetPeerId) {
                activeVoters++;
            }
        }
        if (localPeerId != targetPeerId) {
            activeVoters++;
        }

        int majority = (activeVoters / 2) + 1;
        int deadCount = deadVotes.containsKey(targetPeerId) ? deadVotes.get(targetPeerId).size() : 0;
        int aliveCount = aliveVotes.containsKey(targetPeerId) ? aliveVotes.get(targetPeerId).size() : 0;

        if (deadCount >= majority) {
            finalizeDisconnect(target);
        } else if (aliveCount >= majority) {
            System.out.println("[CONSENSUS] Peer " + targetPeerId + " is ALIVE.");
            cleanupIncident(targetPeerId);
        }
    }

    private void finalizeDisconnect(PeerSession target) {
        int targetPeerId = target.getManifestPeerId();
        if (target.isDisconnected()) {
            cleanupIncident(targetPeerId);
            return;
        }

        target.markDisconnected();
        String agreedPayload = String.format(
                Locale.ROOT,
                "{\"action\":\"AGREED\",\"target_peer\":%d}",
                targetPeerId
        );
        broadcastReliable(MessageType.DISCONNECT, agreedPayload);
        System.out.println("[DISCONNECT CONSENSUS] Peer " + targetPeerId + " (" + target.getDisplayName() + ") removed from active mesh.");
        cleanupIncident(targetPeerId);

        if (onPeerDisconnected != null) {
            onPeerDisconnected.accept(targetPeerId);
        }
    }

    private void cleanupIncident(int targetPeerId) {
        checkingPeers.remove(targetPeerId);
        pongReceivedFrom.remove(targetPeerId);
        votedForTarget.remove(targetPeerId);
        deadVotes.remove(targetPeerId);
        aliveVotes.remove(targetPeerId);
    }

    private void broadcastReliable(MessageType type, String payload) {
        List<PeerSession> sessions = new ArrayList<>(sessionManager.getAllSessions());
        for (PeerSession session : sessions) {
            if (!session.isDisconnected()) {
                try {
                    transport.sendReliableMessage(type, payload, session.getAddress(), session.getPort());
                } catch (Exception e) {
                    System.out.println("Failed to send " + type + " to Peer " + session.getManifestPeerId() + ": " + e.getMessage());
                }
            }
        }
    }

    private void sendUnreliablePacket(MessageType type, PeerSession target, String payload) {
        try {
            transport.sendUnreliableMessage(type, payload, target.getAddress(), target.getPort());
        } catch (Exception e) {
            System.out.println("Failed to send " + type + " to Peer " + target.getManifestPeerId() + ": " + e.getMessage());
        }
    }

    private String extractStringField(String json, String field, String defaultValue) {
        if (json == null) return defaultValue;
        Matcher m = Pattern.compile("\"" + field + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").matcher(json);
        return m.find() ? m.group(1) : defaultValue;
    }

    private int extractIntField(String json, String field, int defaultValue) {
        if (json == null) return defaultValue;
        Matcher m = Pattern.compile("\"" + field + "\"\\s*:\\s*(-?\\d+)").matcher(json);
        return m.find() ? Integer.parseInt(m.group(1)) : defaultValue;
    }

    private long extractLongField(String json, String field, long defaultValue) {
        if (json == null) return defaultValue;
        Matcher m = Pattern.compile("\"" + field + "\"\\s*:\\s*(-?\\d+)").matcher(json);
        return m.find() ? Long.parseLong(m.group(1)) : defaultValue;
    }

    public void stop() {
        timer.cancel();
    }
}