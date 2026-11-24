package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.io.*;
import java.lang.ref.Cleaner;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Resource-backed, immutable prepared artifacts. Verification never executes the operation a second time. */
final class GitPreparedChange implements RepositoryWrite.Preparation {
    private static final Cleaner CLEANER=Cleaner.create();
    @FunctionalInterface interface Recipe { Candidate prepare(GitChangeSandbox sandbox) throws IOException,InterruptedException; }
    record Candidate(String objectId,boolean conflicts,boolean preserveIndexBytes) {}
    record ReferenceScope(Set<String> refs,boolean head){
        static final ReferenceScope NONE=new ReferenceScope(Set.of(),false);
        ReferenceScope {refs=Set.copyOf(refs);}
    }
    final RepositorySnapshot.Location location;
    final List<GitPath> paths,scope;
    final GitChangeState.State before,expected;
    final GitChangeState.FilesState originalFiles,resultFiles;
    final GitChangeSandbox.Environment environment;
    final String expectedAttributes;
    final Candidate candidate;
    final Path directory,beforeIndex,index,objects;
    private final String id=UUID.randomUUID().toString();
    private final Cleaner.Cleanable cleanable;
    private boolean closed;
    volatile GitChangeState.State completed;
    volatile String recovery="";
    GitPreparedReflog finalization;
    GitPreparedHead headChange;
    String finalizationNotice="";
    private static final class Cleanup implements Runnable {
        private final Path directory,sandbox;
        Cleanup(Path directory,Path sandbox){this.directory=directory;this.sandbox=sandbox;}
        public void run(){try{GitChangeState.remove(directory);}catch(IOException ignored){}try{GitChangeState.remove(sandbox);}catch(IOException ignored){}}
    }
    private GitPreparedChange(RepositorySnapshot.Location location,List<GitPath> paths,List<GitPath> scope,GitChangeState.State before,
                              GitChangeState.State expected,GitChangeState.FilesState originalFiles,GitChangeState.FilesState resultFiles,
                              GitChangeSandbox.Environment environment,String expectedAttributes,Candidate candidate,Path directory,
                              Path beforeIndex,Path index,Path objects,Path sandboxDirectory){
        this.location=location;this.paths=List.copyOf(paths);this.scope=List.copyOf(scope);this.before=before;this.expected=expected;
        this.originalFiles=originalFiles;this.resultFiles=resultFiles;this.environment=environment;this.expectedAttributes=expectedAttributes;
        this.candidate=candidate;this.directory=directory;this.beforeIndex=beforeIndex;this.index=index;this.objects=objects;
        cleanable=CLEANER.register(this,new Cleanup(directory,sandboxDirectory));
    }
    static GitPreparedChange prepare(GitProcess process,GitReadContext source,Collection<GitPath> scope,Collection<GitPath> observed,
                                     long timeout,Recipe recipe)throws IOException,InterruptedException {
        return prepare(process,source,scope,observed,ReferenceScope.NONE,timeout,recipe);
    }
    static GitPreparedChange prepare(GitProcess process,GitReadContext source,Collection<GitPath> scope,Collection<GitPath> observed,
                                     ReferenceScope references,long timeout,Recipe recipe)throws IOException,InterruptedException {
        GitNativeCheckout.requireSettled(source.gitDirectory());
        Path directory=Files.createTempDirectory("tuink-prepared-");GitChangeSandbox sandbox=null;
        try {
            var index=GitChangeState.Index.capture(source);var refs=GitChangeState.Refs.capture(source);
            var paths=new LinkedHashSet<>(index.paths());paths.addAll(observed);paths.addAll(scope);
            var files=GitChangeState.FilesState.capture(source,paths,directory.resolve("before"));
            var before=new GitChangeState.State(index,files.identities(),refs);
            sandbox=new GitChangeSandbox(process,source,paths,files,refs,timeout);
            Path beforeIndex=directory.resolve("before.index");Files.copy(sandbox.git.resolve("index"),beforeIndex);
            if(!before.equals(GitChangeState.State.capture(source,paths))||!sandbox.environment.equals(GitChangeSandbox.environment(source,paths)))
                throw GitReadContext.changed("Repository changed while preparing Git result; Review again");
            String sandboxConfig=GitLocalOperation.config(sandbox.read);
            var candidate=recipe.prepare(sandbox);
            if(!sandboxConfig.equals(GitLocalOperation.config(sandbox.read)))throw GitReadContext.invalid("Prepared operation changes Git configuration; this recipe does not publish configuration edits");
            var expectedIndex=GitChangeState.Index.capture(sandbox.read);paths.addAll(expectedIndex.paths());
            var after=GitChangeState.FilesState.capture(sandbox.read,paths,directory.resolve("after"));
            var expected=new GitChangeState.State(expectedIndex,after.identities(),GitChangeState.Refs.capture(sandbox.read));
            if(!before.refs().head().equals(expected.refs().head())&&sandbox.branchConditionalConfiguration)throw GitReadContext.invalid("Branch-conditional configuration cannot be reproduced for this checkout; use native Git");
            GitChangeSandbox.requireStableHookFiles(source,before,expected,paths);
            if(!references.head()&&!before.refs().head().equals(expected.refs().head()))throw GitReadContext.invalid("Prepared operation changes HEAD outside its reviewed scope");
            var refNames=new HashSet<>(before.refs().entries().keySet());refNames.addAll(expected.refs().entries().keySet());
            for(String name:refNames){var old=before.refs().entries().get(name);var next=expected.refs().entries().get(name);
                if(Objects.equals(old,next))continue;
                // An unchanged symbolic alias resolves through its target; publishing it is unnecessary.
                if(old!=null&&next!=null&&!old.symbolic().isEmpty()&&old.symbolic().equals(next.symbolic()))continue;
                if(!references.refs().contains(name)||old!=null&&!old.symbolic().isEmpty()||next!=null&&!next.symbolic().isEmpty())throw GitReadContext.invalid("Prepared operation changes a reference outside its supported reviewed scope");
            }
            var allowed=new HashSet<>(scope);
            for(var path:paths)if(!allowed.contains(path)&&!Objects.equals(before.files().get(path),expected.files().get(path)))throw GitReadContext.invalid("Prepared operation changes a file outside its reviewed scope");
            var beforeOutside=new HashMap<>(before.index().entries());var afterOutside=new HashMap<>(expected.index().entries());
            beforeOutside.keySet().removeIf(key->allowed.contains(key.path()));afterOutside.keySet().removeIf(key->allowed.contains(key.path()));
            if(!beforeOutside.equals(afterOutside))throw GitReadContext.invalid("Prepared operation changes index entries outside its reviewed scope");
            var undoBefore=new HashMap<>(before.index().undo());var undoAfter=new HashMap<>(expected.index().undo());
            undoBefore.keySet().removeIf(key->allowed.contains(key.path()));undoAfter.keySet().removeIf(key->allowed.contains(key.path()));
            if(!undoBefore.equals(undoAfter))throw GitReadContext.invalid("Prepared operation changes resolve-undo outside its reviewed scope");
            Path outputIndex=directory.resolve("after.index");
            if(candidate.preserveIndexBytes())Files.copy(beforeIndex,outputIndex);else Files.copy(sandbox.git.resolve("index"),outputIndex);
            String attributes=GitChangeSandbox.attributes(sandbox.read,paths);
            var headChange=before.refs().head().equals(expected.refs().head())?null:GitPreparedHead.prepare(sandbox,source,before.refs(),expected.refs());
            var prepared=new GitPreparedChange(source.location(),List.copyOf(paths),List.copyOf(scope),before,expected,files,after,sandbox.environment,attributes,candidate,directory,beforeIndex,outputIndex,sandbox.objects(),sandbox.directory);
            prepared.headChange=headChange;return prepared;
        }catch(IOException|InterruptedException|RuntimeException failure){GitChangeState.remove(directory);if(sandbox!=null)sandbox.close();throw failure;}
    }
    void validate(GitReadContext read)throws IOException,InterruptedException {
        GitNativeCheckout.requireSettled(read.gitDirectory());
        if(closed||!location.equals(read.location()))throw GitReadContext.changed("Prepared Git change is no longer available; Review again");
        if(headChange!=null)headChange.validate(read);
        if(!before.equals(GitChangeState.State.capture(read,paths))||!environment.equals(GitChangeSandbox.environment(read,paths)))throw GitReadContext.changed("Repository inputs changed after Review; prepare the result again");
        // File artifacts are capabilities, not unchecked filenames supplied by a caller.
        for(var entry:resultFiles.entries().values())if(entry.artifact()!=null&&!entry.identity().equals(GitChangeState.identity(entry.artifact(),read)))throw GitReadContext.changed("Prepared file artifact changed; Review again");
        if(!GitChangeState.Index.capture(read,index).equals(expected.index()))throw GitReadContext.changed("Prepared index artifact changed; Review again");
    }
    GitChangeState.VerifiedChange verify(GitReadContext read)throws IOException,InterruptedException {
        var actual=GitChangeState.State.capture(read,paths);
        if(!resultEnvironment(read))return null;
        return GitChangeState.verify(this,actual);
    }
    boolean currentResult(GitReadContext read)throws IOException,InterruptedException {
        var target=completed;return target!=null&&target.equals(GitChangeState.State.capture(read,paths))
            &&resultEnvironment(read);
    }
    boolean originalResult(GitReadContext read)throws IOException,InterruptedException {
        return before.equals(GitChangeState.State.capture(read,paths))&&environment.equals(GitChangeSandbox.environment(read,paths));
    }
    String workingReceipt(){
        var expectedEnvironment=new GitChangeSandbox.Environment(environment.config(),expectedAttributes,environment.hooks(),environment.history(),environment.executableHooks());
        return "working-v2:"+expected.fingerprint()+":"+GitLocalOperation.hash(expectedEnvironment.toString());
    }
    boolean runsHooks(){
        var hooks=environment.executableHooks();
        return !candidate.preserveIndexBytes()&&hooks.contains("post-index-change")
            || headChange!=null&&hooks.contains("post-checkout")
            || !before.refs().entries().equals(expected.refs().entries())&&hooks.contains("reference-transaction");
    }
    private boolean resultEnvironment(GitReadContext read)throws IOException,InterruptedException {
        var actual=GitChangeSandbox.environment(read,paths);
        return environment.config().equals(actual.config())&&environment.history().equals(actual.history())
            &&environment.hooks().equals(actual.hooks())&&expectedAttributes.equals(actual.attributes());
    }
    void requireExecutionEnvironment(GitReadContext read)throws IOException,InterruptedException {
        if(!resultEnvironment(read))throw GitReadContext.changed("Configuration, attributes or executable hooks changed before hook execution; hooks were not run and recovery retained");
    }
    @Override public String id(){return id;}
    @Override public String notice(){return finalizationNotice;}
    @Override public void close(){if(!closed){closed=true;cleanable.clean();}}
}
