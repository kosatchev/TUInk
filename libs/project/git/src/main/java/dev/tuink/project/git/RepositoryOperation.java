package dev.tuink.project.git;

/** Platform-free progress and diagnostic streams. No editor text or process stdin is logged. */
public final class RepositoryOperation {
    private RepositoryOperation() {}
    public enum Phase {
        QUEUED("Waiting for repository", true), PREPARING("Checking saved inputs", true),
        RUNNING("Preparing saved version", true), PUBLISHING("Updating index", false),
        RECONCILING("Checking operation result", false), FINISHED("Finished", false);
        private final String label;
        private final boolean stoppable;
        Phase(String label, boolean stoppable) { this.label = label; this.stoppable = stoppable; }
        public String label() { return label; }
        public boolean stoppable() { return stoppable; }
    }
    public enum Stream { STDOUT, STDERR }
    public interface Monitor {
        Monitor NONE = new Monitor() {};
        default void phase(Phase phase) {}
        /** Borrowed bytes; implementations retaining output must copy it before returning. */
        default void output(Stream stream, byte[] bytes, int offset, int length) {}
    }
}
