package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryStash.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Stash-specific intent only. File/index/ref publication and verification belong to the shared executor. */
final class GitStashRecipe {
    static GitPreparedChange prepare(GitProcess process,GitReadContext read,Plan draft,long timeout)throws IOException,InterruptedException {
        var references=new GitPreparedChange.ReferenceScope(draft.action()==Action.CREATE?Set.of("refs/stash"):draft.action()==Action.BRANCH?Set.of("refs/heads/"+draft.selection().branch()):Set.of(),draft.action()==Action.BRANCH);
        var change=GitPreparedChange.prepare(process,read,draft.paths(),draft.verificationPaths(),references,timeout,sandbox->{
            if(draft.action()==Action.DROP)return new GitPreparedChange.Candidate(draft.selection().entry().objectId(),false,true);
            if(draft.action()==Action.CREATE){
                var old=draft.selection();var snapshot=new RepositorySnapshot(sandbox.read.location(),draft.head(),old.catalog().snapshot().entries(),false);
                var catalog=new Catalog(snapshot,old.catalog().entries(),old.catalog().version(),false);
                var selection=new Selection(catalog,null,Action.CREATE,old.message(),old.paths(),old.includeUntracked(),old.keepIndex(),old.restoreIndex(),old.branch(),old.allSaved());
                var merge=new GitMerge(null,sandbox.process,timeout,timeout);
                var plan=new Plan(selection,draft.baseObject(),draft.paths(),draft.verificationPaths(),draft.indexManifest(),draft.indexFlagsManifest(),
                    merge.workingVersion(sandbox.read,draft.verificationPaths()),draft.operationVersion(),draft.outsideWorkingVersion());
                GitProcess.Output output;
                try{output=new GitStashCreate(sandbox,merge,plan,System.nanoTime()+timeout,read.cancelled).run();}
                catch(GitStashCreate.NoChanges empty){return new GitPreparedChange.Candidate("",false,true);}
                return new GitPreparedChange.Candidate(GitReadContext.utf8(output.stdout()).strip(),false,old.keepIndex());
            }
            var args=new ArrayList<String>();args.add("stash");
            if(draft.action()==Action.BRANCH)args.addAll(List.of("branch",draft.selection().branch(),draft.selection().entry().objectId()));
            else {args.add("apply");if(draft.selection().restoreIndex())args.add("--index");args.add(draft.selection().entry().objectId());}
            var output=sandbox.run(new byte[0],args.toArray(String[]::new));
            boolean conflicts=GitChangeState.Index.capture(sandbox.read).entries().keySet().stream().anyMatch(key->key.stage()!=0);
            if(output.exitCode()!=0&&!conflicts)throw GitReadContext.invalid("Cannot prepare stash application: "+GitReadContext.utf8(output.stderr()));
            return new GitPreparedChange.Candidate(draft.selection().entry().objectId(),conflicts,false);
        });
        try {
            if(draft.action()==Action.CREATE&&change.candidate.objectId().isEmpty())change.finalizationNotice="No saved changes yet; save modified documents before creating the stash";
            if(draft.action()==Action.APPLY_DROP||draft.action()==Action.BRANCH||draft.action()==Action.DROP){
                change.finalization=GitPreparedReflog.prepare(process,read,draft,change,timeout);
                if(change.runsHooks())change.finalizationNotice="External hooks can change the result; the stash entry will be retained";
            }
            return change;
        }catch(IOException|InterruptedException|RuntimeException failure){change.close();throw failure;}
    }
    private GitStashRecipe(){}
}
