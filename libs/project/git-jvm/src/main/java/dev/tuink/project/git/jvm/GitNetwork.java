package dev.tuink.project.git.jvm;

import dev.tuink.files.jvm.FileAccessAttributes;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryNetwork.*;
import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/** Native transports share the local write gate; receipts distinguish observed server state from exit status. */
final class GitNetwork {
    private final GitCliRepositoryService service;
    private final GitProcess process;
    private final long readTimeout,writeTimeout;
    private record Fetched(Instant time,String result){}
    private final Map<String,Fetched> fetched=new ConcurrentHashMap<>();
    GitNetwork(GitCliRepositoryService service,GitProcess process,long readTimeout,long writeTimeout){this.service=service;this.process=process;this.readTimeout=readTimeout;this.writeTimeout=writeTimeout;}
    private static Path root(RepositorySnapshot.Location location){return Path.of(URI.create(location.workTree()));}
    private GitReadContext read(RepositoryBranches.Request context,BooleanSupplier cancelled){return new GitReadContext(process,readTimeout,context.location(),cancelled);}
    private static String text(byte[] bytes){return new String(bytes,StandardCharsets.UTF_8);}
    private static String hash(byte[] bytes){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static String oid(String value)throws IOException{if(!value.matches("[0-9a-f]{40}|[0-9a-f]{64}"))throw GitReadContext.invalid("Invalid Git object identity");return value;}
    private static String ref(String value,String prefix)throws IOException {String full=value.startsWith("refs/")?value:prefix+value;if(!full.startsWith(prefix)||!RepositoryRefs.validName(full.substring(prefix.length())))throw GitReadContext.invalid("Choose a valid branch or tag name");return full;}
    private static Map<String,List<String>> config(GitReadContext read,boolean local)throws IOException,InterruptedException {
        var args=new ArrayList<String>(List.of("config"));if(local)args.add("--local");args.addAll(List.of("--null","--get-regexp","^(remote\\.|url\\.|http\\.|https\\.|credential\\.|protocol\\.|include|core\\.sshcommand|extensions\\.)"));
        var output=read.run(true,args.toArray(String[]::new));if(output.exitCode()!=0&&output.exitCode()!=1)throw GitReadContext.invalid("Cannot read remote configuration");
        var result=new LinkedHashMap<String,List<String>>();for(String record:text(output.stdout()).split("\u0000")){int at=record.indexOf('\n');if(at>0)result.computeIfAbsent(record.substring(0,at),ignored->new ArrayList<>()).add(record.substring(at+1));}return result;
    }
    /** Subsections may contain dots; only the last dot separates a remote name from its variable. */
    private static Map<String,Map<String,List<String>>> remoteSections(Map<String,List<String>> values) {
        var sections=new LinkedHashMap<String,Map<String,List<String>>>();
        values.forEach((key,value)->{
            int last=key.lastIndexOf('.');
            if(key.startsWith("remote.")&&last>7)
                sections.computeIfAbsent(key.substring(7,last),ignored->new LinkedHashMap<>()).put(key.substring(last+1),value);
        });
        return sections;
    }
    private static String configVersion(Map<String,List<String>> all,Map<String,List<String>> local) {
        return hash((all+"\0"+local).getBytes(StandardCharsets.UTF_8));
    }
    Catalog catalog(RepositoryBranches.Request context,BooleanSupplier cancelled)throws IOException,InterruptedException {
        var read=read(context,cancelled);read.verify(context.head());var all=config(read,false);var local=config(read,true);
        var names=new TreeSet<>(remoteSections(all).keySet());var localRemotes=remoteSections(local);
        if(names.size()>128)throw GitReadContext.invalid("Remote list exceeds 128 entries");
        var remotes=new ArrayList<Remote>();
        for(String name:names){var urls=urls(read,name,false);var pushes=urls(read,name,true);var fetched=this.fetched.get(context.location().commonDirectory()+name);
            remotes.add(new Remote(name,urls.stream().map(GitNetworkSecrets::display).toList(),pushes.stream().map(GitNetworkSecrets::display).toList(),localRemotes.containsKey(name),fetched==null?null:fetched.time(),fetched==null?"Not fetched in this session":fetched.result()));}
        String version=configVersion(all,local);read.verify(context.head());if(!version.equals(configVersion(config(read,false),config(read,true))))throw GitReadContext.changed("Remote configuration changed; refresh");
        String upstreamRemote="",upstreamRef="";if(context.head().kind()==RepositorySnapshot.HeadKind.BRANCH){var a=read.run(true,"config","--get","branch."+context.head().name()+".remote");var b=read.run(true,"config","--get","branch."+context.head().name()+".merge");upstreamRemote=a.exitCode()==0?text(a.stdout()).strip():"";upstreamRef=b.exitCode()==0?text(b.stdout()).strip():"";}
        return new Catalog(context,remotes,version,upstreamRemote,upstreamRef);
    }
    private List<String> urls(GitReadContext read,String name,boolean push)throws IOException,InterruptedException {
        var result=read.run(true,push?new String[]{"remote","get-url","--push","--all",name}:new String[]{"remote","get-url","--all",name});
        if(result.exitCode()!=0){var values=remoteSections(config(read,false)).getOrDefault(name,Map.of());var urls=values.get(push?"pushurl":"url");if(urls==null&&push)urls=values.get("url");if(urls==null||urls.isEmpty())throw GitReadContext.invalid("Remote has no usable URL");return List.copyOf(urls);}var urls=text(result.stdout()).lines().toList();if(urls.isEmpty()||urls.size()>64)throw GitReadContext.invalid("Remote URL list is unavailable or exceeds its limit");return urls;
    }
    private void verify(Catalog catalog,BooleanSupplier cancelled)throws IOException,InterruptedException {
        if(!catalog(catalog.context(),cancelled).version().equals(catalog.version()))throw GitReadContext.changed("Remote configuration changed; refresh and review");
    }
    private Remote remote(Selection selection)throws IOException {if(!RepositoryNetwork.validRemote(selection.remote()))throw GitReadContext.invalid("Choose a configured remote");var remote=selection.catalog().remote(selection.remote());if(remote==null)throw GitReadContext.invalid("Remote is unavailable");if(!remote.local())throw GitReadContext.invalid("Inherited remote configuration is read only; add a local remote before using its transport");return remote;}
    private GitProcess.Output network(Path root,List<String> command,long deadline,BooleanSupplier cancelled,RepositoryOperation.Monitor monitor,GitNetworkSecrets secrets,GitAskpass.Session auth)throws IOException,InterruptedException {return process.network(root,command,deadline,cancelled,monitor,secrets,auth);}
    private Map<String,String> server(Selection selection,boolean push,long deadline,BooleanSupplier cancelled,GitNetworkSecrets secrets,GitAskpass.Session auth)throws IOException,InterruptedException {
        var r=read(selection.catalog().context(),cancelled);var urls=urls(r,selection.remote(),push);if(push&&urls.size()!=1)throw GitReadContext.invalid("Push requires a remote with one push URL; split multiple destinations into separate remotes");
        String url=urls.getFirst();secrets.url(url);var output=network(root(selection.catalog().context().location()),List.of("ls-remote","--refs","--",url,"refs/heads/*","refs/tags/*"),deadline,cancelled,RepositoryOperation.Monitor.NONE,secrets,auth);
        if(output.exitCode()!=0)throw new IOException(error(output,secrets));var result=new LinkedHashMap<String,String>();
        for(String line:text(output.stdout()).lines().toList()){int tab=line.indexOf('\t');if(tab<0)throw GitReadContext.invalid("Invalid remote ref response");String name=line.substring(tab+1);if(!name.startsWith("refs/heads/")&&!name.startsWith("refs/tags/"))continue;result.put(name,oid(line.substring(0,tab)));if(result.size()>10000)throw GitReadContext.invalid("Remote ref list exceeds 10000 entries");}return result;
    }
    private static String error(GitProcess.Output output,GitNetworkSecrets secrets){String message=secrets.safe(text(output.stderr())).strip();String lower=message.toLowerCase(Locale.ROOT);
        if(lower.contains("authentication")||lower.contains("permission denied")||lower.contains("username")||lower.contains("askpass")||lower.contains("pinentry")||lower.contains("could not read password"))return "Authentication failed or cancelled · check credential helper / SSH agent, or use the supported authentication dialog. "+message;
        return "Git transport failed: "+message;
    }
    Plan prepare(Selection selection,Authentication authentication,BooleanSupplier cancelled)throws IOException,InterruptedException {
        verify(selection.catalog(),cancelled);long deadline=System.nanoTime()+writeTimeout;Action action=selection.action();
        if(action==Action.FETCH_ALL&&selection.catalog().remotes().stream().noneMatch(Remote::local))throw GitReadContext.invalid("Add a local remote first");
        if(action==Action.FETCH_ALL)return new Plan(selection,List.of(),List.of(),List.of(),"","All configured remotes");
        var remote=remote(selection);if(action==Action.FETCH)return new Plan(selection,List.of(),List.of(),List.of(),"",remote.destination(false));
        try(var secrets=new GitNetworkSecrets();var auth=new GitAskpass.Session(authentication,secrets,cancelled,root(selection.catalog().context().location()))){
            var updates=new ArrayList<RefUpdate>();var commits=new ArrayList<String>();List<GitPath> paths=List.of();String localVersion="";RepositoryRewrite.Plan replay=null;
            if(action==Action.PULL_FF||action==Action.PULL_MERGE||action==Action.PULL_REBASE){
                if(selection.catalog().context().head().kind()!=RepositorySnapshot.HeadKind.BRANCH)throw GitReadContext.invalid("Pull needs a checked-out local branch");
                // Fetch is authorized by Pull; only remote-tracking refs change during preparation.
                GitWriteCoordinator.run(Path.of(URI.create(selection.catalog().context().location().commonDirectory())),deadline,cancelled,()->{verify(selection.catalog(),cancelled);var output=network(root(selection.catalog().context().location()),List.of("fetch","--progress","--no-recurse-submodules","--no-tags","--",selection.remote(),ref(selection.destinationRef(),"refs/heads/")),deadline,cancelled,RepositoryOperation.Monitor.NONE,secrets,auth);if(output.exitCode()!=0)throw new IOException(error(output,secrets));return null;});
                fetched.put(selection.catalog().context().location().commonDirectory()+remote.name(),new Fetched(Instant.now(),"Fetch for Pull preview"));
                String branch=ref(selection.destinationRef(),"refs/heads/"),target=server(selection,false,deadline,cancelled,secrets,auth).get(branch);
                // Transport uses the network deadline; start the local read budget only after it completes.
                var r=read(selection.catalog().context(),cancelled);
                if(target==null||r.run(true,"cat-file","-e",target+"^{commit}").exitCode()!=0)throw GitReadContext.changed("Server moved while preparing Pull; fetch and review again");oid(target);
                if(action==Action.PULL_FF&&r.run(true,"merge-base","--is-ancestor",selection.catalog().context().head().objectId(),target).exitCode()!=0)throw GitReadContext.changed("Branches diverged · Pull is Fast-forward only; choose Merge or Rebase separately when supported");
                if(r.run(true,"diff","--cached","--quiet").exitCode()!=0)throw GitReadContext.changed("Pull requires a clean index; commit or unstage prepared changes first");
                var changed=GitTreeReader.changes(r,selection.catalog().context().head().objectId(),target,5000);if(changed.truncated())throw GitReadContext.invalid("Pull affects more than 5000 files; use external Git");var changes=changed.changes();paths=changes.stream().flatMap(c->java.util.stream.Stream.of(c.beforePath(),c.afterPath())).filter(Objects::nonNull).distinct().toList();
                updates.add(new RefUpdate("refs/heads/"+selection.catalog().context().head().name(),branch,selection.catalog().context().head().objectId(),target));
                commits.addAll(text(r.query(true,"log","--no-show-signature","--no-decorate","--format=%h %s","-n","100",selection.catalog().context().head().objectId()+".."+target,"--")).lines().map(GitNetworkSecrets::display).toList());
                if(action==Action.PULL_REBASE){
                    var rewrite=new GitRewrite(service,process,readTimeout,writeTimeout);
                    var draft=rewrite.draft(new RepositoryRewrite.Spec(selection.catalog().context(),RepositoryRewrite.Mode.REBASE,"",target,"",0,false),cancelled);
                    replay=rewrite.prepare(draft,draft.steps(),cancelled);paths=replay.paths();commits.clear();commits.addAll(replay.steps().stream().map(RepositoryRewrite.Step::label).toList());
                }
                if(action!=Action.PULL_REBASE)GitLocalOperation.protectCheckout(r,paths);
                localVersion=localVersion(r,paths);
            }else{
                var remoteRefs=server(selection,true,deadline,cancelled,secrets,auth);var r=read(selection.catalog().context(),cancelled);
                if(action==Action.PUSH||action==Action.PUSH_LEASE){String source=ref(selection.sourceRef(),"refs/heads/"),destination=ref(selection.destinationRef(),"refs/heads/");String after=text(r.query(true,"rev-parse","--verify","--end-of-options",source+"^{commit}")).strip();oid(after);String before=remoteRefs.getOrDefault(destination,"");updates.add(new RefUpdate(source,destination,before,after));
                    if(!before.isEmpty()&&r.run(true,"cat-file","-e",before+"^{commit}").exitCode()!=0)throw GitReadContext.changed("Fetch this remote before previewing outgoing commits");
                    if(action==Action.PUSH_LEASE)commits.add("Local commits to publish:");
                    commits.addAll(text(r.query(true,"log","--no-show-signature","--no-decorate","--format=%h %s","-n","100",before.isEmpty()?after:before+".."+after,"--")).lines().map(GitNetworkSecrets::display).toList());
                    if(action==Action.PUSH_LEASE&&!before.isEmpty()) {commits.add("Server commits removed from this branch:");commits.addAll(text(r.query(true,"log","--no-show-signature","--no-decorate","--format=%h %s","-n","100",after+".."+before,"--")).lines().map(GitNetworkSecrets::display).toList());}
                }else if(action==Action.PUSH_TAGS){if(selection.tags().isEmpty()||selection.tags().size()>128)throw GitReadContext.invalid("Select 1–128 local tags");for(String tag:selection.tags()){String source=ref(tag,"refs/tags/");String after=text(r.query(true,"rev-parse","--verify","--end-of-options",source)).strip();updates.add(new RefUpdate(source,source,remoteRefs.getOrDefault(source,""),oid(after)));}}
                else {String destination=ref(selection.destinationRef(),action==Action.DELETE_BRANCH?"refs/heads/":"refs/tags/");String before=remoteRefs.get(destination);if(before==null)throw GitReadContext.changed("The server ref no longer exists");updates.add(new RefUpdate("",destination,before,""));}
            }
            verify(selection.catalog(),cancelled);return new Plan(selection,updates,commits,paths,localVersion,remote.destination(action.uploads()),replay);
        }
    }
    private String localVersion(GitReadContext read,List<GitPath> paths)throws IOException,InterruptedException {
        return hash((GitCommit.manifest(read)+"\0"+GitWorkingFiles.version(read,paths,64*1024*1024)).getBytes(StandardCharsets.UTF_8));
    }
    RepositoryWrite.Result write(RepositoryWrite.Request request,Authentication authentication,RepositoryOperation.Monitor monitor,BooleanSupplier cancelled){
        long deadline=System.nanoTime()+writeTimeout;monitor.phase(RepositoryOperation.Phase.QUEUED);boolean[] attempted={false};
        try{
            Path gate=request instanceof Creation c?Path.of(URI.create(c.directory())).getParent():Path.of(URI.create(request.location().commonDirectory()));
            return GitWriteCoordinator.run(gate,deadline,cancelled,()->{
                if(request instanceof Change change)return change(change,monitor,cancelled,deadline);
                if(request instanceof Creation creation)return create(creation,authentication,monitor,cancelled,deadline);
                return transfer((Plan)request,authentication,monitor,cancelled,deadline,attempted);
            });
        }catch(IOException|InterruptedException|RuntimeException failure){boolean interrupted=Thread.interrupted();try{
            String message=GitNetworkSecrets.display(failure.getMessage()==null?"Git network operation failed":failure.getMessage());
            // A write may have reached the server. A fresh read, not its exit status, establishes the outcome.
            if(request instanceof Plan&&!attempted[0])return new RepositoryWrite.Result(RepositoryStage.Outcome.UNCHANGED,null,"",message+" · no transfer was started","",cancelled.getAsBoolean()||interrupted,false,List.of());
            var checked=checkBudget(request,"",authentication.nonInteractive(),java.util.concurrent.TimeUnit.SECONDS.toNanos(5));return new RepositoryWrite.Result(request instanceof Plan&&attempted[0]&&checked.outcome()!=RepositoryStage.Outcome.APPLIED?RepositoryStage.Outcome.UNKNOWN:checked.outcome(),checked.snapshot(),"network-unconfirmed",message+" · "+checked.message()+" · a stopped connection can still finish on the server",checked.objectId(),cancelled.getAsBoolean()||interrupted,false,checked.items());
        }finally{if(interrupted)Thread.currentThread().interrupt();monitor.phase(RepositoryOperation.Phase.FINISHED);}}
    }
    private RepositoryWrite.Result transfer(Plan plan,Authentication authentication,RepositoryOperation.Monitor monitor,BooleanSupplier cancelled,long deadline,boolean[] attempted)throws IOException,InterruptedException {
        var selection=plan.selection();verify(selection.catalog(),cancelled);var r=read(selection.catalog().context(),cancelled);monitor.phase(RepositoryOperation.Phase.RUNNING);
        try(var secrets=new GitNetworkSecrets();var auth=new GitAskpass.Session(authentication,secrets,cancelled,root(plan.location()))){
            for(String name:selection.action()==Action.FETCH_ALL?selection.catalog().remotes().stream().filter(Remote::local).map(Remote::name).toList():List.of(selection.remote()))for(String url:urls(r,name,selection.action().uploads()))secrets.url(url);
            if(selection.action()==Action.FETCH||selection.action()==Action.FETCH_ALL){
                var items=new ArrayList<RepositoryWrite.Item>();boolean all=true;
                for(var remote:selection.catalog().remotes())if(remote.local()&&(selection.action()==Action.FETCH_ALL||remote.name().equals(selection.remote()))){
                    if(cancelled.getAsBoolean()){all=false;items.add(new RepositoryWrite.Item(remote.name(),RepositoryStage.Outcome.UNCHANGED,"Not attempted · stopped"));continue;}
                    try{attempted[0]=true;var output=network(root(plan.location()),List.of("fetch","--progress","--no-recurse-submodules","--",remote.name()),deadline,cancelled,monitor,secrets,auth);boolean success=output.exitCode()==0;String message=success?"Fetched at "+Instant.now():error(output,secrets);fetched.put(plan.location().commonDirectory()+remote.name(),new Fetched(Instant.now(),success?message:"Last Fetch failed · tracking refs may be stale"));all&=success;items.add(new RepositoryWrite.Item(remote.name(),success?RepositoryStage.Outcome.APPLIED:RepositoryStage.Outcome.CHANGED,message));}
                    catch(IOException failed){all=false;fetched.put(plan.location().commonDirectory()+remote.name(),new Fetched(Instant.now(),"Fetch interrupted · tracking refs may be partial"));items.add(new RepositoryWrite.Item(remote.name(),RepositoryStage.Outcome.UNKNOWN,secrets.safe(failed.getMessage())));}
                }
                monitor.phase(RepositoryOperation.Phase.RECONCILING);var snapshot=snapshot(plan.location());boolean unknown=items.stream().anyMatch(i->i.outcome()==RepositoryStage.Outcome.UNKNOWN);
                return new RepositoryWrite.Result(unknown?RepositoryStage.Outcome.UNKNOWN:all?RepositoryStage.Outcome.APPLIED:RepositoryStage.Outcome.CHANGED,snapshot,"",plan.label()+": "+items.stream().filter(i->i.outcome()==RepositoryStage.Outcome.APPLIED).count()+"/"+items.size()+" succeeded · "+Instant.now(),"",cancelled.getAsBoolean(),all,items);
            }
            if(selection.action()==Action.PULL_REBASE){
                if(plan.rewrite()==null)throw GitReadContext.invalid("Pull Rebase plan is unavailable; Review again");
                if(!localVersion(r,plan.paths()).equals(plan.localVersion()))throw GitReadContext.changed("Index or working files changed; review Pull again");
                attempted[0]=true;return service.write(plan.rewrite(),monitor,cancelled);
            }
            if(selection.action()==Action.PULL_FF||selection.action()==Action.PULL_MERGE){
                GitLocalOperation.protectCheckout(r,plan.paths());
                if(!localVersion(r,plan.paths()).equals(plan.localVersion()))throw GitReadContext.changed("Index or working files changed; review Pull again");
                var target=plan.updates().getFirst();attempted[0]=true;var checkoutRead=r;var output=process.checkout(checkoutRead,plan.paths(),()->{checkoutRead.verify(plan.head());GitLocalOperation.protectCheckout(checkoutRead,plan.paths());if(!localVersion(checkoutRead,plan.paths()).equals(plan.localVersion()))throw GitReadContext.changed("Saved files changed before Pull checkout");},selection.action()==Action.PULL_FF?List.of("-c","merge.autoStash=false","-c","rebase.autoStash=false","merge","--ff-only","--no-edit","--no-stat","--no-overwrite-ignore",target.after()):List.of("-c","merge.autoStash=false","merge","--ff","--no-commit","--no-edit","--no-autostash","--no-stat","--no-overwrite-ignore",target.after()),new byte[0],deadline,cancelled,monitor);
                monitor.phase(RepositoryOperation.Phase.RECONCILING);var checked=checkBudget(plan,"",authentication.nonInteractive(),java.util.concurrent.TimeUnit.SECONDS.toNanos(5));return new RepositoryWrite.Result(checked.outcome(),checked.snapshot(),checked.token(),output.exitCode()==0?checked.message():error(output,secrets)+" · "+checked.message(),checked.objectId(),cancelled.getAsBoolean(),(output.exitCode()==0||selection.action()==Action.PULL_MERGE)&&checked.succeeded(),checked.items());
            }
            for(var update:plan.updates())if(!update.source().isEmpty()){if(update.source().startsWith("refs/tags/"))r.verifyTag(update.source(),update.after());else r.verifyRef(update.source(),update.after());}
            var now=server(selection,true,deadline,cancelled,secrets,auth);r=read(selection.catalog().context(),cancelled);r.verify(plan.head());for(var update:plan.updates())if(!now.getOrDefault(update.destination(),"").equals(update.before()))throw GitReadContext.changed("Server ref changed; review destination OIDs before sending");
            var args=new ArrayList<String>(List.of("push","--porcelain","--progress","--no-follow-tags","--recurse-submodules=no"));
            if(selection.action()==Action.PUSH_LEASE||selection.action()==Action.DELETE_BRANCH||selection.action()==Action.DELETE_TAG)for(var update:plan.updates())args.add("--force-with-lease="+update.destination()+":"+update.before());
            args.add("--");args.add(selection.remote());for(var update:plan.updates())args.add(update.after()+":"+update.destination());
            attempted[0]=true;var output=network(root(plan.location()),args,deadline,cancelled,monitor,secrets,auth);monitor.phase(RepositoryOperation.Phase.RECONCILING);
            var checked=checkBudget(plan,"",authentication.nonInteractive(),java.util.concurrent.TimeUnit.SECONDS.toNanos(5));String message=checked.message();
            if(checked.succeeded()&&selection.setUpstream()&&(selection.action()==Action.PUSH||selection.action()==Action.PUSH_LEASE)){var update=plan.updates().getFirst();try{var fresh=read(selection.catalog().context(),cancelled);fresh.verifyRef(update.source(),update.after());tracking(fresh,update.source().substring(11),selection.remote(),update.destination(),deadline);}catch(IOException|InterruptedException failed){message+=" · upstream not set; configure it explicitly";}}
            boolean rejected=text(output.stdout()).lines().anyMatch(line->line.startsWith("!")||line.contains("[rejected]")||line.contains("[remote rejected]"));
            var outcome=output.exitCode()!=0&&!rejected&&!checked.succeeded()?RepositoryStage.Outcome.UNKNOWN:checked.outcome();
            return new RepositoryWrite.Result(outcome,checked.snapshot(),outcome==RepositoryStage.Outcome.UNKNOWN?"network-unconfirmed":"",output.exitCode()==0?message:error(output,secrets)+" · "+message+(outcome==RepositoryStage.Outcome.UNKNOWN?" · Check the server result before retrying":""),checked.objectId(),cancelled.getAsBoolean(),checked.succeeded(),checked.items());
        }finally{monitor.phase(RepositoryOperation.Phase.FINISHED);}
    }
    private void tracking(GitReadContext read,String branch,String remote,String destination,long deadline)throws IOException,InterruptedException {
        Path file=Path.of(URI.create(read.location().commonDirectory())).resolve("config");editConfig(file,()->{},candidate->{set(candidate,"branch."+branch+".remote",remote,deadline);set(candidate,"branch."+branch+".merge",destination,deadline);});
    }
    private RepositoryWrite.Result change(Change change,RepositoryOperation.Monitor monitor,BooleanSupplier cancelled,long deadline)throws IOException,InterruptedException {
        verify(change.catalog(),cancelled);if(!RepositoryNetwork.validRemote(change.name()))throw GitReadContext.invalid("Invalid remote name");Remote before=change.catalog().remote(change.name());
        if(change.action()==ConfigAction.ADD&&before!=null)throw GitReadContext.changed("Remote already exists");if(change.action()!=ConfigAction.ADD&&(before==null||!before.local()))throw GitReadContext.invalid("Only local remote configuration can be edited or removed");
        if(change.action()!=ConfigAction.REMOVE){GitNetworkSecrets.validateUrl(change.fetchUrl(),false);GitNetworkSecrets.validateUrl(change.pushUrl(),true);}
        Path file=Path.of(URI.create(change.location().commonDirectory())).resolve("config");monitor.phase(RepositoryOperation.Phase.RUNNING);
        editConfig(file,()->verify(change.catalog(),cancelled),candidate->{
            if(change.action()==ConfigAction.REMOVE){var output=process.write(file.getParent(),List.of("config","--file",candidate.toString(),"--remove-section","remote."+change.name()),new byte[0],null,deadline,cancelled);if(output.exitCode()!=0)throw GitReadContext.changed("Local remote configuration no longer exists");}
            else {set(candidate,"remote."+change.name()+".url",change.fetchUrl(),deadline);if(change.pushUrl().isEmpty())unset(candidate,"remote."+change.name()+".pushurl",deadline);else set(candidate,"remote."+change.name()+".pushurl",change.pushUrl(),deadline);if(change.action()==ConfigAction.ADD)set(candidate,"remote."+change.name()+".fetch","+refs/heads/*:refs/remotes/"+change.name()+"/*",deadline);}
        });monitor.phase(RepositoryOperation.Phase.RECONCILING);return check(change,"",Authentication.NONE);
    }
    @FunctionalInterface private interface Checked {void run()throws IOException,InterruptedException;}
    @FunctionalInterface private interface Edit {void run(Path file)throws IOException,InterruptedException;}
    private void editConfig(Path file,Checked validate,Edit edit)throws IOException,InterruptedException {
        try(var config=new GitConfigFile(file)){
            validate.run();edit.run(config.candidate);config.publish(validate::run);
        }
    }
    private void set(Path file,String key,String value,long deadline)throws IOException,InterruptedException {var output=process.write(file.getParent(),List.of("config","--file",file.toString(),"--replace-all",key,value),new byte[0],null,deadline,()->false);if(output.exitCode()!=0)throw GitReadContext.invalid("Cannot prepare local configuration");}
    private void unset(Path file,String key,long deadline)throws IOException,InterruptedException {var output=process.write(file.getParent(),List.of("config","--file",file.toString(),"--unset-all",key),new byte[0],null,deadline,()->false);if(output.exitCode()!=0&&output.exitCode()!=5)throw GitReadContext.invalid("Cannot prepare local configuration");}
    private RepositorySnapshot snapshot(RepositorySnapshot.Location location)throws IOException {var result=service.status(location.workTree(),()->false);if(result instanceof RepositoryService.Ready ready)return ready.snapshot();throw new IOException("Cannot establish local repository state");}
    RepositoryWrite.Result check(RepositoryWrite.Request request,String token,Authentication authentication){return checkBudget(request,token,authentication,writeTimeout);}
    private RepositoryWrite.Result checkBudget(RepositoryWrite.Request request,String token,Authentication authentication,long budget){
        boolean interrupted=Thread.interrupted();try{
            if(request instanceof Creation creation){Path target=Path.of(URI.create(creation.directory()));var status=service.status(target.toUri().toString(),()->false);if(status instanceof RepositoryService.Ready ready&&root(ready.snapshot().location()).equals(target.toRealPath())){boolean verified=token.startsWith("owned-directory:")&&token.equals("owned-directory:"+creationFingerprint(creation,target));return new RepositoryWrite.Result(verified?RepositoryStage.Outcome.APPLIED:RepositoryStage.Outcome.CHANGED,ready.snapshot(),token,verified?"Owned repository result verified at "+target:"Repository exists; its creation result is not verified",ready.snapshot().head().objectId(),false,verified,List.of());}return new RepositoryWrite.Result(Files.exists(target)?RepositoryStage.Outcome.CHANGED:RepositoryStage.Outcome.UNCHANGED,null,"","Repository creation is incomplete · existing and partial files were kept", "",false,false,List.of());}
            var snapshot=snapshot(request.location());
            if(request instanceof Change change){
                // Configuration writes own the raw local values. Transport URLs have already
                // expanded insteadOf/pushInsteadOf and cannot verify those persisted settings.
                var local=remoteSections(config(read(new RepositoryBranches.Request(snapshot.location(),snapshot.head()),()->false),true));
                var fields=local.getOrDefault(change.name(),Map.of());
                boolean applied=change.action()==ConfigAction.REMOVE?!local.containsKey(change.name())
                    :fields.getOrDefault("url",List.of()).equals(List.of(change.fetchUrl()))
                        &&fields.getOrDefault("pushurl",List.of()).equals(change.pushUrl().isEmpty()?List.of():List.of(change.pushUrl()))
                        &&(change.action()!=ConfigAction.ADD||fields.getOrDefault("fetch",List.of())
                            .equals(List.of("+refs/heads/*:refs/remotes/"+change.name()+"/*")));
                return new RepositoryWrite.Result(applied?RepositoryStage.Outcome.APPLIED:RepositoryStage.Outcome.CHANGED,snapshot,"",
                    applied?change.label()+" completed":"Remote configuration differs from the requested result","",false,applied,List.of());
            }
            var plan=(Plan)request;Action action=plan.selection().action();if(action==Action.PULL_REBASE)return plan.rewrite()==null?RepositoryWrite.Result.unknown("Pull Rebase plan is unavailable"):service.checkWrite(plan.rewrite(),token);if(action==Action.PULL_MERGE){
                String target=plan.updates().getFirst().after();var state=new GitMerge(service,process,readTimeout,writeTimeout).state(new RepositoryBranches.Request(snapshot.location(),snapshot.head()),()->false);
                boolean sameBranch=snapshot.head().name().equals(plan.head().name());boolean applied=sameBranch&&(state.kind()==RepositoryMerge.Kind.MERGE&&state.incoming().contains(target)&&snapshot.head().objectId().equals(plan.head().objectId())||state.kind()==RepositoryMerge.Kind.NONE&&read(new RepositoryBranches.Request(snapshot.location(),snapshot.head()),()->false).run(true,"merge-base","--is-ancestor",target,snapshot.head().objectId()).exitCode()==0);
                return new RepositoryWrite.Result(applied?RepositoryStage.Outcome.APPLIED:state.version().isEmpty()?RepositoryStage.Outcome.UNKNOWN:RepositoryStage.Outcome.UNCHANGED,snapshot,"",state.label()+" · "+state.conflicts().size()+" unresolved path(s) · HEAD @"+snapshot.head().objectId(),snapshot.head().objectId(),false,applied,List.of());
            }if(action==Action.PULL_FF){boolean applied=snapshot.head().objectId().equals(plan.updates().getFirst().after())&&snapshot.head().name().equals(plan.head().name());boolean unchanged=snapshot.head().objectId().equals(plan.head().objectId());return new RepositoryWrite.Result(applied?RepositoryStage.Outcome.APPLIED:unchanged?RepositoryStage.Outcome.UNCHANGED:RepositoryStage.Outcome.CHANGED,snapshot,"",applied?"Fast-forward confirmed @"+snapshot.head().objectId().substring(0,12):unchanged?"HEAD was not fast-forwarded":"HEAD differs; review the actual branch",snapshot.head().objectId(),false,applied,List.of());}
            if(action==Action.FETCH||action==Action.FETCH_ALL)return new RepositoryWrite.Result(RepositoryStage.Outcome.CHANGED,snapshot,"","Fetch tracking refs reread · remote data may be partial; Refresh before another operation","",false,false,List.of());
            try(var secrets=new GitNetworkSecrets();var auth=new GitAskpass.Session(authentication,secrets,()->false,root(plan.location()))){
                var current=catalog(new RepositoryBranches.Request(snapshot.location(),snapshot.head()),()->false);if(!current.version().equals(plan.selection().catalog().version()))return RepositoryWrite.Result.unknown("Remote configuration changed; the original server result cannot be checked safely");
                var state=server(plan.selection(),true,System.nanoTime()+budget,()->false,secrets,auth);var items=new ArrayList<RepositoryWrite.Item>();
                for(var update:plan.updates()){String actual=state.getOrDefault(update.destination(),"");boolean applied=actual.equals(update.after()),same=actual.equals(update.before());items.add(new RepositoryWrite.Item(update.destination(),applied?RepositoryStage.Outcome.APPLIED:same?RepositoryStage.Outcome.UNCHANGED:RepositoryStage.Outcome.CHANGED,"Server OID: "+(actual.isEmpty()?"absent":actual)));}
                boolean all=items.stream().allMatch(i->i.outcome()==RepositoryStage.Outcome.APPLIED);boolean none=items.stream().allMatch(i->i.outcome()==RepositoryStage.Outcome.UNCHANGED);return new RepositoryWrite.Result(all?RepositoryStage.Outcome.APPLIED:none?RepositoryStage.Outcome.UNCHANGED:RepositoryStage.Outcome.CHANGED,snapshot,"",plan.label()+": "+items.stream().filter(i->i.outcome()==RepositoryStage.Outcome.APPLIED).count()+"/"+items.size()+" server refs confirmed"+(token.equals("network-unconfirmed")&&!all?" · observed now; review current OIDs before another operation":""),"",false,all,items);
            }
        }catch(Exception failed){return RepositoryWrite.Result.unknown("Server or local result could not be confirmed · "+GitNetworkSecrets.display(failed.getMessage()==null?"connection unavailable":failed.getMessage()));}finally{if(interrupted)Thread.currentThread().interrupt();}
    }
    private String creationFingerprint(Creation creation,Path target)throws IOException,InterruptedException {
        return creationFingerprint(creation,target,FileAccessAttributes.read(target));
    }
    private String creationFingerprint(Creation creation,Path target,FileAccessAttributes rootAccess)throws IOException,InterruptedException {
        if(creation.kind()==CreationKind.INIT)return GitOwnedDirectory.fingerprint(target.resolve(".git"));
        Path git=target.resolve(".git");
        var location=new RepositorySnapshot.Location(target.toUri().toString(),git.toUri().toString(),git.toUri().toString());
        var read=new GitReadContext(process,readTimeout,location,()->false);
        return GitOwnedDirectory.fingerprint(target,Set.of(git.resolve("index")),rootAccess)+":"+GitChangeState.Index.capture(read).fingerprint();
    }
    private RepositoryWrite.Result create(Creation creation,Authentication authentication,RepositoryOperation.Monitor monitor,BooleanSupplier cancelled,long deadline)throws IOException,InterruptedException {
        Path target=Path.of(URI.create(creation.directory())).toAbsolutePath().normalize();if(target.getParent()==null||!Files.isDirectory(target.getParent()))throw GitReadContext.invalid("Choose an existing parent directory");
        if(Files.isSymbolicLink(target)||Files.exists(target)&&!Files.isDirectory(target,LinkOption.NOFOLLOW_LINKS))throw GitReadContext.invalid("Repository destination is not an ordinary directory");
        if(!creation.branch().isEmpty()&&!RepositoryRefs.validName(creation.branch()))throw GitReadContext.invalid("Invalid initial branch");
        if(Files.exists(target.resolve(".git")))throw GitReadContext.invalid("Destination already contains a repository");
        if(creation.kind()==CreationKind.CLONE){GitNetworkSecrets.validateUrl(creation.url(),false);if(Files.exists(target))try(var stream=Files.list(target)){if(stream.findAny().isPresent())throw GitReadContext.invalid("Clone destination must be empty; existing files were kept");}}
        else if(creation.branch().isEmpty())throw GitReadContext.invalid("Enter the initial branch name");
        boolean existed=Files.exists(target,LinkOption.NOFOLLOW_LINKS);
        // Keep native resolution of local paths, URL aliases and SSH syntax. Only the
        // absolute clone destination belongs to the private publication directory.
        Path cloneDirectory=Path.of("").toAbsolutePath();
        Path owned=Files.createTempDirectory(target.getParent(),".tuink-create-");GitNativeCheckout.recovery(owned);
        Path repository=owned.resolve("repository");
        Files.writeString(owned.resolve("destination.txt"),target.toUri().toString()+"\n");GitChangeJournal.forceFile(owned.resolve("destination.txt"));GitChangeJournal.forceDirectory(owned);GitChangeJournal.forceDirectory(owned.getParent());
        monitor.phase(RepositoryOperation.Phase.RUNNING);
        try(var secrets=new GitNetworkSecrets();var auth=new GitAskpass.Session(authentication,secrets,cancelled,owned)){
            GitProcess.Output output;
            if(creation.kind()==CreationKind.CLONE){secrets.url(creation.url());var args=new ArrayList<String>(List.of("clone","--progress","--no-recurse-submodules"));if(!creation.branch().isEmpty())args.addAll(List.of("--branch",creation.branch()));args.addAll(List.of("--",creation.url(),repository.toString()));output=process.ownedNetwork(cloneDirectory,args,deadline,cancelled,monitor,secrets,auth);}
            else {Files.createDirectory(repository);output=process.ownedWrite(repository,List.of("init","--initial-branch="+creation.branch(),"--",repository.toString()),new byte[0],null,deadline,cancelled,monitor);}
            String token="";
            if(output.exitCode()==0) {
                var destination=creation.kind()==CreationKind.CLONE||!existed?GitOwnedDirectory.reserve(target,existed):GitOwnedDirectory.existingForInit(target);
                token="owned-directory:"+creationFingerprint(creation,repository,destination.rootAttributes(repository));
                var read=new GitReadContext(process,deadline-System.nanoTime(),creation.location(),cancelled);
                monitor.phase(RepositoryOperation.Phase.PUBLISHING);GitOwnedDirectory.publish(repository,destination,read);GitOwnedDirectory.refreshIndex(process,target,deadline,cancelled);
            }
            monitor.phase(RepositoryOperation.Phase.RECONCILING);var result=check(creation,token,authentication);return new RepositoryWrite.Result(result.outcome(),result.snapshot(),token,(output.exitCode()==0?result.message():error(output,secrets)+" · "+result.message())+" · Recovery: "+owned.toUri(),result.objectId(),cancelled.getAsBoolean(),output.exitCode()==0&&result.succeeded(),List.of());
        }finally{monitor.phase(RepositoryOperation.Phase.FINISHED);}
    }
}
