package dev.tuink.project.git;

import java.util.*;

/** Observed Git operation and index stages. The result remains an ordinary editor document. */
public final class RepositoryMerge {
    private RepositoryMerge() {}
    public enum Kind { NONE, MERGE, REBASE, AM, CHERRY_PICK, REVERT, BISECT, UNMERGED, UNKNOWN }
    public enum Action { START, CONTINUE, SKIP, ABORT, RESOLVE }
    public enum Choice { SAVED, CURRENT, INCOMING, DELETE }
    public record State(RepositorySnapshot snapshot, Kind kind, String version, String metadataVersion,
            String indexManifest, List<String> incoming, String onto, String originalHead, String originalRef, String message,
            List<GitPath> conflicts, List<String> details) {
        public State {
            Objects.requireNonNull(snapshot); Objects.requireNonNull(kind); Objects.requireNonNull(version);
            Objects.requireNonNull(metadataVersion); Objects.requireNonNull(indexManifest);
            incoming=List.copyOf(incoming); conflicts=List.copyOf(conflicts); details=List.copyOf(details);
        }
        public boolean active(){return kind!=Kind.NONE;}
        public boolean canContinue(){return Set.of(Kind.MERGE,Kind.REBASE,Kind.AM,Kind.CHERRY_PICK,Kind.REVERT).contains(kind)&&conflicts.isEmpty();}
        public boolean canSkip(){return kind==Kind.REBASE||kind==Kind.AM||kind==Kind.CHERRY_PICK||kind==Kind.REVERT;}
        public boolean canAbort(){return Set.of(Kind.MERGE,Kind.REBASE,Kind.AM,Kind.CHERRY_PICK,Kind.REVERT).contains(kind);}
        public String label(){return switch(kind){case UNKNOWN->"Unrecognized/incomplete Git operation";case NONE->"No unfinished Git operation";case MERGE->"Merge";case REBASE->"Rebase";case AM->"Apply mail patches";case CHERRY_PICK->"Cherry-pick";case REVERT->"Revert";case BISECT->"Manual Bisect · use Git → Bisect";case UNMERGED->"Unmerged index (origin not recorded; e.g. Stash)";};}
    }
    public record Side(int stage, GitPath path, String mode, String objectId, String role, List<String> lines, String rawText, String problem) {
        public Side(int stage,GitPath path,String mode,String objectId,String role,List<String> lines,String problem){this(stage,path,mode,objectId,role,lines,String.join("\n",lines),problem);}
        public Side{Objects.requireNonNull(path);lines=List.copyOf(lines);Objects.requireNonNull(problem);}
        public boolean present(){return !objectId.isEmpty();}
        public boolean text(){return !present()||problem.isEmpty();}
    }
    /** diskVersion is raw SHA-256 for an ordinary saved file, compatible with editor storage; other kinds are opaque. */
    public record Conflict(State state, GitPath path, Side base, Side current, Side incoming,
            String diskVersion, String fileState, boolean editable) {
        public Conflict{Objects.requireNonNull(state);Objects.requireNonNull(path);}
        public List<Side> sides(){return List.of(base,current,incoming);}
    }
    /** Prepared input is revalidated before any file/index mutation. */
    public record Plan(State before, Action action, String sourceRef, String sourceId, List<GitPath> paths,
            String workingVersion, Conflict conflict, Choice choice) implements RepositoryWrite.Request {
        public Plan{Objects.requireNonNull(before);Objects.requireNonNull(action);paths=List.copyOf(paths);}
        public RepositorySnapshot.Location location(){return before.snapshot().location();}
        public RepositorySnapshot.Head head(){return before.snapshot().head();}
        public String label(){return action==Action.START?"Merge":action==Action.RESOLVE?choice==Choice.SAVED?"Mark resolved":"Resolve file · "+choice.name().toLowerCase(Locale.ROOT):action.name().charAt(0)+action.name().substring(1).toLowerCase(Locale.ROOT)+" "+before.label();}
        public String target(){return action==Action.START?sourceRef+" @"+sourceId.substring(0,Math.min(12,sourceId.length())):conflict==null?before.label():conflict.path().label();}
        public boolean changesFiles(){return action!=Action.RESOLVE||choice!=Choice.SAVED;}
        public boolean stagesFile(){return action==Action.RESOLVE;}
    }
    public sealed interface StateResult permits StateReady,Failure {}
    public sealed interface ConflictResult permits ConflictReady,Failure {}
    public sealed interface PlanResult permits PlanReady,Failure {}
    public record StateReady(State state) implements StateResult {}
    public record ConflictReady(Conflict conflict) implements ConflictResult {}
    public record PlanReady(Plan plan) implements PlanResult {}
    public record Failure(RepositoryService.Problem problem,String message) implements StateResult,ConflictResult,PlanResult {}
}
