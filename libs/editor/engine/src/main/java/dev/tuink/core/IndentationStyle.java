package dev.tuink.core;

/** Observed leading indentation in the document sample. */
public enum IndentationStyle {
    TABS("Tabs"), SPACES("Spaces"), MIXED("Mixed"), NONE("None"), UNKNOWN("?");

    private final String label;

    IndentationStyle(String label) { this.label = label; }

    public String label() { return label; }
}
