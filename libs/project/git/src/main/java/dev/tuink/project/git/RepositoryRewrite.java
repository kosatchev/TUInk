package dev.tuink.project.git;

import java.util.*;

/** A reviewed native Git replay. Commit identities and order are explicit. */
public final class RepositoryRewrite {
    private RepositoryRewrite() {}
    public enum Mode {
        CHERRY_PICK("Cherry-pick"), REVERT("Revert"), REBASE("Rebase"), INTERACTIVE("Interactive rebase"), PRESERVE("Rebase preserving merges");
        private final String label;
        Mode(String label) { this.label=label; }
        public String label() { return label; }
        public boolean rebase() { return this==REBASE||this==INTERACTIVE||this==PRESERVE; }
    }
    public enum Action {
        PICK("Pick"), REWORD("Reword"), SQUASH("Squash"), FIXUP("Fixup"), DROP("Drop");
        private final String label;
        Action(String label) { this.label=label; }
        public String label() { return label; }
        public String command() { return name().toLowerCase(Locale.ROOT); }
    }
    public record Spec(RepositoryBranches.Request context, Mode mode, String source,
            String upstream, String onto, int mainline, boolean flatten) {
        public Spec { Objects.requireNonNull(context);Objects.requireNonNull(mode);Objects.requireNonNull(source);
            Objects.requireNonNull(upstream);Objects.requireNonNull(onto); }
    }
    public record Commit(String objectId,List<String> parents,String message) {
        public Commit { Objects.requireNonNull(objectId);parents=List.copyOf(parents);Objects.requireNonNull(message); }
        public String subject() { return message.lines().findFirst().orElse(""); }
        public String shortId() { return objectId.substring(0,Math.min(12,objectId.length())); }
    }
    public record Step(Commit commit,Action action,String message) {
        public Step { Objects.requireNonNull(commit);Objects.requireNonNull(action);Objects.requireNonNull(message); }
        public Step action(Action value) { return new Step(commit,value,message); }
        public Step message(String value) { return new Step(commit,action,value); }
        public String label() { return action.label()+" · "+commit.shortId()+(commit.parents().size()>1?" · merge ← "+String.join(" / ",commit.parents().stream().map(p->p.substring(0,Math.min(12,p.length()))).toList()):"")+" · "+GitPath.display(commit.subject()); }
    }
    public record Draft(Spec spec,RepositoryMerge.State before,String sourceId,String upstreamId,String ontoId,
            List<Commit> commits,List<Commit> flattened,String historyVersion) {
        public Draft { Objects.requireNonNull(spec);Objects.requireNonNull(before);commits=List.copyOf(commits);
            flattened=List.copyOf(flattened);Objects.requireNonNull(historyVersion); }
        public List<Step> steps() { return commits.stream().map(c->new Step(c,Action.PICK,c.message())).toList(); }
    }
    public record Plan(Draft draft,List<Step> steps,List<GitPath> paths,String workingVersion,
            RepositoryMerge.Action control,String message,String editorVersion) implements RepositoryWrite.Request {
        public Plan { Objects.requireNonNull(draft);steps=List.copyOf(steps);paths=List.copyOf(paths);
            Objects.requireNonNull(workingVersion);Objects.requireNonNull(message);Objects.requireNonNull(editorVersion); }
        public RepositorySnapshot.Location location() { return draft.before().snapshot().location(); }
        public RepositorySnapshot.Head head() { return draft.before().snapshot().head(); }
        public String label() { return control==null?draft.spec().mode().label():control.name().charAt(0)+control.name().substring(1).toLowerCase(Locale.ROOT)+" "+draft.before().label(); }
        public String target() { return control!=null?draft.before().label():draft.spec().mode().rebase()?head().label()+" → @"+draft.ontoId().substring(0,12):draft.spec().source()+" @"+draft.sourceId().substring(0,12); }
        public boolean changesFiles() { return true; }
    }
    public record Continuation(RepositoryMerge.State before,String message,boolean managed,String editorVersion,boolean messageEditable) {
        public Continuation(RepositoryMerge.State before,String message,boolean managed,String editorVersion){this(before,message,managed,editorVersion,true);}
    }
    public sealed interface DraftResult permits DraftReady,Failure {}
    public sealed interface PlanResult permits PlanReady,Failure {}
    public sealed interface ContinuationResult permits ContinuationReady,Failure {}
    public record DraftReady(Draft draft) implements DraftResult {}
    public record PlanReady(Plan plan) implements PlanResult {}
    public record ContinuationReady(Continuation continuation) implements ContinuationResult {}
    public record Failure(RepositoryService.Problem problem,String message) implements DraftResult,PlanResult,ContinuationResult {}

    public static String validate(Draft draft,List<Step> steps) {
        if(steps.size()!=draft.commits().size())return "The plan must contain every source commit exactly once";
        var wanted=new HashSet<>(draft.commits());var seen=new HashSet<Commit>();boolean leader=false;
        for(var step:steps) {
            if(!wanted.contains(step.commit())||!seen.add(step.commit()))return "The plan contains an unknown or repeated commit";
            if(step.action()==Action.DROP)continue;
            if((step.action()==Action.SQUASH||step.action()==Action.FIXUP)&&!leader)return "Squash/Fixup needs a preceding retained commit";
            if(step.action()==Action.PICK||step.action()==Action.REWORD)leader=true;
            if(step.action()==Action.REWORD&&step.message().isBlank())return "Enter the Reword message";
            if(step.message().indexOf('\0')>=0||step.message().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>64*1024)return "A commit message must fit 64 KiB and contain no NUL";
        }
        return "";
    }
    /** Regenerate only on explicit request. Unknown/ambiguous markers never pick an arbitrary target. */
    public static List<Step> autosquash(Draft draft) {
        var result=new ArrayList<Step>();var deferred=new ArrayList<Commit>();
        for(var commit:draft.commits()) {
            if(commit.subject().startsWith("fixup! ")||commit.subject().startsWith("squash! "))deferred.add(commit);
            else result.add(new Step(commit,Action.PICK,commit.message()));
        }
        for(var commit:deferred) {
            String subject=commit.subject().substring(commit.subject().startsWith("fixup! ")?7:8);var matches=draft.commits().stream().filter(c->!c.equals(commit)
                &&(c.subject().equals(subject)||subject.length()>=4&&c.objectId().startsWith(subject))).toList();
            if(matches.size()!=1)throw new IllegalArgumentException("No unique autosquash target for "+commit.shortId()+" · "+commit.subject());
            int at=-1;for(int i=0;i<result.size();i++)if(result.get(i).commit().equals(matches.get(0)))at=i;
            if(at<0)throw new IllegalArgumentException("Autosquash target must precede its fixup: "+commit.shortId());
            at++;while(at<result.size()&&(result.get(at).action()==Action.FIXUP||result.get(at).action()==Action.SQUASH))at++;
            result.add(at,new Step(commit,commit.subject().startsWith("fixup! ")?Action.FIXUP:Action.SQUASH,""));
        }
        return List.copyOf(result);
    }
}
