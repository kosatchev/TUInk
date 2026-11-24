package dev.tuink.project.git;

import dev.tuink.editor.diff.TextComparison;
import java.util.*;

/** Raw native patches and mailboxes are separate from rendered Diff text and partial-stage requests. */
public final class RepositoryPatchTransfer {
    private RepositoryPatchTransfer() {}
    public enum Action { EXPORT_DIFF, IMPORT_PATCH, EXPORT_COMMITS, APPLY_SERIES }
    public enum Scope { WORKING, INDEX, BOTH }
    public record Spec(RepositoryBranches.Request context,Action action,String file,Scope scope,String before,String after,GitPath path) {}
    public record FileDiff(RepositorySnapshot.Location location,GitPath path,GitPath originalPath,char marker,String label,List<TextComparison.Row> rows,
            List<Integer> hunks,boolean detailLimited,String notice) implements RepositoryDiff {
        public FileDiff {rows=List.copyOf(rows);hunks=List.copyOf(hunks);}
    }
    public record Plan(Spec spec,RepositoryLocal.Lease lease,byte[] payload,String fileVersion,String beforeId,String afterId,
            String beforeDomain,int commitCount,List<FileDiff> files,List<String> details,RepositoryWrite.Preparation preparation) implements RepositoryLocal.Request {
        public Plan(Spec spec,RepositoryLocal.Lease lease,byte[] payload,String fileVersion,String beforeId,String afterId,
                String beforeDomain,int commitCount,List<FileDiff> files,List<String> details){this(spec,lease,payload,fileVersion,beforeId,afterId,beforeDomain,commitCount,files,details,null);}
        public Plan {payload=payload.clone();files=List.copyOf(files);details=List.copyOf(details);}
        @Override public byte[] payload(){return payload.clone();}
        public boolean export(){return spec.action()==Action.EXPORT_DIFF||spec.action()==Action.EXPORT_COMMITS;}
        public boolean changesFiles(){return spec.action()==Action.APPLY_SERIES||spec.action()==Action.IMPORT_PATCH&&spec.scope()!=Scope.INDEX;}
        public String label(){return switch(spec.action()){case EXPORT_DIFF->"Export patch";case IMPORT_PATCH->"Apply patch";case EXPORT_COMMITS->"Export commits";case APPLY_SERIES->"Apply commit series";};}
        public String target(){return spec.file();}
    }
    public sealed interface PlanResult permits PlanReady,Failure {}
    public record PlanReady(Plan plan) implements PlanResult {}
    public record Failure(RepositoryService.Problem problem,String message) implements PlanResult {}
}
