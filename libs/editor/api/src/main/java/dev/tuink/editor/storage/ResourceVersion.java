package dev.tuink.editor.storage;

/** Immutable provider-owned baseline for bytes actually read or committed. */
public interface ResourceVersion {
    ResourceId resourceId();
    /** Exact bytes of a confirmed read/write, when cheaply available. */
    default ContentFingerprint contentFingerprint() { return null; }
}
