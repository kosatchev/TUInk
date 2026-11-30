package dev.tuink.tui.flow;

/** Display of leading and trailing spaces and tabs in Source. */
public enum WhitespaceMode {
    DETAILED("Tabs and spaces", "true"),
    SIMPLIFIED("Simplified", "simplified"),
    OFF("Off", "false");

    private final String label;
    private final String setting;

    WhitespaceMode(String label, String setting) {
        this.label = label;
        this.setting = setting;
    }

    public String label() { return label; }
    String setting() { return setting; }

    static WhitespaceMode fromVisible(boolean visible) { return visible ? DETAILED : OFF; }
}
