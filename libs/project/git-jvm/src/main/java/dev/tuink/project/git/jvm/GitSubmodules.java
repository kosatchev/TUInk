package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositorySubmodules.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Explicit child checkouts never stage the parent's gitlink or discard child changes. */
final class GitSubmodules extends GitLocalOperation<Plan> {
    private final RepositoryNetwork.Authentication authentication;
    GitSubmodules(GitCliRepositoryService service,GitProcess process,long timeout,long writeTimeout,RepositoryNetwork.Authentication authentication){super(service,process,timeout,writeTimeout);this.authentication=authentication;}
    private String configValue(GitReadContext read,String name,boolean modules)throws IOException,InterruptedException {
        var args=new ArrayList<>(List.of("config"));if(modules)args.addAll(List.of("--file",read.root().resolve(".gitmodules").toString()));
        args.addAll(List.of("--null","--get",name));var output=read.run(true,args.toArray(String[]::new));if(output.exitCode()==1)return "";
        if(output.exitCode()!=0)throw GitReadContext.invalid("Cannot read submodule configuration");String value=GitReadContext.utf8(output.stdout());return value.endsWith("\0")?value.substring(0,value.length()-1):value;
    }
    private static String protectedConfig(GitReadContext read,String name)throws IOException,InterruptedException {
        var excluded=Set.of("submodule."+name+".url","submodule."+name+".active");
        return hash(zeros(read.query(true,"config","--null","--list")).stream().filter(v->!excluded.contains(v.split("\n",2)[0])).toList().toString());
    }
    Catalog catalog(RepositoryBranches.Request context,BooleanSupplier stop)throws IOException,InterruptedException {
        var read=read(context.location(),stop);read.verify(context.head());String config=config(read),index=GitCommit.manifest(read);var names=new HashMap<String,String>();Path modules=read.root().resolve(".gitmodules");
        String modulesVersion=fileVersion(modules,1024*1024);
        if(!modulesVersion.equals("absent")) {
            var output=read.run(true,"config","--null","--file",modules.toString(),"--get-regexp","^submodule\\..*\\.path$");
            if(output.exitCode()!=0&&output.exitCode()!=1)throw GitReadContext.invalid("Invalid .gitmodules");
            for(String row:zeros(output.stdout())){int at=row.indexOf('\n');if(at<0)throw GitReadContext.invalid("Invalid submodule path");String key=row.substring(0,at),name=key.substring(10,key.length()-5);if(name.isBlank()||name.codePoints().anyMatch(Character::isISOControl)||names.put(row.substring(at+1),name)!=null)throw GitReadContext.invalid("Ambiguous submodule path");}
        }
        var entries=new LinkedHashMap<GitPath,Entry>();
        for(String row:zeros(read.query(true,"ls-files","--stage","-z"))) {
            int tab=row.indexOf('\t');if(tab<0)throw GitReadContext.invalid("Invalid gitlink index");var parts=row.substring(0,tab).split(" ");if(!parts[0].equals("160000"))continue;
            String path=row.substring(tab+1);var gitPath=new GitPath(path.getBytes(StandardCharsets.UTF_8));Path child=path(read,gitPath);String name=names.getOrDefault(path,"");String configured=name.isEmpty()?"":configValue(read,"submodule."+name+".url",false);
            String url=configured.isEmpty()&&Files.exists(modules)?configValue(read,"submodule."+name+".url",true):configured;
            String current="",version="absent";boolean initialized=false,dirty=false,conflicted=!parts[2].equals("0");
            if(Files.isSymbolicLink(child)) {dirty=true;version=GitWorkingFiles.version(read,List.of(gitPath),64*1024*1024);}
            else if(Files.isDirectory(child)&&Files.exists(child.resolve(".git"),LinkOption.NOFOLLOW_LINKS)) {
                var result=service.status(child.toUri().toString(),stop);
                if(!(result instanceof RepositoryService.Ready ready)||!Path.of(java.net.URI.create(ready.snapshot().location().workTree())).equals(child.toRealPath()))throw GitReadContext.invalid("Submodule checkout identity is unavailable");
                var snapshot=ready.snapshot();initialized=true;current=snapshot.head().objectId();var childRead=read(snapshot.location(),stop);
                var operation=state(new RepositoryBranches.Request(snapshot.location(),snapshot.head()),stop);dirty=snapshot.truncated()||!snapshot.entries().isEmpty()||operation.active();
                version=hash(snapshot.head()+operation.version()+snapshot.entries()+config(childRead)+fileVersion(childRead.gitDirectory().resolve("tuink/checkout-pending"),4096));
            } else if(Files.exists(child)) {
                if(!Files.isDirectory(child))dirty=true;else try(var stream=Files.list(child)){dirty=stream.findAny().isPresent();}version=dirty?"nonempty":"empty";
            }
            if(!initialized&&!name.isEmpty())version=hash(version+"|"+new GitSubmoduleDirectory(process,read,gitPath,name,timeout).inspect().signature());
            Entry previous=entries.get(gitPath);if(previous!=null)conflicted=true;
            entries.put(gitPath,new Entry(gitPath,name,parts[1],current,GitNetworkSecrets.display(url),!configured.isEmpty(),initialized,dirty,conflicted,version));
            if(entries.size()>200)throw GitReadContext.invalid("Submodule list exceeds 200 entries");
        }
        read.verify(context.head());if(!config.equals(config(read))||!index.equals(GitCommit.manifest(read))||!modulesVersion.equals(fileVersion(modules,1024*1024)))throw GitReadContext.changed("Submodule configuration/index changed; Refresh");
        return new Catalog(context,List.copyOf(entries.values()),hash(config+index+modulesVersion+entries));
    }
    Plan prepare(Spec spec,BooleanSupplier stop)throws IOException,InterruptedException {
        var context=spec.catalog().context();var catalog=catalog(context,stop);if(!catalog.version().equals(spec.catalog().version())||!catalog.entries().contains(spec.entry()))throw GitReadContext.changed("Submodule state changed; Refresh");
        var entry=spec.entry();if(entry.name().isBlank()||entry.conflicted())throw GitReadContext.invalid("Resolve .gitmodules and the staged gitlink before this operation");
        if(spec.action()==Action.UPDATE) {
            if(entry.initialized()) {
                var child=service.status(path(read(context.location(),stop),entry.path()).toUri().toString(),stop);
                if(!(child instanceof RepositoryService.Ready ready))throw GitReadContext.changed("Submodule checkout is unavailable");
                GitNativeCheckout.requireSettled(Path.of(java.net.URI.create(ready.snapshot().location().gitDirectory())));
            }else {
                var store=new GitSubmoduleDirectory(process,read(context.location(),stop),entry.path(),entry.name(),timeout);
                store.requireAttachable(store.inspect(),false);
            }
        }
        var before=state(context,stop);if(before.active())throw GitReadContext.invalid("Finish the parent Git operation first");
        if(before.snapshot().entries().stream().anyMatch(e->e.path().label().equals(".gitmodules")))throw GitReadContext.invalid("Save and commit .gitmodules before initializing or updating");
        if(spec.action()==Action.UPDATE&&entry.dirty())throw GitReadContext.invalid("Submodule contains changes, untracked files or an active operation; save and commit/stash them in the child first");
        var read=read(context.location(),stop);String raw=configValue(read,"submodule."+entry.name()+".url",false);if(raw.isEmpty())raw=configValue(read,"submodule."+entry.name()+".url",true);GitNetworkSecrets.validateUrl(raw,false);
        var paths=List.of(new GitPath(".gitmodules".getBytes(StandardCharsets.UTF_8)),entry.path());
        return new Plan(spec,lease(before,paths,stop),catalog.version(),protectedConfig(read,entry.name()),List.of(entry.path().label(),"Target staged gitlink @"+entry.targetId(),"Current child @"+entry.currentId(),"URL: "+entry.url(),"Parent HEAD and staged gitlink stay unchanged","Existing checkout changes are protected; configured update commands are never executed"));
    }
    @Override void validate(Plan plan,GitReadContext read,BooleanSupplier stop)throws IOException,InterruptedException {
        if(!catalog(plan.spec().catalog().context(),stop).version().equals(plan.beforeDomain()))throw GitReadContext.changed("Parent or child changed after Review");
    }
    @Override GitProcess.Output execute(Plan plan,GitReadContext read,long deadline,BooleanSupplier stop,RepositoryOperation.Monitor monitor)throws IOException,InterruptedException {
        var entry=plan.spec().entry();String name=entry.path().utf8().orElseThrow();
        if(plan.spec().action()==Action.INITIALIZE)return process.write(read.root(),List.of("--literal-pathspecs","submodule","init","--",name),new byte[0],null,deadline,stop,monitor);
        String modulesVersion=fileVersion(read.root().resolve(".gitmodules"),1024*1024);
        validate(plan,read,stop);
        GitChangeExecutor.Revalidate parentCurrent=()->{
            if(!state(plan.spec().catalog().context(),stop).version().equals(plan.lease().before().version())
                ||!refs(read).equals(plan.lease().refs())||!protectedConfig(read,entry.name()).equals(plan.protectedConfigVersion())
                ||!modulesVersion.equals(fileVersion(read.root().resolve(".gitmodules"),1024*1024)))
                throw GitReadContext.changed("Parent configuration, index or operation changed during submodule update; Review again");
        };
        try(var secrets=new GitNetworkSecrets();var auth=new GitAskpass.Session(authentication,secrets,stop,read.root())) {
            Path child=path(read,entry.path());
            if(entry.initialized()) {
                var childStatus=service.status(child.toUri().toString(),stop);var snapshot=((RepositoryService.Ready)childStatus).snapshot();var childRead=read(snapshot.location(),deadline,stop);
                return GitWriteCoordinator.run(Path.of(java.net.URI.create(snapshot.location().commonDirectory())),deadline,stop,()->{
                    childRead.verifyLocation();
                    if(childRead.run(true,"cat-file","-e",entry.targetId()+"^{commit}").exitCode()!=0) {
                        String url=GitReadContext.utf8(childRead.query(true,"remote","get-url","origin")).replaceFirst("\n$","");GitNetworkSecrets.validateUrl(url,false);secrets.url(url);
                        var fetched=fetch(childRead,child,childRead.gitDirectory(),"origin",entry.targetId(),deadline,stop,monitor,secrets,auth);if(fetched.exitCode()!=0)return safe(fetched,secrets);
                    }
                    if(!catalog(plan.spec().catalog().context(),stop).version().equals(plan.beforeDomain()))throw GitReadContext.changed("Submodule changed during fetch; Review again");
                    var changes=GitTreeReader.changes(childRead,snapshot.head().objectId(),entry.targetId(),5001);if(changes.truncated())throw GitReadContext.invalid("Submodule checkout exceeds 5000 paths");var paths=new LinkedHashSet<GitPath>();
                    for(var c:changes.changes()){if(c.beforePath()!=null)paths.add(c.beforePath());if(c.afterPath()!=null)paths.add(c.afterPath());if(c.beforeMode().equals("160000")||c.afterMode().equals("160000"))throw GitReadContext.invalid("Open and update nested submodules separately");}
                    protectCheckout(childRead,List.copyOf(paths));
                    return safe(process.checkout(childRead,paths,()->{parentCurrent.run();childRead.verifyLocation();if(!catalog(plan.spec().catalog().context(),stop).version().equals(plan.beforeDomain()))throw GitReadContext.changed("Submodule changed before checkout");protectCheckout(childRead,List.copyOf(paths));},List.of("-c","submodule.recurse=false","checkout","--detach","--no-recurse-submodules","--no-overwrite-ignore",entry.targetId()),new byte[0],deadline,stop,monitor),secrets);
                });
            }
            // Initialization never gives native Git the user's child directory as a clone destination.
            if(!catalog(plan.spec().catalog().context(),stop).version().equals(plan.beforeDomain()))throw GitReadContext.changed("Submodule changed before initialization");
            var store=new GitSubmoduleDirectory(process,read,entry.path(),entry.name(),timeout);var retained=store.inspect();store.requireAttachable(retained,false);
            var journal=GitChangeJournal.nativeCheckout(read,"Initialize submodule checkout");GitNativeCheckout.recovery(journal.directory);journal.state("PREPARED");
            var initialized=process.write(read.root(),List.of("--literal-pathspecs","submodule","init","--",name),new byte[0],null,deadline,stop,monitor);
            if(initialized.exitCode()!=0)return initialized;
            String url=configValue(read,"submodule."+entry.name()+".url",false);GitNetworkSecrets.validateUrl(url,false);secrets.url(url);
            String registered=hash(url+"\0"+configValue(read,"submodule."+entry.name()+".active",false));
            GitChangeExecutor.Revalidate initializationCurrent=()->{
                parentCurrent.run();
                if(!registered.equals(hash(configValue(read,"submodule."+entry.name()+".url",false)+"\0"
                    +configValue(read,"submodule."+entry.name()+".active",false))))
                    throw GitReadContext.changed("Submodule URL or registration changed during initialization; Review again");
            };
            if(retained.present()) {
                var result=GitWriteCoordinator.run(store.directory,deadline,stop,()->{
                    initializationCurrent.run();
                    var childRead=store.attach(retained,deadline,stop);
                    if(childRead.run(true,"cat-file","-e",entry.targetId()+"^{commit}").exitCode()!=0) {
                        var fetched=fetch(read,child,store.directory,url,entry.targetId(),deadline,stop,monitor,secrets,auth);
                        if(fetched.exitCode()!=0)return fetched;
                    }
                    var targetPaths=GitWorkingFiles.treeEntries(childRead,entry.targetId()).keySet();
                    return process.checkout(childRead,targetPaths,()->{initializationCurrent.run();store.requireCurrent(retained,true);childRead.verifyLocation();store.emptyChild();},
                        List.of("-c","submodule.recurse=false","checkout","--detach","--force",entry.targetId()),new byte[0],deadline,stop,monitor);
                });
                journal.state(result.exitCode()==0?"COMPLETED":"NATIVE_FAILED");return safe(result,secrets);
            }
            Path owned=journal.directory.resolve("owned-child");
            // Let Git resolve local paths, insteadOf aliases and SSH syntax from
            // the superproject, even though the absolute destination is private.
            var cloned=process.ownedNetwork(read.root(),List.of("clone","--no-checkout","--no-recurse-submodules","--",url,owned.toString()),deadline,stop,monitor,secrets,auth);
            if(cloned.exitCode()!=0)return safe(cloned,secrets);
            if(process.run(owned,List.of("cat-file","-e",entry.targetId()+"^{commit}"),deadline,stop).exitCode()!=0) {
                var fetched=fetch(read,owned,owned.resolve(".git"),url,entry.targetId(),deadline,stop,monitor,secrets,auth);
                if(fetched.exitCode()!=0)return safe(fetched,secrets);
            }
            var checkout=process.ownedWrite(owned,List.of("-c","submodule.recurse=false","checkout","--detach",entry.targetId()),new byte[0],null,deadline,stop,monitor);
            if(checkout.exitCode()!=0)return safe(checkout,secrets);
            Files.createDirectories(child.getParent());boolean exists=Files.exists(child,LinkOption.NOFOLLOW_LINKS);var destination=GitOwnedDirectory.reserve(child,exists);
            monitor.phase(RepositoryOperation.Phase.PUBLISHING);initializationCurrent.run();store.publish(owned,destination,journal,retained,deadline,stop);
            journal.state("COMPLETED");return safe(checkout,secrets);
        }
    }
    private GitProcess.Output fetch(GitReadContext parent,Path child,Path administration,String url,String target,long deadline,
            BooleanSupplier stop,RepositoryOperation.Monitor monitor,GitNetworkSecrets secrets,GitAskpass.Session auth)throws IOException,InterruptedException {
        return process.network(parent.root(),List.of("--git-dir="+administration,"--work-tree="+child,"fetch","--no-tags","--",url,target),deadline,stop,monitor,secrets,auth);
    }
    static GitProcess.Output safe(GitProcess.Output output,GitNetworkSecrets secrets){return new GitProcess.Output(output.exitCode(),secrets.safe(new String(output.stdout(),StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8),secrets.safe(new String(output.stderr(),StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8),output.stdoutTruncated(),output.stderrTruncated());}
    @Override String domain(Plan plan,GitReadContext read)throws IOException,InterruptedException{return catalog(context(plan.location(),read.cancelled),read.cancelled).version();}
    @Override boolean configurationExpected(Plan plan,Observed now)throws IOException,InterruptedException{return protectedConfig(read(plan.location(),()->false),plan.spec().entry().name()).equals(plan.protectedConfigVersion());}
    @Override boolean expected(Plan plan,Observed now)throws IOException,InterruptedException {
        if(!now.refs().equals(plan.lease().refs())||!now.state().snapshot().head().equals(plan.head())||!now.state().indexManifest().equals(plan.lease().before().indexManifest()))return false;
        var after=catalog(context(plan.location(),()->false),()->false);var entry=after.entries().stream().filter(e->e.path().equals(plan.spec().entry().path())).findFirst().orElse(null);
        return entry!=null&&entry.registered()&&(plan.spec().action()==Action.INITIALIZE||entry.initialized()&&!entry.dirty()&&entry.currentId().equals(entry.targetId()));
    }
}
