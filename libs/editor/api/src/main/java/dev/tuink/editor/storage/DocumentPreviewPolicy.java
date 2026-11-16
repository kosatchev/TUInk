package dev.tuink.editor.storage;

/** Initial bounded sampling; subsequent prepared ranges use their disk-backed source. */
public record DocumentPreviewPolicy(int headLines, int tailLines) {
    public static final DocumentPreviewPolicy STANDARD = new DocumentPreviewPolicy(2000, 200);
    public static final DocumentPreviewPolicy LOG = new DocumentPreviewPolicy(200, 2000);

    public DocumentPreviewPolicy {
        if (headLines < 1 || tailLines < 1 || headLines > DocumentOpenPreview.MAX_LINES
            || tailLines > DocumentOpenPreview.MAX_LINES)
            throw new IllegalArgumentException("Invalid initial preview line limits");
    }
}
