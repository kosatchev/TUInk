package dev.tuink.project.git;

import java.util.*;

/** Shared saved-state lease for explicit local repository tools. */
public final class RepositoryLocal {
    private RepositoryLocal() {}
    public record Lease(RepositoryMerge.State before,List<GitPath> paths,String workingVersion,Map<String,String> refs,String configVersion) {
        public Lease { paths=List.copyOf(paths);refs=Map.copyOf(refs); }
    }
    public interface Request extends RepositoryWrite.Request {
        Lease lease();
        boolean changesFiles();
        String beforeDomain();
        default RepositorySnapshot.Location location(){return lease().before().snapshot().location();}
        default RepositorySnapshot.Head head(){return lease().before().snapshot().head();}
    }
}
