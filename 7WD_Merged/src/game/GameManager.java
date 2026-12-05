
package game;

import data.Card;
import data.CardDatabase;
import data.WonderBoard;
import data.WonderStage;
import data.ResourceType;

import java.util.Collections;
import java.util.HashMap;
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

        // Chained cards require no resources or coins.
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

        // Determine which resources are still missing
        // after considering the player's own production.
        Map<ResourceType, Integer> missingResources =
                isFree
                        ? Collections.emptyMap()
                        : player.getMissingProductionResources(
                        card.getResourceCost(),
                        cardDatabase,
                        wonderBoard
                );

        // Verify that purchased resources cover every shortage.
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

        // Check that no unnecessary resource purchases were included.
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

        // Chaining makes the card free.
        // Otherwise, pay its coin cost.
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

}
