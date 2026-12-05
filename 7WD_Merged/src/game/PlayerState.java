
package game;

import data.ResourceType;
import data.Card;
import data.CardDatabase;
import data.ResourceProduction;
import data.WonderBoard;

import java.util.EnumMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Collections;

public class PlayerState {

    private final int peerId;
    private int coins = 3;
    private int completedWonderStages = 0;

    private final Map<ResourceType, Integer> resources =
            new EnumMap<>(ResourceType.class);
    private final Set<String> builtCards = new HashSet<>();
    private final Map<String, Card> builtCardDetails = new LinkedHashMap<>();

    public PlayerState(int peerId) {
        this.peerId = peerId;

        for (ResourceType resource : ResourceType.values()) {
            resources.put(resource, 0);
        }
    }

    public int getPeerId() {
        return peerId;
    }

    public int getCoins() {
        return coins;
    }

    public void setCoins(int coins) {
        if (coins < 0) {
            throw new IllegalArgumentException(
                    "Coins cannot be negative."
            );
        }

        this.coins = coins;
    }

    public void addCoins(int amount) {
        setCoins(coins + amount);
    }

    public boolean spendCoins(int amount) {

        if (amount < 0 || coins < amount) {
            return false;
        }

        coins -= amount;
        return true;
    }

    public int getCompletedWonderStages() {
        return completedWonderStages;
    }

    public void incrementCompletedWonderStages() {
        completedWonderStages++;
    }

    public int getResourceCount(ResourceType resource) {
        return resources.getOrDefault(resource, 0);
    }

    public void addResource(ResourceType resource, int amount) {
        if (resource == null || amount < 0) {
            throw new IllegalArgumentException(
                    "Invalid resource or amount."
            );
        }

        resources.put(
                resource,
                getResourceCount(resource) + amount
        );
    }

    public Map<ResourceType, Integer> getResources() {
        return new EnumMap<>(resources);
    }

    public boolean hasBuiltCard(String cardName) {
        return builtCards.contains(cardName);
    }

    public boolean hasBuiltCard(String cardName, int age) {
        String key = age + ":" + cardName;
        return builtCardDetails.containsKey(key);
    }

    public void addBuiltCard(String cardName) {
        if (cardName == null || cardName.isBlank()) {
            throw new IllegalArgumentException("Card name cannot be empty.");
        }

        builtCards.add(cardName);
    }

    public void addBuiltCard(Card card) {
        if (card == null) {
            throw new IllegalArgumentException("Card cannot be null.");
        }

        String key = card.getAge() + ":" + card.getName();

        builtCards.add(card.getName());
        builtCardDetails.put(key, card);
    }

    public Set<String> getBuiltCards() {
        return new HashSet<>(builtCards);
    }

    public List<Card> getBuiltCardDetails() {
        return new ArrayList<>(builtCardDetails.values());
    }

    public Map<ResourceType, Integer> getMissingResources(Card card) {

        Map<ResourceType, Integer> missing = new EnumMap<>(ResourceType.class);

        for (Map.Entry<ResourceType, Integer> requirement
                : card.getResourceCost().entrySet()) {

            ResourceType resource = requirement.getKey();
            int required = requirement.getValue();
            int available = getResourceCount(resource);

            if (available < required) {
                missing.put(resource, required - available);
            }
        }

        return missing;
    }


    public boolean canAffordResources(
            Map<ResourceType, Integer> requiredResources,
            CardDatabase database,
            WonderBoard wonderBoard) {

        if (requiredResources == null || database == null) {
            return false;
        }

        // Start with the required resources.
        Map<ResourceType, Integer> remainingCost =
                new EnumMap<>(ResourceType.class);

        remainingCost.putAll(requiredResources);

        // Account for fixed production.
        Map<ResourceType, Integer> production =
                getFixedProduction(database, wonderBoard);

        for (Map.Entry<ResourceType, Integer> entry :
                production.entrySet()) {

            ResourceType resource = entry.getKey();

            int remaining = remainingCost.getOrDefault(resource, 0);

            remainingCost.put(
                    resource,
                    Math.max(0, remaining - entry.getValue())
            );
        }

        // Account for flexible production.
        List<Set<ResourceType>> flexibleOptions =
                getFlexibleProduction(database);

        return canCoverFlexibleResources(
                flexibleOptions,
                remainingCost,
                0
        );
    }


