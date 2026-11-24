package dev.tuink.project.git;

import java.util.List;

/** A reviewed test program is started only by an explicit write operation. */
public final class RepositoryBisectRun {
    private RepositoryBisectRun() {}
    public record Spec(RepositoryBranches.Request context,String command,String directory,
            int testTimeoutSeconds,int maximumSteps) {}
    public record Plan(Spec spec,RepositoryLocal.Lease lease,RepositoryBisect.State state,
            String beforeDomain,List<String> details) implements RepositoryLocal.Request {
        public Plan { details=List.copyOf(details); }
        public boolean changesFiles(){return true;}
        public String label(){return "Run automatic Bisect";}
        public String target(){return spec.command();}
    }
    public sealed interface Result permits Prepared,Failure {}
    public record Prepared(Plan plan) implements Result {}
    public record Failure(RepositoryService.Problem problem,String message) implements Result {}
}
