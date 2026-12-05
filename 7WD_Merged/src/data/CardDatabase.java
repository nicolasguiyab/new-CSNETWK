package data;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.EnumSet;

public class CardDatabase {

    private static final Pattern COST_TOKEN_PATTERN = Pattern.compile("^(\\d+)\\s*([A-Za-z]+)$");

    private final Map<String, Card> cardsByAgeAndName = new LinkedHashMap<>();
    private final List<Card> age1Cards = new ArrayList<>();
    private final List<Card> age2Cards = new ArrayList<>();
    private final List<Card> age3Cards = new ArrayList<>();
    private final List<Card> guildCards = new ArrayList<>();
    private final Map<String, WonderBoard> wondersByKey = new LinkedHashMap<>();
    private final List<String> wonderBoardNames = new ArrayList<>();

    public void loadAll(String resourcesDir) throws IOException {
        loadAgeCsv(resourcesDir + "/age1.csv", 1, age1Cards);
        loadAgeCsv(resourcesDir + "/age2.csv", 2, age2Cards);
        loadAgeCsv(resourcesDir + "/age3.csv", 3, age3Cards);
        loadGuildsCsv(resourcesDir + "/guilds.csv");
        loadWondersCsv(resourcesDir + "/wonders.csv");
    }

    private void loadAgeCsv(String path, int age, List<Card> targetList) throws IOException {
        try (BufferedReader br = new BufferedReader(new FileReader(path, StandardCharsets.UTF_8))) {
            String line;
            boolean headerSeen = false;
            while ((line = br.readLine()) != null) {
                List<String> cols = parseCsvLine(line);
                if (cols.size() < 11) continue;
                if (!headerSeen) {
                    String h0 = cols.get(0).trim();
                    if (h0.equalsIgnoreCase("Card Name") || h0.equalsIgnoreCase("Name")) headerSeen = true;
                    continue;
                }
                String name = cols.get(0).trim();
                if (name.isEmpty()) continue;

                CardColor color = CardColor.fromString(cols.get(1));
                CostParsed cost = parseCost(cols.get(2));
                String effect = cols.get(3).trim();
                List<String> chainFrom = parseChainList(cols.get(4));
                List<String> chainTo = parseChainList(cols.get(5));

                Map<Integer, Integer> counts = new HashMap<>();
                for (int p = 3; p <= 7; p++) {
                    counts.put(p, parseIntSafe(cols.get(6 + (p - 3))));
                }

                ResourceProduction production = parseResourceProduction(effect);

                Card card = new Card(
                        name,
                        age,
                        color,
                        cost.coins,
                        cost.resources,
                        effect,
                        chainFrom,
                        chainTo,
                        counts,
                        production
                );
                targetList.add(card);
                cardsByAgeAndName.put(age + ":" + name, card);
            }
        }
    }

    private void loadGuildsCsv(String path) throws IOException {
        try (BufferedReader br = new BufferedReader(new FileReader(path, StandardCharsets.UTF_8))) {
            String line;
            boolean headerSeen = false;
            while ((line = br.readLine()) != null) {
                List<String> cols = parseCsvLine(line);
                if (cols.size() < 4) continue;
                if (!headerSeen) {
                    String h0 = cols.get(0).trim();
                    if (h0.equalsIgnoreCase("Card Name") || h0.equalsIgnoreCase("Guild Name") || h0.equalsIgnoreCase("Name")) {
                        headerSeen = true;
                    }
                    continue;
                }
                String name = cols.get(0).trim();
                if (name.isEmpty()) continue;

                CardColor color = CardColor.fromString(cols.get(1));
                CostParsed cost = parseCost(cols.get(2));
                String effect = cols.get(3).trim();

                Card guild = new Card(name, 3, color, cost.coins, cost.resources, effect, List.of(), List.of(), Map.of());
                guildCards.add(guild);
                cardsByAgeAndName.put("3:" + name, guild);
            }
        }
    }

    private void loadWondersCsv(String path) throws IOException {
        try (BufferedReader br = new BufferedReader(new FileReader(path, StandardCharsets.UTF_8))) {
            String line;
            boolean headerSeen = false;
            while ((line = br.readLine()) != null) {
                List<String> cols = parseCsvLine(line);
                if (cols.size() < 6) continue;
                if (!headerSeen) {
                    String h0 = cols.get(0).trim();
                    if (h0.equalsIgnoreCase("Board") || h0.equalsIgnoreCase("Board Name") || h0.equalsIgnoreCase("Wonder")) {
                        headerSeen = true;
                    }
                    continue;
                }
                String boardName = cols.get(0).trim();
                if (boardName.isEmpty()) continue;

                String side = cols.get(1).trim().toUpperCase();
                ResourceType startRes = parseSingleResource(cols.get(2));
                int stageNum = parseIntSafe(cols.get(3));
                CostParsed cost = parseCost(cols.get(4));
                String effect = cols.get(5).trim();

                String key = boardName + ":" + side;
                WonderBoard board = wondersByKey.computeIfAbsent(key, k -> new WonderBoard(boardName, side, startRes));
                board.addStage(new WonderStage(stageNum, cost.resources, effect));

                if (!wonderBoardNames.contains(boardName)) {
                    wonderBoardNames.add(boardName);
                }
            }
        }
    }

