package dev.tuink.project.git;

import java.util.*;

/** Manual bisection never runs a user's test command. */
public final class RepositoryBisect {
    private RepositoryBisect() {}
    public enum Action { START, GOOD, BAD, SKIP, RESET }
    public record State(RepositoryMerge.State operation,boolean active,String version,String original,String originalId,
            String bad,List<String> good,List<String> skipped,String goodTerm,String badTerm,String found,List<String> details) {
        public State {good=List.copyOf(good);skipped=List.copyOf(skipped);details=List.copyOf(details);}
    }
    public record Spec(RepositoryBranches.Request context,Action action,String good,String bad) {}
    public record Plan(Spec spec,RepositoryLocal.Lease lease,State state,String goodId,String badId,
            String beforeDomain,List<String> details) implements RepositoryLocal.Request {
        public Plan {details=List.copyOf(details);}
        public boolean changesFiles(){return true;}
        public String label(){return "Bisect · "+spec.action().name().toLowerCase(Locale.ROOT);}
        public String target(){return spec.action()==Action.START?goodId+" → "+badId:spec.action()==Action.RESET?state.original()+" @"+state.originalId():head().objectId();}
    }
    public sealed interface StateResult permits StateReady,Failure {}
    public sealed interface PlanResult permits PlanReady,Failure {}
    public record StateReady(State state) implements StateResult {}
    public record PlanReady(Plan plan) implements PlanResult {}
    public record Failure(RepositoryService.Problem problem,String message) implements StateResult,PlanResult {}
}