    public Map<ResourceType, Integer> getMissingProductionResources(
            Map<ResourceType, Integer> requiredResources,
            CardDatabase database,
            WonderBoard wonderBoard) {

        if (requiredResources == null || database == null) {
            return Collections.emptyMap();
        }

        Map<ResourceType, Integer> remainingCost =
                new EnumMap<>(ResourceType.class);

        remainingCost.putAll(requiredResources);

        // Subtract fixed production.
        Map<ResourceType, Integer> fixedProduction =
                getFixedProduction(database, wonderBoard);

        for (Map.Entry<ResourceType, Integer> entry
                : fixedProduction.entrySet()) {

            ResourceType resource = entry.getKey();

            int remaining = remainingCost.getOrDefault(resource, 0);

            remainingCost.put(
                    resource,
                    Math.max(0, remaining - entry.getValue())
            );
        }

        // Use flexible production where possible.
        List<Set<ResourceType>> flexibleOptions =
                getFlexibleProduction(database);

        Map<ResourceType, Integer> bestMissing =
                new EnumMap<>(remainingCost);

        findBestFlexibleAllocation(
                flexibleOptions,
                remainingCost,
                0,
                bestMissing
        );

        bestMissing.entrySet().removeIf(entry -> entry.getValue() <= 0);

        return bestMissing;
    }

    private void findBestFlexibleAllocation(
            List<Set<ResourceType>> flexibleOptions,
            Map<ResourceType, Integer> remainingCost,
            int index,
            Map<ResourceType, Integer> bestMissing) {

        if (index >= flexibleOptions.size()) {

            int currentTotal = remainingCost.values().stream()
                    .mapToInt(Integer::intValue)
                    .sum();

            int bestTotal = bestMissing.values().stream()
                    .mapToInt(Integer::intValue)
                    .sum();

            if (currentTotal < bestTotal) {
                bestMissing.clear();
                bestMissing.putAll(remainingCost);
            }

            return;
        }

        // Option 1: Leave this flexible production unused.
        findBestFlexibleAllocation(
                flexibleOptions,
                remainingCost,
                index + 1,
                bestMissing
        );

        // Option 2: Assign it to one of its possible resources.
        for (ResourceType resource : flexibleOptions.get(index)) {

            int needed = remainingCost.getOrDefault(resource, 0);

            if (needed <= 0) {
                continue;
            }

            remainingCost.put(resource, needed - 1);

            findBestFlexibleAllocation(
                    flexibleOptions,
                    remainingCost,
                    index + 1,
                    bestMissing
            );

            remainingCost.put(resource, needed);
        }
    }


    public boolean canAfford(Card card) {

        if (card == null) {
            return false;
        }

        if (card.canChainFrom(getBuiltCards())) {
            return true;
        }

        return coins >= card.getCoinCost()
                && getMissingResources(card).isEmpty();
    }

    public Map<ResourceType, Integer> getFixedProduction(
            CardDatabase database,
            WonderBoard wonderBoard) {

        Map<ResourceType, Integer> production =
                new EnumMap<>(ResourceType.class);

        // Include the Wonder's starting resource.
        if (wonderBoard != null &&
                wonderBoard.getStartingResource() != null) {

            production.merge(
                    wonderBoard.getStartingResource(),
                    1,
                    Integer::sum
            );
        }

        for (Card card : builtCardDetails.values()) {

            ResourceProduction cardProduction =
                    card.getResourceProduction();

            for (Map.Entry<ResourceType, Integer> entry :
                    cardProduction.getFixedProduction().entrySet()) {

                production.merge(
                        entry.getKey(),
                        entry.getValue(),
                        Integer::sum
                );
            }
        }

        return production;
    }

    public List<Set<ResourceType>> getFlexibleProduction(
            CardDatabase database) {

        List<Set<ResourceType>> flexibleOptions =
                new ArrayList<>();

        for (Card card : builtCardDetails.values()) {

            ResourceProduction production =
                    card.getResourceProduction();

            if (production.hasFlexibleProduction()) {
                flexibleOptions.add(
                        production.getFlexibleProduction()
                );
            }
        }

        return flexibleOptions;
    }

