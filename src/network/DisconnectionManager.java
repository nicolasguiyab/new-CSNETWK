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
    private final Map<String, TimeoutIncident> timeoutIncidents =
            new HashMap<>();

    private final Map<Integer, Set<String>> incidentsByTarget =
            new HashMap<>();

    private final Set<String> resolvedTimeoutIncidents =
            new HashSet<>();
    private final Set<Integer> pongReceivedFrom = new HashSet<>();
    // Tracks outstanding PING timestamps for each peer.
    private final Map<Integer, Set<Long>> pendingPingTimestamps =
            new HashMap<>();
    private final Map<Integer, Set<Long>> TimeoutPingTimestamps = new HashMap<>();
    private final Set<Integer> votedForTarget = new HashSet<>();
    private final Map<Integer, Set<Integer>> deadVotes = new HashMap<>();
    private final Map<Integer, Set<Integer>> aliveVotes = new HashMap<>();

    private static class TimeoutIncident {
        private final int targetPeerId;
        private final String detail;

        // Peers that have reported this exact incident.
        private final Set<Integer> reporters = new HashSet<>();

        // Local PING-check state for this incident.
        private boolean pingCheckStarted = false;
        private int pingAttempts = 0;
        private long lastPingTimestamp = -1L;
        private final Set<Long> pingTimestamps = new HashSet<>();

        private boolean resolvedAlive = false;
        private boolean localReportSent = false;

        private TimeoutIncident(int targetPeerId, String detail) {
            this.targetPeerId = targetPeerId;
            this.detail = detail;
        }
    }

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

    public void startResourceTimeoutIncident(
            int targetPeerId,
            String detail,
            String incidentId) {

        PeerSession target =
                sessionManager.getSession(String.valueOf(targetPeerId));

        if (target == null || target.isDisconnected()) {
            System.out.println(
                    "[TIMEOUT INCIDENT] Target Peer "
                            + targetPeerId + " is unavailable."
            );
            return;
        }

        if (incidentId == null
                || !incidentId.matches("[0-9a-fA-F]{16}")) {
            System.out.println(
                    "[TIMEOUT INCIDENT] Invalid incident ID."
            );
            return;
        }

        if (ringAssignment == null) {
            System.out.println(
                    "[TIMEOUT INCIDENT] Ring assignment is unavailable."
            );
            return;
        }

        int offendingSeat =
                ringAssignment.getSeatForPeer(targetPeerId);

        if (offendingSeat < 0) {
            System.out.println(
                    "[TIMEOUT INCIDENT] Could not determine target seat."
            );
            return;
        }

        TimeoutIncident incident =
                new TimeoutIncident(targetPeerId, detail);

        // The originating peer is the first reporter.
        incident.reporters.add(localPeerId);

        synchronized (this) {
            if (resolvedTimeoutIncidents.contains(incidentId)
                    || timeoutIncidents.containsKey(incidentId)) {
                System.out.println(
                        "[TIMEOUT INCIDENT] Duplicate incident ignored: "
                                + incidentId
                );
                return;
            }

            timeoutIncidents.put(incidentId, incident);

            incidentsByTarget
                    .computeIfAbsent(targetPeerId, k -> new HashSet<>())
                    .add(incidentId);
        }

        String escapedDetail = detail
                .replace("\\", "\\\\")
                .replace("\"", "\\\"");

        String payload = String.format(
                Locale.ROOT,
                "{\"code\":\"TIMEOUT\",\"offending_peer\":%d,"
                        + "\"detail\":\"%s\",\"incident_id\":\"%s\"}",
                offendingSeat,
                escapedDetail,
                incidentId
        );

        System.out.println(
                "[TIMEOUT INCIDENT STARTED] Target Peer "
                        + targetPeerId
                        + " | Seat " + offendingSeat
                        + " | Incident " + incidentId
        );

        // Do not send the report to the suspected unresponsive peer.
        broadcastReliableExcept(
                MessageType.ERROR,
                payload,
                targetPeerId
        );
    }

    private void startIncidentPing(String incidentId) {
        TimeoutIncident incident;

        synchronized (this) {
            incident = timeoutIncidents.get(incidentId);

            if (incident == null
                    || incident.pingCheckStarted
                    || incident.resolvedAlive
                    || incident.localReportSent) {
                return;
            }

            incident.pingCheckStarted = true;
            incident.pingAttempts = 1;
        }

        PeerSession target =
                sessionManager.getSession(
                        String.valueOf(incident.targetPeerId)
                );

        if (target == null || target.isDisconnected()) {
            return;
        }

        long timestamp = sendPing(target);

        synchronized (this) {
            incident.lastPingTimestamp = timestamp;
            incident.pingTimestamps.add(timestamp);
        }

        System.out.println(
                "[INCIDENT PING] Peer " + incident.targetPeerId
                        + " | Incident " + incidentId
                        + " | Attempt 1/2"
        );

        timer.schedule(
                new TimerTask() {
                    @Override
                    public void run() {
                        onIncidentPingTimeout(incidentId, timestamp);
                    }
                },
                PING_TIMEOUT_MS
        );
    }

    private void onIncidentPingTimeout(
            String incidentId,
            long timestamp) {

        TimeoutIncident incident;

        synchronized (this) {
            incident = timeoutIncidents.get(incidentId);

            if (incident == null
                    || incident.resolvedAlive
                    || incident.lastPingTimestamp != timestamp) {
                return;
            }

            if (incident.pingAttempts >= 2) {
                if (incident.localReportSent) {
                    return;
                }

                incident.localReportSent = true;
                incident.reporters.add(localPeerId);
            } else {
                incident.pingAttempts = 2;
            }
        }

        if (incident.pingAttempts == 2
                && !incident.localReportSent) {

            PeerSession target =
                    sessionManager.getSession(
                            String.valueOf(incident.targetPeerId)
                    );

            if (target == null || target.isDisconnected()) {
                return;
            }

            long retryTimestamp = sendPing(target);

            synchronized (this) {
                incident.lastPingTimestamp = retryTimestamp;
                incident.pingTimestamps.add(retryTimestamp);
            }

            System.out.println(
                    "[INCIDENT PING RETRY] Peer "
                            + incident.targetPeerId
                            + " | Incident " + incidentId
                            + " | Attempt 2/2"
            );

            timer.schedule(
                    new TimerTask() {
                        @Override
                        public void run() {
                            onIncidentPingTimeout(incidentId, retryTimestamp);
                        }
                    },
                    PING_TIMEOUT_MS
            );

            return;
        }

        System.out.println(
                "[INCIDENT PING FAILED] Peer "
                        + incident.targetPeerId
                        + " | Incident " + incidentId
        );

        broadcastIncidentCorroboration(incidentId, incident);
    }

    private void broadcastIncidentCorroboration(
            String incidentId,
            TimeoutIncident incident) {

        int offendingSeat =
                ringAssignment.getSeatForPeer(incident.targetPeerId);

        String escapedDetail = incident.detail
                .replace("\\", "\\\\")
                .replace("\"", "\\\"");

        String payload = String.format(
                Locale.ROOT,
                "{\"code\":\"TIMEOUT\",\"offending_peer\":%d,"
                        + "\"detail\":\"%s\",\"incident_id\":\"%s\"}",
                offendingSeat,
                escapedDetail,
                incidentId
        );

        System.out.println(
                "[TIMEOUT CORROBORATION SENT] Target Peer "
                        + incident.targetPeerId
                        + " | Incident " + incidentId
        );

        broadcastReliableExcept(
                MessageType.ERROR,
                payload,
                incident.targetPeerId
        );

        checkIncidentConsensus(incidentId);
    }

    private synchronized void checkIncidentConsensus(String incidentId) {
        if (resolvedTimeoutIncidents.contains(incidentId)) {
            return;
        }

        TimeoutIncident incident =
                timeoutIncidents.get(incidentId);

        if (incident == null || incident.resolvedAlive) {
            return;
        }

        Set<Integer> expectedReporters = new HashSet<>();

        // Include every currently live peer except the suspected target.
        for (PeerSession session : sessionManager.getAllSessions()) {
            int peerId = session.getManifestPeerId();

            if (peerId != incident.targetPeerId
                    && !session.isDisconnected()) {
                expectedReporters.add(peerId);
            }
        }

        // Include this peer exactly once.
        if (localPeerId != incident.targetPeerId) {
            expectedReporters.add(localPeerId);
        }

        System.out.println(
                "[INCIDENT CONSENSUS] Target Peer "
                        + incident.targetPeerId
                        + " | Incident " + incidentId
                        + " | Required reporters=" + expectedReporters
                        + " | Received reporters=" + incident.reporters
        );

        // Every remaining live peer must independently corroborate.
        if (!incident.reporters.containsAll(expectedReporters)) {
            return;
        }

        PeerSession target =
                sessionManager.getSession(
                        String.valueOf(incident.targetPeerId)
                );

        if (target == null || target.isDisconnected()) {
            return;
        }

        resolvedTimeoutIncidents.add(incidentId);

        System.out.println(
                "[INCIDENT CONSENSUS REACHED] Target Peer "
                        + incident.targetPeerId
                        + " | Incident " + incidentId
        );

        finalizeDisconnect(target);
    }

    // Reports a timeout for a peer and starts mesh-wide PING/PONG verification.
    // Called when this peer's reliable channel to another peer
