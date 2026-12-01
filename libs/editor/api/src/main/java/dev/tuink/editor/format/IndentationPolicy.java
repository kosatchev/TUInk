package dev.tuink.editor.format;

/** Requested whitespace representation; the indentation action defines column or level conversion. */
public enum IndentationPolicy {
    KEEP("Keep existing"), TABS("Tabs"), SPACES("Spaces");

    private final String label;

    IndentationPolicy(String label) { this.label = label; }

    public String label() { return label; }
}
