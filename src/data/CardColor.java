package data;

public enum CardColor {
    BROWN, GREY, BLUE, YELLOW, GREEN, RED, PURPLE;

    public static CardColor fromString(String s) {
        if (s == null) return null;
        return CardColor.valueOf(s.trim().toUpperCase());
    }
}