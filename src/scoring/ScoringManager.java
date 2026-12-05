package scoring;

import ceremony.RingAssignment;
import data.CardDatabase;
import data.WonderBoard;
import game.GameManager;
import game.GameManager.ScoreBreakdown;
import game.PlayerState;
import network.ReliableUDPTransport;
import protocol.Message;
import protocol.MessageType;
import session.PeerSession;
import session.SessionManager;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ScoringManager {

    private final int localPeerId;
    private final GameManager gameManager;
    private final ReliableUDPTransport transport;

    private SessionManager sessionManager;
    private RingAssignment ringAssignment;

    private final Map<Integer, ScoreBreakdown> verifiedReports = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> finalCoinsByPeer = new ConcurrentHashMap<>();
    private final Map<Integer, String> receivedGameEnds = new ConcurrentHashMap<>();

    private volatile boolean gameEnded = false;
    private volatile String winnerSummary = "";

    public ScoringManager(int localPeerId, GameManager gameManager, ReliableUDPTransport transport) {
        this.localPeerId = localPeerId;
        this.gameManager = gameManager;
        this.transport = transport;
    }

    public void setSessionManager(SessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    public void setRingAssignment(RingAssignment ringAssignment) {
        this.ringAssignment = ringAssignment;
    }

    /**
     * Item 3: Broadcasts SCORE_REPORT for the local peer and checks if all live peers have reported.
     */
    public void broadcastScoreReport(List<Integer> livePeerIds, ScoreBreakdown breakdown) {
        if (breakdown == null) return;

        PlayerState localState = gameManager.getOrCreatePlayerState(localPeerId);
        int localCoins = localState.getCoins();
        int seat = (ringAssignment != null) ? ringAssignment.getSeatForPeer(localPeerId) : localPeerId;

        verifiedReports.put(localPeerId, breakdown);
        finalCoinsByPeer.put(localPeerId, localCoins);

        String jsonPayload = String.format(
                Locale.ROOT,
                "{\"peer_id\":%d,\"seat\":%d,\"military\":%d,\"treasury\":%d,\"wonder\":%d,"
                        + "\"civilian\":%d,\"scientific\":%d,\"commercial\":%d,\"guilds\":%d,\"total\":%d,\"coins\":%d}",
                localPeerId,
                seat,
                breakdown.military(),
                breakdown.coins(),
                breakdown.wonders(),
                breakdown.civilian(),
                breakdown.science(),
                breakdown.commercial(),
                breakdown.guilds(),
                breakdown.total(),
                localCoins
        );

        System.out.println("[SCORING] Broadcasting SCORE_REPORT for Peer " + localPeerId
                + " -> Total=" + breakdown.total() + " VP (" + localCoins + " coins)");

        if (sessionManager != null && transport != null) {
            for (PeerSession session : sessionManager.getAllSessions()) {
                if (!session.isDisconnected()) {
                    try {
                        transport.sendReliableMessage(
                                MessageType.SCORE_REPORT,
                                jsonPayload,
                                session.getAddress(),
                                session.getPort()
                        );
                    } catch (Exception e) {
                        System.err.println("[SCORING] Failed sending SCORE_REPORT to Peer "
                                + session.getManifestPeerId() + ": " + e.getMessage());
                    }
                }
            }
        }

        tryCompleteGameEnd(livePeerIds);
    }

    /**
     * Handles incoming SCORE_REPORT (Item 3) and GAME_END (Item 4) messages.
     */
    public void handleMessage(Message msg, List<Integer> livePeerIds) {
        if (msg == null) return;

        if (msg.getType() == MessageType.SCORE_REPORT) {
            handleScoreReport(msg, livePeerIds);
        } else if (msg.getType() == MessageType.GAME_END) {
            handleGameEnd(msg);
        }
    }

    private void handleScoreReport(Message msg, List<Integer> livePeerIds) {
        int senderPeerId = msg.getSenderPeerId();
        String payload = msg.getPayload();

        ScoreBreakdown reported = parseScoreReport(senderPeerId, payload);
        if (reported == null) {
            broadcastProtocolViolation(senderPeerId, "Malformed SCORE_REPORT from Peer " + senderPeerId);
            return;
        }

        // Cross-check every category against independently computed public log state
        ScoreBreakdown expected = computeExpectedBreakdown(senderPeerId, livePeerIds);
        if (expected != null && !matchesBreakdown(reported, expected)) {
            String detail = String.format(
                    Locale.ROOT,
                    "SCORE_REPORT mismatch for Peer %d: reported total=%d [mil=%d,tre=%d,won=%d,civ=%d,sci=%d,com=%d,gld=%d] "
                            + "vs expected total=%d [mil=%d,tre=%d,won=%d,civ=%d,sci=%d,com=%d,gld=%d]",
                    senderPeerId,
                    reported.total(), reported.military(), reported.coins(), reported.wonders(),
                    reported.civilian(), reported.science(), reported.commercial(), reported.guilds(),
                    expected.total(), expected.military(), expected.coins(), expected.wonders(),
                    expected.civilian(), expected.science(), expected.commercial(), expected.guilds()
            );
            System.err.println("[PROTOCOL VIOLATION] " + detail);
            broadcastProtocolViolation(senderPeerId, detail);
            return;
        }

        PlayerState senderState = gameManager.getOrCreatePlayerState(senderPeerId);
        int reportedCoins = extractJsonInt(payload, "coins", senderState.getCoins());

        verifiedReports.put(senderPeerId, reported);
        finalCoinsByPeer.put(senderPeerId, reportedCoins);

        System.out.println("[SCORING VERIFIED] Peer " + senderPeerId
                + " | Total=" + reported.total() + " VP | Coins=" + reportedCoins);

        tryCompleteGameEnd(livePeerIds);
    }

    /**
     * Item 4: Once all live peers' SCORE_REPORTs are verified, determines the winner
     * (highest VP, tie-broken by treasury coins) and broadcasts GAME_END.
     */
    private void tryCompleteGameEnd(List<Integer> livePeerIds) {
        if (gameEnded || livePeerIds == null || livePeerIds.isEmpty()) return;

        for (int peerId : livePeerIds) {
            if (!verifiedReports.containsKey(peerId)) {
                return; // Still waiting for remaining live peer(s)
            }
        }

        List<Integer> sortedPeers = new ArrayList<>(livePeerIds);
        sortedPeers.sort((a, b) -> {
            ScoreBreakdown sa = verifiedReports.get(a);
            ScoreBreakdown sb = verifiedReports.get(b);
            int vpCmp = Integer.compare(sb.total(), sa.total());
            if (vpCmp != 0) return vpCmp;
            int coinsCmp = Integer.compare(
                    finalCoinsByPeer.getOrDefault(b, 0),
                    finalCoinsByPeer.getOrDefault(a, 0)
            );
            if (coinsCmp != 0) return coinsCmp;
            return Integer.compare(a, b);
        });

        int topPeerId = sortedPeers.get(0);
        ScoreBreakdown topScore = verifiedReports.get(topPeerId);
        int topCoins = finalCoinsByPeer.getOrDefault(topPeerId, 0);
        int winnerSeat = (ringAssignment != null) ? ringAssignment.getSeatForPeer(topPeerId) : topPeerId;

        List<Integer> tiedWinners = new ArrayList<>();
        for (int pid : sortedPeers) {
            ScoreBreakdown s = verifiedReports.get(pid);
            int c = finalCoinsByPeer.getOrDefault(pid, 0);
            if (s.total() == topScore.total() && c == topCoins) {
                tiedWinners.add(pid);
            }
        }

        StringBuilder scoresJson = new StringBuilder("[");
        for (int i = 0; i < sortedPeers.size(); i++) {
            int pid = sortedPeers.get(i);
            ScoreBreakdown s = verifiedReports.get(pid);
            int c = finalCoinsByPeer.getOrDefault(pid, 0);
            int seat = (ringAssignment != null) ? ringAssignment.getSeatForPeer(pid) : pid;
            if (i > 0) scoresJson.append(",");
            scoresJson.append(String.format(
                    Locale.ROOT,
                    "{\"seat\":%d,\"peer_id\":%d,\"total\":%d,\"coins\":%d}",
                    seat, pid, s.total(), c
            ));
        }
        scoresJson.append("]");

        String gameEndJson = String.format(
                Locale.ROOT,
                "{\"winner_seat\":%d,\"winner_peer_id\":%d,\"final_scores\":%s}",
                winnerSeat, topPeerId, scoresJson
        );

        gameEnded = true;
        winnerSummary = (tiedWinners.size() > 1)
                ? "Tied Winners: Peers " + tiedWinners + " (" + topScore.total() + " VP, " + topCoins + " coins)"
                : "Winner: Peer " + topPeerId + " (Seat " + winnerSeat + ") with " + topScore.total() + " VP (" + topCoins + " coins)";
        receivedGameEnds.put(localPeerId, gameEndJson);

        if (sessionManager != null && transport != null) {
            for (PeerSession session : sessionManager.getAllSessions()) {
                if (!session.isDisconnected()) {
                    try {
                        transport.sendReliableMessage(
                                MessageType.GAME_END,
                                gameEndJson,
                                session.getAddress(),
                                session.getPort()
                        );
                    } catch (Exception e) {
                        System.err.println("[GAME_END] Failed sending to Peer "
                                + session.getManifestPeerId() + ": " + e.getMessage());
                    }
                }
            }
        }

        printScoresSummary();
    }

    private void handleGameEnd(Message msg) {
        int senderPeerId = msg.getSenderPeerId();
        receivedGameEnds.put(senderPeerId, msg.getPayload());
        System.out.println("[GAME_END RECEIVED] From Peer " + senderPeerId + ": " + msg.getPayload());
    }

    /**
     * Re-evaluates GAME_END consensus if a peer disconnects while waiting for SCORE_REPORTs.
     */
    public void onPeerDisconnected(int disconnectedPeerId, List<Integer> remainingLivePeerIds) {
        verifiedReports.remove(disconnectedPeerId);
        finalCoinsByPeer.remove(disconnectedPeerId);
        tryCompleteGameEnd(remainingLivePeerIds);
    }

    public void printScoresSummary() {
        System.out.println("\n==================== FINAL SCOREBOARD ====================");
        if (verifiedReports.isEmpty()) {
            System.out.println("No score reports recorded yet.");
            System.out.println("==========================================================\n");
            return;
        }

        List<Integer> ranked = new ArrayList<>(verifiedReports.keySet());
        ranked.sort((a, b) -> {
            ScoreBreakdown sa = verifiedReports.get(a);
            ScoreBreakdown sb = verifiedReports.get(b);
            int vpCmp = Integer.compare(sb.total(), sa.total());
            if (vpCmp != 0) return vpCmp;
            return Integer.compare(
                    finalCoinsByPeer.getOrDefault(b, 0),
                    finalCoinsByPeer.getOrDefault(a, 0)
            );
        });

        int rank = 1;
        for (int pid : ranked) {
            ScoreBreakdown s = verifiedReports.get(pid);
            int coins = finalCoinsByPeer.getOrDefault(pid, 0);
            String name = getDisplayNameForPeer(pid);
            System.out.printf(
                    Locale.ROOT,
                    "#%d %s (Peer %d) -> TOTAL: %d VP (Coins: %d) | Mil=%d, Tre=%d, Won=%d, Civ=%d, Sci=%d, Com=%d, Gld=%d%n",
                    rank++, name, pid, s.total(), coins,
                    s.military(), s.coins(), s.wonders(), s.civilian(), s.science(), s.commercial(), s.guilds()
            );
        }

        if (!winnerSummary.isBlank()) {
            System.out.println("----------------------------------------------------------");
            System.out.println(winnerSummary);
        }
        System.out.println("==========================================================\n");
    }

    private ScoreBreakdown computeExpectedBreakdown(int peerId, List<Integer> livePeerIds) {
        if (ringAssignment != null) {
            List<Integer> ringOrder = new ArrayList<>();
            for (int pid : ringAssignment.getRingOrder()) {
                if (livePeerIds.contains(pid)) {
                    ringOrder.add(pid);
                }
            }
            if (!ringOrder.contains(peerId)) {
                ringOrder = livePeerIds;
            }

            Map<Integer, WonderBoard> boards = new HashMap<>();
            CardDatabase db = gameManager.getCardDatabase();
            for (int pid : ringOrder) {
                RingAssignment.WonderAssignment wa = ringAssignment.getWonderForPeer(pid);
                if (wa != null && db != null) {
                    boards.put(pid, db.getWonderBoard(wa.boardName(), wa.side()));
                }
            }
            return gameManager.computeScoreBreakdown(peerId, ringOrder, boards);
        }
        return gameManager.computeScoreBreakdown(peerId, null);
    }

    private boolean matchesBreakdown(ScoreBreakdown a, ScoreBreakdown b) {
        return a.military() == b.military()
                && a.coins() == b.coins()
                && a.wonders() == b.wonders()
                && a.civilian() == b.civilian()
                && a.science() == b.science()
                && a.commercial() == b.commercial()
                && a.guilds() == b.guilds()
                && a.total() == b.total();
    }

    private ScoreBreakdown parseScoreReport(int senderPeerId, String payload) {
        if (payload == null || payload.isBlank()) return null;

        if (payload.contains("|")) {
            ScoreBreakdown parsed = ScoreBreakdown.fromPayload(payload);
            return (parsed != null && parsed.peerId() == senderPeerId) ? parsed : null;
        }

        int military = extractJsonInt(payload, "military", Integer.MIN_VALUE);
        int treasury = extractJsonInt(payload, "treasury", Integer.MIN_VALUE);
        int wonder = extractJsonInt(payload, "wonder", Integer.MIN_VALUE);
        int civilian = extractJsonInt(payload, "civilian", Integer.MIN_VALUE);
        int scientific = extractJsonInt(payload, "scientific",
                extractJsonInt(payload, "science", Integer.MIN_VALUE));
        int commercial = extractJsonInt(payload, "commercial", Integer.MIN_VALUE);
        int guilds = extractJsonInt(payload, "guilds", Integer.MIN_VALUE);
        int total = extractJsonInt(payload, "total", Integer.MIN_VALUE);

        if (military == Integer.MIN_VALUE || treasury == Integer.MIN_VALUE
                || wonder == Integer.MIN_VALUE || civilian == Integer.MIN_VALUE
                || scientific == Integer.MIN_VALUE || commercial == Integer.MIN_VALUE
                || guilds == Integer.MIN_VALUE || total == Integer.MIN_VALUE) {
            return null;
        }

        if (treasury < 0 || wonder < 0 || civilian < 0 || scientific < 0 || commercial < 0 || guilds < 0) {
            return null;
        }

        ScoreBreakdown breakdown = ScoreBreakdown.fromCategories(
                senderPeerId, military, treasury, wonder, civilian, commercial, guilds, scientific
        );
        return (breakdown.total() == total) ? breakdown : null;
    }

    private int extractJsonInt(String json, String key, int defaultValue) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(-?\\d+)").matcher(json);
        return m.find() ? Integer.parseInt(m.group(1)) : defaultValue;
    }

    private void broadcastProtocolViolation(int offendingPeerId, String detail) {
        int offendingSeat = (ringAssignment != null) ? ringAssignment.getSeatForPeer(offendingPeerId) : offendingPeerId;
        String errPayload = String.format(
                Locale.ROOT,
                "{\"code\":\"PROTOCOL_VIOLATION\",\"offending_peer\":%d,\"detail\":\"%s\"}",
                offendingSeat,
                detail.replace("\\", "\\\\").replace("\"", "\\\"")
        );

        if (sessionManager != null && transport != null) {
            for (PeerSession s : sessionManager.getAllSessions()) {
                if (!s.isDisconnected()) {
                    try {
                        transport.sendReliableMessage(MessageType.ERROR, errPayload, s.getAddress(), s.getPort());
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    private String getDisplayNameForPeer(int peerId) {
        if (peerId == localPeerId) return "You";
        if (sessionManager != null) {
            PeerSession s = sessionManager.getSession(String.valueOf(peerId));
            if (s != null) return s.getDisplayName();
        }
        return "Peer-" + peerId;
    }

    public boolean isGameEnded() { return gameEnded; }
    public String getWinnerSummary() { return winnerSummary; }
    public Map<Integer, ScoreBreakdown> getVerifiedReports() {
        return Collections.unmodifiableMap(verifiedReports);
    }
}
