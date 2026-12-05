package ceremony;

import data.Card;
import data.CardDatabase;
import lobby.LobbyManager;
import network.ReliableUDPTransport;
import protocol.Message;
import protocol.MessageType;
import session.PeerSession;
import session.SessionManager;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RandomnessCeremony {

    public static final long T_SEED_TIMEOUT_MS = 10_000L;

    public enum State {
        IDLE,
        COMMITTING,
        REVEALING,
        CONFIRMING,
        COMPLETE,
        ABORTED
    }

    private final int localPeerId;
    private final SessionManager sessionManager;
    private final ReliableUDPTransport transport;
    private final boolean useBothWonderSides;
    private final CardDatabase cardDatabase;

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "7WD-Ceremony-Timer");
        t.setDaemon(true);
        return t;
    });

    private State state = State.IDLE;
    private byte[] localNonce;
    private String localCommitmentHex;

    private final Map<Integer, String> commitmentsByPeerId = new HashMap<>();
    private final Map<Integer, byte[]> verifiedNoncesByPeerId = new HashMap<>();
    private final Map<Integer, String> pendingRevealsHex = new HashMap<>();
    private final Map<Integer, RingConfirmPayload> receivedConfirms = new HashMap<>();

    private RingAssignment ringAssignment;
    private ScheduledFuture<?> activeBarrierTimeout;
    private Consumer<RingAssignment> onCeremonyComplete;

    private record RingConfirmPayload(int seat, String wonderBoard, String wonderSide) {}

    public RandomnessCeremony(
            int localPeerId,
            SessionManager sessionManager,
            ReliableUDPTransport transport,
            boolean useBothWonderSides) {
        this(localPeerId, sessionManager, transport, useBothWonderSides, null);
    }

    public RandomnessCeremony(
            int localPeerId,
            SessionManager sessionManager,
            ReliableUDPTransport transport,
            boolean useBothWonderSides,
            CardDatabase cardDatabase) {
        this.localPeerId = localPeerId;
        this.sessionManager = sessionManager;
        this.transport = transport;
        this.useBothWonderSides = useBothWonderSides;
        this.cardDatabase = cardDatabase;
    }

    public void setOnCeremonyComplete(Consumer<RingAssignment> callback) {
        this.onCeremonyComplete = callback;
    }

    public synchronized State getState() {
        return state;
    }

    public synchronized RingAssignment getRingAssignment() {
        return ringAssignment;
    }

    public synchronized void start() {
        if (state != State.IDLE) return;

        List<Integer> liveIds = getLivePeerIds();
        if (liveIds.size() < LobbyManager.MIN_PLAYERS) {
            abortSession("Insufficient live peers for Randomness Ceremony (" + liveIds.size() + " < 3)");
            return;
        }

        state = State.COMMITTING;
        localNonce = CeremonyDerivation.generateNonce();
        localCommitmentHex = CeremonyDerivation.sha256Hex(localNonce);

        commitmentsByPeerId.put(localPeerId, localCommitmentHex);
        verifiedNoncesByPeerId.put(localPeerId, localNonce);

        System.out.println("[CEREMONY] Step 1: Broadcasting SEED_COMMIT (" + localCommitmentHex.substring(0, 12) + "...)");
        String json = String.format("{\"commitment\":\"%s\"}", localCommitmentHex);
        broadcastToLivePeers(MessageType.SEED_COMMIT, json);

        scheduleBarrierTimeout(State.COMMITTING);
        checkCommitBarrier();
    }

    public synchronized void onPeerDisconnected(int peerId) {
        if (state == State.COMMITTING) {
            checkCommitBarrier();
        } else if (state == State.REVEALING) {
            checkRevealBarrier();
        } else if (state == State.CONFIRMING) {
            checkConfirmBarrier();
        }
    }

    public synchronized void handleMessage(Message msg) {
        int senderId = msg.getSenderPeerId();
        PeerSession senderSession = sessionManager.getSession(String.valueOf(senderId));
        if (senderSession == null || senderSession.isDisconnected()) {
            return;
        }

        switch (msg.getType()) {
            case SEED_COMMIT -> onSeedCommit(senderId, senderSession, msg.getPayload());
            case SEED_REVEAL -> onSeedReveal(senderId, senderSession, msg.getPayload());
            case RING_CONFIRM -> onRingConfirm(senderId, msg.getPayload());
            default -> {}
        }
    }

    private void onSeedCommit(int senderId, PeerSession session, String json) {
        String commitment = extractJsonString(json, "commitment");
        if (commitment == null || !commitment.matches("^[0-9a-fA-F]{64}$")) {
            raiseProtocolViolation("INVALID_COMMITMENT", senderId, "Malformed 64-char SHA-256 commitment");
            markPeerDisconnected(senderId, "Malformed SEED_COMMIT");
            checkCommitBarrier();
            return;
        }

        String normalized = commitment.toLowerCase(Locale.ROOT);
        if (commitmentsByPeerId.containsKey(senderId)) {
            if (!commitmentsByPeerId.get(senderId).equals(normalized)) {
                raiseProtocolViolation("EQUIVOCATION", senderId, "Conflicting SEED_COMMIT received from Peer " + senderId);
                markPeerDisconnected(senderId, "Conflicting SEED_COMMIT");
            }
            return;
        }

        commitmentsByPeerId.put(senderId, normalized);
        session.setSeedCommitment(normalized);

        if (pendingRevealsHex.containsKey(senderId)) {
            String queuedReveal = pendingRevealsHex.remove(senderId);
            verifyRevealAndStore(senderId, session, queuedReveal);
        }

        checkCommitBarrier();
    }

    private void onSeedReveal(int senderId, PeerSession session, String json) {
        String nonceHex = extractJsonString(json, "nonce");
        if (nonceHex == null || !nonceHex.matches("^[0-9a-fA-F]{64}$")) {
            raiseProtocolViolation("COMMITMENT_MISMATCH", senderId, "Malformed 64-char hex nonce in SEED_REVEAL");
            markPeerDisconnected(senderId, "Malformed SEED_REVEAL");
            if (state == State.REVEALING) checkRevealBarrier();
            return;
        }

        if (!commitmentsByPeerId.containsKey(senderId)) {
            pendingRevealsHex.put(senderId, nonceHex);
            return;
        }

        verifyRevealAndStore(senderId, session, nonceHex);
        if (state == State.REVEALING) {
            checkRevealBarrier();
        }
    }

    private void verifyRevealAndStore(int senderId, PeerSession session, String nonceHex) {
        if (verifiedNoncesByPeerId.containsKey(senderId)) {
            return;
        }

        byte[] nonceBytes;
        try {
            nonceBytes = CeremonyDerivation.fromHex(nonceHex);
        } catch (IllegalArgumentException e) {
            raiseProtocolViolation("COMMITMENT_MISMATCH", senderId, "Invalid hex encoding in SEED_REVEAL");
            markPeerDisconnected(senderId, "Invalid hex in SEED_REVEAL");
            return;
        }

        String computedCommit = CeremonyDerivation.sha256Hex(nonceBytes);
        String expectedCommit = commitmentsByPeerId.get(senderId);

        if (!computedCommit.equalsIgnoreCase(expectedCommit)) {
            raiseProtocolViolation(
                    "COMMITMENT_MISMATCH",
                    senderId,
                    "SHA256(SEED_REVEAL) != SEED_COMMIT for Peer " + senderId
            );
            markPeerDisconnected(senderId, "SEED_REVEAL commitment mismatch");
            return;
        }

        verifiedNoncesByPeerId.put(senderId, nonceBytes);
        session.setSeedNonceHex(nonceHex.toLowerCase(Locale.ROOT));
    }

    private void checkCommitBarrier() {
        if (state != State.COMMITTING) return;

        List<Integer> liveIds = getLivePeerIds();
        if (liveIds.size() < LobbyManager.MIN_PLAYERS) {
            abortSession("Live player count dropped below minimum (" + liveIds.size() + " < 3)");
            return;
        }

        if (commitmentsByPeerId.keySet().containsAll(liveIds)) {
            cancelBarrierTimeout();
            transitionToReveal();
        }
    }

    private void transitionToReveal() {
        state = State.REVEALING;
        String localNonceHex = CeremonyDerivation.toHex(localNonce);
        System.out.println("[CEREMONY] Step 2: All commits collected. Broadcasting SEED_REVEAL (" + localNonceHex.substring(0, 12) + "...)");
        String json = String.format("{\"nonce\":\"%s\"}", localNonceHex);
        broadcastToLivePeers(MessageType.SEED_REVEAL, json);

        scheduleBarrierTimeout(State.REVEALING);
        checkRevealBarrier();
    }

    private void checkRevealBarrier() {
        if (state != State.REVEALING) return;

        List<Integer> liveIds = getLivePeerIds();
        if (liveIds.size() < LobbyManager.MIN_PLAYERS) {
            abortSession("Live player count dropped below minimum during reveal (" + liveIds.size() + " < 3)");
            return;
        }

        if (verifiedNoncesByPeerId.keySet().containsAll(liveIds)) {
            cancelBarrierTimeout();
            computeSeedAndConfirmRing(liveIds);
        }
    }

    private void computeSeedAndConfirmRing(List<Integer> liveIds) {
        Map<Integer, byte[]> activeNonces = new HashMap<>();
        for (int pid : liveIds) {
            activeNonces.put(pid, verifiedNoncesByPeerId.get(pid));
        }

        byte[] sharedSeed = CeremonyDerivation.computeSharedSeed(activeNonces);
        List<String> boardNames = CeremonyDerivation.OFFICIAL_WONDERS;
        List<String> guildNames = CeremonyDerivation.OFFICIAL_GUILDS;
        if (cardDatabase != null
                && !cardDatabase.getAllWonderBoardNames().isEmpty()
                && !cardDatabase.getAllGuilds().isEmpty()) {
            boardNames = cardDatabase.getAllWonderBoardNames();
            guildNames = cardDatabase.getAllGuilds().stream().map(Card::getName).toList();
        }

        this.ringAssignment = CeremonyDerivation.deriveAll(
                sharedSeed, localPeerId, liveIds, useBothWonderSides, boardNames, guildNames
        );

        for (PeerSession session : sessionManager.getAllSessions()) {
            int pid = session.getManifestPeerId();
            if (!session.isDisconnected() && ringAssignment.getRingOrder().contains(pid)) {
                session.setSeat(ringAssignment.getSeatForPeer(pid));
                RingAssignment.WonderAssignment wa = ringAssignment.getWonderForPeer(pid);
                if (wa != null) {
                    session.setWonderBoard(wa.boardName());
                    session.setWonderSide(wa.side());
                }
            }
        }

        System.out.println("\n" + ringAssignment.toSummaryString() + "\n");

        state = State.CONFIRMING;
        RingAssignment.WonderAssignment myWonder = ringAssignment.getWonderForPeer(localPeerId);
        receivedConfirms.put(localPeerId, new RingConfirmPayload(
                ringAssignment.getLocalSeat(), myWonder.boardName(), myWonder.side()
        ));

        String json = String.format(
                "{\"seat\":%d,\"wonder_board\":\"%s\",\"wonder_side\":\"%s\"}",
                ringAssignment.getLocalSeat(),
                myWonder.boardName(),
                myWonder.side()
        );
        System.out.println("[CEREMONY] Step 3: Broadcasting RING_CONFIRM -> " + json);
        broadcastToLivePeers(MessageType.RING_CONFIRM, json);

        scheduleBarrierTimeout(State.CONFIRMING);
        checkConfirmBarrier();
    }

    private void onRingConfirm(int senderId, String json) {
        int seat = extractJsonInt(json, "seat");
        String board = extractJsonString(json, "wonder_board");
        String side = extractJsonString(json, "wonder_side");

        if (seat < 0 || board == null || side == null) {
            raiseProtocolViolation("PROTOCOL_VIOLATION", senderId, "Malformed RING_CONFIRM payload from Peer " + senderId);
            return;
        }

        receivedConfirms.put(senderId, new RingConfirmPayload(seat, board, side));
        if (state == State.CONFIRMING) {
            checkConfirmBarrier();
        }
    }

    private void checkConfirmBarrier() {
        if (state != State.CONFIRMING || ringAssignment == null) return;

        List<Integer> liveIds = getLivePeerIds();
        if (liveIds.size() < LobbyManager.MIN_PLAYERS) {
            abortSession("Live player count dropped below minimum during confirm (" + liveIds.size() + " < 3)");
            return;
        }

        for (int pid : liveIds) {
            RingConfirmPayload confirm = receivedConfirms.get(pid);
            if (confirm == null) {
                return;
            }

            int expectedSeat = ringAssignment.getSeatForPeer(pid);
            RingAssignment.WonderAssignment expectedWonder = ringAssignment.getWonderForPeer(pid);

            if (confirm.seat() != expectedSeat
                    || !expectedWonder.boardName().equals(confirm.wonderBoard())
                    || !expectedWonder.side().equalsIgnoreCase(confirm.wonderSide())) {
                raiseProtocolViolation(
                        "PROTOCOL_VIOLATION",
                        pid,
                        String.format(
                                "RING_CONFIRM mismatch for Peer %d: received (seat=%d, board=%s, side=%s), expected (seat=%d, board=%s, side=%s)",
                                pid, confirm.seat(), confirm.wonderBoard(), confirm.wonderSide(),
                                expectedSeat, expectedWonder.boardName(), expectedWonder.side()
                        )
                );
                abortSession("RING_CONFIRM disagreement with Peer " + pid);
                return;
            }

            PeerSession session = sessionManager.getSession(String.valueOf(pid));
            if (session != null) {
                session.markRingConfirmed();
            }
        }

        cancelBarrierTimeout();
        state = State.COMPLETE;
        System.out.println("[CEREMONY COMPLETE] All peers verified Ring order, Wonders, and Guilds!");
        if (onCeremonyComplete != null) {
            onCeremonyComplete.accept(ringAssignment);
        }
    }

    private void scheduleBarrierTimeout(State expectedState) {
        cancelBarrierTimeout();
        activeBarrierTimeout = scheduler.schedule(() -> handleBarrierTimeout(expectedState),
                T_SEED_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    private void cancelBarrierTimeout() {
        if (activeBarrierTimeout != null) {
            activeBarrierTimeout.cancel(false);
            activeBarrierTimeout = null;
        }
    }

    private synchronized void handleBarrierTimeout(State timedOutState) {
        if (state != timedOutState) return;

        List<Integer> liveIds = getLivePeerIds();
        for (int pid : liveIds) {
            if (pid == localPeerId) continue;
            boolean responded = switch (timedOutState) {
                case COMMITTING -> commitmentsByPeerId.containsKey(pid);
                case REVEALING -> verifiedNoncesByPeerId.containsKey(pid);
                case CONFIRMING -> receivedConfirms.containsKey(pid);
                default -> true;
            };
            if (!responded) {
                markPeerDisconnected(pid, "Timed out after " + T_SEED_TIMEOUT_MS + "ms during " + timedOutState);
            }
        }

        if (timedOutState == State.COMMITTING) checkCommitBarrier();
        else if (timedOutState == State.REVEALING) checkRevealBarrier();
        else if (timedOutState == State.CONFIRMING) checkConfirmBarrier();
    }

    private void markPeerDisconnected(int peerId, String reason) {
        PeerSession session = sessionManager.getSession(String.valueOf(peerId));
        if (session != null && !session.isDisconnected()) {
            session.markDisconnected();
            System.out.println("[DISCONNECTED] Peer " + peerId + " marked DISCONNECTED: " + reason);
        }
    }

    private void raiseProtocolViolation(String code, int offendingPeerId, String detail) {
        int reportedOffender = offendingPeerId;
        if (ringAssignment != null) {
            int seat = ringAssignment.getSeatForPeer(offendingPeerId);
            if (seat >= 0) reportedOffender = seat;
        }
        System.err.println("[PROTOCOL_VIOLATION] code=" + code + " offending_peer=" + reportedOffender + " detail=" + detail);
        String json = String.format(
                "{\"code\":\"%s\",\"offending_peer\":%d,\"detail\":\"%s\"}",
                code, reportedOffender, detail.replace("\"", "\\\"")
        );
        broadcastToLivePeers(MessageType.ERROR, json);
    }

    private void abortSession(String reason) {
        cancelBarrierTimeout();
        state = State.ABORTED;
        System.err.println("[SESSION ABORTED] " + reason);
        String json = String.format(
                "{\"code\":\"SESSION_ABORT\",\"offending_peer\":0,\"detail\":\"%s\"}",
                reason.replace("\"", "\\\"")
        );
        broadcastToLivePeers(MessageType.ERROR, json);
    }

    private List<Integer> getLivePeerIds() {
        Set<Integer> ids = new TreeSet<>();
        ids.add(localPeerId);
        for (PeerSession session : sessionManager.getAllSessions()) {
            if (!session.isDisconnected()) {
                ids.add(session.getManifestPeerId());
            }
        }
        return new ArrayList<>(ids);
    }

    private void broadcastToLivePeers(MessageType type, String jsonPayload) {
        for (PeerSession session : sessionManager.getAllSessions()) {
            if (!session.isDisconnected()) {
                try {
                    transport.sendReliableMessage(type, jsonPayload, session.getAddress(), session.getPort());
                } catch (Exception e) {
                    System.out.println("Failed sending " + type + " to Peer " + session.getManifestPeerId() + ": " + e.getMessage());
                }
            }
        }
    }

    public void shutdown() {
        cancelBarrierTimeout();
        scheduler.shutdownNow();
    }

    private String extractJsonString(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private int extractJsonInt(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(\\d+)").matcher(json);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }
}