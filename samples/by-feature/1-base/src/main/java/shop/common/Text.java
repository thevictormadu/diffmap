package shop.common;

public final class Text {
    private Text() {
    }

    public static String clean(String value) {
        return value == null ? "" : value.strip();
    }
}
