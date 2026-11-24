package dev.tuink.project.git;

import dev.tuink.editor.diff.TextComparison;
import java.util.List;
import java.util.Objects;

/** Pinned, read-only commit metadata, whole-tree comparison and line authorship. */
public final class RepositoryInspect {
    private RepositoryInspect() {}
    public record Person(String name,String email,String date) {}
    public record Details(RepositoryRefs.Target target,String tree,List<String> parents,Person author,Person committer,
                          String message,List<String> refs,String signature) {
        public Details { parents=List.copyOf(parents);refs=List.copyOf(refs); }
    }
    public record Compare(RepositoryBranches.Request context,String before,String after,RepositoryRefs.Target beforeLease,RepositoryRefs.Target afterLease) {
        public Compare(RepositoryBranches.Request context,String before,String after){this(context,before,after,null,null);}
        public Compare { Objects.requireNonNull(context);Objects.requireNonNull(before);Objects.requireNonNull(after); }
    }
    public record Trees(Compare request,RepositoryRefs.Target before,RepositoryRefs.Target after,
                        List<RepositoryBranches.Change> changes,boolean truncated) {
        public Trees {changes=List.copyOf(changes);}
        public String label(){return (before==null?"empty tree":before.commitId().substring(0,12))+" → "+after.commitId().substring(0,12);}
    }
    public record TreeFile(Trees trees,RepositoryBranches.Change change) {
        public TreeFile {if(!trees.changes().contains(change))throw new IllegalArgumentException("File is not in this comparison");}
    }
    public record FileDiff(TreeFile request,TextComparison text) implements RepositoryDiff {
        public RepositorySnapshot.Location location(){return request.trees().request().context().location();}
        public GitPath path(){return request.change().path();}
        public String label(){return request.trees().label();}
        public List<TextComparison.Row> rows(){return text.rows();}
        public List<Integer> hunks(){return text.hunks();}
        public boolean detailLimited(){return text.detailLimited();}
        public String notice(){return text.notice();}
    }
    public record BlameRequest(RepositoryBranches.Request context,GitPath path,List<String> lines,long revision) {
        public BlameRequest {Objects.requireNonNull(context);Objects.requireNonNull(path);lines=List.copyOf(lines);
            if(lines.size()>RepositoryFileHistory.MAX_LINES)throw new IllegalArgumentException("Blame supports at most 12000 lines");
            long size=0;for(var line:lines){size+=line.length();if(line.indexOf('\n')>=0||line.indexOf('\r')>=0||line.indexOf('\0')>=0||line.length()>RepositoryFileHistory.MAX_LINE)
                throw new IllegalArgumentException("Blame requires bounded text lines");}
            if(size>RepositoryFileHistory.MAX_TEXT)throw new IllegalArgumentException("Blame text exceeds 1 MiB characters");
        }
    }
    public record Line(String objectId,int originalLine,GitPath path,String author,String email,String date,String subject,
                       boolean boundary,String previousObject,GitPath previousPath) {
        public boolean committed(){return !objectId.isEmpty();}
        public static Line uncommitted(GitPath path){return new Line("",-1,path,"Uncommitted","","","Unsaved or working change",false,"",null);}
    }
    public record Blame(BlameRequest request,List<Line> lines,String notice) {public Blame {lines=List.copyOf(lines);}}
    public record VersionRequest(RepositoryRefs.Target target,GitPath path) {}
    public record Version(VersionRequest request,String objectId,String mode,List<String> lines,String notice) {public Version {lines=List.copyOf(lines);}}
    public sealed interface HeadFileResult permits HeadBlob, NoHeadFile, Failure {}
    public record HeadBlob(byte[] bytes) implements HeadFileResult {
        public HeadBlob { bytes = bytes.clone(); }
        @Override public byte[] bytes() { return bytes.clone(); }
    }
    public record NoHeadFile() implements HeadFileResult {}
    public sealed interface DetailsResult permits DetailsReady,Failure {}
    public sealed interface CompareResult permits TreesReady,Failure {}
    public sealed interface FileResult permits FileReady,Failure {}
    public sealed interface BlameResult permits BlameReady,Failure {}
    public sealed interface VersionResult permits VersionReady,Failure {}
    public record DetailsReady(Details details) implements DetailsResult {}
    public record TreesReady(Trees trees) implements CompareResult {}
    public record FileReady(FileDiff diff) implements FileResult {}
    public record BlameReady(Blame blame) implements BlameResult {}
    public record VersionReady(Version version) implements VersionResult {}
    public record Failure(RepositoryService.Problem problem,String message) implements DetailsResult,CompareResult,FileResult,BlameResult,VersionResult,HeadFileResult {}
}