// has independently exceeded RETRY_MAX.
    public void reportTimeout(int targetPeerId, String reason) {

        PeerSession target =
                sessionManager.getSession(String.valueOf(targetPeerId));

        if (target == null || target.isDisconnected()) {
            System.out.println(
                    "[TIMEOUT IGNORED] Peer "
                            + targetPeerId + " is unavailable."
            );
            return;
        }

        // Prevent duplicate timeout checks for the same peer.
        if (checkingPeers.contains(targetPeerId)) {
            System.out.println(
                    "[TIMEOUT IGNORED] Peer "
                            + targetPeerId
                            + " already has an active timeout check."
            );
            return;
        }

        // Generate a 16-character hexadecimal incident ID.
        String incidentId = java.util.UUID.randomUUID()
                .toString()
                .replace("-", "")
                .substring(0, 16);

        System.out.println(
                "[TIMEOUT REPORTED] Peer " + targetPeerId
                        + " | Reason: " + reason
                        + " | Incident: " + incidentId
        );

        // Report the timeout to the other peers.
        sendError(
                "TIMEOUT",
                targetPeerId,
                reason,
                incidentId
        );

        // Perform PING/PONG verification with one retry.
        // Do NOT disconnect the target here.
        startPingCheck(targetPeerId);
    }

    /**
     * Sends a diagnostic PING without starting disconnection consensus.
     * A missing PONG only produces a timeout log. It never disconnects
     * the selected peer.
     */
    public void pingPeerForStatus(int targetPeerId) {

        PeerSession target =
                sessionManager.getSession(String.valueOf(targetPeerId));

        if (target == null || target.isDisconnected()) {
            System.out.println(
                    "[PING CHECK] Peer " + targetPeerId
                            + " is unavailable."
            );
            return;
        }

        long sentAtMs = sendPing(target);

        System.out.println(
                "[PING CHECK SENT] Peer " + targetPeerId
                        + " | sent_at_ms=" + sentAtMs
        );

        timer.schedule(new TimerTask() {
            @Override
            public void run() {

                boolean stillPending;

                synchronized (DisconnectionManager.this) {
                    Set<Long> timestamps =
                            pendingPingTimestamps.get(targetPeerId);

                    stillPending = timestamps != null
                            && timestamps.remove(sentAtMs);

                    if (timestamps != null && timestamps.isEmpty()) {
                        pendingPingTimestamps.remove(targetPeerId);
                    }
                }

                if (stillPending) {
                    System.out.println(
                            "[PING CHECK TIMEOUT] Peer " + targetPeerId
                                    + " did not answer. "
                                    + "No disconnection was declared."
                    );
                }
            }
        }, PING_TIMEOUT_MS);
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

    private synchronized void handleError(int reporterPeerId, String payload) {
        String code = extractStringField(payload, "code", "UNKNOWN");
        String detail = extractStringField(payload, "detail", payload);

        System.out.println(
                "[ERROR RECEIVED] code=" + code
                        + " from Peer " + reporterPeerId
                        + " detail=" + detail
        );

        // Only TIMEOUT incidents with a valid incident ID
        // participate in resource-timeout consensus.
        if (!"TIMEOUT".equals(code)) {
            return;
        }

        String incidentId =
                extractStringField(payload, "incident_id", null);

        if (incidentId == null
                || !incidentId.matches("[0-9a-fA-F]{16}")) {
            System.out.println(
                    "[TIMEOUT INCIDENT IGNORED] Missing or invalid incident_id."
            );
            return;
        }

        // The protocol's offending_peer field contains a seat,
        // not a manifest peer ID.
        int offendingSeat =
                extractIntField(payload, "offending_peer", -1);

        if (ringAssignment == null || offendingSeat < 0) {
            System.out.println(
                    "[TIMEOUT INCIDENT IGNORED] Ring assignment or seat is invalid."
            );
            return;
        }

        List<Integer> ring = ringAssignment.getRingOrder();

        if (offendingSeat >= ring.size()) {
            System.out.println(
                    "[TIMEOUT INCIDENT IGNORED] Invalid offending seat: "
                            + offendingSeat
            );
            return;
        }

        int targetPeerId = ring.get(offendingSeat);

        if (targetPeerId == localPeerId
                || targetPeerId == reporterPeerId) {
            System.out.println(
                    "[TIMEOUT INCIDENT IGNORED] Invalid incident target."
            );
            return;
        }

        PeerSession target =
                sessionManager.getSession(String.valueOf(targetPeerId));

        if (target == null || target.isDisconnected()) {
            return;
        }

        TimeoutIncident incident =
                timeoutIncidents.get(incidentId);

        if (incident == null) {
            incident = new TimeoutIncident(targetPeerId, detail);

            timeoutIncidents.put(incidentId, incident);

            incidentsByTarget
                    .computeIfAbsent(targetPeerId, k -> new HashSet<>())
                    .add(incidentId);

        } else if (incident.targetPeerId != targetPeerId) {
            System.out.println(
                    "[TIMEOUT INCIDENT IGNORED] Incident ID target mismatch: "
                            + incidentId
            );
            return;
        }

        boolean added = incident.reporters.add(reporterPeerId);

        if (added) {
            System.out.println(
                    "[TIMEOUT INCIDENT RECORDED] Target Peer "
                            + targetPeerId
                            + " | Incident " + incidentId
                            + " | Reporter Peer " + reporterPeerId
                            + " | Reports=" + incident.reporters
            );
        }

        startIncidentPing(incidentId);
        checkIncidentConsensus(incidentId);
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

    private synchronized long sendPing(PeerSession target) {

        int peerId = target.getManifestPeerId();
        long sentAtMs = System.currentTimeMillis();

        Set<Long> timestamps =
                pendingPingTimestamps.computeIfAbsent(
                        peerId,
                        k -> new HashSet<>()
                );

        while (timestamps.contains(sentAtMs)) {
            sentAtMs++;
        }

        timestamps.add(sentAtMs);

        String payload = String.format(
                Locale.ROOT,
                "{\"sent_at_ms\":%d}",
                sentAtMs
        );

        sendUnreliablePacket(
                MessageType.PING,
                target,
                payload
        );

        System.out.println(
                "[PING SENT] -> Peer " + peerId
                        + " | sent_at_ms=" + sentAtMs
        );

        return sentAtMs;
    }

    private void handlePing(int senderPeerId, String payload) {

        PeerSession sender =
                sessionManager.getSession(String.valueOf(senderPeerId));

        if (sender == null || sender.isDisconnected()) {
            return;
        }

        long sentAtMs =
                extractLongField(payload, "sent_at_ms", -1);

        if (sentAtMs < 0) {
            System.out.println(
                    "[PING ERROR] Invalid timestamp from Peer "
                            + senderPeerId
            );
            return;
        }

        String pongPayload = String.format(
                Locale.ROOT,
                "{\"echo_sent_at_ms\":%d}",
                sentAtMs
        );

        sendUnreliablePacket(
                MessageType.PONG,
                sender,
                pongPayload
        );

        System.out.println(
                "[PONG SENT] -> Peer " + senderPeerId
                        + " | echo_sent_at_ms=" + sentAtMs
        );
    }

    private synchronized void handlePong(
            int responderPeerId,
            String payload) {

        long echoedTimestamp =
                extractLongField(payload, "echo_sent_at_ms", -1);

        if (echoedTimestamp < 0) {
            System.out.println(
                    "[PONG ERROR] Invalid timestamp from Peer "
                            + responderPeerId
            );
            return;
        }

        Set<Long> timestamps =
                pendingPingTimestamps.get(responderPeerId);

        if (timestamps == null
                || !timestamps.remove(echoedTimestamp)) {

            System.out.println(
                    "[PONG IGNORED] Unmatched timestamp from Peer "
                            + responderPeerId
            );
            return;
        }

        if (timestamps.isEmpty()) {
            pendingPingTimestamps.remove(responderPeerId);
        }

        long rtt = System.currentTimeMillis() - echoedTimestamp;

        System.out.println(
                "[PONG RECEIVED] <- Peer " + responderPeerId
                        + " | RTT=" + rtt + " ms"
        );

        // A valid PONG also establishes reachability during an
        // automatic timeout check, if one is currently running.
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
        PeerSession sender =
                sessionManager.getSession(String.valueOf(senderPeerId));

        if (sender == null || sender.isDisconnected()) {
            return;
        }

        String reason =
                extractStringField(payload, "reason", "UNKNOWN");

        System.out.println(
                "[DISCONNECT RECEIVED] Peer "
                        + senderPeerId
                        + " | Reason: " + reason
        );

        finalizeDisconnect(sender);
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

        Set<String> incidentIds =
                incidentsByTarget.remove(targetPeerId);

        if (incidentIds != null) {
            for (String id : incidentIds) {
                timeoutIncidents.remove(id);
                resolvedTimeoutIncidents.add(id);
            }
        }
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