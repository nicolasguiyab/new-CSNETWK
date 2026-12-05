package game;

import data.Card;
import data.CardDatabase;
import data.WonderBoard;
import data.WonderStage;
import data.ResourceType;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class GameManager {

    private final CardDatabase cardDatabase;

    private final Map<Integer, PlayerState> playerStates =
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

        for (Integer peerId : peerIds) {
            playerStates.put(peerId, new PlayerState(peerId));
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

        if (!player.canAffordResources(
                selectedStage.getResourceCost(),
                cardDatabase,
                wonderBoard)) {

            System.out.println(
                    "[GAME] Peer " + peerId
                            + " cannot afford Wonder Stage " + stageIndex
            );
            return false;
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
}