    public Card getCard(String cardName, int age) {
        return cardsByAgeAndName.get(age + ":" + cardName);
    }

    // Compatibility method for older code.
// When a name exists in multiple Ages, this returns the earliest Age.
    public Card getCard(String cardName) {
        for (int age = 1; age <= 3; age++) {
            Card card = getCard(cardName, age);

            if (card != null) {
                return card;
            }
        }

        return null;
    }

    public List<Card> getAllGuilds() {
        return Collections.unmodifiableList(guildCards);
    }

    public List<String> getAllWonderBoardNames() {
        return Collections.unmodifiableList(wonderBoardNames);
    }

    public WonderBoard getWonderBoard(String boardName, String side) {
        return wondersByKey.get(boardName + ":" + side.toUpperCase());
    }

    public List<String> buildDeckForAge(int age, int playerCount, List<String> selectedGuilds) {
        List<Card> source = switch (age) {
            case 1 -> age1Cards;
            case 2 -> age2Cards;
            case 3 -> age3Cards;
            default -> throw new IllegalArgumentException("Invalid age: " + age);
        };

        List<String> deck = new ArrayList<>();
        for (Card c : source) {
            int count = c.getCountForPlayers(playerCount);
            for (int i = 0; i < count; i++) {
                deck.add(c.getName());
            }
        }
        if (age == 3 && selectedGuilds != null) {
            deck.addAll(selectedGuilds);
        }
        return deck;
    }

    private static class CostParsed {
        int coins = 0;
        Map<ResourceType, Integer> resources = new EnumMap<>(ResourceType.class);
    }

    private ResourceType parseSingleResource(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.trim();
        ResourceType direct = ResourceType.fromString(trimmed);
        if (direct != null) return direct;
        Matcher m = COST_TOKEN_PATTERN.matcher(trimmed);
        if (m.matches()) {
            return ResourceType.fromString(m.group(2));
        }
        return null;
    }

    private CostParsed parseCost(String raw) {
        CostParsed result = new CostParsed();
        if (raw == null || raw.isBlank()) {
            return result;
        }
        String trimmedRaw = raw.trim();
        if (trimmedRaw.equalsIgnoreCase("Free") || trimmedRaw.equals("—") || trimmedRaw.equals("-")) {
            return result;
        }
        for (String part : trimmedRaw.split(",")) {
            String item = part.trim();
            if (item.isEmpty()) continue;
            Matcher m = COST_TOKEN_PATTERN.matcher(item);
            if (m.matches()) {
                int qty = parseIntSafe(m.group(1));
                String unit = m.group(2);
                if (unit.toLowerCase(Locale.ROOT).startsWith("coin")) {
                    result.coins += qty;
                } else {
                    ResourceType res = ResourceType.fromString(unit);
                    if (res != null) {
                        result.resources.merge(res, qty, Integer::sum);
                    }
                }
            }
        }
        return result;
    }

    private List<String> parseChainList(String raw) {
        if (raw == null || raw.isBlank() || raw.trim().equals("—") || raw.trim().equals("-")) {
            return List.of();
        }
        List<String> list = new ArrayList<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) list.add(trimmed);
        }
        return list;
    }

    private int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private List<String> parseCsvLine(String line) {
        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                inQuotes = !inQuotes;
            } else if (c == ',' && !inQuotes) {
                result.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        result.add(current.toString());
        return result;
    }


    private ResourceProduction parseResourceProduction(String effect) {

        Map<ResourceType, Integer> fixedProduction =
                new EnumMap<>(ResourceType.class);

        Set<ResourceType> flexibleProduction =
                new HashSet<>();

        if (effect == null || !effect.startsWith("Produces")) {
            return new ResourceProduction(
                    fixedProduction,
                    flexibleProduction,
                    true
            );
        }

        boolean tradable = !effect.contains("cannot be sold");

        // Remove explanatory text inside parentheses.
        String productionText = effect.split("\\(")[0].trim();

        // Example: Produces 1 of: Ore, Clay
        if (productionText.contains("of:")) {

            String choices = productionText.substring(
                    productionText.indexOf("of:") + 3
            ).trim();

            for (String resourceName : choices.split(",")) {

                ResourceType resource =
                        ResourceType.fromString(resourceName.trim());

                if (resource != null) {
                    flexibleProduction.add(resource);
                }
            }

        } else {

            // Example: Produces 2 Wood
            String[] parts = productionText.split("\\s+");

            if (parts.length >= 3) {

                int quantity = Integer.parseInt(parts[1]);

                ResourceType resource =
                        ResourceType.fromString(parts[2]);

                if (resource != null) {
                    fixedProduction.put(resource, quantity);
                }
            }
        }

        return new ResourceProduction(
                fixedProduction,
                flexibleProduction,
                tradable
        );
    }

}