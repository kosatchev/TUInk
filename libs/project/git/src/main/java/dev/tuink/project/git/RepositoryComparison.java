package dev.tuink.project.git;

import java.util.List;
import java.util.Objects;

/** Immutable saved-data comparison. Line numbers are zero based; -1 means no corresponding line. */
public final class RepositoryComparison {
    private RepositoryComparison() {}
    public enum Kind {
        STAGED("HEAD → Index"), UNSTAGED("Index → Working tree");
        private final String label;
        Kind(String label) { this.label = label; }
        public String label() { return label; }
    }
    public record Request(RepositorySnapshot.Location location, RepositorySnapshot.Head head,
        RepositorySnapshot.Entry entry, Kind kind) {
        public Request { Objects.requireNonNull(location); Objects.requireNonNull(head); Objects.requireNonNull(entry); Objects.requireNonNull(kind); }
    }
    public record Version(String head, String index, String diskDigest, long diskSize) {
        public Version { Objects.requireNonNull(head); Objects.requireNonNull(index); Objects.requireNonNull(diskDigest); }
    }
    public record Source(String uri, String digest, long byteSize, List<String> lines) {
        public Source { Objects.requireNonNull(uri); Objects.requireNonNull(digest); lines = List.copyOf(lines); }
    }
    public record Row(char marker, int before, int after, int sourceLine, String text) {
        public Row { Objects.requireNonNull(text); }
        public String label() {
            return marker == '@' || marker == 'h' ? text
                : String.format("%5s %5s %c %s", before < 0 ? "" : before + 1, after < 0 ? "" : after + 1,
                    marker, displayText(text));
        }
    }
    private static String displayText(String text) {
        StringBuilder safe = new StringBuilder();
        text.codePoints().forEach(value -> {
            if (value == '\t') safe.append("\\t");
            else if (Character.isISOControl(value) || value == 0x2028 || value == 0x2029) safe.append(String.format("\\u%04x", value));
            else safe.appendCodePoint(value);
        });
        return safe.toString();
    }
    public record Snapshot(Request request, Version version, List<Row> rows, List<Integer> hunks,
        Source source, boolean detailLimited, String notice) implements RepositoryDiff {
        public Snapshot {
            Objects.requireNonNull(request); Objects.requireNonNull(version); rows = List.copyOf(rows);
            hunks = List.copyOf(hunks); Objects.requireNonNull(notice);
        }
        @Override public RepositorySnapshot.Location location() { return request.location(); }
        @Override public GitPath path() { return request.entry().path(); }
        @Override public String label() { return request.kind().label(); }
    }
    public sealed interface Result permits Ready, Failure, Cancelled {}
    public record Ready(Snapshot snapshot) implements Result { public Ready { Objects.requireNonNull(snapshot); } }
    public record Failure(RepositoryService.Problem problem, String message) implements Result {
        public Failure { Objects.requireNonNull(problem); Objects.requireNonNull(message); }
    }
    public record Cancelled() implements Result {}
}
