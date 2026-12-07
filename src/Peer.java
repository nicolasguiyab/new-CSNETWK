import ceremony.RandomnessCeremony;
import ceremony.RingAssignment;

import data.CardDatabase;
import data.WonderBoard;
import data.ResourceType;
import data.Card;
import data.WonderStage;

import lobby.*;

import network.DisconnectionManager;
import network.ReceivedMessage;
import network.ReliableUDPTransport;

import protocol.Message;
import protocol.MessageType;

import scoring.ScoringManager;

import session.PeerSession;
import session.SessionManager;

import game.*;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import java.net.DatagramSocket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public class Peer {

    private final String displayName;
    private final int gamePort;
    private final int lobbyPort;
    private final byte[] sessionId;
    private final String localLobbyPeerId;
    private final boolean useBothWonderSides;

    private int localManifestPeerId = -1;
    private volatile boolean verbose;

    private final Object stateLock = new Object();

    private final LobbyManager lobbyManager;
    private final LobbyService lobbyService;
    private final SessionManager sessionManager;
    private final CardDatabase cardDatabase;
    private final Set<String> processedActionAnnouncements = new HashSet<>();

    // Out-of-order draft packet buffers
    private final Map<Integer, Message> deferredCardCommits = new HashMap<>();
    private final Map<Integer, Message> deferredCardReveals = new HashMap<>();
    private final Map<Integer, Message> deferredActionAnnounces = new HashMap<>();

    private DatagramSocket gameSocket;
    private ReliableUDPTransport transport;
    private DisconnectionManager disconnectionManager;
    private ScoringManager scoringManager;
    private Consumer<String> chatListener;
    private RandomnessCeremony randomnessCeremony;
    private RingAssignment ringAssignment;
    private final DraftManager draftManager = new DraftManager();
    private WonderBoard localWonderBoard;
    private List<String> currentHand = List.of();
    private List<String> age2Deck = List.of();
    private List<String> age3Deck = List.of();
    private int currentAge = 0;
    private PendingBuild pendingBuild;
    private GameManager gameManager;
    private volatile boolean sessionAborted = false;

    // AGE_END synchronization
    private final Map<Integer, Integer> ageEndShields = new ConcurrentHashMap<>();
    private boolean localAgeEndSent = false;

    // HAND_PASS synchronization
    private final Set<Integer> receivedHandPasses = new HashSet<>();
    private boolean localHandPassSent = false;
    private List<String> incomingHand = new ArrayList<>();
    private final List<ResourcePurchase> currentBuildPurchases =
            new ArrayList<>();
    private final ScheduledExecutorService tradeTimeoutExecutor =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "trade-timeout");
                thread.setDaemon(true);
                return thread;
            });

    public Peer(String displayName, String roomCode, int gamePort, int lobbyPort, boolean verbose) throws Exception {
        this(displayName, roomCode, gamePort, lobbyPort, verbose, false, "resources");
    }

    public Peer(
            String displayName,
            String roomCode,
            int gamePort,
            int lobbyPort,
            boolean verbose,
            boolean useBothWonderSides,
            String resourcesDir) throws Exception {
        this.displayName = displayName;
        this.gamePort = gamePort;
        this.lobbyPort = lobbyPort;
        this.verbose = verbose;
        this.useBothWonderSides = useBothWonderSides;
        this.sessionId = deriveSessionId(roomCode);
        this.localLobbyPeerId = generateRandomHex(16);

        this.cardDatabase = new CardDatabase();
        this.gameManager = new GameManager(cardDatabase);
        try {
            this.cardDatabase.loadAll(resourcesDir);
        } catch (Exception e) {
            System.out.println("[WARN] Could not load CSV card data from '" + resourcesDir + "': " + e.getMessage());
        }

        this.lobbyManager = new LobbyManager();
        this.sessionManager = new SessionManager();
        this.lobbyService = new LobbyService(
                sessionId, localLobbyPeerId, displayName, gamePort, lobbyPort, lobbyManager, verbose
        );
        this.lobbyService.setOnLobbyClosed(this::onLobbyClosed);
    }

    private byte[] deriveSessionId(String roomCode) throws Exception {
        byte[] full = MessageDigest.getInstance("SHA-256").digest(roomCode.getBytes(StandardCharsets.UTF_8));
        return Arrays.copyOf(full, 16);
    }

    private String generateRandomHex(int numBytes) {
        byte[] b = new byte[numBytes];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x & 0xFF));
        return sb.toString();
    }

    public void start() throws Exception {
        System.out.println("=== 7WD PEER (" + displayName + ") | Port: " + gamePort + " | Verbose: " + verbose + " ===");
        lobbyService.start();
        System.out.println("Commands: /roster | /start | /sessions | /ring | /hand | /draft start | /choose | /gamestate | /send | /group | /timeout | /error | /score | /scores | /verbose on|off | /quit");
    }

    private void onLobbyClosed(Map<Integer, PeerInfo> manifest) {
        try {
            System.out.println("\n[PHASE] Lobby closed! Starting Session Discovery (HELLO)...");
            for (Map.Entry<Integer, PeerInfo> entry : manifest.entrySet()) {
                if (entry.getValue().getLobbyPeerId().equals(localLobbyPeerId)) {
                    localManifestPeerId = entry.getKey();
                } else {
                    PeerInfo info = entry.getValue();
                    sessionManager.addSession(
                            String.valueOf(entry.getKey()),
                            info.getDisplayName(),
                            info.getAddress(),
                            info.getPort()
                    );
                }
            }

            gameManager.initializePlayers(manifest.keySet());

            System.out.println(
                    "[GAME STATE] Initialized "
                            + gameManager.getAllPlayerStates().size()
                            + " player states."
            );

            gameSocket = new DatagramSocket(gamePort);
            transport = new ReliableUDPTransport(gameSocket, sessionId, localManifestPeerId, verbose);
            transport.setOnChannelFailed(this::handleChannelFailed);

            disconnectionManager = new DisconnectionManager(localManifestPeerId, sessionManager, transport);
            disconnectionManager.setOnPeerDisconnected(this::handleConsensusPeerDisconnected);

            scoringManager = new ScoringManager(localManifestPeerId, gameManager, transport);
            scoringManager.setSessionManager(sessionManager);

            randomnessCeremony = new RandomnessCeremony(
                    localManifestPeerId, sessionManager, transport, useBothWonderSides, cardDatabase
            );
            randomnessCeremony.setOnCeremonyComplete(this::onCeremonyComplete);

            transport.start(this::handleTransportMessage);

            for (PeerSession session : sessionManager.getAllSessions()) {
                sendHello(session);
            }
        } catch (Exception e) {
            System.out.println("Session startup error: " + e.getMessage());
        }
    }

    private void handleChannelFailed(String channelKey) {
        PeerSession failed = sessionManager.getSessionByChannelKey(channelKey);
        if (failed != null && !failed.isDisconnected()) {
            System.out.println("[CHANNEL TIMEOUT] Peer " + failed.getManifestPeerId()
                    + " (" + failed.getDisplayName() + ") exceeded RETRY_MAX. Starting consensus check...");
            if (disconnectionManager != null) {
                disconnectionManager.reportTimeout(failed.getManifestPeerId(), "Reliable UDP channel retry limit exceeded");
            } else {
                handleConsensusPeerDisconnected(failed.getManifestPeerId());
            }
        }
    }

    private void handleConsensusPeerDisconnected(int peerId) {
        synchronized (stateLock) {

            if (sessionAborted) {
                return;
            }

            PeerSession session = sessionManager.getSession(String.valueOf(peerId));
            if (session != null && !session.isDisconnected()) {
                session.markDisconnected();
            }
            System.out.println("[DISCONNECTED] Peer " + peerId + " removed from active game.");

            deferredCardCommits.remove(peerId);
            deferredCardReveals.remove(peerId);
            deferredActionAnnounces.remove(peerId);

            // Abort if the number of active players falls below the minimum.
            int livePlayers = getLivePeerIds().size();

            if (livePlayers < 3) {
                sessionAborted = true;

                System.out.println("\n========================================");
                System.out.println("[SESSION ABORTED]");
                System.out.println("Only " + livePlayers + " active player(s) remain.");
                System.out.println("Minimum required players: 3");
                System.out.println("Game activity has been stopped.");
                System.out.println("========================================\n");

                stop();
                return;
            }

            checkHelloBarrierAndStartCeremony();
            if (randomnessCeremony != null) {
                randomnessCeremony.onPeerDisconnected(peerId);
            }

            if (pendingResourceRequests.containsKey(peerId)) {
                ResourceRequest req = pendingResourceRequests.remove(peerId);
                if (req != null && req.timeoutTask != null) {
                    req.timeoutTask.cancel(false);
                }
                if (pendingBuild != null) {
                    pendingBuild.waitingForSellers.remove(peerId);
                    requestResourcesForPendingBuild();
                }
            }

            draftManager.removeActivePeer(peerId);
            if (draftManager.getPhase() == DraftManager.Phase.COMMIT && draftManager.allCommitsReceived()) {
                if (draftManager.beginRevealPhase()) {
                    broadcastCardReveal();
                    flushDeferredCardReveals();
                }
            } else if (draftManager.getPhase() == DraftManager.Phase.REVEAL && draftManager.allRevealsReceived()) {
                resolveLocalRevealAndAnnounce();
            }

            trySendHandPass();
            tryCompleteHandPass();
            if (localAgeEndSent && currentAge > 0) {
                tryCompleteAgeEnd(currentAge);
            }
            if (scoringManager != null) {
                scoringManager.onPeerDisconnected(peerId, getLivePeerIds());
            }
        }
    }

    private void sendHello(PeerSession session) {
        if (session.isHelloSent()) return;
        try {
            transport.sendReliableMessage(MessageType.HELLO, "{}", session.getAddress(), session.getPort());
            session.markHelloSent();
        } catch (Exception e) {
            System.out.println("Failed to send HELLO: " + e.getMessage());
        }
    }

    private void checkHelloBarrierAndStartCeremony() {
        if (randomnessCeremony == null || randomnessCeremony.getState() != RandomnessCeremony.State.IDLE) {
            return;
        }
        for (PeerSession session : sessionManager.getAllSessions()) {
            if (!session.isDisconnected() && !session.isHandshakeComplete()) {
                return;
            }
        }
        System.out.println("\n[PHASE] All HELLO handshakes complete! Starting Randomness Ceremony (Section 7.6)...");
        randomnessCeremony.start();
    }

    private void onCeremonyComplete(RingAssignment assignment) {
        synchronized (stateLock) {
            this.ringAssignment = assignment;
            if (disconnectionManager != null) {
                disconnectionManager.setRingAssignment(assignment);
            }
            if (scoringManager != null) {
                scoringManager.setRingAssignment(assignment);
            }

            if (!cardDatabase.getAllWonderBoardNames().isEmpty()) {

                int playerCount = assignment.getRingOrder().size();

                RingAssignment.WonderAssignment myWonder =
                        assignment.getWonderForPeer(localManifestPeerId);

                localWonderBoard = cardDatabase.getWonderBoard(
                        myWonder.boardName(),
                        myWonder.side()
                );

                List<String> age1Deck = assignment.shuffleAgeDeck(
                        1,
                        cardDatabase.buildDeckForAge(1, playerCount, null)
                );

                this.age2Deck = assignment.shuffleAgeDeck(
                        2,
                        cardDatabase.buildDeckForAge(2, playerCount, null)
                );

                this.age3Deck = assignment.shuffleAgeDeck(
                        3,
                        cardDatabase.buildDeckForAge(
                                3,
                                playerCount,
                                assignment.getSelectedGuilds()
                        )
                );

                System.out.println("[DECKS READY] Age I=" + age1Deck.size()
                        + " | Age II=" + age2Deck.size()
                        + " | Age III=" + age3Deck.size()
                        + (localWonderBoard != null
                        ? " | Starting Resource=" + localWonderBoard.getStartingResource()
                        : ""));

                currentHand = new ArrayList<>(
                        assignment.dealHandForLocalSeat(age1Deck, 7)
                );

                currentAge = 1;

                System.out.println("[AGE I DEAL COMPLETE] Seat "
                        + assignment.getLocalSeat()
                        + " locally assigned "
                        + currentHand.size()
                        + " cards. The hand was NOT transmitted.");
            }

            System.out.println(
                    "[PHASE] Ready for Age I Draft Turn 1 (Section 7.8)!"
            );
        }
    }

    private void handleTransportMessage(ReceivedMessage received) {
        Message msg = received.getMessage();

        if (sessionAborted) {
            System.out.println("[SESSION ABORTED] Ignoring "
                    + msg.getType() + " from Peer "
                    + msg.getSenderPeerId());
            return;
        }

        String senderKey = String.valueOf(msg.getSenderPeerId());
        PeerSession session = sessionManager.getSession(senderKey);

        switch (msg.getType()) {
            case HELLO -> {
                if (session != null) {
                    session.markHelloReceived();
                    try {
                        transport.sendReliableMessage(MessageType.HELLO_ACK, "{}", received.getSenderAddress(), received.getSenderPort());
                        session.markHelloAckSent();
                        if (session.isHandshakeComplete()) {
                            System.out.println("[HANDSHAKE COMPLETE] Peer " + senderKey);
                            checkHelloBarrierAndStartCeremony();
                        }
                    } catch (Exception e) {
                        System.out.println("Failed to send HELLO_ACK: " + e.getMessage());
                    }
                }
            }
            case HELLO_ACK -> {
                if (session != null) {
                    session.markHelloAckReceived();
                    if (session.isHandshakeComplete()) {
                        System.out.println("[HANDSHAKE COMPLETE] Peer " + senderKey);
                        checkHelloBarrierAndStartCeremony();
                    }
                }
            }
            case SEED_COMMIT, SEED_REVEAL, RING_CONFIRM -> {
                if (randomnessCeremony != null) {
                    randomnessCeremony.handleMessage(msg);
                }
            }
            case CARD_COMMIT -> {
                synchronized (stateLock) {
                    handleCardCommit(msg, senderKey);
                }
            }
            case RESOURCE_BUY -> {
                synchronized (stateLock) {
                    handleResourceBuy(msg, senderKey);
                }
            }
            case RESOURCE_OFFER -> {
                synchronized (stateLock) {
                    handleResourceOffer(msg, senderKey);
                }
            }
            case RESOURCE_QUERY -> {
                synchronized (stateLock) {
                    handleResourceQuery(msg, senderKey);
                }
            }
            case CARD_REVEAL -> {
                synchronized (stateLock) {
                    handleCardReveal(msg, senderKey);
                }
            }
            case ACTION_ANNOUNCE -> {
                synchronized (stateLock) {
                    handleActionAnnounce(msg, senderKey);
                }
            }
            case HAND_PASS -> {
                synchronized (stateLock) {
                    handleHandPass(msg, senderKey);
                }
            }
            case AGE_END -> {
                synchronized (stateLock) {
                    handleAgeEnd(msg, senderKey);
                }
            }
            case SCORE_REPORT, GAME_END -> {
                if (scoringManager != null) {
                    try {
                        scoringManager.handleMessage(msg, getLivePeerIds());
                    } catch (Exception e) {
                        System.out.println("[SCORING ERROR] " + e.getMessage());
                    }
                }
            }
            case ERROR, PING, PONG, DISCONNECT -> {
                if (disconnectionManager != null) {
                    disconnectionManager.handleMessage(msg);
                }
            }
            case DIRECT_MESSAGE -> {
                String line = "[DM from Peer " + senderKey + "] " + msg.getPayload();
                System.out.println(line);
                if (chatListener != null) chatListener.accept(line);
            }
            case GROUP_MESSAGE -> {
                String line = "[GROUP from Peer " + senderKey + "] " + msg.getPayload();
                System.out.println(line);
                if (chatListener != null) chatListener.accept(line);
            }
            default -> System.out.println("[UNHANDLED] " + msg.getType() + " from Peer " + senderKey);
        }
    }

    public void sendDirectMessage(String targetPeerId, String text) {
        if (transport == null) {
            System.out.println("Chat is only available after the Lobby closes (RFC Section 7.12).");
            return;
        }
        PeerSession session = sessionManager.getSession(targetPeerId);
        if (session == null || session.isDisconnected()) {
            System.out.println("Peer not found or disconnected: " + targetPeerId);
            return;
        }
        try {
            String json = "{\"text\":\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
            transport.sendReliableMessage(MessageType.DIRECT_MESSAGE, json, session.getAddress(), session.getPort());
        } catch (Exception e) {
            System.out.println("DM failed: " + e.getMessage());
        }
    }

    private boolean sendToPeer(
            int peerId,
            MessageType messageType,
            String jsonPayload) {

        if (transport == null) {
            System.out.println("[NETWORK] Transport is not ready.");
            return false;
        }

        PeerSession session =
                sessionManager.getSession(String.valueOf(peerId));

        if (session == null || session.isDisconnected()) {
            System.out.println(
                    "[NETWORK] Peer " + peerId + " is unavailable."
            );
            return false;
        }

        try {
            transport.sendReliableMessage(
                    messageType,
                    jsonPayload,
                    session.getAddress(),
                    session.getPort()
            );

            return true;

        } catch (Exception e) {
            System.out.println(
                    "[NETWORK] Failed to send "
                            + messageType + " to Peer "
                            + peerId + ": " + e.getMessage()
            );

            return false;
        }
    }

    private void broadcastError(String code, int offendingSeat, String detail, String incidentId) {
        String escapedDetail = detail.replace("\\", "\\\\").replace("\"", "\\\"");
        String payload;
        if (incidentId != null && !incidentId.isBlank()) {
            payload = String.format(
                    Locale.ROOT,
                    "{\"code\":\"%s\",\"offending_peer\":%d,\"detail\":\"%s\",\"incident_id\":\"%s\"}",
                    code, offendingSeat, escapedDetail, incidentId
            );
        } else {
            payload = String.format(
                    Locale.ROOT,
                    "{\"code\":\"%s\",\"offending_peer\":%d,\"detail\":\"%s\"}",
                    code, offendingSeat, escapedDetail
            );
        }

        System.err.println("[ERROR BROADCAST] " + payload);
        for (PeerSession session : sessionManager.getAllSessions()) {
            if (!session.isDisconnected()) {
                sendToPeer(session.getManifestPeerId(), MessageType.ERROR, payload);
            }
        }
    }

    private void startAgeEndResolution(int age) {
        if (localAgeEndSent) return;
        localAgeEndSent = true;

        int myShields = gameManager.computeShields(
                localManifestPeerId,
                getWonderBoardForPeer(localManifestPeerId)
        );

        ageEndShields.put(localManifestPeerId, myShields);

        String payload = String.format(
                Locale.ROOT,
                "{\"age\":%d,\"shields\":%d}",
                age, myShields
        );

        for (PeerSession session : sessionManager.getAllSessions()) {
            if (!session.isDisconnected()) {
                sendToPeer(session.getManifestPeerId(), MessageType.AGE_END, payload);
            }
        }

        System.out.println("[AGE_END SENT] Age " + age + " | Shields=" + myShields);
        tryCompleteAgeEnd(age);
    }

    private void handleAgeEnd(Message msg, String senderKey) {
        int senderPeerId = msg.getSenderPeerId();
        PeerSession session = sessionManager.getSession(senderKey);
        if (session == null || session.isDisconnected()) return;

        Matcher ageMatcher = Pattern.compile("\"age\"\\s*:\\s*(\\d+)").matcher(msg.getPayload());
        Matcher shieldsMatcher = Pattern.compile("\"shields\"\\s*:\\s*(\\d+)").matcher(msg.getPayload());

        if (!ageMatcher.find() || !shieldsMatcher.find()) {
            broadcastError("MALFORMED_MESSAGE", ringAssignment.getSeatForPeer(senderPeerId),
                    "Malformed AGE_END payload from Peer " + senderPeerId, null);
            return;
        }

        int age = Integer.parseInt(ageMatcher.group(1));
        int reportedShields = Integer.parseInt(shieldsMatcher.group(1));

        if (age != currentAge) {
            broadcastError("OUT_OF_PHASE", ringAssignment.getSeatForPeer(senderPeerId),
                    "AGE_END for Age " + age + " received during Age " + currentAge, null);
            return;
        }

        int expectedShields = gameManager.computeShields(
                senderPeerId,
                getWonderBoardForPeer(senderPeerId)
        );

        if (reportedShields != expectedShields) {
            System.err.println("[AGE_MISMATCH] Peer " + senderPeerId
                    + " reported " + reportedShields + " shields, expected " + expectedShields);
            broadcastError("AGE_MISMATCH", ringAssignment.getSeatForPeer(senderPeerId),
                    "Shield mismatch: reported " + reportedShields + ", expected " + expectedShields, null);
            return;
        }

        ageEndShields.put(senderPeerId, reportedShields);
        System.out.println("[AGE_END VERIFIED] Peer " + senderPeerId + " | Age " + age + " | Shields=" + reportedShields);
        tryCompleteAgeEnd(age);
    }

    private void tryCompleteAgeEnd(int age) {
        if (!localAgeEndSent) return;

        List<Integer> liveRing = new ArrayList<>();
        for (int peerId : ringAssignment.getRingOrder()) {
            if (peerId == localManifestPeerId) {
                liveRing.add(peerId);
            } else {
                PeerSession s = sessionManager.getSession(String.valueOf(peerId));
                if (s != null && !s.isDisconnected()) {
                    liveRing.add(peerId);
                }
            }
        }

        if (!ageEndShields.keySet().containsAll(liveRing)) {
            return;
        }

        Map<Integer, WonderBoard> boards = new HashMap<>();
        for (int peerId : liveRing) {
            boards.put(peerId, getWonderBoardForPeer(peerId));
        }

        gameManager.resolveMilitaryForAge(age, liveRing, boards);

        ageEndShields.clear();
        localAgeEndSent = false;

        if (age < 3) {
            int nextAge = age + 1;
            currentAge = nextAge;
            List<String> nextDeck = (nextAge == 2) ? age2Deck : age3Deck;
            currentHand = new ArrayList<>(ringAssignment.dealHandForLocalSeat(nextDeck, 7));

            draftManager.beginTurn(nextAge, 1, new HashSet<>(liveRing));
            System.out.println("[AGE " + nextAge + " STARTED] Dealt " + currentHand.size()
                    + " cards to Seat " + ringAssignment.getLocalSeat() + ". Ready for Turn 1!");
            flushDeferredCardCommits();
        } else {
            System.out.println("[PHASE] Age III Military Resolution complete! Broadcasting end-game score report...");
            broadcastLocalEndGameScore();
        }
    }

    public void broadcastLocalEndGameScore() {
        if (scoringManager == null) return;
        try {
            List<Integer> liveIds = getLivePeerIds();
            GameManager.ScoreBreakdown breakdown;

            if (ringAssignment != null) {
                List<Integer> liveRing = new ArrayList<>();
                for (int pid : ringAssignment.getRingOrder()) {
                    if (liveIds.contains(pid)) {
                        liveRing.add(pid);
                    }
                }
                Map<Integer, WonderBoard> boards = new HashMap<>();
                for (int pid : liveRing) {
                    boards.put(pid, getWonderBoardForPeer(pid));
                }
                breakdown = gameManager.computeScoreBreakdown(localManifestPeerId, liveRing, boards);
            } else {
                breakdown = gameManager.computeScoreBreakdown(
                        localManifestPeerId,
                        getWonderBoardForPeer(localManifestPeerId)
                );
            }

            scoringManager.broadcastScoreReport(liveIds, breakdown);
        } catch (Exception e) {
            System.out.println("[SCORING ERROR] " + e.getMessage());
        }
    }

    private List<Integer> getLivePeerIds() {
        List<Integer> liveIds = new ArrayList<>();
        if (localManifestPeerId >= 0) {
            liveIds.add(localManifestPeerId);
        }
        for (PeerSession session : sessionManager.getAllSessions()) {
            if (!session.isDisconnected()) {
                liveIds.add(session.getManifestPeerId());
            }
        }
        return liveIds;
    }

    private void handleResourceQuery(Message msg, String senderKey) {

        int buyerPeerId = msg.getSenderPeerId();

        PeerSession session = sessionManager.getSession(senderKey);

        if (session == null || session.isDisconnected()) {
            System.out.println("[TRADE] Query from unknown or disconnected peer.");
            return;
        }

        Pattern pattern = Pattern.compile(
                "\\{\"resource\":\"([A-Z]+)\",\"qty\":(\\d+)\\}"
        );

        Matcher matcher = pattern.matcher(msg.getPayload());

        if (!matcher.matches()) {
            System.out.println("[TRADE] Invalid RESOURCE_QUERY payload.");
            return;
        }

        ResourceType resource;

        try {
            resource = ResourceType.valueOf(matcher.group(1));
        } catch (IllegalArgumentException e) {
            System.out.println("[TRADE] Unknown resource requested.");
            return;
        }

        int requestedQuantity = Integer.parseInt(matcher.group(2));

        if (requestedQuantity <= 0) {
            System.out.println("[TRADE] Invalid requested quantity.");
            return;
        }

        if (ringAssignment == null) {
            return;
        }

        int leftPeerId = ringAssignment.getLeftNeighborPeerId();
        int rightPeerId = ringAssignment.getRightNeighborPeerId();

        if (buyerPeerId != leftPeerId && buyerPeerId != rightPeerId) {
            System.out.println("[TRADE] Request rejected: buyer is not a neighbor.");
            return;
        }

        PlayerState sellerState = getPlayerState(localManifestPeerId);

        if (sellerState == null) {
            System.out.println("[TRADE] Local player state is unavailable.");
            return;
        }

        int available = sellerState.getTradableResourceCount(
                resource,
                cardDatabase,
                localWonderBoard
        );

        int offeredQuantity = Math.min(
                requestedQuantity,
                available
        );

        int pricePerUnit = getPriceForBuyer(
                buyerPeerId,
                resource
        );

        String response = String.format(
                Locale.ROOT,
                "{\"resource\":\"%s\",\"qty_available\":%d,\"price_per_unit\":%d}",
                resource.name(),
                offeredQuantity,
                pricePerUnit
        );

        if (offeredQuantity > 0) {
            outgoingResourceOffers.put(
                    buyerPeerId,
                    new ResourceOfferData(
                            resource,
                            offeredQuantity,
                            pricePerUnit
                    )
            );
        }

        sendToPeer(
                buyerPeerId,
                MessageType.RESOURCE_OFFER,
                response
        );

        System.out.println(
                "[RESOURCE OFFER] Offered "
                        + offeredQuantity + " " + resource
                        + " to Peer " + buyerPeerId
        );
    }

    private void handleActionAnnounce(Message msg, String senderKey) {

        int senderPeerId = msg.getSenderPeerId();

        PeerSession session = sessionManager.getSession(senderKey);

        if (session == null || session.isDisconnected()) {
            System.out.println("[ACTION] Unknown or disconnected peer.");
            return;
        }

        String payload = msg.getPayload();

        Matcher actionMatcher = Pattern.compile(
                "\"action\"\\s*:\\s*\"(BUILD|WONDER_STAGE|DISCARD)\""
        ).matcher(payload);

        if (!actionMatcher.find()) {
            System.out.println("[ACTION] Invalid action announcement.");
            return;
        }

        String action = actionMatcher.group(1);

        Matcher ageMatcher = Pattern.compile(
                "\"age\"\\s*:\\s*(\\d+)"
        ).matcher(payload);

        Matcher turnMatcher = Pattern.compile(
                "\"turn\"\\s*:\\s*(\\d+)"
        ).matcher(payload);

        if (!ageMatcher.find() || !turnMatcher.find()) {
            System.out.println("[ACTION] Missing age or turn.");
            return;
        }

        int age = Integer.parseInt(ageMatcher.group(1));
        int turn = Integer.parseInt(turnMatcher.group(1));

        if (age < 1 || age > 3 || turn < 1 || turn > 6) {
            System.out.println("[ACTION] Invalid age or turn.");
            return;
        }

        // Buffer early ACTION_ANNOUNCE packets arriving before local reveal resolution completes
        if (age == draftManager.getCurrentAge()
                && turn == draftManager.getCurrentTurn()
                && draftManager.getPhase() != DraftManager.Phase.RESOLVED) {
            deferredActionAnnounces.putIfAbsent(senderPeerId, msg);
            System.out.println(
                    "[ACTION BUFFERED] Peer " + senderPeerId
                            + " | Age " + age + " | Turn " + turn
                            + " (waiting for RESOLVED phase)."
            );
            return;
        }

        if (age == draftManager.getCurrentAge()
                && turn == draftManager.getCurrentTurn() + 1
                && draftManager.getPhase() == DraftManager.Phase.RESOLVED) {
            deferredActionAnnounces.putIfAbsent(senderPeerId, msg);
            System.out.println(
                    "[ACTION BUFFERED] Peer " + senderPeerId
                            + " | Age " + age + " | Turn " + turn
                            + " (waiting for next turn)."
            );
            return;
        }

        if (age != currentAge) {
            System.out.println("[ACTION] Announcement belongs to another age.");
            return;
        }

        if (turn != draftManager.getCurrentTurn()) {
            System.out.println(
                    "[ACTION] Announcement belongs to another turn."
            );
            return;
        }

        if (draftManager.getPhase() != DraftManager.Phase.RESOLVED) {
            System.out.println(
                    "[ACTION] Draft is not ready for action announcements."
            );
            return;
        }

        DraftManager.CardReveal reveal =
                draftManager.getReveal(senderPeerId);

        if (reveal == null) {
            System.out.println(
                    "[ACTION] No accepted reveal found for peer "
                            + senderPeerId
            );
            return;
        }

        boolean validAction = reveal.getAction().equals(action);

        boolean validBuildFallback =
                "BUILD".equals(reveal.getAction())
                        && "DISCARD".equals(action);

        if (!validAction && !validBuildFallback) {
            System.out.println(
                    "[ACTION] Announcement does not match the revealed action."
            );
            return;
        }

        String announcementKey =
                senderPeerId + "-" + age + "-" + turn;

        if (processedActionAnnouncements.contains(announcementKey)) {
            System.out.println(
                    "[ACTION] Duplicate announcement ignored."
            );
            return;
        }

        if ("BUILD".equals(action)) {

            Matcher cardMatcher = Pattern.compile(
                    "\"card_id\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\""
            ).matcher(payload);

            if (!cardMatcher.find()) {
                System.out.println(
                        "[ACTION] BUILD announcement has no card_id."
                );
                return;
            }

            String cardId = cardMatcher.group(1)
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\");

            if (!cardId.equals(reveal.getCardId())) {
                System.out.println(
                        "[ACTION] BUILD card does not match the accepted reveal."
                );
                return;
            }

            Card card = cardDatabase.getCard(cardId, age);

            if (card == null) {
                System.out.println(
                        "[ACTION] Card not found in database: " + cardId
                );
                return;
            }

            if (card.getAge() != age) {
                System.out.println(
                        "[ACTION] Card age mismatch: " + cardId
                                + " | Database Age: " + card.getAge()
                                + " | Announcement Age: " + age
                );
                return;
            }

            Matcher coinsMatcher = Pattern.compile(
                    "\"coins\"\\s*:\\s*(\\d+)"
            ).matcher(payload);

            if (!coinsMatcher.find()) {
                System.out.println(
                        "[ACTION] Missing coin payment information."
                );
                return;
            }

            int announcedCoins = Integer.parseInt(coinsMatcher.group(1));

            PlayerState buyerState =
                    gameManager.getOrCreatePlayerState(senderPeerId);

            boolean isFree = card.canChainFrom(
                    buyerState.getBuiltCards()
            );

            int expectedCoins = isFree ? 0 : card.getCoinCost();

            if (announcedCoins != expectedCoins) {
                System.out.println(
                        "[ACTION] Incorrect BUILD coin payment."
                );
                return;
            }

            Matcher resourcesMatcher = Pattern.compile(
                    "\"resources_bought\"\\s*:\\s*\\[(.*?)\\]"
            ).matcher(payload);

            if (!resourcesMatcher.find()) {
                System.out.println(
                        "[ACTION] Missing resources_bought."
                );
                return;
            }

            String resourcesJson = resourcesMatcher.group(1);

            List<TradeSettlement> settlements;

            try {
                settlements = validateTradeSettlements(
                        resourcesJson,
                        senderPeerId
                );
            } catch (IllegalArgumentException e) {
                System.out.println(
                        "[ACTION] Invalid trade settlement: " + e.getMessage()
                );
                return;
            }

            Map<ResourceType, Integer> purchasedResources =
                    new EnumMap<>(ResourceType.class);

            Pattern purchasePattern = Pattern.compile(
                    "\\{\\s*\"from_seat\"\\s*:\\s*(\\d+)"
                            + "\\s*,\\s*\"resource\"\\s*:\\s*\"([A-Z]+)\""
                            + "\\s*,\\s*\"qty\"\\s*:\\s*(\\d+)\\s*\\}"
            );

            Matcher purchaseMatcher =
                    purchasePattern.matcher(resourcesJson);

            int parsedPurchases = 0;

            while (purchaseMatcher.find()) {

                parsedPurchases++;

                int sellerSeat =
                        Integer.parseInt(purchaseMatcher.group(1));

                ResourceType resource;

                try {
                    resource = ResourceType.valueOf(
                            purchaseMatcher.group(2)
                    );
                } catch (IllegalArgumentException e) {
                    System.out.println(
                            "[ACTION] Unknown purchased resource."
                    );
                    return;
                }

                int quantity =
                        Integer.parseInt(purchaseMatcher.group(3));

                if (quantity <= 0
                        || sellerSeat < 0
                        || sellerSeat >= ringAssignment.getRingOrder().size()) {

                    System.out.println(
                            "[ACTION] Invalid resource purchase."
                    );
                    return;
                }

                int sellerPeerId =
                        ringAssignment.getRingOrder().get(sellerSeat);

                if (sellerPeerId == senderPeerId) {
                    System.out.println(
                            "[ACTION] A player cannot buy resources from themselves."
                    );
                    return;
                }

                purchasedResources.merge(
                        resource,
                        quantity,
                        Integer::sum
                );
            }

            if (settlements.size() != parsedPurchases) {
                System.out.println(
                        "[ACTION] Trade settlement count does not match purchases."
                );
                return;
            }

            Map<ResourceType, Integer> missingResources =
                    gameManager.getMissingResourcesForBuild(
                            senderPeerId,
                            cardId,
                            age,
                            getWonderBoardForPeer(senderPeerId)
                    );

            for (Map.Entry<ResourceType, Integer> entry
                    : missingResources.entrySet()) {

                int purchasedQuantity =
                        purchasedResources.getOrDefault(
                                entry.getKey(),
                                0
                        );

                if (purchasedQuantity < entry.getValue()) {
                    System.out.println(
                            "[ACTION] Purchased resources do not cover "
                                    + "the card's missing requirements."
                    );
                    return;
                }
            }

            int totalTradeCost = 0;

            for (TradeSettlement settlement : settlements) {
                totalTradeCost += settlement.coins;
            }

            boolean localPeerParticipatedInTrade = false;

            for (TradeSettlement settlement : settlements) {

                if (localManifestPeerId == settlement.buyerPeerId
                        || localManifestPeerId == settlement.sellerPeerId) {

                    localPeerParticipatedInTrade = true;
                    break;
                }
            }

            int requiredCoins = announcedCoins;

            if (!localPeerParticipatedInTrade) {
                requiredCoins += totalTradeCost;
            }

            if (buyerState.getCoins() < requiredCoins) {
                System.out.println(
                        "[ACTION] Buyer cannot afford the announced costs."
                );
                return;
            }

            boolean success = gameManager.applyBuild(
                    senderPeerId,
                    cardId,
                    age,
                    getWonderBoardForPeer(senderPeerId),
                    purchasedResources
            );

            if (!success) {
                System.out.println(
                        "[GAME] Could not apply BUILD announcement from peer "
                                + senderPeerId
                );
                return;
            }

            for (TradeSettlement settlement : settlements) {

                if (localManifestPeerId == settlement.buyerPeerId
                        || localManifestPeerId == settlement.sellerPeerId) {
                    continue;
                }

                PlayerState settlementBuyer =
                        gameManager.getOrCreatePlayerState(
                                settlement.buyerPeerId
                        );

                PlayerState settlementSeller =
                        gameManager.getOrCreatePlayerState(
                                settlement.sellerPeerId
                        );

                if (!settlementBuyer.spendCoins(settlement.coins)) {
                    System.out.println(
                            "[ACTION] Trade settlement failed: "
                                    + "insufficient buyer coins."
                    );
                    return;
                }

                settlementSeller.addCoins(settlement.coins);
            }

            System.out.println(
                    "[PUBLIC ACTION] Peer " + senderPeerId
                            + " built " + cardId
                            + " | Age " + age
                            + " | Turn " + turn
            );

            processedActionAnnouncements.add(announcementKey);

            trySendHandPass();


        } else if ("WONDER_STAGE".equals(action)) {

            Matcher stageMatcher = Pattern.compile(
                    "\"stage_index\"\\s*:\\s*(\\d+)"
            ).matcher(payload);

            if (!stageMatcher.find()) {
                System.out.println(
                        "[ACTION] Missing Wonder Stage index."
                );
                return;
            }

            int stageIndex = Integer.parseInt(stageMatcher.group(1));

            WonderBoard board = getWonderBoardForPeer(senderPeerId);

            PlayerState buyerState =
                    gameManager.getOrCreatePlayerState(senderPeerId);

            WonderStage selectedStage = null;

            if (board != null) {
                for (WonderStage stage : board.getStages()) {
                    if (stage.getStageIndex() == stageIndex) {
                        selectedStage = stage;
                        break;
                    }
                }
            }

            if (selectedStage == null) {
                System.out.println("[ACTION] Wonder Stage not found.");
                return;
            }

            Matcher resourcesMatcher = Pattern.compile(
                    "\"resources_bought\"\\s*:\\s*\\[(.*?)\\]"
            ).matcher(payload);

            if (!resourcesMatcher.find()) {
                System.out.println(
                        "[ACTION] Missing resources_bought."
                );
                return;
            }

            String resourcesJson = resourcesMatcher.group(1);

            List<TradeSettlement> settlements;

            try {
                settlements = validateTradeSettlements(
                        resourcesJson,
                        senderPeerId
                );
            } catch (IllegalArgumentException e) {
                System.out.println(
                        "[ACTION] Invalid trade settlement: " + e.getMessage()
                );
                return;
            }

            Map<ResourceType, Integer> purchasedResources =
                    new EnumMap<>(ResourceType.class);

            Pattern purchasePattern = Pattern.compile(
                    "\\{\\s*\"from_seat\"\\s*:\\s*(\\d+)"
                            + "\\s*,\\s*\"resource\"\\s*:\\s*\"([A-Z]+)\""
                            + "\\s*,\\s*\"qty\"\\s*:\\s*(\\d+)\\s*\\}"
            );

            Matcher purchaseMatcher =
                    purchasePattern.matcher(resourcesJson);

            int parsedPurchases = 0;

            while (purchaseMatcher.find()) {

                parsedPurchases++;

                int sellerSeat = Integer.parseInt(purchaseMatcher.group(1));

                ResourceType resource;

                try {
                    resource = ResourceType.valueOf(purchaseMatcher.group(2));
                } catch (IllegalArgumentException e) {
                    System.out.println("[ACTION] Unknown purchased resource.");
                    return;
                }

                int quantity = Integer.parseInt(purchaseMatcher.group(3));

                if (quantity <= 0
                        || sellerSeat < 0
                        || sellerSeat >= ringAssignment.getRingOrder().size()) {
                    System.out.println("[ACTION] Invalid resource purchase.");
                    return;
                }

                int sellerPeerId =
                        ringAssignment.getRingOrder().get(sellerSeat);

                if (sellerPeerId == senderPeerId) {
                    System.out.println(
                            "[ACTION] A player cannot buy resources from themselves."
                    );
                    return;
                }

                purchasedResources.merge(
                        resource,
                        quantity,
                        Integer::sum
                );
            }

            if (settlements.size() != parsedPurchases) {
                System.out.println(
                        "[ACTION] Trade settlement count does not match purchases."
                );
                return;
            }

            Map<ResourceType, Integer> missingResources =
                    buyerState.getMissingProductionResources(
                            selectedStage.getResourceCost(),
                            cardDatabase,
                            board
                    );

            for (Map.Entry<ResourceType, Integer> entry
                    : missingResources.entrySet()) {

                int purchasedQuantity =
                        purchasedResources.getOrDefault(entry.getKey(), 0);

                if (purchasedQuantity < entry.getValue()) {
                    System.out.println(
                            "[ACTION] Purchased resources do not cover "
                                    + "the Wonder Stage requirements."
                    );
                    return;
                }
            }

            int totalTradeCost = 0;

            for (TradeSettlement settlement : settlements) {
                totalTradeCost += settlement.coins;
            }

            boolean localPeerParticipatedInTrade = false;

            for (TradeSettlement settlement : settlements) {
                if (localManifestPeerId == settlement.buyerPeerId
                        || localManifestPeerId == settlement.sellerPeerId) {
                    localPeerParticipatedInTrade = true;
                    break;
                }
            }

            if (!localPeerParticipatedInTrade
                    && buyerState.getCoins() < totalTradeCost) {
                System.out.println(
                        "[ACTION] Buyer cannot afford the announced trade costs."
                );
                return;
            }

            boolean success = gameManager.applyWonderStage(
                    senderPeerId,
                    stageIndex,
                    board,
                    purchasedResources
            );

            if (!success) {
                System.out.println(
                        "[GAME] Could not apply Wonder Stage announcement."
                );
                return;
            }

            for (TradeSettlement settlement : settlements) {

                if (localManifestPeerId == settlement.buyerPeerId
                        || localManifestPeerId == settlement.sellerPeerId) {
                    continue;
                }

                PlayerState settlementBuyer =
                        gameManager.getOrCreatePlayerState(
                                settlement.buyerPeerId
                        );

                PlayerState settlementSeller =
                        gameManager.getOrCreatePlayerState(
                                settlement.sellerPeerId
                        );

                if (!settlementBuyer.spendCoins(settlement.coins)) {
                    System.out.println(
                            "[ACTION] Trade settlement failed: "
                                    + "insufficient buyer coins."
                    );
                    return;
                }

                settlementSeller.addCoins(settlement.coins);
            }

            System.out.println(
                    "[PUBLIC ACTION] Peer " + senderPeerId
                            + " completed Wonder Stage " + stageIndex
                            + " | Age " + age
                            + " | Turn " + turn
            );

            processedActionAnnouncements.add(announcementKey);

            trySendHandPass();


        } else if ("DISCARD".equals(action)) {

            boolean success =
                    gameManager.applyDiscard(senderPeerId);

            if (!success) {
                System.out.println(
                        "[GAME] Could not apply DISCARD announcement."
                );
                return;
            }

            System.out.println(
                    "[PUBLIC ACTION] Peer " + senderPeerId
                            + " discarded a card"
                            + " | Age " + age
                            + " | Turn " + turn
            );

            processedActionAnnouncements.add(announcementKey);

            trySendHandPass();
        }
    }

    private void handleHandPass(Message msg, String senderKey) {

        int senderPeerId = msg.getSenderPeerId();

        PeerSession session = sessionManager.getSession(senderKey);

        if (session == null || session.isDisconnected()) {
            System.out.println("[HAND_PASS] Unknown or disconnected sender.");
            return;
        }

        if (draftManager.getPhase() != DraftManager.Phase.RESOLVED) {
            System.out.println("[HAND_PASS] Draft has not been resolved.");
            return;
        }

        int age = draftManager.getCurrentAge();
        int turn = draftManager.getCurrentTurn();

        int expectedSender;

        if (age == 1 || age == 3) {
            expectedSender = ringAssignment.getRightNeighborPeerId();
        } else if (age == 2) {
            expectedSender = ringAssignment.getLeftNeighborPeerId();
        } else {
            System.out.println("[HAND_PASS] Invalid Age.");
            return;
        }

        if (senderPeerId != expectedSender) {
            System.out.println("[HAND_PASS] Message received from the wrong neighbor.");
            return;
        }

        if (receivedHandPasses.contains(senderPeerId)) {
            System.out.println("[HAND_PASS] Duplicate hand pass ignored.");
            return;
        }

        Matcher ageMatcher = Pattern.compile(
                "\"age\"\\s*:\\s*(\\d+)"
        ).matcher(msg.getPayload());

        Matcher turnMatcher = Pattern.compile(
                "\"turn\"\\s*:\\s*(\\d+)"
        ).matcher(msg.getPayload());

        Matcher cardsMatcher = Pattern.compile(
                "\"cards\"\\s*:\\s*\\[(.*?)]"
        ).matcher(msg.getPayload());

        if (!ageMatcher.find() || !turnMatcher.find()
                || !cardsMatcher.find()) {
            System.out.println("[HAND_PASS] Invalid payload.");
            return;
        }

        int receivedAge = Integer.parseInt(ageMatcher.group(1));
        int receivedTurn = Integer.parseInt(turnMatcher.group(1));

        if (receivedAge != age || receivedTurn != turn) {
            System.out.println("[HAND_PASS] Wrong Age or Turn.");
            return;
        }

        List<String> cards = new ArrayList<>();
        Matcher cardMatcher = Pattern.compile(
                "\"((?:\\\\.|[^\"\\\\])*)\""
        ).matcher(cardsMatcher.group(1));

        while (cardMatcher.find()) {
            String card = cardMatcher.group(1)
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\");

            cards.add(card);
        }

        int expectedCardCount = (turn == 6) ? 0 : 7 - turn;

        if (cards.size() != expectedCardCount) {
            System.out.println(
                    "[HAND_PASS] Incorrect number of cards. Expected "
                            + expectedCardCount + ", received " + cards.size()
            );
            return;
        }

        incomingHand = new ArrayList<>(cards);
        receivedHandPasses.add(senderPeerId);

        System.out.println(
                "[HAND_PASS RECEIVED] From Peer " + senderPeerId
                        + " | Cards: " + incomingHand.size()
        );

        tryCompleteHandPass();
    }

    public void sendGroupMessage(String text) {
        if (transport == null) {
            System.out.println("Chat is only available after the Lobby closes (RFC Section 7.12).");
            return;
        }
        String json = "{\"text\":\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
        for (PeerSession session : sessionManager.getAllSessions()) {
            if (session.isDisconnected()) continue;
            try {
                transport.sendReliableMessage(MessageType.GROUP_MESSAGE, json, session.getAddress(), session.getPort());
            } catch (Exception e) {
                System.out.println("Group message failed to Peer " + session.getManifestPeerId());
            }
        }
    }

    public void setVerbose(boolean verbose) {
        this.verbose = verbose;
        lobbyService.setVerbose(verbose);
        if (transport != null) transport.setVerbose(verbose);
        System.out.println("Verbose mode: " + (verbose ? "ON" : "OFF"));
    }

    public void stop() {
        tradeTimeoutExecutor.shutdownNow();
        if (disconnectionManager != null) disconnectionManager.stop();
        if (randomnessCeremony != null) randomnessCeremony.shutdown();
        if (transport != null) transport.stop();
        lobbyService.stop();
    }

    public static void main(String[] args) throws Exception {

        if (args.length < 4) {
            System.out.println(
                    "Usage: java Peer <displayName> <roomCode> <gamePort> <lobbyPort> [--verbose] [--both-sides] [--resources <dir>]"
            );
            return;
        }

        boolean verbose = false;
        boolean bothSides = false;
        String resourcesDir = "resources";

        for (int i = 4; i < args.length; i++) {

            if (args[i].equalsIgnoreCase("--verbose")) {
                verbose = true;
            }
            else if (args[i].equalsIgnoreCase("--both-sides")) {
                bothSides = true;
            }
            else if (args[i].equalsIgnoreCase("--resources")
                    && i + 1 < args.length) {

                resourcesDir = args[++i];
            }
        }

        Peer peer = new Peer(
                args[0],
                args[1],
                Integer.parseInt(args[2]),
                Integer.parseInt(args[3]),
                verbose,
                bothSides,
                resourcesDir
        );

        peer.start();

        Scanner sc = new Scanner(System.in);

        while (true) {

            String line = sc.nextLine().trim();

            if (line.equalsIgnoreCase("/quit")) {
                break;
            }

            else if (line.equalsIgnoreCase("/start")) {
                peer.lobbyService.broadcastStartVote();
            }

            else if (line.equalsIgnoreCase("/verbose on")) {
                peer.setVerbose(true);
            }

            else if (line.equalsIgnoreCase("/verbose off")) {
                peer.setVerbose(false);
            }

            else if (line.equalsIgnoreCase("/roster")) {

                peer.lobbyManager.getAllPeers().forEach(p ->
                        System.out.println(
                                p.getDisplayName()
                                        + " (" + p.getLobbyPeerId().substring(0, 8)
                                        + "...) @ "
                                        + p.getAddress()
                                        + ":" + p.getPort()
                        )
                );
            }

            else if (line.equalsIgnoreCase("/gamestate")) {
                peer.displayGameState();
            }

            else if (line.equalsIgnoreCase("/sessions")) {

                System.out.println(
                        "Local Manifest Peer ID: "
                                + peer.localManifestPeerId
                );

                peer.sessionManager.getAllSessions().forEach(s ->
                        System.out.println(
                                "Peer " + s.getManifestPeerId()
                                        + " (" + s.getDisplayName() + ")"
                                        + " | Handshake=" + s.isHandshakeComplete()
                                        + " | Seat=" + s.getSeat()
                                        + " | Wonder=" + s.getWonderBoard()
                                        + " (" + s.getWonderSide() + ")"
                                        + " | RingConfirmed=" + s.isRingConfirmed()
                                        + " | Disconnected=" + s.isDisconnected()
                        )
                );
            }

            else if (line.equalsIgnoreCase("/ring")) {

                if (peer.ringAssignment != null) {
                    System.out.println(
                            peer.ringAssignment.toSummaryString()
                    );
                }
                else {
                    System.out.println(
                            "Ring derivation not complete yet."
                    );
                }
            }

            else if (line.equalsIgnoreCase("/hand")) {

                if (peer.currentAge == 0) {

                    System.out.println(
                            "Age I has not been dealt yet."
                    );
                }
                else {

                    System.out.println(
                            "=== PRIVATE HAND | AGE "
                                    + peer.currentAge + " ==="
                    );

                    for (int i = 0;
                         i < peer.currentHand.size();
                         i++) {

                        System.out.println(
                                (i + 1) + ". "
                                        + peer.currentHand.get(i)
                        );
                    }

                    System.out.println(
                            "These cards are local only; "
                                    + "/hand does not send them to other peers."
                    );
                }
            }

            else if (line.equalsIgnoreCase("/draft start")) {
                peer.startFirstDraftTurn();
            }

            else if (line.startsWith("/choose ")) {

                String[] parts = line.split("\\s+");

                if (parts.length != 3) {
                    System.out.println("Usage: /choose <card number> <BUILD|WONDER_STAGE|DISCARD>");
                } else {
                    try {
                        int cardNumber = Integer.parseInt(parts[1]);
                        String action = parts[2].toUpperCase(Locale.ROOT);

                        peer.chooseAndCommit(cardNumber, action);

                    } catch (NumberFormatException e) {
                        System.out.println("Card number must be a number.");
                    }
                }
            }

            else if (line.startsWith("/send ")) {

                String[] parts = line.split(" ", 3);

                if (parts.length == 3) {
                    peer.sendDirectMessage(parts[1], parts[2]);
                }
                else {
                    System.out.println(
                            "Usage: /send <peerId> <message>"
                    );
                }
            }

            else if (line.startsWith("/group ")) {

                peer.sendGroupMessage(line.substring(7));
            }

            else if (line.startsWith("/timeout ")) {

                String[] parts = line.split("\\s+", 3);

                if (parts.length < 2) {
                    System.out.println("Usage: /timeout <manifestPeerId> [reason]");
                } else {
                    try {
                        int targetId = Integer.parseInt(parts[1]);
                        String reason = (parts.length == 3) ? parts[2] : "Manual timeout check";
                        peer.reportPeerTimeout(targetId, reason);
                    } catch (NumberFormatException e) {
                        System.out.println("Peer ID must be a number.");
                    }
                }
            }

            else if (line.startsWith("/error ")) {

                String[] parts = line.split("\\s+", 4);

                if (parts.length < 4) {
                    System.out.println("Usage: /error <manifestPeerId> <ERROR_CODE> <detail>");
                } else {
                    try {
                        int targetId = Integer.parseInt(parts[1]);
                        peer.sendProtocolError(targetId, parts[2], parts[3]);
                    } catch (NumberFormatException e) {
                        System.out.println("Peer ID must be a number.");
                    }
                }
            }

            else if (line.equalsIgnoreCase("/score")) {
                peer.broadcastLocalEndGameScore();
            }

            else if (line.equalsIgnoreCase("/scores")) {
                if (peer.scoringManager != null) {
                    peer.scoringManager.printScoresSummary();
                } else {
                    System.out.println("Scoring has not started yet.");
                }
            }

            else if (!line.isEmpty()) {

                System.out.println(
                        "Unknown command: " + line
                );
                System.out.println(
                        "Available commands: /roster, /gamestate, /start, "
                                + "/sessions, /ring, /hand, /draft start, /choose, "
                                + "/send, /group, /timeout, /error, /score, /scores, /verbose on, /verbose off, /quit"
                );
            }
        }

        peer.stop();
        sc.close();
    }

    private void broadcastCardCommit() {

        if (transport == null || ringAssignment == null) {
            System.out.println("[DRAFT] Game is not ready.");
            return;
        }

        DraftManager.LocalSelection selection =
                draftManager.getLocalSelection();

        if (selection == null) {
            System.out.println("[DRAFT] Select a card first.");
            return;
        }

        int age = draftManager.getCurrentAge();
        int turn = draftManager.getCurrentTurn();

        String jsonPayload = String.format(
                Locale.ROOT,
                "{\"age\":%d,\"turn\":%d,\"commitment\":\"%s\"}",
                age,
                turn,
                selection.getCommitment()
        );

        boolean recorded = draftManager.recordCommit(
                localManifestPeerId,
                selection.getCommitment()
        );

        if (!recorded) {
            System.out.println("[DRAFT] Could not record local commitment.");
            return;
        }

        for (PeerSession session : sessionManager.getAllSessions()) {

            if (session.isDisconnected()) {
                continue;
            }

            try {
                transport.sendReliableMessage(
                        MessageType.CARD_COMMIT,
                        jsonPayload,
                        session.getAddress(),
                        session.getPort()
                );

                System.out.println(
                        "[CARD_COMMIT SENT] To Peer "
                                + session.getManifestPeerId()
                );

            } catch (Exception e) {
                System.out.println(
                        "[CARD_COMMIT ERROR] Peer "
                                + session.getManifestPeerId()
                                + ": " + e.getMessage()
                );
            }
        }

        if (draftManager.allCommitsReceived()) {
            System.out.println("[DRAFT] All player commitments have been received.");

            if (draftManager.beginRevealPhase()) {
                broadcastCardReveal();
                flushDeferredCardReveals();
            }
        }

        System.out.println(
                "[CARD_COMMIT] Your commitment has been broadcast."
        );
    }

    private void handleCardCommit(Message msg, String senderKey) {

        PeerSession session = sessionManager.getSession(senderKey);

        if (session == null || session.isDisconnected()) {
            System.out.println(
                    "[CARD_COMMIT REJECTED] Unknown or disconnected peer: "
                            + senderKey
            );
            return;
        }

        String payload = msg.getPayload();

        Pattern pattern = Pattern.compile(
                "\\{\"age\":(\\d+),\"turn\":(\\d+),\"commitment\":\"([0-9a-fA-F]{64})\"\\}"
        );

        Matcher matcher = pattern.matcher(payload);

        if (!matcher.matches()) {
            System.out.println(
                    "[CARD_COMMIT REJECTED] Invalid payload from Peer "
                            + senderKey
            );
            return;
        }

        int age = Integer.parseInt(matcher.group(1));
        int turn = Integer.parseInt(matcher.group(2));
        String commitment = matcher.group(3);

        if (age == draftManager.getCurrentAge()
                && turn == draftManager.getCurrentTurn() + 1
                && draftManager.getPhase() == DraftManager.Phase.RESOLVED) {

            deferredCardCommits.putIfAbsent(
                    msg.getSenderPeerId(),
                    msg
            );

            System.out.println(
                    "[CARD_COMMIT DEFERRED] Peer " + senderKey
                            + " | Waiting for HAND_PASS completion."
            );

            return;
        }

        if (age != draftManager.getCurrentAge()
                || turn != draftManager.getCurrentTurn()) {

            System.out.println(
                    "[CARD_COMMIT REJECTED] Wrong Age/Turn from Peer "
                            + senderKey
            );

            return;
        }

        boolean accepted = draftManager.recordCommit(
                msg.getSenderPeerId(),
                commitment
        );

        if (!accepted) {
            System.out.println(
                    "[CARD_COMMIT REJECTED] Duplicate or invalid commitment from Peer "
                            + senderKey
            );
            return;
        }

        System.out.println(
                "[CARD_COMMIT RECEIVED] Peer "
                        + senderKey
                        + " | Age " + age
                        + " | Turn " + turn
        );

        if (draftManager.allCommitsReceived()) {

            System.out.println(
                    "[DRAFT] All player commitments have been received."
            );

            if (draftManager.beginRevealPhase()) {
                broadcastCardReveal();
                flushDeferredCardReveals();
            }
        }
    }

    private void flushDeferredCardCommits() {
        if (deferredCardCommits.isEmpty()) return;

        Map<Integer, Message> readyCommits = new HashMap<>(deferredCardCommits);
        deferredCardCommits.clear();

        for (Map.Entry<Integer, Message> entry : readyCommits.entrySet()) {
            int peerId = entry.getKey();
            System.out.println("[CARD_COMMIT] Processing deferred commitment from Peer " + peerId);
            handleCardCommit(entry.getValue(), String.valueOf(peerId));
        }
    }

    private void flushDeferredCardReveals() {
        if (deferredCardReveals.isEmpty()) return;

        Map<Integer, Message> readyReveals = new HashMap<>(deferredCardReveals);
        deferredCardReveals.clear();

        for (Map.Entry<Integer, Message> entry : readyReveals.entrySet()) {
            int peerId = entry.getKey();
            System.out.println("[CARD_REVEAL] Processing buffered reveal from Peer " + peerId);
            handleCardReveal(entry.getValue(), String.valueOf(peerId));
        }
    }

    private void flushDeferredActionAnnounces() {
        if (deferredActionAnnounces.isEmpty()) return;

        Map<Integer, Message> readyAnnounces = new HashMap<>(deferredActionAnnounces);
        deferredActionAnnounces.clear();

        for (Map.Entry<Integer, Message> entry : readyAnnounces.entrySet()) {
            int peerId = entry.getKey();
            System.out.println("[ACTION] Processing buffered announcement from Peer " + peerId);
            handleActionAnnounce(entry.getValue(), String.valueOf(peerId));
        }
    }

    private void startFirstDraftTurn() {
        synchronized (stateLock) {

            if (sessionAborted) {
                System.out.println("[SESSION ABORTED] Cannot start another draft turn.");
                return;
            }

            if (ringAssignment == null || currentAge != 1) {
                System.out.println("[DRAFT] Age I is not ready.");
                return;
            }

            // Prevent accidentally restarting the draft after it has begun.
            if (draftManager.getCurrentAge() != 0
                    || draftManager.getPhase() != DraftManager.Phase.IDLE) {

                System.out.println(
                        "[DRAFT] Age I Turn 1 has already been started. "
                                + "Ignoring duplicate start request."
                );
                return;
            }

            Set<Integer> activePeerIds = new HashSet<>();
            activePeerIds.add(localManifestPeerId);

            for (PeerSession session : sessionManager.getAllSessions()) {
                if (!session.isDisconnected()) {
                    activePeerIds.add(session.getManifestPeerId());
                }
            }

            draftManager.beginTurn(1, 1, activePeerIds);

            System.out.println(
                    "[DRAFT READY] Age I, Turn 1 | Active players: "
                            + activePeerIds.size()
            );

            flushDeferredCardCommits();
        }
    }

    private void chooseAndCommit(int cardNumber, String action) {
        synchronized (stateLock) {

            if (sessionAborted) {
                System.out.println("[SESSION ABORTED] Cannot perform another game action.");
                return;
            }

            if (currentAge == 0 || draftManager.getPhase() != DraftManager.Phase.COMMIT) {
                System.out.println("[DRAFT] No active commitment phase.");
                return;
            }

            if (cardNumber < 1 || cardNumber > currentHand.size()) {
                System.out.println("[DRAFT] Invalid card number.");
                return;
            }

            String cardId = currentHand.get(cardNumber - 1);

            if ("BUILD".equalsIgnoreCase(action)) {

                Card card = cardDatabase.getCard(cardId, currentAge);

                if (card == null) {
                    System.out.println(
                            "[BUILD] Card not found in database."
                    );
                    return;
                }

                PlayerState playerState =
                        gameManager.getOrCreatePlayerState(localManifestPeerId);

                WonderBoard board =
                        getWonderBoardForPeer(localManifestPeerId);

                boolean isFree = card.canChainFrom(
                        playerState.getBuiltCards()
                );

                if (!isFree) {

                    Map<ResourceType, Integer> missingResources =
                            gameManager.getMissingResourcesForBuild(
                                    localManifestPeerId,
                                    cardId,
                                    currentAge,
                                    board
                            );

                    int totalTradeCost = 0;

                    int leftPeerId =
                            ringAssignment.getLeftNeighborPeerId();

                    int rightPeerId =
                            ringAssignment.getRightNeighborPeerId();

                    PlayerState leftState =
                            getPlayerState(leftPeerId);

                    PlayerState rightState =
                            getPlayerState(rightPeerId);

                    for (Map.Entry<ResourceType, Integer> entry
                            : missingResources.entrySet()) {

                        ResourceType resource = entry.getKey();
                        int requiredQuantity = entry.getValue();

                        int leftAvailable =
                                leftState.getTradableResourceCount(
                                        resource,
                                        cardDatabase,
                                        getWonderBoardForPeer(leftPeerId)
                                );

                        int rightAvailable =
                                rightState.getTradableResourceCount(
                                        resource,
                                        cardDatabase,
                                        getWonderBoardForPeer(rightPeerId)
                                );

                        int fromLeft = Math.min(
                                requiredQuantity,
                                leftAvailable
                        );

                        int remaining = requiredQuantity - fromLeft;

                        int fromRight = Math.min(
                                remaining,
                                rightAvailable
                        );

                        remaining -= fromRight;

                        if (remaining > 0) {
                            System.out.println(
                                    "[BUILD] Cannot afford " + cardId
                                            + ". Missing " + remaining
                                            + " additional " + resource + "."
                            );
                            return;
                        }

                        totalTradeCost += fromLeft
                                * getTradingPriceBetween(
                                localManifestPeerId,
                                leftPeerId,
                                resource
                        );

                        totalTradeCost += fromRight
                                * getTradingPriceBetween(
                                localManifestPeerId,
                                rightPeerId,
                                resource
                        );
                    }

                    int totalRequiredCoins =
                            card.getCoinCost() + totalTradeCost;

                    if (playerState.getCoins() < totalRequiredCoins) {
                        System.out.println(
                                "[BUILD] Cannot afford " + cardId
                                        + ". Required coins: " + totalRequiredCoins
                                        + " | Available coins: " + playerState.getCoins()
                        );
                        return;
                    }
                }
            }

            if ("WONDER_STAGE".equalsIgnoreCase(action)) {

                WonderBoard board = getWonderBoardForPeer(localManifestPeerId);

                PlayerState playerState =
                        gameManager.getOrCreatePlayerState(localManifestPeerId);

                int nextStageIndex =
                        playerState.getCompletedWonderStages() + 1;

                WonderStage nextStage = null;

                for (WonderStage stage : board.getStages()) {
                    if (stage.getStageIndex() == nextStageIndex) {
                        nextStage = stage;
                        break;
                    }
                }

                if (nextStage == null) {
                    System.out.println("[WONDER] No remaining Wonder Stages.");
                    return;
                }

                if (!canAffordWonderStageWithTrading(
                        playerState,
                        nextStage,
                        board)) {

                    System.out.println(
                            "[WONDER] Cannot afford Wonder Stage "
                                    + nextStageIndex
                    );
                    System.out.println(
                            "[DRAFT] Choose another action or card."
                    );
                    return;
                }
            }

            try {
                draftManager.selectCard(currentHand, cardId, action);

                System.out.println("[DRAFT] Selected card: " + cardId);

                broadcastCardCommit();

            } catch (IllegalArgumentException | IllegalStateException e) {
                System.out.println("[DRAFT ERROR] " + e.getMessage());
            }
        }
    }

    private void broadcastCardReveal() {

        DraftManager.LocalSelection selection =
                draftManager.getLocalSelection();

        if (selection == null) {
            System.out.println("[REVEAL ERROR] Local selection is missing.");
            return;
        }

        String action = selection.getAction();
        String jsonPayload;

        if ("BUILD".equals(action)) {
            jsonPayload = String.format(
                    Locale.ROOT,
                    "{\"age\":%d,\"turn\":%d,\"action\":\"%s\",\"nonce\":\"%s\",\"card_id\":\"%s\"}",
                    draftManager.getCurrentAge(),
                    draftManager.getCurrentTurn(),
                    action,
                    selection.getNonce(),
                    selection.getCardId().replace("\\", "\\\\").replace("\"", "\\\"")
            );
        } else {
            jsonPayload = String.format(
                    Locale.ROOT,
                    "{\"age\":%d,\"turn\":%d,\"action\":\"%s\",\"nonce\":\"%s\"}",
                    draftManager.getCurrentAge(),
                    draftManager.getCurrentTurn(),
                    action,
                    selection.getNonce()
            );
        }

        boolean localRevealRecorded = draftManager.recordReveal(
                localManifestPeerId,
                new DraftManager.CardReveal(
                        selection.getAction(),
                        selection.getNonce(),
                        "BUILD".equals(selection.getAction())
                                ? selection.getCardId()
                                : null
                )
        );

        if (!localRevealRecorded) {
            System.out.println("[REVEAL ERROR] Could not record local reveal.");
            return;
        }

        System.out.println("[REVEAL] Local reveal recorded.");

        for (PeerSession session : sessionManager.getAllSessions()) {

            if (session.isDisconnected()) {
                continue;
            }

            try {
                transport.sendReliableMessage(
                        MessageType.CARD_REVEAL,
                        jsonPayload,
                        session.getAddress(),
                        session.getPort()
                );

                System.out.println(
                        "[CARD_REVEAL SENT] To Peer "
                                + session.getManifestPeerId()
                );

            } catch (Exception e) {
                System.out.println(
                        "[CARD_REVEAL ERROR] Peer "
                                + session.getManifestPeerId()
                                + ": " + e.getMessage()
                );
            }
        }

        System.out.println("[CARD_REVEAL] Your selection has been revealed.");
    }

    private void handleCardReveal(Message msg, String senderKey) {

        PeerSession session = sessionManager.getSession(senderKey);

        if (session == null || session.isDisconnected()) {
            System.out.println("[REVEAL REJECTED] Unknown or disconnected peer.");
            return;
        }

        String payload = msg.getPayload();

        Pattern pattern = Pattern.compile(
                "\\{\"age\":(\\d+),\"turn\":(\\d+),\"action\":\"(BUILD|WONDER_STAGE|DISCARD)\",\"nonce\":\"([0-9a-fA-F]{32})\"(?:,\"card_id\":\"((?:\\\\.|[^\"\\\\])*)\")?\\}"
        );

        Matcher matcher = pattern.matcher(payload);

        if (!matcher.matches()) {
            System.out.println("[REVEAL REJECTED] Invalid payload from Peer " + senderKey);
            return;
        }

        int age = Integer.parseInt(matcher.group(1));
        int turn = Integer.parseInt(matcher.group(2));
        String action = matcher.group(3);
        String nonce = matcher.group(4);
        String cardId = matcher.group(5) != null
                ? matcher.group(5).replace("\\\"", "\"").replace("\\\\", "\\")
                : null;

        // Buffer early CARD_REVEAL packets arriving while still in COMMIT (or one turn ahead in RESOLVED)
        if ((age == draftManager.getCurrentAge()
                && turn == draftManager.getCurrentTurn()
                && draftManager.getPhase() == DraftManager.Phase.COMMIT)
                || (age == draftManager.getCurrentAge()
                && turn == draftManager.getCurrentTurn() + 1
                && draftManager.getPhase() == DraftManager.Phase.RESOLVED)) {
            deferredCardReveals.putIfAbsent(msg.getSenderPeerId(), msg);
            System.out.println(
                    "[REVEAL BUFFERED] Peer " + senderKey
                            + " | Age " + age + " | Turn " + turn
                            + " (waiting for REVEAL phase)."
            );
            return;
        }

        if (age != draftManager.getCurrentAge()
                || turn != draftManager.getCurrentTurn()) {
            System.out.println("[REVEAL REJECTED] Wrong Age/Turn from Peer " + senderKey);
            return;
        }

        if ("BUILD".equals(action) && cardId == null) {
            System.out.println("[REVEAL REJECTED] BUILD requires card_id.");
            return;
        }

        if (!"BUILD".equals(action) && cardId != null) {
            System.out.println("[REVEAL REJECTED] card_id must be omitted for this action.");
            return;
        }

        String originalCommitment =
                draftManager.getCommitment(msg.getSenderPeerId());

        if (originalCommitment == null) {
            System.out.println("[REVEAL REJECTED] No commitment found for Peer " + senderKey);
            return;
        }

        if ("BUILD".equals(action)) {

            String calculatedCommitment =
                    DraftManager.computeCommitment(cardId, action, nonce);

            if (!originalCommitment.equalsIgnoreCase(calculatedCommitment)) {
                System.out.println(
                        "[REVEAL REJECTED] Commitment verification failed for Peer "
                                + senderKey
                );
                return;
            }

            System.out.println(
                    "[REVEAL VERIFIED] Peer " + senderKey
                            + " | BUILD | " + cardId
            );

        } else {
            System.out.println(
                    "[REVEAL RECEIVED] Peer " + senderKey
                            + " | " + action
                            + " | Commitment cannot be independently verified "
                            + "without optional card_id disclosure."
            );
        }

        boolean accepted = draftManager.recordReveal(
                msg.getSenderPeerId(),
                new DraftManager.CardReveal(action, nonce, cardId)
        );

        if (!accepted) {
            System.out.println(
                    "[REVEAL REJECTED] Duplicate or invalid reveal from Peer "
                            + senderKey
            );
            return;
        }

        if (draftManager.allRevealsReceived()) {
            resolveLocalRevealAndAnnounce();
        }
    }

    private void resolveLocalRevealAndAnnounce() {
        if (draftManager.getPhase() != DraftManager.Phase.REVEAL
                || !draftManager.allRevealsReceived()) {
            return;
        }

        System.out.println(
                "[DRAFT] All player reveals have been received."
        );

        draftManager.markResolved();

        System.out.println(
                "[DRAFT] Age "
                        + draftManager.getCurrentAge()
                        + ", Turn "
                        + draftManager.getCurrentTurn()
                        + " — REVEAL phase complete."
        );

        flushDeferredActionAnnounces();

        DraftManager.LocalSelection selection =
                draftManager.getLocalSelection();

        if (selection != null) {

            switch (selection.getAction()) {

                case "BUILD":
                    announceLocalBuild();
                    break;

                case "WONDER_STAGE":
                    announceLocalWonderStage();
                    break;

                case "DISCARD":
                    announceLocalDiscard();
                    break;

                default:
                    System.out.println(
                            "[DRAFT] Unknown local action."
                    );
                    break;
            }
        }
    }

    private boolean validateLocalSelection() {

        DraftManager.LocalSelection selection =
                draftManager.getLocalSelection();

        if (selection == null) {
            System.out.println(
                    "[DRAFT] No local selection found."
            );
            return false;
        }

        DraftManager.CardReveal reveal =
                draftManager.getReveal(localManifestPeerId);

        if (reveal == null) {
            System.out.println(
                    "[DRAFT] Local reveal not found."
            );
            return false;
        }

        if (!selection.getAction().equals(reveal.getAction())) {
            System.out.println(
                    "[DRAFT] Local action does not match its reveal."
            );
            return false;
        }

        if (!selection.getNonce().equals(reveal.getNonce())) {
            System.out.println(
                    "[DRAFT] Local nonce does not match its reveal."
            );
            return false;
        }

        if ("BUILD".equals(selection.getAction())
                && !selection.getCardId().equals(reveal.getCardId())) {
            System.out.println(
                    "[DRAFT] Local card ID does not match its reveal."
            );
            return false;
        }

        return true;
    }

    private void removeSelectedCardFromHand() {

        DraftManager.LocalSelection selection =
                draftManager.getLocalSelection();

        if (selection == null) {
            System.out.println("[HAND] No local selection found.");
            return;
        }

        String selectedCard = selection.getCardId();

        if (!currentHand.remove(selectedCard)) {
            System.out.println(
                    "[HAND] Could not find selected card: " + selectedCard
            );
            return;
        }

        System.out.println(
                "[HAND] Removed selected card: " + selectedCard
                        + " | Remaining cards: " + currentHand.size()
        );
    }

    private void announceLocalDiscard() {

        if (!validateLocalSelection()) {
            return;
        }

        DraftManager.LocalSelection selection =
                draftManager.getLocalSelection();

        if (!"DISCARD".equals(selection.getAction())) {
            return;
        }

        int age = draftManager.getCurrentAge();
        int turn = draftManager.getCurrentTurn();

        boolean success = gameManager.applyDiscard(localManifestPeerId);

        if (!success) {
            System.out.println(
                    "[DRAFT] Could not apply local DISCARD."
            );
            return;
        }

        removeSelectedCardFromHand();

        String payload =
                "{\"action\":\"DISCARD\","
                        + "\"age\":" + age + ","
                        + "\"turn\":" + turn
                        + "}";

        broadcastActionAnnounce(payload);

        System.out.println(
                "[PUBLIC ACTION] You discarded a card"
                        + " | Age " + age
                        + " | Turn " + turn
        );

        processedActionAnnouncements.add(
                localManifestPeerId + "-" + age + "-" + turn
        );

        trySendHandPass();
    }


    private void announceLocalWonderStage() {

        if (!validateLocalSelection()) {
            return;
        }

        DraftManager.LocalSelection selection =
                draftManager.getLocalSelection();

        if (!"WONDER_STAGE".equals(selection.getAction())) {
            return;
        }

        int age = draftManager.getCurrentAge();
        int turn = draftManager.getCurrentTurn();

        String cardId = selection.getCardId();

        PlayerState localState =
                gameManager.getOrCreatePlayerState(localManifestPeerId);

        int stageIndex =
                localState.getCompletedWonderStages() + 1;

        WonderBoard board =
                getWonderBoardForPeer(localManifestPeerId);

        WonderStage selectedStage = null;

        if (board != null) {
            for (WonderStage stage : board.getStages()) {
                if (stage.getStageIndex() == stageIndex) {
                    selectedStage = stage;
                    break;
                }
            }
        }

        if (selectedStage == null) {
            System.out.println("[WONDER] Wonder Stage not found.");
            return;
        }

        Map<ResourceType, Integer> missingResources =
                localState.getMissingProductionResources(
                        selectedStage.getResourceCost(),
                        cardDatabase,
                        board
                );

        if (!missingResources.isEmpty() && pendingBuild == null) {

            pendingBuild = new PendingBuild(
                    cardId,
                    age,
                    turn,
                    "WONDER_STAGE",
                    missingResources
            );

            System.out.println(
                    "[WONDER] Missing resources: " + missingResources
            );

            System.out.println(
                    "[WONDER] Requesting resources before completing stage."
            );

            requestResourcesForPendingBuild();
            return;
        }

        if (pendingBuild != null
                && (!pendingBuild.cardId.equals(cardId)
                || pendingBuild.age != age
                || pendingBuild.turn != turn
                || !"WONDER_STAGE".equals(pendingBuild.action))) {

            System.out.println(
                    "[WONDER] Pending action does not match current selection."
            );
            return;
        }

        Map<ResourceType, Integer> purchasedResources =
                new EnumMap<>(ResourceType.class);

        StringBuilder resourcesJson = new StringBuilder();

        if (pendingBuild != null) {
            for (ResourcePurchase purchase : pendingBuild.purchases) {

                purchasedResources.merge(
                        purchase.resource,
                        purchase.quantity,
                        Integer::sum
                );

                int sellerSeat =
                        ringAssignment.getSeatForPeer(purchase.sellerPeerId);

                if (sellerSeat < 0) {
                    System.out.println("[WONDER] Invalid seller seat.");
                    return;
                }

                if (resourcesJson.length() > 0) {
                    resourcesJson.append(",");
                }

                resourcesJson.append("{")
                        .append("\"from_seat\":").append(sellerSeat).append(",")
                        .append("\"resource\":\"").append(purchase.resource.name()).append("\",")
                        .append("\"qty\":").append(purchase.quantity)
                        .append("}");
            }
        }

        boolean success = gameManager.applyWonderStage(
                localManifestPeerId,
                stageIndex,
                board,
                purchasedResources
        );

        if (!success) {
            System.out.println(
                    "[DRAFT] Could not complete your Wonder Stage."
            );
            return;
        }

        removeSelectedCardFromHand();

        String payload =
                "{\"action\":\"WONDER_STAGE\","
                        + "\"age\":" + age + ","
                        + "\"turn\":" + turn + ","
                        + "\"stage_index\":" + stageIndex + ","
                        + "\"resources_bought\":["
                        + resourcesJson
                        + "]"
                        + "}";

        broadcastActionAnnounce(payload);

        System.out.println(
                "[PUBLIC ACTION] You completed Wonder Stage "
                        + stageIndex
                        + " | Age " + age
                        + " | Turn " + turn
        );

        processedActionAnnouncements.add(
                localManifestPeerId + "-" + age + "-" + turn
        );

        trySendHandPass();

        pendingBuild = null;
        currentBuildPurchases.clear();
    }


    private void announceLocalBuild() {

        if (!validateLocalSelection()) {
            return;
        }

        DraftManager.LocalSelection selection =
                draftManager.getLocalSelection();

        if (!"BUILD".equals(selection.getAction())) {
            return;
        }

        int age = draftManager.getCurrentAge();
        int turn = draftManager.getCurrentTurn();

        String cardId = selection.getCardId();

        PlayerState localState =
                gameManager.getOrCreatePlayerState(localManifestPeerId);

        Card card = cardDatabase.getCard(cardId, age);

        if (card == null) {
            System.out.println("[DRAFT] Card not found.");
            return;
        }

        Map<ResourceType, Integer> missingResources =
                gameManager.getMissingResourcesForBuild(
                        localManifestPeerId,
                        cardId,
                        age,
                        getWonderBoardForPeer(localManifestPeerId)
                );

        if (!missingResources.isEmpty() && pendingBuild == null) {
            pendingBuild = new PendingBuild(
                    cardId,
                    age,
                    turn,
                    "BUILD",
                    missingResources
            );

            System.out.println("[BUILD] Missing resources for " + card.getName()
                    + ": " + missingResources);

            System.out.println("[BUILD] Waiting for resource trading before construction.");

            requestResourcesForPendingBuild();
            return;
        }

        if (pendingBuild != null
                && (!pendingBuild.cardId.equals(cardId)
                || pendingBuild.age != age
                || pendingBuild.turn != turn)) {

            System.out.println("[BUILD] Pending BUILD does not match current selection.");
            return;
        }

        Map<ResourceType, Integer> purchasedResources =
                new EnumMap<>(ResourceType.class);

        if (pendingBuild != null) {
            for (ResourcePurchase purchase : pendingBuild.purchases) {
                purchasedResources.merge(
                        purchase.resource,
                        purchase.quantity,
                        Integer::sum
                );
            }
        }

        boolean isFree = card.canChainFrom(localState.getBuiltCards());

        int coinsPaid = isFree ? 0 : card.getCoinCost();

        boolean success = gameManager.applyBuild(
                localManifestPeerId,
                cardId,
                currentAge,
                getWonderBoardForPeer(localManifestPeerId),
                purchasedResources
        );

        if (!success) {
            System.out.println(
                    "[DRAFT] Could not build " + cardId
            );
            return;
        }

        removeSelectedCardFromHand();

        StringBuilder resourcesJson = new StringBuilder();

        if (pendingBuild != null) {
            for (ResourcePurchase purchase : pendingBuild.purchases) {

                int sellerSeat =
                        ringAssignment.getSeatForPeer(purchase.sellerPeerId);

                if (sellerSeat < 0) {
                    System.out.println("[BUILD] Invalid seller seat.");
                    return;
                }

                if (resourcesJson.length() > 0) {
                    resourcesJson.append(",");
                }

                resourcesJson.append("{")
                        .append("\"from_seat\":").append(sellerSeat).append(",")
                        .append("\"resource\":\"").append(purchase.resource.name()).append("\",")
                        .append("\"qty\":").append(purchase.quantity)
                        .append("}");
            }
        }

        String escapedCardId = cardId
                .replace("\\", "\\\\")
                .replace("\"", "\\\"");

        String payload =
                "{\"action\":\"BUILD\","
                        + "\"age\":" + age + ","
                        + "\"turn\":" + turn + ","
                        + "\"card_id\":\"" + escapedCardId + "\","
                        + "\"cost_paid\":{"
                        + "\"coins\":" + coinsPaid + ","
                        + "\"resources_bought\":["
                        + resourcesJson
                        + "]"
                        + "}"
                        + "}";

        broadcastActionAnnounce(payload);

        System.out.println(
                "[PUBLIC ACTION] You built " + cardId
                        + " | Age " + age
                        + " | Turn " + turn
        );

        processedActionAnnouncements.add(
                localManifestPeerId + "-" + age + "-" + turn
        );

        trySendHandPass();

        pendingBuild = null;
        currentBuildPurchases.clear();
    }

    private boolean canAffordWonderStageWithTrading(
            PlayerState playerState,
            WonderStage stage,
            WonderBoard board) {

        if (playerState == null || stage == null || board == null
                || ringAssignment == null) {
            return false;
        }

        Map<ResourceType, Integer> missingResources =
                playerState.getMissingProductionResources(
                        stage.getResourceCost(),
                        cardDatabase,
                        board
                );

        List<Integer> ring = ringAssignment.getRingOrder();
        int seat = ringAssignment.getSeatForPeer(localManifestPeerId);

        if (seat < 0 || ring.isEmpty()) {
            return false;
        }

        int leftPeerId = ring.get(
                (seat - 1 + ring.size()) % ring.size()
        );

        int rightPeerId = ring.get(
                (seat + 1) % ring.size()
        );

        PlayerState leftState = getPlayerState(leftPeerId);
        PlayerState rightState = getPlayerState(rightPeerId);

        int totalTradeCost = 0;

        for (Map.Entry<ResourceType, Integer> entry
                : missingResources.entrySet()) {

            ResourceType resource = entry.getKey();
            int required = entry.getValue();

            int leftAvailable = leftState.getTradableResourceCount(
                    resource, cardDatabase,
                    getWonderBoardForPeer(leftPeerId)
            );

            int rightAvailable = rightState.getTradableResourceCount(
                    resource, cardDatabase,
                    getWonderBoardForPeer(rightPeerId)
            );

            int fromLeft = Math.min(required, leftAvailable);
            int remaining = required - fromLeft;
            int fromRight = Math.min(remaining, rightAvailable);

            remaining -= fromRight;

            if (remaining > 0) {
                return false;
            }

            totalTradeCost += fromLeft * getTradingPriceBetween(
                    localManifestPeerId, leftPeerId, resource
            );

            totalTradeCost += fromRight * getTradingPriceBetween(
                    localManifestPeerId, rightPeerId, resource
            );
        }

        return playerState.getCoins() >= totalTradeCost;
    }

    private PlayerState getPlayerState(int peerId) {
        return gameManager.getOrCreatePlayerState(peerId);
    }

    private int getHandPassTargetPeerId() {

        if (ringAssignment == null) {
            throw new IllegalStateException(
                    "Ring assignment is not ready."
            );
        }

        if (currentAge == 1 || currentAge == 3) {
            return ringAssignment.getLeftNeighborPeerId();
        }

        if (currentAge == 2) {
            return ringAssignment.getRightNeighborPeerId();
        }

        throw new IllegalStateException(
                "Invalid Age for HAND_PASS: " + currentAge
        );
    }

    public WonderBoard getWonderBoardForPeer(int peerId) {

        if (ringAssignment == null) {
            return null;
        }

        RingAssignment.WonderAssignment assignment =
                ringAssignment.getWonderForPeer(peerId);

        if (assignment == null) {
            return null;
        }

        return cardDatabase.getWonderBoard(
                assignment.boardName(),
                assignment.side()
        );
    }

    private final Map<Integer, ResourceRequest> pendingResourceRequests =
            new ConcurrentHashMap<>();

    private final Map<Integer, ResourceOfferData> pendingResourceOffers =
            new HashMap<>();

    private final Map<Integer, ResourceOfferData> outgoingResourceOffers =
            new HashMap<>();

    private static class ResourceRequest {
        private final ResourceType resource;
        private final int quantity;

        private int retryCount = 0;
        private ScheduledFuture<?> timeoutTask;

        private ResourceRequest(ResourceType resource, int quantity) {
            this.resource = resource;
            this.quantity = quantity;
        }
    }

    private static class ResourceOfferData {
        private final ResourceType resource;
        private final int quantity;
        private final int basePrice;

        private ResourceOfferData(
                ResourceType resource,
                int quantity,
                int basePrice) {

            this.resource = resource;
            this.quantity = quantity;
            this.basePrice = basePrice;
        }
    }

    private static class ResourcePurchase {
        private final int sellerPeerId;
        private final ResourceType resource;
        private final int quantity;

        private ResourcePurchase(
                int sellerPeerId,
                ResourceType resource,
                int quantity) {

            this.sellerPeerId = sellerPeerId;
            this.resource = resource;
            this.quantity = quantity;
        }
    }

    private static class TradeSettlement {
        private final int buyerPeerId;
        private final int sellerPeerId;
        private final int coins;

        private TradeSettlement(
                int buyerPeerId,
                int sellerPeerId,
                int coins) {

            this.buyerPeerId = buyerPeerId;
            this.sellerPeerId = sellerPeerId;
            this.coins = coins;
        }
    }

    private static class PendingBuild {
        private final String cardId;
        private final int age;
        private final int turn;

        private final Map<ResourceType, Integer> missingResources;
        private final String action;
        private final List<ResourcePurchase> purchases = new ArrayList<>();
        private final Set<Integer> waitingForSellers = new HashSet<>();
        private final Set<String> attemptedSellerResources = new HashSet<>();

        private PendingBuild(
                String cardId,
                int age,
                int turn,
                String action,
                Map<ResourceType, Integer> missingResources) {

            this.cardId = cardId;
            this.age = age;
            this.turn = turn;
            this.action = action;

            this.missingResources = new EnumMap<>(ResourceType.class);
            this.missingResources.putAll(missingResources);
        }
    }

    private void handleResourceOffer(Message msg, String senderKey) {

        int sellerPeerId = msg.getSenderPeerId();

        PeerSession session = sessionManager.getSession(senderKey);

        if (session == null || session.isDisconnected()) {
            System.out.println(
                    "[TRADE] Offer from unknown or disconnected peer."
            );
            return;
        }

        ResourceRequest request =
                pendingResourceRequests.get(sellerPeerId);

        if (request == null) {
            System.out.println(
                    "[TRADE] Unsolicited offer from Peer " + sellerPeerId
            );
            return;
        }

        // Cancel the timeout timer immediately upon receiving a valid reply.
        if (request.timeoutTask != null) {
            request.timeoutTask.cancel(false);
        }

        Pattern pattern = Pattern.compile(
                "\\{\"resource\":\"([A-Z]+)\",\"qty_available\":(\\d+),\"price_per_unit\":(\\d+)\\}"
        );

        Matcher matcher = pattern.matcher(msg.getPayload());

        if (!matcher.matches()) {
            System.out.println(
                    "[TRADE] Invalid RESOURCE_OFFER payload."
            );
            return;
        }

        ResourceType offeredResource;

        try {
            offeredResource = ResourceType.valueOf(matcher.group(1));
        } catch (IllegalArgumentException e) {
            System.out.println(
                    "[TRADE] Unknown resource in offer."
            );
            return;
        }

        int offeredQuantity =
                Integer.parseInt(matcher.group(2));

        int basePrice =
                Integer.parseInt(matcher.group(3));

        if (offeredResource != request.resource) {
            System.out.println(
                    "[TRADE] Offer rejected: wrong resource."
            );
            return;
        }

        if (offeredQuantity > request.quantity) {
            System.out.println(
                    "[TRADE] Offer rejected: excessive quantity."
            );
            return;
        }

        if (basePrice < 0) {
            System.out.println(
                    "[TRADE] Offer rejected: invalid price."
            );
            return;
        }

        if (offeredQuantity <= 0) {

            System.out.println(
                    "[TRADE] Peer " + sellerPeerId
                            + " has no available " + offeredResource + "."
            );

            pendingResourceRequests.remove(sellerPeerId);

            if (pendingBuild != null) {
                pendingBuild.waitingForSellers.remove(sellerPeerId);
                requestResourcesForPendingBuild();
            }

            return;
        }

        int expectedPrice = getTradingPriceBetween(
                localManifestPeerId,
                sellerPeerId,
                offeredResource
        );

        if (basePrice != expectedPrice) {
            System.out.println(
                    "[TRADE] Offer rejected: incorrect price."
                            + " Expected " + expectedPrice
                            + " but received " + basePrice
            );
            return;
        }

        int remainingNeeded = (pendingBuild != null)
                ? pendingBuild.missingResources.getOrDefault(offeredResource, offeredQuantity)
                : offeredQuantity;
        int quantityToBuy = Math.min(offeredQuantity, Math.max(1, remainingNeeded));

        int pricePerUnit = expectedPrice;
        int totalCost = pricePerUnit * quantityToBuy;

        PlayerState buyerState =
                getPlayerState(localManifestPeerId);

        if (buyerState == null) {
            System.out.println(
                    "[TRADE] Buyer state is unavailable."
            );
            return;
        }

        if (buyerState.getCoins() < totalCost) {
            System.out.println(
                    "[TRADE] Cannot afford this offer."
            );
            return;
        }

        System.out.println("[RESOURCE OFFER RECEIVED]");
        System.out.println("Seller: Peer " + sellerPeerId);
        System.out.println("Resource: " + offeredResource);
        System.out.println("Available: " + offeredQuantity);
        System.out.println("Buying: " + quantityToBuy);
        System.out.println("Price per unit: " + pricePerUnit);
        System.out.println("Total cost: " + totalCost);

        ResourceOfferData offer = new ResourceOfferData(
                offeredResource,
                quantityToBuy,
                pricePerUnit
        );

        pendingResourceOffers.put(sellerPeerId, offer);

        String purchasePayload = String.format(
                Locale.ROOT,
                "{\"resource\":\"%s\",\"qty\":%d,\"coins\":%d}",
                offeredResource.name(),
                quantityToBuy,
                totalCost
        );

        if (!buyerState.spendCoins(totalCost)) {
            System.out.println(
                    "[TRADE] Could not deduct purchase payment."
            );

            pendingResourceOffers.remove(sellerPeerId);
            return;
        }

        PlayerState sellerState =
                getPlayerState(sellerPeerId);

        sellerState.addCoins(totalCost);

        boolean sent = sendToPeer(
                sellerPeerId,
                MessageType.RESOURCE_BUY,
                purchasePayload
        );

        if (!sent) {

            buyerState.addCoins(totalCost);
            sellerState.spendCoins(totalCost);

            pendingResourceOffers.remove(sellerPeerId);
            pendingResourceRequests.remove(sellerPeerId);

            System.out.println(
                    "[TRADE] Purchase could not be sent."
            );
            return;
        }

        if (pendingBuild != null) {

            int remaining =
                    pendingBuild.missingResources.getOrDefault(
                            offeredResource,
                            0
                    );

            int updatedRemaining =
                    Math.max(0, remaining - quantityToBuy);

            if (updatedRemaining == 0) {
                pendingBuild.missingResources.remove(
                        offeredResource
                );
            } else {
                pendingBuild.missingResources.put(
                        offeredResource,
                        updatedRemaining
                );
            }

            pendingBuild.purchases.add(
                    new ResourcePurchase(
                            sellerPeerId,
                            offeredResource,
                            quantityToBuy
                    )
            );

            pendingBuild.waitingForSellers.remove(sellerPeerId);
        }

        currentBuildPurchases.add(
                new ResourcePurchase(
                        sellerPeerId,
                        offeredResource,
                        quantityToBuy
                )
        );

        pendingResourceRequests.remove(sellerPeerId);

        if (pendingBuild != null) {

            if (pendingBuild.missingResources.isEmpty()) {

                System.out.println(
                        "[TRADE] All required resources have been purchased."
                );

                System.out.println(
                        "[TRADE] Continuing " + pendingBuild.action + ": " + pendingBuild.cardId
                );

                if ("WONDER_STAGE".equals(pendingBuild.action)) {
                    announceLocalWonderStage();
                } else {
                    announceLocalBuild();
                }

            } else {

                System.out.println(
                        "[TRADE] Remaining resources: "
                                + pendingBuild.missingResources
                );

                requestResourcesForPendingBuild();
            }
        }

        System.out.println(
                "[RESOURCE BUY SENT] Bought "
                        + quantityToBuy + " " + offeredResource
                        + " from Peer " + sellerPeerId
                        + " for " + totalCost + " coins."
        );
    }

    private void handleResourceBuy(Message msg, String senderKey) {

        int buyerPeerId = msg.getSenderPeerId();

        PeerSession session = sessionManager.getSession(senderKey);

        if (session == null || session.isDisconnected()) {
            System.out.println(
                    "[TRADE] Purchase from unknown or disconnected peer."
            );
            return;
        }

        ResourceOfferData offer =
                outgoingResourceOffers.get(buyerPeerId);

        if (offer == null) {
            System.out.println(
                    "[TRADE] No outstanding offer for this buyer."
            );
            return;
        }

        Pattern pattern = Pattern.compile(
                "\\{\"resource\":\"([A-Z]+)\",\"qty\":(\\d+),\"coins\":(\\d+)\\}"
        );

        Matcher matcher = pattern.matcher(msg.getPayload());

        if (!matcher.matches()) {
            System.out.println(
                    "[TRADE] Invalid RESOURCE_BUY payload."
            );
            return;
        }

        ResourceType resource;

        try {
            resource = ResourceType.valueOf(matcher.group(1));
        } catch (IllegalArgumentException e) {
            System.out.println(
                    "[TRADE] Unknown purchased resource."
            );
            return;
        }

        int quantity = Integer.parseInt(matcher.group(2));
        int coins = Integer.parseInt(matcher.group(3));

        if (resource != offer.resource
                || quantity <= 0
                || quantity > offer.quantity) {

            System.out.println(
                    "[TRADE] Purchase does not match the offer."
            );
            return;
        }

        if (coins < 0) {
            System.out.println(
                    "[TRADE] Invalid payment amount."
            );
            return;
        }

        PlayerState buyerState =
                getPlayerState(buyerPeerId);

        PlayerState sellerState =
                gameManager.getOrCreatePlayerState(localManifestPeerId);

        if (buyerState == null) {
            System.out.println(
                    "[TRADE] Buyer state is unavailable."
            );
            return;
        }

        int expectedPrice = getPriceForBuyer(
                buyerPeerId,
                resource
        );

        int expectedCoins = expectedPrice * quantity;

        if (coins != expectedCoins) {
            System.out.println(
                    "[TRADE] Incorrect payment amount."
                            + " Expected " + expectedCoins
                            + " but received " + coins
            );
            return;
        }

        if (buyerState.getCoins() < coins) {
            System.out.println(
                    "[TRADE] Buyer cannot afford the purchase."
            );
            return;
        }

        if (!buyerState.spendCoins(coins)) {
            System.out.println(
                    "[TRADE] Coin transfer failed."
            );
            return;
        }

        sellerState.addCoins(coins);

        outgoingResourceOffers.remove(buyerPeerId);

        System.out.println(
                "[RESOURCE PURCHASE COMPLETE] Peer " + buyerPeerId
                        + " bought " + quantity + " " + resource
                        + " from you for " + coins + " coins."
        );
    }

    private void broadcastActionAnnounce(String jsonPayload) {

        for (PeerSession session : sessionManager.getAllSessions()) {

            if (session.isDisconnected()) {
                continue;
            }

            try {
                transport.sendReliableMessage(
                        MessageType.ACTION_ANNOUNCE,
                        jsonPayload,
                        session.getAddress(),
                        session.getPort()
                );

            } catch (Exception e) {
                System.out.println(
                        "[ACTION ANNOUNCE ERROR] Peer "
                                + session.getManifestPeerId()
                                + ": " + e.getMessage()
                );
            }
        }
    }

    private void requestResourcesForPendingBuild() {

        if (pendingBuild == null || ringAssignment == null) {
            return;
        }

        if (pendingBuild.missingResources.isEmpty()) {
            return;
        }

        List<Integer> ring = ringAssignment.getRingOrder();
        int seat = ringAssignment.getSeatForPeer(localManifestPeerId);

        if (seat < 0 || ring.isEmpty()) {
            System.out.println(
                    "[TRADE] Unable to determine neighboring players."
            );
            return;
        }

        Map.Entry<ResourceType, Integer> missing =
                pendingBuild.missingResources.entrySet()
                        .iterator()
                        .next();

        ResourceType resource = missing.getKey();
        int quantity = missing.getValue();

        int leftNeighborId = ring.get(
                (seat - 1 + ring.size()) % ring.size()
        );

        int rightNeighborId = ring.get(
                (seat + 1) % ring.size()
        );

        PeerSession leftSession = sessionManager.getSession(String.valueOf(leftNeighborId));
        PeerSession rightSession = sessionManager.getSession(String.valueOf(rightNeighborId));

        String leftAttemptKey = leftNeighborId + ":" + resource.name();
        String rightAttemptKey = rightNeighborId + ":" + resource.name();

        int targetPeerId = -1;

        if (leftSession != null && !leftSession.isDisconnected()
                && !pendingBuild.attemptedSellerResources.contains(leftAttemptKey)
                && !pendingResourceRequests.containsKey(leftNeighborId)) {

            targetPeerId = leftNeighborId;

        } else if (rightSession != null && !rightSession.isDisconnected()
                && !pendingBuild.attemptedSellerResources.contains(rightAttemptKey)
                && !pendingResourceRequests.containsKey(rightNeighborId)) {

            targetPeerId = rightNeighborId;
        }

        if (targetPeerId == -1) {

            System.out.println(
                    "[TRADE] Both neighbors have been checked for " + resource + "."
            );

            System.out.println(
                    "[TRADE] No neighbor can provide the required resources."
            );

            announceBuildFallbackDiscard();
            return;
        }

        String payload = String.format(
                Locale.ROOT,
                "{\"resource\":\"%s\",\"qty\":%d}",
                resource.name(),
                quantity
        );

        pendingResourceRequests.put(
                targetPeerId,
                new ResourceRequest(resource, quantity)
        );

        pendingBuild.waitingForSellers.add(targetPeerId);
        pendingBuild.attemptedSellerResources.add(targetPeerId + ":" + resource.name());

        boolean sent = sendToPeer(
                targetPeerId,
                MessageType.RESOURCE_QUERY,
                payload
        );

        if (!sent) {

            pendingResourceRequests.remove(targetPeerId);
            pendingBuild.waitingForSellers.remove(targetPeerId);

            System.out.println(
                    "[TRADE] Could not contact Peer " + targetPeerId
            );

            if ("BUILD".equals(pendingBuild.action)) {
                announceBuildFallbackDiscard();
            } else {
                System.out.println(
                        "[WONDER] Required resources could not be obtained. "
                                + "Wonder Stage was not completed."
                );
            }
            return;
        }

        scheduleResourceRequestTimeout(targetPeerId);

        System.out.println(
                "[TRADE] Requested " + quantity + " " + resource
                        + " from Peer " + targetPeerId
        );
    }

    private void sendHandPass() {

        if (localHandPassSent) {
            System.out.println("[HAND_PASS] Your hand has already been sent.");
            return;
        }

        if (draftManager.getPhase() != DraftManager.Phase.RESOLVED) {
            System.out.println("[HAND_PASS] Draft has not been resolved.");
            return;
        }

        int targetPeerId = getHandPassTargetPeerId();

        List<String> cardsToPass;

        if (draftManager.getCurrentTurn() == 6) {
            cardsToPass = new ArrayList<>();
        } else {
            cardsToPass = new ArrayList<>(currentHand);
        }

        StringBuilder json = new StringBuilder();
        json.append("{\"age\":")
                .append(currentAge)
                .append(",\"turn\":")
                .append(draftManager.getCurrentTurn())
                .append(",\"cards\":[");

        for (int i = 0; i < cardsToPass.size(); i++) {
            if (i > 0) {
                json.append(",");
            }

            String card = cardsToPass.get(i)
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"");

            json.append("\"").append(card).append("\"");
        }

        json.append("]}");

        boolean sent = sendToPeer(
                targetPeerId,
                MessageType.HAND_PASS,
                json.toString()
        );

        if (sent) {
            localHandPassSent = true;
            tryCompleteHandPass();

            System.out.println(
                    "[HAND_PASS SENT] Remaining cards sent to Peer "
                            + targetPeerId
                            + " | Cards: " + cardsToPass.size()
            );
        }
    }

    private boolean allActionsAnnouncedForCurrentTurn() {

        int age = draftManager.getCurrentAge();
        int turn = draftManager.getCurrentTurn();

        for (int peerId : draftManager.getActivePeers()) {

            String key = peerId + "-" + age + "-" + turn;

            if (!processedActionAnnouncements.contains(key)) {
                return false;
            }
        }

        return true;
    }

    private void trySendHandPass() {

        if (draftManager.getPhase() != DraftManager.Phase.RESOLVED) {
            return;
        }

        if (!allActionsAnnouncedForCurrentTurn()) {
            return;
        }

        if (!localHandPassSent) {
            sendHandPass();
        }
    }

    private void tryCompleteHandPass() {

        if (!localHandPassSent) {
            return;
        }

        int age = draftManager.getCurrentAge();
        int turn = draftManager.getCurrentTurn();

        int expectedSender;

        if (age == 1 || age == 3) {
            expectedSender = ringAssignment.getRightNeighborPeerId();
        } else if (age == 2) {
            expectedSender = ringAssignment.getLeftNeighborPeerId();
        } else {
            return;
        }

        if (!receivedHandPasses.contains(expectedSender)) {
            return;
        }

        System.out.println(
                "[HAND_PASS COMPLETE] Age " + age + ", Turn " + turn
        );

        if (turn == 6) {
            currentHand = new ArrayList<>();
            receivedHandPasses.clear();
            incomingHand = new ArrayList<>();
            localHandPassSent = false;
            System.out.println("[AGE COMPLETE] Age " + age + " draft finished. Starting Military Resolution (Section 7.10)...");
            startAgeEndResolution(age);
            return;
        }

        currentHand = new ArrayList<>(incomingHand);

        Set<Integer> activePeers = draftManager.getActivePeers();

        receivedHandPasses.clear();
        incomingHand = new ArrayList<>();
        localHandPassSent = false;

        draftManager.beginTurn(age, turn + 1, activePeers);

        flushDeferredCardCommits();
        flushDeferredCardReveals();
        flushDeferredActionAnnounces();

        System.out.println(
                "[NEXT TURN] Age " + age
                        + ", Turn " + (turn + 1)
                        + " | Cards in hand: " + currentHand.size()
        );
    }

    private void displayGameState() {

        System.out.println("\n========== GAME STATE ==========");

        for (PlayerState player :
                gameManager.getAllPlayerStates().values()) {

            System.out.println(
                    "Peer ID: " + player.getPeerId()
            );

            System.out.println(
                    "Coins: " + player.getCoins()
            );

            System.out.println(
                    "Military Score: " + player.getMilitaryScore()
            );

            System.out.println(
                    "Built Cards: " + player.getBuiltCards()
            );

            System.out.println(
                    "Wonder Stages: "
                            + player.getCompletedWonderStages()
            );

            System.out.println("--------------------------------");
        }
    }

    private int getPriceForBuyer(
            int buyerPeerId,
            ResourceType resource) {

        if (ringAssignment == null) {
            throw new IllegalStateException(
                    "Ring assignment is not ready."
            );
        }

        List<Integer> ring = ringAssignment.getRingOrder();

        int buyerSeat = ringAssignment.getSeatForPeer(buyerPeerId);

        if (buyerSeat < 0) {
            throw new IllegalArgumentException(
                    "Buyer is not in the seating ring."
            );
        }

        int playerCount = ring.size();

        int buyerLeftPeerId =
                ring.get((buyerSeat - 1 + playerCount) % playerCount);

        int buyerRightPeerId =
                ring.get((buyerSeat + 1) % playerCount);

        PlayerState buyerState = getPlayerState(buyerPeerId);

        return buyerState.getTradingPrice(
                resource,
                localManifestPeerId,
                buyerLeftPeerId,
                buyerRightPeerId,
                getWonderBoardForPeer(buyerPeerId)
        );
    }

    private int getTradingPriceBetween(
            int buyerPeerId,
            int sellerPeerId,
            ResourceType resource) {

        if (ringAssignment == null) {
            throw new IllegalStateException(
                    "Ring assignment is not ready."
            );
        }

        List<Integer> ring = ringAssignment.getRingOrder();

        int buyerSeat = ringAssignment.getSeatForPeer(buyerPeerId);

        if (buyerSeat < 0) {
            throw new IllegalArgumentException(
                    "Buyer is not in the seating ring."
            );
        }

        int playerCount = ring.size();

        int leftNeighborId =
                ring.get((buyerSeat - 1 + playerCount) % playerCount);

        int rightNeighborId =
                ring.get((buyerSeat + 1) % playerCount);

        PlayerState buyerState = getPlayerState(buyerPeerId);

        return buyerState.getTradingPrice(
                resource,
                sellerPeerId,
                leftNeighborId,
                rightNeighborId,
                getWonderBoardForPeer(buyerPeerId)
        );
    }

    private List<TradeSettlement> validateTradeSettlements(
            String resourcesJson,
            int buyerPeerId) {

        List<TradeSettlement> settlements = new ArrayList<>();

        if (resourcesJson == null || resourcesJson.isBlank()) {
            return settlements;
        }

        Pattern purchasePattern = Pattern.compile(
                "\\{\\s*\"from_seat\"\\s*:\\s*(\\d+)"
                        + "\\s*,\\s*\"resource\"\\s*:\\s*\"([A-Z]+)\""
                        + "\\s*,\\s*\"qty\"\\s*:\\s*(\\d+)\\s*\\}"
        );

        Matcher matcher = purchasePattern.matcher(resourcesJson);

        int playerCount = ringAssignment.getRingOrder().size();

        while (matcher.find()) {

            int sellerSeat = Integer.parseInt(matcher.group(1));
            ResourceType resource;

            try {
                resource = ResourceType.valueOf(matcher.group(2));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(
                        "Unknown resource in trade announcement."
                );
            }

            int quantity = Integer.parseInt(matcher.group(3));

            if (sellerSeat < 0 || sellerSeat >= playerCount || quantity <= 0) {
                throw new IllegalArgumentException(
                        "Invalid seller seat or purchase quantity."
                );
            }

            int sellerPeerId =
                    ringAssignment.getRingOrder().get(sellerSeat);

            if (sellerPeerId == buyerPeerId) {
                throw new IllegalArgumentException(
                        "A player cannot purchase resources from themselves."
                );
            }

            int buyerSeat = ringAssignment.getSeatForPeer(buyerPeerId);

            int leftNeighbor = ringAssignment.getRingOrder().get(
                    (buyerSeat - 1 + playerCount) % playerCount
            );

            int rightNeighbor = ringAssignment.getRingOrder().get(
                    (buyerSeat + 1) % playerCount
            );

            if (sellerPeerId != leftNeighbor
                    && sellerPeerId != rightNeighbor) {
                throw new IllegalArgumentException(
                        "Seller is not an immediate neighbor."
                );
            }

            int pricePerUnit = getTradingPriceBetween(
                    buyerPeerId,
                    sellerPeerId,
                    resource
            );

            int totalCoins = pricePerUnit * quantity;

            settlements.add(
                    new TradeSettlement(
                            buyerPeerId,
                            sellerPeerId,
                            totalCoins
                    )
            );
        }

        return settlements;
    }

    private void announceBuildFallbackDiscard() {

        if (!validateLocalSelection()) {
            return;
        }

        DraftManager.LocalSelection selection =
                draftManager.getLocalSelection();

        if (!"BUILD".equals(selection.getAction())) {
            return;
        }

        int age = draftManager.getCurrentAge();
        int turn = draftManager.getCurrentTurn();

        String cardId = selection.getCardId();
        String nonce = selection.getNonce();

        boolean success = gameManager.applyDiscard(localManifestPeerId);

        if (!success) {
            System.out.println(
                    "[BUILD FALLBACK] Could not apply DISCARD."
            );
            return;
        }

        removeSelectedCardFromHand();

        String escapedCardId = cardId
                .replace("\\", "\\\\")
                .replace("\"", "\\\"");

        String escapedNonce = nonce
                .replace("\\", "\\\\")
                .replace("\"", "\\\"");

        String payload =
                "{\"action\":\"DISCARD\","
                        + "\"age\":" + age + ","
                        + "\"turn\":" + turn + ","
                        + "\"card_id\":\"" + escapedCardId + "\","
                        + "\"nonce\":\"" + escapedNonce + "\""
                        + "}";

        broadcastActionAnnounce(payload);

        System.out.println(
                "[BUILD FALLBACK] Resource trading failed."
                        + " You discarded " + cardId
                        + " and gained 3 coins."
        );

        processedActionAnnouncements.add(
                localManifestPeerId + "-" + age + "-" + turn
        );

        pendingBuild = null;
        pendingResourceRequests.clear();
        pendingResourceOffers.clear();
        currentBuildPurchases.clear();

        trySendHandPass();
    }

    private void scheduleResourceRequestTimeout(int targetPeerId) {

        ResourceRequest request =
                pendingResourceRequests.get(targetPeerId);

        if (request == null) {
            return;
        }

        if (request.timeoutTask != null) {
            request.timeoutTask.cancel(false);
        }

        request.timeoutTask = tradeTimeoutExecutor.schedule(() -> {
            synchronized (stateLock) {
                if (pendingResourceRequests.get(targetPeerId) != request) {
                    return;
                }

                if (request.retryCount < 1) {

                    request.retryCount++;

                    String payload = String.format(
                            Locale.ROOT,
                            "{\"resource\":\"%s\",\"qty\":%d}",
                            request.resource.name(),
                            request.quantity
                    );

                    System.out.println(
                            "[TRADE] No response from Peer " + targetPeerId
                                    + ". Retrying RESOURCE_QUERY."
                    );

                    boolean sent = sendToPeer(
                            targetPeerId,
                            MessageType.RESOURCE_QUERY,
                            payload
                    );

                    if (sent) {
                        scheduleResourceRequestTimeout(targetPeerId);
                        return;
                    }
                }

                if (!pendingResourceRequests.remove(targetPeerId, request)) {
                    return;
                }
                if (pendingBuild != null) {
                    pendingBuild.waitingForSellers.remove(targetPeerId);
                }

                System.out.println(
                        "[TRADE] Peer " + targetPeerId
                                + " did not respond after retry."
                );

                // RFC Section 7.9: Start shared TIMEOUT incident consensus.
                String incidentId = generateRandomHex(8);

                if (disconnectionManager != null) {
                    disconnectionManager.startResourceTimeoutIncident(
                            targetPeerId,
                            "Neighbor Peer " + targetPeerId
                                    + " did not respond to RESOURCE_QUERY after retry.",
                            incidentId
                    );
                } else {
                    System.out.println(
                            "[TIMEOUT INCIDENT ERROR] DisconnectionManager is unavailable."
                    );
                }

                requestResourcesForPendingBuild();
            }
        }, 5, TimeUnit.SECONDS);
    }

    // === Public API for PeerGUI ===
    public String getDisplayName() { return displayName; }
    public int getGamePort() { return gamePort; }
    public int getLobbyPort() { return lobbyPort; }
    public int getLocalManifestPeerId() { return localManifestPeerId; }
    public boolean isVerbose() { return verbose; }
    public int getCurrentAge() { return currentAge; }
    public List<String> getCurrentHand() { return new ArrayList<>(currentHand); }
    public WonderBoard getLocalWonderBoard() { return localWonderBoard; }
    public LobbyManager getLobbyManager() { return lobbyManager; }
    public SessionManager getSessionManager() { return sessionManager; }
    public RingAssignment getRingAssignment() { return ringAssignment; }
    public DraftManager getDraftManager() { return draftManager; }
    public GameManager getGameManager() { return gameManager; }
    public void setChatListener(Consumer<String> listener) { this.chatListener = listener; }

    public void broadcastLobbyStartVote() {
        lobbyService.broadcastStartVote();
    }

    public void guiStartDraftTurn() {
        startFirstDraftTurn();
    }

    public void guiChooseAndCommit(int cardNumber, String action) {
        chooseAndCommit(cardNumber, action);
    }

    public void reportPeerTimeout(int targetPeerId, String reason) {
        if (disconnectionManager == null) {
            System.out.println("[DISCONNECT] Session has not started yet.");
            return;
        }
        disconnectionManager.reportTimeout(targetPeerId, reason);
    }

    public void pingPeerForStatus(int targetPeerId) {

        if (disconnectionManager == null) {
            System.out.println(
                    "[PING CHECK] Session has not started yet."
            );
            return;
        }

        disconnectionManager.pingPeerForStatus(targetPeerId);
    }

    public void sendProtocolError(int targetPeerId, String errorCode, String detail) {
        if (disconnectionManager == null) {
            System.out.println("[ERROR] Session has not started yet.");
            return;
        }
        disconnectionManager.sendError(errorCode, targetPeerId, detail, null);
    }

    public String describeCard(String cardId) {
        if (currentAge == 0) return cardId;
        Card c = cardDatabase.getCard(cardId, currentAge);
        if (c == null) return cardId;
        return c.getName() + "  |  Coins: " + c.getCoinCost()
                + "  |  Cost: " + c.getResourceCost()
                + "  |  Effect: " + c.getEffectText();
    }

    private void displayPlayers() {

        if (ringAssignment == null) {
            System.out.println("[PLAYERS] Ring assignment is not ready.");
            return;
        }

        System.out.println("\n========== PLAYER STATUS ==========");

        for (int peerId : ringAssignment.getRingOrder()) {

            PlayerState player = getPlayerState(peerId);

            RingAssignment.WonderAssignment wonder =
                    ringAssignment.getWonderForPeer(peerId);

            PeerSession session =
                    sessionManager.getSession(String.valueOf(peerId));

            String playerName;

            if (peerId == localManifestPeerId) {
                playerName = displayName + " (YOU)";
            } else if (session != null) {
                playerName = session.getDisplayName();
            } else {
                playerName = "Unknown";
            }

            WonderBoard board = getWonderBoardForPeer(peerId);

            System.out.println("\nPeer " + peerId
                    + " | Seat " + ringAssignment.getSeatForPeer(peerId));

            System.out.println("Player: " + playerName);

            if (wonder != null) {
                System.out.println(
                        "Wonder: " + wonder.boardName()
                                + " (Side " + wonder.side() + ")"
                );
            }

            System.out.println("Coins: " + player.getCoins());

            Map<ResourceType, Integer> fixedProduction =
                    player.getFixedProduction(
                            cardDatabase,
                            getWonderBoardForPeer(peerId)
                    );

            List<Set<ResourceType>> flexibleProduction =
                    player.getFlexibleProduction(cardDatabase);

            System.out.println(
                    "Fixed Production: " + fixedProduction
            );

            System.out.println(
                    "Flexible Production: "
                            + (flexibleProduction.isEmpty()
                            ? "None" : flexibleProduction)
            );

            System.out.println("Fixed Resource Production: "
                    + fixedProduction);

            System.out.println("Flexible Resource Production: "
                    + (flexibleProduction.isEmpty()
                    ? "None" : flexibleProduction));

            System.out.println("Built Cards: " + player.getBuiltCards());

            System.out.println("Wonder Stages: "
                    + player.getCompletedWonderStages());

            System.out.println("-----------------------------------");
        }
    }

    private void displayHelp() {

        System.out.println("\n========== AVAILABLE COMMANDS ==========");

        System.out.println("\nGAME");
        System.out.println("/start                         - Vote to start the game");
        System.out.println("/draft start                   - Start the first draft turn");
        System.out.println("/hand                          - Display your current hand");
        System.out.println("/choose <number> <action>      - Select a card and action");
        System.out.println("                                 Actions: BUILD, WONDER_STAGE, DISCARD");
        System.out.println("/gamestate                     - Display game state");
        System.out.println("/players                       - Display all players and their status");
        System.out.println("/ring                          - Display seating arrangement");

        System.out.println("\nNETWORK");
        System.out.println("/roster                        - Display lobby participants");
        System.out.println("/sessions                      - Display connected peer sessions");

        System.out.println("\nCHAT");
        System.out.println("/send <peerId> <message>       - Send a private message");
        System.out.println("/group <message>               - Send a group message");

        System.out.println("\nSETTINGS");
        System.out.println("/verbose on                    - Enable detailed logs");
        System.out.println("/verbose off                   - Disable detailed logs");
        System.out.println("/help                          - Display this command list");
        System.out.println("/quit                          - Exit the game");

        System.out.println("=========================================\n");
    }
}
