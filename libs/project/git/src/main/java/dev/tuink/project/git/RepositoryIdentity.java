package dev.tuink.project.git;

import java.util.Objects;

/** Identity edits are explicit; reading the effective identity never writes Git config. */
public final class RepositoryIdentity {
    private RepositoryIdentity() {}
    public enum Scope { REPOSITORY, GLOBAL }
    public record Snapshot(RepositorySnapshot.Location location, RepositorySnapshot.Head head, Scope scope,
            String name, String email, String effectiveName, String effectiveEmail, String version) {
        public Snapshot {
            Objects.requireNonNull(location); Objects.requireNonNull(head); Objects.requireNonNull(scope);
            Objects.requireNonNull(name); Objects.requireNonNull(email); Objects.requireNonNull(effectiveName);
            Objects.requireNonNull(effectiveEmail); Objects.requireNonNull(version);
        }
    }
    public record Change(Snapshot before, String name, String email) implements RepositoryWrite.Request {
        public Change { Objects.requireNonNull(before); Objects.requireNonNull(name); Objects.requireNonNull(email); }
        public RepositorySnapshot.Location location() { return before.location(); }
        public RepositorySnapshot.Head head() { return before.head(); }
        public String label() { return "Set Git identity"; }
        public String target() { return before.scope() == Scope.GLOBAL ? "Global" : "Repository"; }
        public boolean valid() { return validName(name) && validEmail(email); }
    }
    public static boolean validName(String name) {
        return !name.isBlank() && name.length() <= 256 && name.codePoints().noneMatch(c -> Character.isISOControl(c) || c == '<' || c == '>');
    }
    public static boolean validEmail(String email) {
        return email.length() <= 320 && email.indexOf('@') > 0 && !email.endsWith("@")
            && email.codePoints().noneMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c) || c == '<' || c == '>');
    }
    public sealed interface Result permits Ready, Failure, Cancelled {}
    public record Ready(Snapshot snapshot) implements Result { public Ready { Objects.requireNonNull(snapshot); } }
    public record Failure(RepositoryService.Problem problem, String message) implements Result {
        public Failure { Objects.requireNonNull(problem); Objects.requireNonNull(message); }
    }
    public record Cancelled() implements Result {}
}
