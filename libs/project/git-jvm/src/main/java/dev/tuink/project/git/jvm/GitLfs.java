package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryLfs.*;
import com.github.openjson.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** The installed extension owns pointer parsing, object transfer and checkout. */
final class GitLfs extends GitLocalOperation<Plan> {
    private final RepositoryNetwork.Authentication authentication;
    GitLfs(GitCliRepositoryService service,GitProcess process,long timeout,long writeTimeout,RepositoryNetwork.Authentication authentication){super(service,process,timeout,writeTimeout);this.authentication=authentication;}
    Catalog catalog(RepositoryBranches.Request context,BooleanSupplier stop)throws IOException,InterruptedException {
        var read=read(context.location(),stop);read.verify(context.head());var version=read.run(true,"lfs","version");
        if(version.exitCode()!=0)return new Catalog(context,false,"",List.of(),List.of(),"missing","Git LFS is not installed · install git-lfs to use these operations");
        String config=config(read),index=GitCommit.manifest(read);var output=read.run(true,"lfs","ls-files","--json");
        if(output.exitCode()!=0)throw GitReadContext.invalid("Cannot list LFS objects: "+GitNetworkSecrets.display(GitReadContext.utf8(output.stderr())));
        var entries=new ArrayList<Entry>();
        try {
            var object=new JSONObject(GitReadContext.utf8(output.stdout()));var array=object.optJSONArray("files");
            if(array==null){if(!object.has("files")||!object.isNull("files"))throw GitReadContext.invalid("Invalid LFS file list");array=new com.github.openjson.JSONArray();}
            if(array.length()>5000)throw GitReadContext.invalid("LFS list exceeds 5000 files");
            for(int i=0;i<array.length();i++) {
                var file=array.getJSONObject(i);String oid=file.getString("oid");if(!oid.matches("[0-9a-f]{64}"))throw GitReadContext.invalid("Unsupported LFS object identity");
                var path=new GitPath(file.getString("name").getBytes(StandardCharsets.UTF_8));path(read,path);
                entries.add(new Entry(path,oid,file.getLong("size"),file.optBoolean("checkout",false),file.optBoolean("downloaded",false)));
            }
        }catch(com.github.openjson.JSONException malformed){throw GitReadContext.invalid("The installed Git LFS does not provide a supported JSON file list");}
        var patterns=read.run(true,"lfs","track");if(patterns.exitCode()!=0)throw GitReadContext.invalid("Cannot list LFS tracking patterns");
        String attributes=fileVersion(read.root().resolve(".gitattributes"),1024*1024);
        read.verify(context.head());if(!config.equals(config(read))||!index.equals(GitCommit.manifest(read)))throw GitReadContext.changed("LFS context changed; Refresh");
        return new Catalog(context,true,GitReadContext.utf8(version.stdout()).strip(),entries,
            GitReadContext.utf8(patterns.stdout()).lines().toList(),hash(config+index+attributes+entries),"Pointer / checked-out content and local object availability are separate");
    }
    Plan prepare(Spec spec,BooleanSupplier stop)throws IOException,InterruptedException {
        var context=spec.catalog().context();var current=catalog(context,stop);if(!current.installed())throw GitReadContext.invalid(current.message());
        if(!current.stateVersion().equals(spec.catalog().stateVersion()))throw GitReadContext.changed("LFS files or configuration changed; Refresh");
        var before=state(context,stop);if(before.active())throw GitReadContext.invalid("Finish the current Git operation before LFS changes");
        String value=spec.value();if(value.isBlank()||value.length()>1024||value.startsWith("-")||value.codePoints().anyMatch(Character::isISOControl))throw GitReadContext.invalid("Enter one pattern or configured remote");
        var read=read(context.location(),stop);var paths=new ArrayList<GitPath>();
        if(spec.action()==Action.TRACK||spec.action()==Action.UNTRACK) {
            if(read.run(true,"config","--get","filter.lfs.clean").exitCode()!=0)throw GitReadContext.invalid("Configure Git LFS first (git lfs install --local), then Review tracking");
            var file=new GitPath(".gitattributes".getBytes(StandardCharsets.UTF_8));path(read,file);fileVersion(read.root().resolve(".gitattributes"),1024*1024);paths.add(file);
        } else {
            if(!RepositoryNetwork.validRemote(value)||read.run(true,"remote","get-url",value).exitCode()!=0)throw GitReadContext.invalid("Choose an existing remote");
            String url=GitReadContext.utf8(read.query(true,"remote","get-url",value)).strip();GitNetworkSecrets.validateUrl(url,false);
            if(spec.action()==Action.PULL) {
                for(var e:before.snapshot().entries())if(!e.untracked()&&!indexedPointer(read,e,current))throw GitReadContext.invalid("Commit or stash saved tracked changes before LFS Pull: "+e.path().label());
                // Native LFS never overwrites full/modified content. Only pointers/missing files can be replaced.
                for(var e:current.entries())if(!e.contentPresent())paths.add(e.path());
                for(var path:paths){Path file=path(read,path);if(Files.exists(file)&&Files.size(file)>4096)throw GitReadContext.invalid("An LFS pointer changed; Refresh before Pull");}
            }
        }
        var details=new ArrayList<String>();details.add(spec.action()+" · "+value);details.add(current.version());
        details.add(spec.action()==Action.TRACK||spec.action()==Action.UNTRACK?"Edit root .gitattributes · index is kept · existing history is not migrated":"Native transport · credential helper / SSH agent / authentication dialog");
        if(spec.action()==Action.PULL)details.add("Fetch and hydrate all indexed LFS files · existing full content is protected by native LFS");
        return new Plan(spec,lease(before,paths,stop),current.stateVersion(),details);
    }
    /** Git may report a raw pointer as modified against a cached full-file stat, despite identical staged bytes. */
    private boolean indexedPointer(GitReadContext read,RepositorySnapshot.Entry entry,Catalog catalog)throws IOException,InterruptedException {
        if(entry.conflict()||entry.index()!=RepositorySnapshot.Change.NONE||entry.workTree()!=RepositorySnapshot.Change.MODIFIED
                ||catalog.entries().stream().noneMatch(e->e.path().equals(entry.path())&&!e.contentPresent()))return false;
        Path file=path(read,entry.path());if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>4096)return false;
        var rows=zeros(read.query(true,"ls-files","--stage","-z","--",entry.path().utf8().orElseThrow()));if(rows.size()!=1)return false;
        int tab=rows.getFirst().indexOf('\t');if(tab<0)return false;var parts=rows.getFirst().substring(0,tab).split(" ");
        return parts.length==3&&parts[2].equals("0")&&Arrays.equals(fileBytes(file,4096),read.blob(parts[1]));
    }
    @Override void validate(Plan plan,GitReadContext read,BooleanSupplier stop)throws IOException,InterruptedException {
        if(!catalog(plan.spec().catalog().context(),stop).stateVersion().equals(plan.beforeDomain()))throw GitReadContext.changed("LFS state changed after Review");
    }
    @Override GitProcess.Output execute(Plan plan,GitReadContext read,long deadline,BooleanSupplier stop,RepositoryOperation.Monitor monitor)throws IOException,InterruptedException {
        var spec=plan.spec();
        if(spec.action()==Action.TRACK||spec.action()==Action.UNTRACK)
            return GitNativeCheckout.run(process,read,plan.lease().paths(),()->{current(plan.lease(),stop);validate(plan,read,stop);},true,"LFS tracking",deadline,stop,monitor,(work,index)->process.checkoutIndex(read,work,index,new byte[0],List.of("lfs",spec.action()==Action.TRACK?"track":"untrack","--",spec.value()),deadline,stop,monitor));
        try(var secrets=new GitNetworkSecrets();var auth=new GitAskpass.Session(authentication,secrets,stop,read.root())) {
            secrets.url(GitReadContext.utf8(read.query(true,"remote","get-url",spec.value())).strip());
            var urls=read.run(true,"config","--get-regexp","^(lfs\\..*url|remote\\..*lfsurl)$");if(urls.exitCode()==0)for(String line:GitReadContext.utf8(urls.stdout()).lines().toList()){int at=line.indexOf(' ');if(at>=0)secrets.url(line.substring(at+1));}
            var args=List.of("lfs",spec.action()==Action.FETCH?"fetch":"pull","--include=","--exclude=",spec.value());
            return GitSubmodules.safe(spec.action()==Action.FETCH?process.network(read.root(),args,deadline,stop,monitor,secrets,auth):process.networkCheckout(read,plan.lease().paths(),()->{current(plan.lease(),stop);validate(plan,read,stop);},false,args,deadline,stop,monitor,secrets,auth),secrets);
        }
    }
    @Override String domain(Plan plan,GitReadContext read)throws IOException,InterruptedException{return catalog(context(plan.location(),read.cancelled),read.cancelled).stateVersion();}
    /** Hydrated objects can exceed the text editor's 64 MiB input bound; hashing stays streaming. */
    @Override String workingVersion(GitReadContext read,List<GitPath> paths)throws IOException,InterruptedException {
        try {
            var digest=java.security.MessageDigest.getInstance("SHA-256");byte[] block=new byte[65536];
            for(var path:paths){read.check();digest.update(path.bytes());digest.update((byte)0);Path file=path(read,path);
                if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS)){digest.update((byte)0);continue;}
                if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))throw GitReadContext.invalid("LFS checkout target must be an ordinary file");
                digest.update((byte)1);try(var input=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){for(int count;(count=input.read(block))!=-1;){read.check();digest.update(block,0,count);}}digest.update((byte)0);
            }
            return HexFormat.of().formatHex(digest.digest());
        }catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
    @Override boolean expected(Plan plan,Observed now)throws IOException,InterruptedException {
        if(!now.refs().equals(plan.lease().refs())||!now.state().snapshot().head().equals(plan.head())||!now.state().indexManifest().equals(plan.lease().before().indexManifest()))return false;
        var read=read(plan.location(),()->false);var spec=plan.spec();var after=catalog(context(plan.location(),()->false),()->false);
        if(spec.action()==Action.TRACK||spec.action()==Action.UNTRACK) {
            String attributes=Files.exists(read.root().resolve(".gitattributes"))?new String(fileBytes(read.root().resolve(".gitattributes"),1024*1024),StandardCharsets.UTF_8):"";
            // Native track's dry-run is not proof; inspect the resulting rule and native listing.
            boolean present=after.patterns().stream().anyMatch(line->line.strip().startsWith(spec.value()+" ")||line.strip().equals(spec.value()));
            if(spec.action()==Action.TRACK)return present&&attributes.contains("filter=lfs");
            return !present;
        }
        if(spec.action()==Action.PULL)return after.entries().stream().allMatch(Entry::contentPresent);
        return now.working().equals(plan.lease().workingVersion())&&now.state().snapshot().entries().equals(plan.lease().before().snapshot().entries());
    }
}