    private boolean canCoverFlexibleResources(
            List<Set<ResourceType>> flexibleOptions,
            Map<ResourceType, Integer> remainingCost,
            int index) {

        // All flexible production sources have been considered.
        if (index >= flexibleOptions.size()) {
            return remainingCost.values().stream()
                    .allMatch(quantity -> quantity <= 0);
        }

        // Try each resource that this production source can produce.
        for (ResourceType resource : flexibleOptions.get(index)) {

            int needed = remainingCost.getOrDefault(resource, 0);

            if (needed <= 0) {
                continue;
            }

            // Use this flexible source for the selected resource.
            remainingCost.put(resource, needed - 1);

            if (canCoverFlexibleResources(
                    flexibleOptions,
                    remainingCost,
                    index + 1)) {

                remainingCost.put(resource, needed);
                return true;
            }

            // Restore the resource cost before trying another choice.
            remainingCost.put(resource, needed);
        }

        // This production source may also be left unused.
        return canCoverFlexibleResources(
                flexibleOptions,
                remainingCost,
                index + 1);
    }

    public boolean canAfford(
            Card card,
            CardDatabase database,
            WonderBoard wonderBoard) {

        if (card == null || database == null) {
            return false;
        }

        // Check whether the card can be built for free through chaining.
        if (card.canChainFrom(getBuiltCards())) {
            return true;
        }

        // Check coin cost.
        if (coins < card.getCoinCost()) {
            return false;
        }

        // Get the player's fixed production.
        Map<ResourceType, Integer> production =
                getFixedProduction(database, wonderBoard);

        // Calculate the remaining resource requirements.
        Map<ResourceType, Integer> remainingCost =
                new EnumMap<>(ResourceType.class);

        remainingCost.putAll(card.getResourceCost());

        for (Map.Entry<ResourceType, Integer> entry :
                production.entrySet()) {

            ResourceType resource = entry.getKey();

            int remaining = remainingCost.getOrDefault(resource, 0);

            remainingCost.put(
                    resource,
                    Math.max(0, remaining - entry.getValue())
            );
        }

        // Get the player's flexible production choices.
        List<Set<ResourceType>> flexibleOptions =
                getFlexibleProduction(database);

        // Check whether flexible production covers the remaining costs.
        return canCoverFlexibleResources(
                flexibleOptions,
                remainingCost,
                0
        );
    }

    public int getTradableResourceCount(
            ResourceType resource,
            CardDatabase database,
            WonderBoard wonderBoard) {

        if (resource == null || database == null) {
            return 0;
        }

        int quantity = 0;

        // The Wonder's starting resource can be offered.
        if (wonderBoard != null
                && wonderBoard.getStartingResource() == resource) {
            quantity++;
        }

        for (Card card : builtCardDetails.values()) {

            ResourceProduction production =
                    card.getResourceProduction();

            if (!production.isTradable()) {
                continue;
            }

            quantity += production.getFixedProduction()
                    .getOrDefault(resource, 0);

            if (production.getFlexibleProduction().contains(resource)) {
                quantity++;
            }
        }

        return quantity;
    }


    public int getTradingPrice(
            ResourceType resource,
            int sellerPeerId,
            int leftNeighborPeerId,
            int rightNeighborPeerId) {

        return getTradingPrice(
                resource,
                sellerPeerId,
                leftNeighborPeerId,
                rightNeighborPeerId,
                null
        );
    }

    public int getTradingPrice(
            ResourceType resource,
            int sellerPeerId,
            int leftNeighborPeerId,
            int rightNeighborPeerId,
            WonderBoard wonderBoard) {

        if (resource == null) {
            throw new IllegalArgumentException("Resource cannot be null.");
        }

        boolean isRawResource = resource.isRawMaterial();
        boolean isManufactured = resource.isManufacturedGood();

        // Olympia Wonder, Side B:
        // Raw resources from either neighbor cost 1 coin.
        if (isRawResource
                && wonderBoard != null
                && "Olympia".equalsIgnoreCase(wonderBoard.getBoardName())
                && "B".equalsIgnoreCase(wonderBoard.getSide())) {
            return 1;
        }

        // West Trading Post: raw resources from the left neighbor.
        if (isRawResource
                && sellerPeerId == leftNeighborPeerId
                && builtCards.contains("West Trading Post")) {
            return 1;
        }

        // East Trading Post: raw resources from the right neighbor.
        if (isRawResource
                && sellerPeerId == rightNeighborPeerId
                && builtCards.contains("East Trading Post")) {
            return 1;
        }

        // Marketplace: manufactured goods from either neighbor.
        if (isManufactured
                && builtCards.contains("Marketplace")) {
            return 1;
        }

        return 2;
    }

}
