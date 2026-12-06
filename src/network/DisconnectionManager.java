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
    private final Map<Integer, Set<Long>> pendingPingTimestamps = new HashMap<>();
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
        broadcastReliableExcept(MessageType.ERROR, payload, targetPeerId);
    }

    // Reports a timeout for a peer and starts mesh-wide PING/PONG verification.
    public void reportTimeout(int targetPeerId, String reason) {
        PeerSession target = sessionManager.getSession(String.valueOf(targetPeerId));

        if (target == null || target.isDisconnected()) {
            System.out.println("[DISCONNECT] Peer " + targetPeerId + " is not available.");
            return;
        }

        // Do not create another incident if this peer is already being checked.
        if (!startPingCheck(targetPeerId)) {
            System.out.println("[TIMEOUT IGNORED] Peer " + targetPeerId
                    + " already has an active timeout check.");
            return;
        }

        String incidentId = java.util.UUID.randomUUID()
                .toString().replace("-", "").substring(0, 16);

        System.out.println("[TIMEOUT REPORTED] Checking reachability of Peer " + targetPeerId);
        sendError("TIMEOUT", targetPeerId, reason, incidentId);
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
            handlePong(senderPeerId, payload);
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

    private synchronized boolean startPingCheck(int targetPeerId) {
        PeerSession target = sessionManager.getSession(String.valueOf(targetPeerId));

        if (target == null || target.isDisconnected()) {
            return false;
        }

        if (checkingPeers.contains(targetPeerId)) {
            return false;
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

        return true;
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
        int peerId = target.getManifestPeerId();
        long sentAtMs = System.currentTimeMillis();

        synchronized (pendingPingTimestamps) {
            pendingPingTimestamps
                    .computeIfAbsent(peerId, k -> new HashSet<>())
                    .add(sentAtMs);
        }

        String payload = String.format(
                Locale.ROOT,
                "{\"sent_at_ms\":%d}",
                sentAtMs
        );

        sendUnreliablePacket(MessageType.PING, target, payload);

        System.out.println("[PING SENT] -> Peer " + peerId
                + " | sent_at_ms=" + sentAtMs);
    }

    private void handlePing(int senderPeerId, String payload) {
        PeerSession sender =
                sessionManager.getSession(String.valueOf(senderPeerId));

        if (sender == null || sender.isDisconnected()) {
            return;
        }

        long sentAtMs = extractLongField(payload, "sent_at_ms", -1);

        if (sentAtMs < 0) {
            System.out.println("[PING ERROR] Invalid PING timestamp from Peer "
                    + senderPeerId);
            return;
        }

        String pongPayload = String.format(
                Locale.ROOT,
                "{\"echo_sent_at_ms\":%d}",
                sentAtMs
        );

        sendUnreliablePacket(MessageType.PONG, sender, pongPayload);

        System.out.println("[PONG SENT] -> Peer " + senderPeerId
                + " | echo_sent_at_ms=" + sentAtMs);
    }

    private void handlePong(int responderPeerId, String payload) {
        long echoedTimestamp =
                extractLongField(payload, "echo_sent_at_ms", -1);

        boolean matched = false;

        synchronized (pendingPingTimestamps) {
            Set<Long> timestamps =
                    pendingPingTimestamps.get(responderPeerId);

            if (timestamps != null) {
                matched = timestamps.remove(echoedTimestamp);

                if (timestamps.isEmpty()) {
                    pendingPingTimestamps.remove(responderPeerId);
                }
            }
        }

        if (!matched) {
            System.out.println("[PONG IGNORED] Invalid or unmatched timestamp from Peer "
                    + responderPeerId);
            return;
        }

        long rtt = System.currentTimeMillis() - echoedTimestamp;

        System.out.println("[PONG RECEIVED] <- Peer " + responderPeerId
                + " | RTT=" + rtt + " ms");

        pongReceivedFrom.add(responderPeerId);

        if (checkingPeers.contains(responderPeerId)) {
            castVote(responderPeerId, false);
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
        broadcastReliableExcept(MessageType.DISCONNECT, payload, targetPeerId);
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

    private synchronized void checkConsensus(int targetPeerId) {
        PeerSession target = sessionManager.getSession(String.valueOf(targetPeerId));

        if (target == null || target.isDisconnected()) {
            cleanupIncident(targetPeerId);
            return;
        }

        // Include only peers that are still considered reachable.
        Set<Integer> activeVoters = new HashSet<>();

        for (PeerSession session : sessionManager.getAllSessions()) {
            int peerId = session.getManifestPeerId();

            if (peerId == targetPeerId
                    || session.isDisconnected()
                    || hasLocalDeadVote(peerId)) {
                continue;
            }

            activeVoters.add(peerId);
        }

        // Ensure the local peer is counted exactly once.
        if (localPeerId != targetPeerId) {
            activeVoters.add(localPeerId);
        }

        Set<Integer> dead = deadVotes.getOrDefault(targetPeerId, new HashSet<>());
        Set<Integer> alive = aliveVotes.getOrDefault(targetPeerId, new HashSet<>());

        int deadCount = 0;
        int aliveCount = 0;

        for (int voterId : activeVoters) {
            if (dead.contains(voterId)) {
                deadCount++;
            }
            if (alive.contains(voterId)) {
                aliveCount++;
            }
        }

        System.out.println("[CONSENSUS CHECK] Peer " + targetPeerId
                + " | active voters=" + activeVoters
                + " | dead votes=" + deadCount
                + " | alive votes=" + aliveCount);

        // Every remaining live peer must confirm the failure.
        if (!activeVoters.isEmpty() && deadCount == activeVoters.size()) {
            finalizeDisconnect(target);
        } else if (aliveCount >= (activeVoters.size() / 2) + 1) {
            System.out.println("[CONSENSUS] Peer " + targetPeerId + " is ALIVE.");
            cleanupIncident(targetPeerId);
        }
    }

    private boolean hasLocalDeadVote(int peerId) {
        Set<Integer> votes = deadVotes.get(peerId);
        return votes != null && votes.contains(localPeerId);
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

        // Re-check other pending incidents because the active peer count changed.
        for (Integer pendingTarget : new HashSet<>(checkingPeers)) {
            checkConsensus(pendingTarget);
        }
    }

    private void cleanupIncident(int targetPeerId) {
        checkingPeers.remove(targetPeerId);
        pongReceivedFrom.remove(targetPeerId);

        synchronized (pendingPingTimestamps) {
            pendingPingTimestamps.remove(targetPeerId);
        }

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

    private void broadcastReliableExcept(
            MessageType type,
            String payload,
            int excludedPeerId) {

        List<PeerSession> sessions = new ArrayList<>(sessionManager.getAllSessions());

        for (PeerSession session : sessions) {
            if (session.isDisconnected()
                    || session.getManifestPeerId() == excludedPeerId) {
                continue;
            }

            try {
                transport.sendReliableMessage(
                        type,
                        payload,
                        session.getAddress(),
                        session.getPort()
                );
            } catch (Exception e) {
                System.out.println("Failed to send " + type
                        + " to Peer " + session.getManifestPeerId()
                        + ": " + e.getMessage());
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