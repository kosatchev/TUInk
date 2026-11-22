package dev.tuink.editor.storage;

/** SHA-256 of exact file bytes, including BOM/EOL. This is not a Git object ID. */
public record ContentFingerprint(String sha256, long byteSize) {
    public ContentFingerprint {
        if (sha256 == null || !sha256.matches("[0-9a-f]{64}") || byteSize < 0)
            throw new IllegalArgumentException("Invalid file content fingerprint");
    }
}
