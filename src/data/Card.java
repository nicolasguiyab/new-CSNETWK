package data;

import java.util.*;

public class Card {

    private final String name;
    private final int age;
    private final CardColor color;
    private final int coinCost;
    private final Map<ResourceType, Integer> resourceCost;
    private final String effectText;
    private final List<String> chainFrom;
    private final List<String> chainTo;
    private final Map<Integer, Integer> countByPlayers;
    private final ResourceProduction resourceProduction;

    // Original constructor - preserved for compatibility
    public Card(
            String name,
            int age,
            CardColor color,
            int coinCost,
            Map<ResourceType, Integer> resourceCost,
            String effectText,
            List<String> chainFrom,
            List<String> chainTo,
            Map<Integer, Integer> countByPlayers) {

        this(
                name, age, color, coinCost, resourceCost,
                effectText, chainFrom, chainTo, countByPlayers,
                new ResourceProduction(
                        new EnumMap<>(ResourceType.class),
                        Set.of(),
                        true
                )
        );
    }

    // New constructor with resource production
    public Card(
            String name,
            int age,
            CardColor color,
            int coinCost,
            Map<ResourceType, Integer> resourceCost,
            String effectText,
            List<String> chainFrom,
            List<String> chainTo,
            Map<Integer, Integer> countByPlayers,
            ResourceProduction resourceProduction) {

        this.name = name;
        this.age = age;
        this.color = color;
        this.coinCost = coinCost;
        this.resourceCost = Collections.unmodifiableMap(resourceCost);
        this.effectText = effectText;
        this.chainFrom = Collections.unmodifiableList(chainFrom);
        this.chainTo = Collections.unmodifiableList(chainTo);
        this.countByPlayers = Collections.unmodifiableMap(countByPlayers);
        this.resourceProduction = resourceProduction;
    }

    public String getName() { return name; }
    public int getAge() { return age; }
    public CardColor getColor() { return color; }
    public int getCoinCost() { return coinCost; }
    public Map<ResourceType, Integer> getResourceCost() { return resourceCost; }
    public String getEffectText() { return effectText; }
    public List<String> getChainFrom() { return chainFrom; }
    public List<String> getChainTo() { return chainTo; }

    public int getCountForPlayers(int playerCount) {
        return countByPlayers.getOrDefault(playerCount, 0);
    }

    public boolean isFree() {
        return coinCost == 0 && resourceCost.isEmpty();
    }

    public ResourceProduction getResourceProduction() {
        return resourceProduction;
    }

    public boolean canChainFrom(Set<String> builtCards) {
        for (String prereq : chainFrom) {
            if (builtCards.contains(prereq)) return true;
        }
        return false;
    }

    @Override
    public String toString() {
        return name + " [" + color + ", Age " + age + "]";
    }
}