package game;

import data.Card;
import data.CardColor;
import data.CardDatabase;
import data.WonderBoard;
import data.WonderStage;
import data.ResourceType;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class GameManager {

    private final CardDatabase cardDatabase;

    private final Map<Integer, PlayerState> playerStates =
            new HashMap<>();

    private final Map<Integer, Integer> defeatTokensByPeer =
            new HashMap<>();

    public GameManager(CardDatabase cardDatabase) {
        if (cardDatabase == null) {
            throw new IllegalArgumentException(
                    "Card database cannot be null."
            );
        }

        this.cardDatabase = cardDatabase;
    }

    public void initializePlayers(Iterable<Integer> peerIds) {

        playerStates.clear();
        defeatTokensByPeer.clear();

        for (Integer peerId : peerIds) {
            playerStates.put(peerId, new PlayerState(peerId));
            defeatTokensByPeer.put(peerId, 0);
        }

        System.out.println(
                "[GAME] Initialized "
                        + playerStates.size()
                        + " player states."
        );
    }


    public PlayerState getPlayerState(int peerId) {
        return playerStates.get(peerId);
    }

    public Map<Integer, PlayerState> getAllPlayerStates() {
        return Collections.unmodifiableMap(
                new HashMap<>(playerStates)
        );
    }

    public Card getCard(String cardId, int age) {
        return cardDatabase.getCard(cardId, age);
    }

    public CardDatabase getCardDatabase() {
        return cardDatabase;
    }

    public int getDefeatTokens(int peerId) {
        return defeatTokensByPeer.getOrDefault(peerId, 0);
    }

    public Map<ResourceType, Integer> getMissingResourcesForBuild(
            int peerId,
            String cardId,
            int age,
            WonderBoard wonderBoard) {

        Card card = cardDatabase.getCard(cardId, age);

        if (card == null) {
            return Collections.emptyMap();
        }

        PlayerState player = getOrCreatePlayerState(peerId);

        if (card.canChainFrom(player.getBuiltCards())) {
            return Collections.emptyMap();
        }

        return player.getMissingProductionResources(
                card.getResourceCost(),
                cardDatabase,
                wonderBoard
        );
    }

    public PlayerState getOrCreatePlayerState(int peerId) {
        return playerStates.computeIfAbsent(
                peerId,
                PlayerState::new
        );
    }

    public boolean hasPlayerState(int peerId) {
        return playerStates.containsKey(peerId);
    }

    public boolean applyBuild(
            int peerId,
            String cardId,
            int age,
            WonderBoard wonderBoard) {

        return applyBuild(
                peerId,
                cardId,
                age,
                wonderBoard,
                Collections.emptyMap()
        );
    }

    public boolean applyBuild(
            int peerId,
            String cardId,
            int age,
            WonderBoard wonderBoard,
            Map<ResourceType, Integer> purchasedResources) {

        if (cardId == null || cardId.isBlank()) {
            System.out.println("[GAME] Invalid card ID.");
            return false;
        }

        Card card = cardDatabase.getCard(cardId, age);

        if (card == null) {
            System.out.println("[GAME] Card not found: " + cardId);
            return false;
        }

        PlayerState player = getOrCreatePlayerState(peerId);

        if (player.hasBuiltCard(cardId, age)) {
            System.out.println(
                    "[GAME] Player " + peerId
                            + " already has this card."
            );
            return false;
        }

        boolean isFree = card.canChainFrom(player.getBuiltCards());

        Map<ResourceType, Integer> missingResources =
                isFree
                        ? Collections.emptyMap()
                        : player.getMissingProductionResources(
                        card.getResourceCost(),
                        cardDatabase,
                        wonderBoard
                );

        for (Map.Entry<ResourceType, Integer> entry
                : missingResources.entrySet()) {

            int purchased = purchasedResources == null
                    ? 0
                    : purchasedResources.getOrDefault(entry.getKey(), 0);

            if (purchased < entry.getValue()) {
                System.out.println(
                        "[GAME] Insufficient " + entry.getKey()
                                + " for " + cardId
                );
                return false;
            }
        }

        if (purchasedResources != null) {
            for (Map.Entry<ResourceType, Integer> entry
                    : purchasedResources.entrySet()) {

                int required = missingResources.getOrDefault(
                        entry.getKey(), 0
                );

                if (entry.getValue() < 0 || entry.getValue() != required) {
                    System.out.println(
                            "[GAME] Invalid purchased resource quantity."
                    );
                    return false;
                }
            }
        }

        if (!isFree && !player.spendCoins(card.getCoinCost())) {
            System.out.println("[GAME] Insufficient coins.");
            return false;
        }

        player.addBuiltCard(card);

        System.out.println(
                "[GAME] Player " + peerId + " built " + cardId
        );

        return true;
    }


    public boolean applyWonderStage(
            int peerId,
            int stageIndex,
            WonderBoard wonderBoard) {

        return applyWonderStage(
                peerId,
                stageIndex,
                wonderBoard,
                Collections.emptyMap()
        );
    }

    public boolean applyWonderStage(
            int peerId,
            int stageIndex,
            WonderBoard wonderBoard,
            Map<ResourceType, Integer> purchasedResources) {

        if (wonderBoard == null) {
            System.out.println("[GAME] Wonder board not found.");
            return false;
        }

        PlayerState player = getOrCreatePlayerState(peerId);

        int expectedStage = player.getCompletedWonderStages() + 1;

        if (stageIndex != expectedStage) {
            System.out.println(
                    "[GAME] Invalid Wonder Stage. Expected stage "
                            + expectedStage
            );
            return false;
        }

        WonderStage selectedStage = null;

        for (WonderStage stage : wonderBoard.getStages()) {
            if (stage.getStageIndex() == stageIndex) {
                selectedStage = stage;
                break;
            }
        }

        if (selectedStage == null) {
            System.out.println(
                    "[GAME] Wonder Stage does not exist."
            );
            return false;
        }

        Map<ResourceType, Integer> missingResources =
                player.getMissingProductionResources(
                        selectedStage.getResourceCost(),
                        cardDatabase,
                        wonderBoard
                );

        if (purchasedResources == null) {
            purchasedResources = Collections.emptyMap();
        }

        for (Map.Entry<ResourceType, Integer> entry
                : missingResources.entrySet()) {

            int purchased = purchasedResources.getOrDefault(
                    entry.getKey(), 0
            );

            if (purchased < entry.getValue()) {
                System.out.println(
                        "[GAME] Insufficient " + entry.getKey()
                                + " for Wonder Stage " + stageIndex
                );
                return false;
            }
        }

        for (Map.Entry<ResourceType, Integer> entry
                : purchasedResources.entrySet()) {

            int required = missingResources.getOrDefault(
                    entry.getKey(), 0
            );

            if (entry.getValue() < 0
                    || entry.getValue() != required) {

                System.out.println(
                        "[GAME] Invalid purchased resource quantity."
                );
                return false;
            }
        }

        player.incrementCompletedWonderStages();

        System.out.println(
                "[GAME] Peer " + peerId
                        + " completed Wonder Stage " + stageIndex
                        + " of " + wonderBoard.getBoardName()
        );

        return true;
    }


    public boolean applyDiscard(int peerId) {

        PlayerState player = getOrCreatePlayerState(peerId);

        player.addCoins(3);

        System.out.println(
                "[GAME] Peer " + peerId
                        + " discarded a card and received 3 coins."
        );
        return true;
    }

    public int computeShields(int peerId, WonderBoard wonderBoard) {
        PlayerState player = getOrCreatePlayerState(peerId);
        return player.getTotalShields(wonderBoard);
    }

    /**
     * Resolves military conflict for all live peers in the Ring at the end of an Age (RFC Section 7.10).
     * Win: +1 (Age I), +3 (Age II), +5 (Age III). Loss: -1. Tie: 0.
     */
    public void resolveMilitaryForAge(
            int age,
            List<Integer> liveRingOrder,
            Map<Integer, WonderBoard> wonderBoardsByPeer) {

        int winReward = switch (age) {
            case 1 -> 1;
            case 2 -> 3;
            case 3 -> 5;
            default -> throw new IllegalArgumentException("Invalid Age: " + age);
        };

        int n = liveRingOrder.size();
        if (n < 2) return;

        Map<Integer, Integer> shieldsByPeer = new HashMap<>();
        for (int peerId : liveRingOrder) {
            shieldsByPeer.put(peerId, computeShields(peerId, wonderBoardsByPeer.get(peerId)));
        }

        System.out.println("\n=== MILITARY RESOLUTION (AGE " + age + ") ===");
        for (int i = 0; i < n; i++) {
            int peerId = liveRingOrder.get(i);
            int leftPeerId = liveRingOrder.get((i - 1 + n) % n);
            int rightPeerId = liveRingOrder.get((i + 1) % n);

            int myShields = shieldsByPeer.get(peerId);
            int leftShields = shieldsByPeer.get(leftPeerId);
            int rightShields = shieldsByPeer.get(rightPeerId);

            PlayerState state = getOrCreatePlayerState(peerId);

            int leftDelta = compareShields(myShields, leftShields, winReward);
            int rightDelta = compareShields(myShields, rightShields, winReward);

            if (leftDelta != 0) state.addMilitaryToken(leftDelta);
            if (rightDelta != 0) state.addMilitaryToken(rightDelta);

            if (leftDelta < 0) defeatTokensByPeer.merge(peerId, 1, Integer::sum);
            if (rightDelta < 0) defeatTokensByPeer.merge(peerId, 1, Integer::sum);

            System.out.printf(
                    "Peer %d (Shields=%d) vs Left Peer %d (%d) -> %+d | vs Right Peer %d (%d) -> %+d | Total Military=%d%n",
                    peerId, myShields,
                    leftPeerId, leftShields, leftDelta,
                    rightPeerId, rightShields, rightDelta,
                    state.getMilitaryScore()
            );
        }
        System.out.println("=========================================\n");
    }

    private int compareShields(int myShields, int neighborShields, int winReward) {
        if (myShields > neighborShields) return winReward;
        if (myShields < neighborShields) return -1;
        return 0;
    }

    public record ScoreBreakdown(
            int peerId,
            int military,
            int coins,
            int wonders,
            int civilian,
            int commercial,
            int guilds,
            int science,
            int total
    ) {
        public static ScoreBreakdown fromCategories(
                int peerId,
                int military,
                int coins,
                int wonders,
                int civilian,
                int commercial,
                int guilds,
                int science) {
            int sum = military + coins + wonders + civilian + commercial + guilds + science;
            return new ScoreBreakdown(peerId, military, coins, wonders, civilian, commercial, guilds, science, sum);
        }

        public String toPayload() {
            return peerId + "|" + military + "|" + coins + "|" + wonders
                    + "|" + civilian + "|" + commercial + "|" + guilds + "|" + science + "|" + total;
        }

        public static ScoreBreakdown fromPayload(String payload) {
            if (payload == null) return null;
            String[] parts = payload.split("\\|");
            if (parts.length != 9) return null;
            try {
                int id = Integer.parseInt(parts[0].trim());
                int mil = Integer.parseInt(parts[1].trim());
                int coi = Integer.parseInt(parts[2].trim());
                int won = Integer.parseInt(parts[3].trim());
                int civ = Integer.parseInt(parts[4].trim());
                int com = Integer.parseInt(parts[5].trim());
                int gld = Integer.parseInt(parts[6].trim());
                int sci = Integer.parseInt(parts[7].trim());
                int reportedTotal = Integer.parseInt(parts[8].trim());

                if (coi < 0 || won < 0 || civ < 0 || com < 0 || gld < 0 || sci < 0) {
                    return null;
                }
                ScoreBreakdown parsed = fromCategories(id, mil, coi, won, civ, com, gld, sci);
                return parsed.total == reportedTotal ? parsed : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    public ScoreBreakdown computeScoreBreakdown(int peerId, WonderBoard wonderBoard) {
        Map<Integer, WonderBoard> boards = new HashMap<>();
        if (wonderBoard != null) {
            boards.put(peerId, wonderBoard);
        }
        return computeScoreBreakdown(peerId, List.of(peerId), boards);
    }

    public ScoreBreakdown computeScoreBreakdown(
            int peerId,
            List<Integer> liveRingOrder,
            Map<Integer, WonderBoard> wonderBoardsByPeer) {

        PlayerState state = getOrCreatePlayerState(peerId);
        WonderBoard wonderBoard = (wonderBoardsByPeer != null) ? wonderBoardsByPeer.get(peerId) : null;

        int n = (liveRingOrder != null) ? liveRingOrder.size() : 0;
        int idx = (liveRingOrder != null) ? liveRingOrder.indexOf(peerId) : -1;
        int leftPeerId = (idx >= 0 && n > 1) ? liveRingOrder.get((idx - 1 + n) % n) : peerId;
        int rightPeerId = (idx >= 0 && n > 1) ? liveRingOrder.get((idx + 1) % n) : peerId;

        // 1. Military
        int military = state.getMilitaryScore();

        // 2. Treasury (1 VP per 3 coins)
        int coins = state.getCoins() / 3;

        // 3. Wonders
        int wonders = 0;
        boolean hasBabylonWildcard = false;
        if (wonderBoard != null) {
            for (WonderStage stage : wonderBoard.getStages()) {
                if (stage.getStageIndex() <= state.getCompletedWonderStages()) {
                    wonders += extractPoints(stage.getEffectText());
                    if (stage.getEffectText() != null
                            && stage.getEffectText().toUpperCase().contains("SCIENCE")) {
                        hasBabylonWildcard = true;
                    }
                }
            }
        }

        // 4. Civilian (Blue)
        int civilian = 0;
        for (Card card : state.getBuiltCardDetails()) {
            if (card.getColor() == CardColor.BLUE) {
                civilian += extractPoints(card.getEffectText());
            }
        }

        // 5. Science (Green + wildcards)
        int tablets = 0, compasses = 0, gears = 0, wildcards = hasBabylonWildcard ? 1 : 0;
        for (Card card : state.getBuiltCardDetails()) {
            String upperEffect = (card.getEffectText() == null) ? "" : card.getEffectText().toUpperCase();
            if (card.getColor() == CardColor.GREEN) {
                if (upperEffect.contains("TABLET")) tablets++;
                else if (upperEffect.contains("COMPASS")) compasses++;
                else if (upperEffect.contains("GEAR")) gears++;
            } else if ("Scientists Guild".equalsIgnoreCase(card.getName())) {
                wildcards++;
            }
        }
        int science = computeOptimalScienceScore(tablets, compasses, gears, wildcards);

        // 6. Commercial (Yellow)
        int commercial = 0;
        for (Card card : state.getBuiltCardDetails()) {
            if (card.getColor() == CardColor.YELLOW) {
                commercial += switch (card.getName()) {
                    case "Haven" -> countColor(state, CardColor.BROWN);
                    case "Lighthouse" -> countColor(state, CardColor.YELLOW);
                    case "Chamber of Commerce" -> 2 * countColor(state, CardColor.GREY);
                    case "Arena" -> state.getCompletedWonderStages();
                    default -> extractPoints(card.getEffectText());
                };
            }
        }

        // 7. Guilds (Purple)
        PlayerState leftState = getOrCreatePlayerState(leftPeerId);
        PlayerState rightState = getOrCreatePlayerState(rightPeerId);
        int guilds = 0;
        for (Card card : state.getBuiltCardDetails()) {
            if (card.getColor() == CardColor.PURPLE) {
                guilds += switch (card.getName()) {
                    case "Workers Guild" ->
                            countColor(leftState, CardColor.BROWN) + countColor(rightState, CardColor.BROWN);
                    case "Craftsmens Guild" ->
                            2 * (countColor(leftState, CardColor.GREY) + countColor(rightState, CardColor.GREY));
                    case "Traders Guild" ->
                            countColor(leftState, CardColor.YELLOW) + countColor(rightState, CardColor.YELLOW);
                    case "Philosophers Guild" ->
                            countColor(leftState, CardColor.GREEN) + countColor(rightState, CardColor.GREEN);
                    case "Spies Guild" ->
                            countColor(leftState, CardColor.RED) + countColor(rightState, CardColor.RED);
                    case "Magistrates Guild" ->
                            countColor(leftState, CardColor.BLUE) + countColor(rightState, CardColor.BLUE);
                    case "Shipowners Guild" ->
                            countColor(state, CardColor.BROWN)
                                    + countColor(state, CardColor.GREY)
                                    + countColor(state, CardColor.PURPLE);
                    case "Builders Guild" ->
                            state.getCompletedWonderStages()
                                    + leftState.getCompletedWonderStages()
                                    + rightState.getCompletedWonderStages();
                    case "Strategists Guild" ->
                            getDefeatTokens(leftPeerId) + getDefeatTokens(rightPeerId);
                    default -> 0; // Scientists Guild is scored in Science above
                };
            }
        }

        return ScoreBreakdown.fromCategories(
                peerId, military, coins, wonders, civilian, commercial, guilds, science
        );
    }

    private int computeOptimalScienceScore(int t, int c, int g, int wildcards) {
        if (wildcards == 0) {
            int sets = Math.min(t, Math.min(c, g));
            return (t * t) + (c * c) + (g * g) + (7 * sets);
        }
        int best = 0;
        for (int addT = 0; addT <= wildcards; addT++) {
            for (int addC = 0; addC <= wildcards - addT; addC++) {
                int addG = wildcards - addT - addC;
                best = Math.max(best, computeOptimalScienceScore(t + addT, c + addC, g + addG, 0));
            }
        }
        return best;
    }

    private int countColor(PlayerState player, CardColor color) {
        int count = 0;
        for (Card c : player.getBuiltCardDetails()) {
            if (c.getColor() == color) count++;
        }
        return count;
    }

    private int extractPoints(String effectText) {
        if (effectText == null || effectText.isBlank()) return 0;
        Matcher m = Pattern.compile("(\\d+)\\s+(?:VP|victory point)", Pattern.CASE_INSENSITIVE).matcher(effectText);
        int sum = 0;
        while (m.find()) {
            sum += Integer.parseInt(m.group(1));
        }
        return sum;
    }
}
