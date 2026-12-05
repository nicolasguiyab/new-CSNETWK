package data;

public enum ResourceType {
    WOOD, ORE, CLAY, STONE, GLASS, PAPYRUS, TEXTILE;

    public static ResourceType fromString(String s) {
        if (s == null) return null;
        return switch (s.trim().toUpperCase()) {
            case "WOOD", "W" -> WOOD;
            case "ORE", "O" -> ORE;
            case "CLAY", "C" -> CLAY;
            case "STONE", "S" -> STONE;
            case "GLASS", "G" -> GLASS;
            case "PAPYRUS", "P" -> PAPYRUS;
            case "TEXTILE", "L", "T" -> TEXTILE;
            default -> null;
        };
    }

    public boolean isRawMaterial() {
        return this == WOOD || this == ORE || this == CLAY || this == STONE;
    }

    public boolean isManufacturedGood() {
        return this == GLASS || this == PAPYRUS || this == TEXTILE;
    }
}