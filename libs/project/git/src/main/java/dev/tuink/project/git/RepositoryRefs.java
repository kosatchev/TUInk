package dev.tuink.project.git;

import java.util.Objects;

/** Explicit local ref mutations. A target pins both the ref object and its peeled commit. */
public final class RepositoryRefs {
    private RepositoryRefs() {}
    public enum Action {
        NEW_BRANCH("New branch"), TRACK("New tracking branch"), RENAME("Rename branch"),
        DELETE_BRANCH("Delete local branch"), UPSTREAM("Set upstream"), CLEAR_UPSTREAM("Clear upstream"),
        SWITCH("Switch branch"), CREATE_TAG("Create tag"), DELETE_TAG("Delete local tag");
        private final String label;
        Action(String label) { this.label=label; }
        public String label() { return label; }
    }
    public record Target(RepositorySnapshot.Location location, RepositorySnapshot.Head head,
                         String ref, String objectId, String commitId) {
        public Target {
            Objects.requireNonNull(location); Objects.requireNonNull(head); Objects.requireNonNull(ref);
            if (!oid(objectId) || !oid(commitId) || !ref.isEmpty() && !(ref.startsWith("refs/heads/")
                    || ref.startsWith("refs/remotes/") || ref.startsWith("refs/tags/")) || ref.indexOf('\0')>=0
                    || !ref.startsWith("refs/tags/")&&!objectId.equals(commitId))
                throw new IllegalArgumentException("Invalid ref target");
        }
        public String name() { return ref.isEmpty()?commitId.substring(0,12):ref.replaceFirst("^refs/(heads|remotes|tags)/",""); }
        public boolean local() { return ref.startsWith("refs/heads/"); }
        public boolean remote() { return ref.startsWith("refs/remotes/"); }
        public boolean tag() { return ref.startsWith("refs/tags/"); }
        public String label() { return GitPath.display(name())+" @"+commitId.substring(0,12); }
    }
    public record Preview(Target target, String upstream, String worktree, boolean merged,
                          String configVersion, String tagType, String tagMessage, String indexVersion) {
        public Preview { Objects.requireNonNull(target); Objects.requireNonNull(upstream); Objects.requireNonNull(worktree);
            Objects.requireNonNull(configVersion); Objects.requireNonNull(tagType); Objects.requireNonNull(tagMessage); Objects.requireNonNull(indexVersion); }
    }
    public record Change(Preview preview, Action action, String name, Target upstream, boolean annotated,
                         String message, boolean force, boolean switchAfter,RepositorySigning.Options signing) implements RepositoryWrite.Request {
        public Change(Preview preview,Action action,String name,Target upstream,boolean annotated,String message,boolean force,boolean switchAfter){this(preview,action,name,upstream,annotated,message,force,switchAfter,RepositorySigning.Options.INHERIT);}
        public Change { Objects.requireNonNull(preview); Objects.requireNonNull(action); Objects.requireNonNull(name); Objects.requireNonNull(message);Objects.requireNonNull(signing); }
        @Override public RepositorySnapshot.Location location() { return preview.target().location(); }
        @Override public RepositorySnapshot.Head head() { return preview.target().head(); }
        @Override public String label() { return action.label(); }
        @Override public String target() { return preview.target().label()+(name.isEmpty()?"":" → "+GitPath.display(name)); }
        public boolean changesFiles() { return action==Action.SWITCH || switchAfter && (action==Action.NEW_BRANCH || action==Action.TRACK); }
    }
    public sealed interface Result permits Ready, Failure, Cancelled {}
    public record Ready(Preview preview) implements Result { public Ready { Objects.requireNonNull(preview); } }
    public record Failure(RepositoryService.Problem problem,String message) implements Result {}
    public record Cancelled() implements Result {}
    public static boolean validName(String value) {
        return value!=null&&!value.isBlank()&&value.length()<=240&&!value.startsWith("-")&&!value.startsWith("/")
            &&!value.endsWith("/")&&!value.endsWith(".")&&!value.contains("..")&&!value.contains("//")&&!value.contains("@{")
            &&!value.equals("@")&&java.util.Arrays.stream(value.split("/",-1)).noneMatch(p->p.startsWith(".")||p.endsWith(".lock"))
            &&value.codePoints().noneMatch(c->Character.isISOControl(c)||Character.isWhitespace(c)||"~^:?*[\\".indexOf(c)>=0);
    }
    private static boolean oid(String value) { return value!=null&&value.matches("[0-9a-f]{40}|[0-9a-f]{64}"); }
}
