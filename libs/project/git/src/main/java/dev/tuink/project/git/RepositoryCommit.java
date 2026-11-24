package dev.tuink.project.git;

import java.util.List;
import java.util.Objects;

/** The exact staged composition shown by the commit form, separate from its retained message draft. */
public final class RepositoryCommit {
    private RepositoryCommit() {}
    public record Preview(RepositorySnapshot snapshot, String indexManifest, String version, String author, String problem, List<String> mergeHeads, String operationVersion, String initialMessage) {
        public Preview(RepositorySnapshot snapshot,String indexManifest,String version,String author,String problem){this(snapshot,indexManifest,version,author,problem,List.of(),"","");}
        public Preview {
            Objects.requireNonNull(snapshot); Objects.requireNonNull(indexManifest); Objects.requireNonNull(version);
            Objects.requireNonNull(author); Objects.requireNonNull(problem);mergeHeads=List.copyOf(mergeHeads);Objects.requireNonNull(operationVersion);Objects.requireNonNull(initialMessage);
        }
        public List<RepositorySnapshot.Entry> files() { return snapshot.entries().stream().filter(RepositorySnapshot.Entry::staged).toList(); }
        public boolean available() { return problem.isEmpty() && (!files().isEmpty()||!mergeHeads.isEmpty()); }
    }
    public enum Mode { NORMAL, AMEND_MESSAGE, AMEND_STAGED, FIXUP }
    public record Request(Preview preview, String message, Mode mode,RepositoryRefs.Target fixupTarget,RepositorySigning.Options signing) implements RepositoryWrite.Request {
        public Request(Preview preview,String message,Mode mode,RepositoryRefs.Target fixupTarget){this(preview,message,mode,fixupTarget,RepositorySigning.Options.INHERIT);}
        public Request(Preview preview,String message){this(preview,message,Mode.NORMAL,null);}
        public Request { Objects.requireNonNull(preview); Objects.requireNonNull(message);Objects.requireNonNull(mode);Objects.requireNonNull(signing);
            if(mode==Mode.FIXUP&&fixupTarget==null)throw new IllegalArgumentException("Fixup needs a target"); }
        public RepositorySnapshot.Location location() { return preview.snapshot().location(); }
        public RepositorySnapshot.Head head() { return preview.snapshot().head(); }
        public String label() { return mode==Mode.NORMAL?preview.mergeHeads().isEmpty()?"Commit":"Commit merge":mode==Mode.FIXUP?"Create fixup commit":"Amend"; }
        public String target() { return mode==Mode.FIXUP?fixupTarget.label():head().label(); }
        public boolean amend(){return mode==Mode.AMEND_MESSAGE||mode==Mode.AMEND_STAGED;}
        public boolean messageOnly(){return mode==Mode.AMEND_MESSAGE;}
        public boolean available(){return preview.problem().isEmpty()&&(!amend()||!head().objectId().isEmpty())&&(messageOnly()||!preview.files().isEmpty()||!preview.mergeHeads().isEmpty());}
    }
    public sealed interface Result permits Ready, Failure, Cancelled {}
    public record Ready(Preview preview) implements Result { public Ready { Objects.requireNonNull(preview); } }
    public record Failure(RepositoryService.Problem problem, String message) implements Result {
        public Failure { Objects.requireNonNull(problem); Objects.requireNonNull(message); }
    }
    public record Cancelled() implements Result {}
}
