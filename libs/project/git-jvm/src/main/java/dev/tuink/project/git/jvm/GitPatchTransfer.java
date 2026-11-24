package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryPatchTransfer.*;
import dev.tuink.editor.diff.TextComparison;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Exact native patch bytes; preview application happens only in an owned temporary repository. */
final class GitPatchTransfer extends GitLocalOperation<Plan> {
    static final int BYTES=16*1024*1024,FILES=200,ROWS=40000,CHARACTERS=4*1024*1024;
    private record Change(GitPath before,GitPath after,String oldObject,String oldMode,String newMode) {}
    private record Part(byte[] patch,List<Change> changes,List<String> messages) {}
    private record Data(String mode,byte[] bytes) {boolean absent(){return bytes==null;}}
    record Pending(String version,List<GitPath> paths) {}
    GitPatchTransfer(GitCliRepositoryService service,GitProcess process,long timeout,long writeTimeout){super(service,process,timeout,writeTimeout);}
    private static boolean export(Spec s){return s.action()==Action.EXPORT_DIFF||s.action()==Action.EXPORT_COMMITS;}
    private static boolean series(Spec s){return s.action()==Action.EXPORT_COMMITS||s.action()==Action.APPLY_SERIES;}
    private byte[] raw(GitReadContext read,List<String> args,boolean diffExit)throws IOException,InterruptedException {
        var bytes=new ByteArrayOutputStream();var result=process.runTo(read.root(),args,System.nanoTime()+timeout,read.cancelled,bytes,BYTES);
        if(result.exitCode()!=0&&(!diffExit||result.exitCode()!=1))throw GitReadContext.invalid("Cannot export native Git patch: "+GitReadContext.utf8(result.stderr()));return bytes.toByteArray();
    }
    private byte[] diff(Spec s,GitReadContext read,String before,String after)throws IOException,InterruptedException {
        var args=new ArrayList<>(List.of("--literal-pathspecs","-c","diff.autoRefreshIndex=false","diff","--binary","--full-index","--no-ext-diff","--no-textconv","--no-color","--src-prefix=a/","--dst-prefix=b/","--no-relative"));
        boolean untracked=s.path()!=null&&s.scope()==Scope.WORKING&&s.before().isBlank()&&read.run(true,"--literal-pathspecs","ls-files","--error-unmatch","--",s.path().utf8().orElseThrow()).exitCode()!=0;
        if(untracked){path(read,s.path());args.addAll(List.of("--no-index","--","/dev/null",s.path().utf8().orElseThrow()));return raw(read,args,true);}
        if(!s.before().isBlank()){args.add(before);args.add(after);}else if(s.scope()==Scope.INDEX)args.add("--cached");else if(s.scope()==Scope.BOTH){if(s.context().head().objectId().isEmpty())throw GitReadContext.invalid("Use Index export before the first commit");args.add(s.context().head().objectId());}
        args.add("--");if(s.path()!=null)args.add(s.path().utf8().orElseThrow(()->GitReadContext.invalid("Patch export needs representable file names")));return raw(read,args,false);
    }
    private byte[] commits(GitReadContext read,String before,String after)throws IOException,InterruptedException {
        String range=before.isBlank()?after:before+".."+after;
        if(!before.isBlank()&&read.run(true,"merge-base","--is-ancestor",before,after).exitCode()!=0)throw GitReadContext.invalid("Choose an ancestor as the exclusive start of the commit series");
        var ids=GitReadContext.utf8(read.query(true,"rev-list","--reverse","--topo-order","--max-count=201",range,"--")).lines().toList();
        if(ids.isEmpty()||ids.size()>200)throw GitReadContext.invalid("Export supports 1–200 commits");
        if(!GitReadContext.utf8(read.query(true,"rev-list","--min-parents=2",range,"--")).isBlank())throw GitReadContext.invalid("Mail patch export requires a linear series without merge commits");
        for(String id:ids)if(read.run(true,"diff-tree","-r","--root","--quiet",id,"--").exitCode()==0)throw GitReadContext.invalid("Empty commits need external Git; they are not silently omitted from the exported series");
        var args=new ArrayList<>(List.of("format-patch","--stdout","--binary","--full-index","--no-cover-letter","--no-signature","--no-numbered","--no-thread","--subject-prefix=PATCH","--encoding=UTF-8","--no-stat","--no-ext-diff","--no-textconv","--no-color","--src-prefix=a/","--dst-prefix=b/"));
        if(before.isBlank())args.add("--root");args.add(range);args.add("--");return raw(read,args,false);
    }
    private List<GitPath> paths(GitReadContext read,byte[] patch,boolean reverse)throws IOException,InterruptedException {
        var args=new ArrayList<>(List.of("apply","--numstat","-z"));if(reverse)args.add("--reverse");args.add("-");
        var output=process.readInput(read.root(),args,patch,System.nanoTime()+timeout,read.cancelled);if(output.exitCode()!=0)throw GitReadContext.invalid("Invalid patch: "+GitReadContext.utf8(output.stderr()));var result=new ArrayList<GitPath>();
        byte[] bytes=output.stdout();int start=0;
        for(int end=0;end<bytes.length;end++)if(bytes[end]==0){
            int tab=start;while(tab<end&&bytes[tab]!='\t')tab++;tab++;while(tab<end&&bytes[tab]!='\t')tab++;
            if(tab>=end)throw GitReadContext.invalid("Invalid patch file record");
            var p=new GitPath(Arrays.copyOfRange(bytes,tab+1,end));
            p.utf8().orElseThrow(()->GitReadContext.invalid("Patch preview requires UTF-8 file names; use external Git for raw names"));
            path(read,p);result.add(p);start=end+1;
        }
        if(start!=bytes.length)throw GitReadContext.invalid("Incomplete patch file record");
        return result;
    }
    private Part part(GitReadContext read,byte[] patch,List<String> messages)throws IOException,InterruptedException {
        var after=paths(read,patch,false);var before=paths(read,patch,true);Collections.reverse(before);if(after.size()!=before.size()||after.isEmpty())throw GitReadContext.invalid("Patch has no ordinary file changes");
        String text=new String(patch,StandardCharsets.UTF_8);if(Pattern.compile("(?m)^(?:(?:new file mode|deleted file mode|old mode|new mode) 160000|index [^\\n]+ 160000)$").matcher(text).find())throw GitReadContext.invalid("Submodule patch application needs external Git");
        var chunks=Pattern.compile("(?m)^diff --git ").split(text,-1);var changes=new ArrayList<Change>();var seen=new HashSet<GitPath>();
        for(int i=0;i<after.size();i++) {
            GitPath a=before.get(i),b=after.get(i);if(seen.contains(a)||!a.equals(b)&&seen.contains(b))throw GitReadContext.invalid("Overlapping file changes need a single combined patch per path");seen.add(a);seen.add(b);
            String old="",oldMode="",newMode="";if(chunks.length==after.size()+1){String chunk=chunks[i+1];var index=Pattern.compile("(?m)^index ([0-9a-f]{7,64})\\.\\.[0-9a-f]{7,64}(?: ([0-7]{6}))?$",Pattern.MULTILINE).matcher(chunk);if(index.find()){old=index.group(1);if(index.group(2)!=null)oldMode=newMode=index.group(2);}
                var mode=Pattern.compile("(?m)^(new file mode|deleted file mode|old mode|new mode) ([0-7]{6})$").matcher(chunk);while(mode.find())switch(mode.group(1)){case "new file mode"->{oldMode="000000";newMode=mode.group(2);}case "deleted file mode"->{oldMode=mode.group(2);newMode="000000";}case "old mode"->oldMode=mode.group(2);case "new mode"->newMode=mode.group(2);default->{}}
            }
            changes.add(new Change(a,b,old,oldMode,newMode));
        }
        return new Part(patch,List.copyOf(changes),List.copyOf(messages));
    }
    private List<Part> mailbox(GitReadContext read,byte[] payload)throws IOException,InterruptedException {
        Path temp=Files.createTempDirectory("tuink-mail-preview-");try {
            Path source=temp.resolve("series.mbox"),split=Files.createDirectory(temp.resolve("parts"));Files.write(source,payload);
            var output=process.run(read.root(),List.of("mailsplit","--keep-cr","-o"+split,"--",source.toString()),System.nanoTime()+timeout,read.cancelled);
            if(output.exitCode()!=0)throw GitReadContext.invalid("Choose a valid mbox commit series");List<Path> files;try(var stream=Files.list(split)){files=stream.sorted().toList();}
            if(files.isEmpty()||files.size()>200)throw GitReadContext.invalid("Mailbox supports 1–200 commit messages");var result=new ArrayList<Part>();int messages=0;
            for(Path mail:files){read.check();Path body=temp.resolve("message"),patch=temp.resolve("patch");
                var info=process.readInput(read.root(),List.of("-c","i18n.commitEncoding=UTF-8","mailinfo","-u","--no-scissors",body.toString(),patch.toString()),fileBytes(mail,BYTES),System.nanoTime()+timeout,read.cancelled);
                if(info.exitCode()!=0)throw GitReadContext.invalid("Cannot decode a commit message in this mailbox");byte[] bytes=fileBytes(body,65536);messages+=bytes.length;if(messages>CHARACTERS)throw GitReadContext.invalid("Mailbox message preview exceeds 4 MiB");
                var lines=new ArrayList<>(GitReadContext.utf8(info.stdout()).lines().toList());lines.addAll(GitReadContext.utf8(bytes).lines().toList());result.add(part(read,fileBytes(patch,BYTES),lines));
            }return List.copyOf(result);
        }finally{remove(temp);}
    }
    /** Native AM persists its remaining messages; review them again after a restart. */
    Pending pending(GitReadContext read)throws IOException,InterruptedException {
        var metadata=GitMerge.metadata(read);int next,last;
        try{next=Integer.parseInt(metadata.getOrDefault("rebase-apply/next","0").strip());last=Integer.parseInt(metadata.getOrDefault("rebase-apply/last","0").strip());}
        catch(NumberFormatException invalid){throw GitReadContext.invalid("Cannot read the remaining AM message range");}
        if(next<1||last<next||last-next>=200)throw GitReadContext.invalid("Review of the remaining AM series supports 1–200 messages");
        var payload=new ByteArrayOutputStream();var versions=new StringBuilder();
        for(int i=next;i<=last;i++){read.check();byte[] mail=fileBytes(read.gitDirectory().resolve("rebase-apply").resolve(String.format(Locale.ROOT,"%04d",i)),BYTES);if(payload.size()+mail.length+1>BYTES)throw GitReadContext.invalid("Remaining AM messages exceed 16 MiB");versions.append(i).append(':').append(hash(mail)).append('\n');payload.writeBytes(mail);payload.write('\n');}
        versions.append(fileVersion(read.gitDirectory().resolve("rebase-apply/patch"),BYTES));var paths=new LinkedHashSet<GitPath>();
        for(var part:mailbox(read,payload.toByteArray()))for(var change:part.changes()){paths.add(change.before());paths.add(change.after());}
        if(paths.size()>5000)throw GitReadContext.invalid("Remaining AM series exceeds 5000 affected paths");return new Pending(hash(versions.toString()),List.copyOf(paths));
    }
    private Map<GitPath,Data> index(GitReadContext read)throws IOException,InterruptedException {
        var result=new HashMap<GitPath,Data>();
        GitWorkingFiles.entries(read.query(true,"ls-files","--stage","-z"),true).forEach((path,entry)->
            result.put(path,new Data(entry.mode(),entry.object().getBytes(StandardCharsets.US_ASCII))));
        return result;
    }
    private Data blob(GitReadContext read,String object,String mode)throws IOException,InterruptedException {
        if(object.isBlank()||object.chars().allMatch(c->c=='0'))return new Data("",null);var resolved=read.run(true,"rev-parse","--verify","--end-of-options",object+"^{blob}");if(resolved.exitCode()!=0)throw GitReadContext.invalid("Patch base blob is unavailable");String id=GitReadContext.utf8(resolved.stdout()).strip();return new Data(mode.isBlank()?"100644":mode,read.object("blob",id,BYTES));
    }
    private Data indexData(GitReadContext read,Map<GitPath,Data> index,GitPath p)throws IOException,InterruptedException {var entry=index.get(p);return entry==null?new Data("",null):blob(read,new String(entry.bytes(),StandardCharsets.US_ASCII),entry.mode());}
    private Data treeData(GitReadContext read,String id,GitPath p)throws IOException,InterruptedException {
        if(id.isBlank())return new Data("",null);var rows=zeros(read.query(true,"--literal-pathspecs","ls-tree","-z",id,"--",p.utf8().orElseThrow()));if(rows.isEmpty())return new Data("",null);String row=rows.get(0);int at=row.indexOf('\t');String[] header=row.substring(0,at).split(" ");return blob(read,header[2],header[0]);
    }
    private Map<GitPath,Data> disk(GitReadContext read,Collection<GitPath> names)throws IOException,InterruptedException {
        var result=new LinkedHashMap<GitPath,Data>();
        try(var capture=new GitWorkingFiles.Snapshot(read)) {
            var entries=capture.capture(names,BYTES,2L*BYTES);
            for(var name:names){var entry=entries.get(name);result.put(name,entry==null?new Data("",null):new Data(entry.mode(),capture.raw(name,entry,BYTES)));}
        }
        return result;
    }
    private void put(Path temp,GitPath name,Data data,GitReadContext read)throws IOException,InterruptedException {
        if(data.absent())return;Path file=temp.resolve(name.utf8().orElseThrow()).normalize();if(!file.startsWith(temp)||file.equals(temp))throw GitReadContext.invalid("Unsafe preview path");Files.createDirectories(file.getParent());
        if(data.mode().equals("120000")) {
            String object=GitReadContext.utf8(previewCommand(temp,read,data.bytes(),"hash-object","-w","--stdin","--no-filters").stdout()).strip();
            if(!object.matches("[0-9a-f]{40}|[0-9a-f]{64}"))throw GitReadContext.invalid("Invalid preview symlink object");
            var input=new ByteArrayOutputStream();input.writeBytes(("120000 "+object+"\t").getBytes(StandardCharsets.US_ASCII));input.writeBytes(name.bytes());input.write(0);
            previewCommand(temp,read,input.toByteArray(),"update-index","-z","--index-info");
            previewCommand(temp,read,GitWorkingFiles.paths(List.of(name)),"checkout-index","--force","-z","--stdin");
        }else if(data.mode().equals("100644")||data.mode().equals("100755")){Files.write(file,data.bytes(),StandardOpenOption.CREATE_NEW);if(data.mode().equals("100755"))try{var permissions=Files.getPosixFilePermissions(file);permissions.add(PosixFilePermission.OWNER_EXECUTE);Files.setPosixFilePermissions(file,permissions);}catch(UnsupportedOperationException unavailable){throw GitReadContext.invalid("Executable mode preview is unavailable on this filesystem");}}
        else throw GitReadContext.invalid("Non-regular patch entry needs external Git");
    }
    private GitProcess.Output previewCommand(Path temp,GitReadContext read,byte[] input,String...arguments)throws IOException,InterruptedException {
        var args=new ArrayList<>(List.of("--literal-pathspecs","-c","core.hooksPath="+temp.resolve("no-hooks"),"-c","core.symlinks=true","-c","core.filemode=true"));args.addAll(List.of(arguments));
        var result=process.readInput(temp,args,input,System.nanoTime()+timeout,read.cancelled);
        if(result.exitCode()!=0)throw GitReadContext.invalid("Cannot construct a byte-preserving patch preview: "+GitReadContext.utf8(result.stderr()));return result;
    }
    private List<FileDiff> preview(Spec spec,GitReadContext read,List<Part> parts,String beforeId)throws IOException,InterruptedException {
        Path temp=Files.createTempDirectory("tuink-patch-preview-");try {
            String format=GitReadContext.utf8(read.query(true,"rev-parse","--show-object-format")).strip();if(!Set.of("sha1","sha256").contains(format))throw GitReadContext.invalid("Unsupported preview object format");
            var init=process.run(temp,List.of("init","--template=","--initial-branch=tuink-preview","--object-format="+format),System.nanoTime()+timeout,read.cancelled);if(init.exitCode()!=0)throw GitReadContext.invalid("Cannot initialize isolated patch preview");
            previewCommand(temp,read,new byte[0],"config","--local","core.symlinks","true");
            previewCommand(temp,read,new byte[0],"config","--local","core.filemode","true");
            var temporaryRead=new GitReadContext(process,timeout,new RepositorySnapshot.Location(temp.toUri().toString(),temp.resolve(".git").toUri().toString(),temp.resolve(".git").toUri().toString()),read.cancelled);
            var index=index(read);var before=new LinkedHashMap<GitPath,Data>();var touched=new LinkedHashSet<GitPath>();int bytes=0;
            Map<GitPath,Data> saved=!series(spec)&&!export(spec)&&spec.scope()==Scope.WORKING
                ?disk(read,parts.stream().flatMap(part->part.changes().stream()).map(Change::before).distinct().toList()):Map.of();
            for(var part:parts){for(var c:part.changes()) {
                for(var p:List.of(c.before(),c.after())){touched.add(p);if(touched.size()>(series(spec)?FILES:2*FILES))throw GitReadContext.invalid("Patch preview supports at most 200 files");}
                if(!before.containsKey(c.before())) {
                    Data data;
                    if(!series(spec)&&!export(spec))data=spec.scope()==Scope.WORKING?saved.get(c.before()):indexData(read,index,c.before());
                    else if(c.oldMode().equals("000000")||!c.oldObject().isBlank()&&c.oldObject().chars().allMatch(ch->ch=='0'))data=new Data("",null);
                    else if(spec.action()==Action.EXPORT_DIFF&&!spec.before().isBlank()||spec.action()==Action.EXPORT_DIFF&&spec.scope()!=Scope.WORKING)data=treeData(read,beforeId,c.before());
                    else if(!c.oldObject().isBlank()){try{data=blob(read,c.oldObject(),c.oldMode());}catch(IOException unavailable){data=indexData(read,index,c.before());}}
                    else data=indexData(read,index,c.before());
                    before.put(c.before(),data);if(data.bytes()!=null)bytes+=data.bytes().length;if(bytes>BYTES)throw GitReadContext.invalid("Patch preview input exceeds 16 MiB");put(temp,c.before(),data,read);
                }
                if(!c.after().equals(c.before())&&!before.containsKey(c.after()))before.put(c.after(),new Data("",null));
            }
                var applied=process.readInput(temp,List.of("-c","core.worktree="+temp,"-c","core.autocrlf=false","apply","--whitespace=nowarn","-"),part.patch(),System.nanoTime()+timeout,read.cancelled);
                if(applied.exitCode()!=0)throw GitReadContext.invalid("Cannot construct exact patch preview; fetch its base objects or split the series: "+GitReadContext.utf8(applied.stderr()));
            }
            var output=disk(temporaryRead,touched);
            var comparisons=new ArrayList<Change>();if(series(spec))for(var p:touched)comparisons.add(new Change(p,p,"","",""));else comparisons.addAll(parts.get(0).changes());
            if(comparisons.size()>FILES)throw GitReadContext.invalid("Patch preview supports at most 200 files");var diffs=new ArrayList<FileDiff>();int rows=0,characters=0;
            for(var change:comparisons){read.check();var p=change.after();Data left=before.getOrDefault(change.before(),new Data("",null)),right=output.get(p);if(right.bytes()!=null)bytes+=right.bytes().length;if(bytes>2*BYTES)throw GitReadContext.invalid("Patch preview output exceeds 16 MiB");if(series(spec)&&left.absent()&&right.absent())continue;
                String a="Before: "+change.before().label()+" ["+left.mode()+"]",b="After: "+p.label()+" ["+right.mode()+"]";TextComparison text;
                var oldLines=left.absent()?List.<String>of():GitComparison.lines(left.bytes());var newLines=right.absent()?List.<String>of():GitComparison.lines(right.bytes());
                if(left.mode().equals("120000")||right.mode().equals("120000")||oldLines==null||newLines==null)text=new TextComparison(List.of(new TextComparison.Row('h',-1,-1,-1,"--- "+a),new TextComparison.Row('h',-1,-1,-1,"+++ "+b),new TextComparison.Row('h',-1,-1,-1,"Binary, symlink or non-UTF-8 content · native patch bytes are retained")),List.of(),false,"Text preview unavailable");
                else text=UnifiedComparison.render(a,b,oldLines,newLines,read.cancelled);
                rows+=text.rows().size();for(var row:text.rows())characters+=row.text().length();if(rows>ROWS||characters>CHARACTERS)throw GitReadContext.invalid("Patch text preview exceeds 40000 rows or 4 MiB");
                char marker=left.absent()?'A':right.absent()?'D':!change.before().equals(p)?'R':'M';diffs.add(new FileDiff(spec.context().location(),p,change.before().equals(p)?null:change.before(),marker,"Patch preview",text.rows(),text.hunks(),text.detailLimited(),text.notice()));
            }return List.copyOf(diffs);
        }finally{remove(temp);}
    }
    private static void remove(Path path)throws IOException {if(!Files.exists(path,LinkOption.NOFOLLOW_LINKS))return;try(var walk=Files.walk(path)){for(Path p:walk.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
    private void destination(Spec spec,GitReadContext read)throws IOException {
        Path output=external(spec.file());if(Files.exists(output,LinkOption.NOFOLLOW_LINKS))throw GitReadContext.invalid("Export uses a new file; choose an unused destination");
        Path parent=output.getParent();if(!Files.isDirectory(parent,LinkOption.NOFOLLOW_LINKS)||!parent.toRealPath().equals(parent))throw GitReadContext.invalid("Choose an existing physical export folder");
        if(output.startsWith(read.gitDirectory())||output.startsWith(Path.of(URI.create(read.location().commonDirectory()))))throw GitReadContext.invalid("Cannot export into Git administration files");
    }
    private List<String> applyArgs(Spec spec,boolean check,boolean reverse){var args=new ArrayList<>(List.of("apply","--whitespace=nowarn"));if(spec.scope()==Scope.INDEX)args.add("--cached");else if(spec.scope()==Scope.BOTH)args.add("--index");if(check)args.add("--check");if(reverse)args.add("--reverse");args.add("-");return args;}
    Plan prepare(Spec spec,BooleanSupplier stop)throws IOException,InterruptedException {
        if(!export(spec)){var admission=read(spec.context().location(),stop);GitChangeSandbox.attributes(admission,GitChangeState.Index.capture(admission).paths());}
        var before=state(spec.context(),stop);var read=read(spec.context().location(),stop);if(!export(spec)&&before.active())throw GitReadContext.invalid("Finish the active Git operation before importing patches");
        if(spec.action()==Action.APPLY_SERIES&&before.snapshot().head().objectId().isBlank())throw GitReadContext.invalid("Commit series import requires an existing initial commit; use external Git for root mailboxes into an unborn branch");
        if(spec.action()==Action.APPLY_SERIES&&before.snapshot().entries().stream().anyMatch(e->!e.untracked()))throw GitReadContext.invalid("Commit or stash saved tracked changes before applying a commit series");
        Path file=external(spec.file());String beforeId="",afterId="";byte[] payload;RepositoryLocal.Lease lease=null;
        if(export(spec)) {
            destination(spec,read);var inputs=new LinkedHashSet<GitPath>();for(var e:before.snapshot().entries()){inputs.add(e.path());if(e.originalPath()!=null)inputs.add(e.originalPath());}if(spec.path()!=null)inputs.add(spec.path());lease=lease(before,List.copyOf(inputs),stop);
            if(spec.action()==Action.EXPORT_COMMITS){beforeId=spec.before().isBlank()?"":resolve(read,spec.before());afterId=resolve(read,spec.after().isBlank()?"HEAD":spec.after());payload=commits(read,beforeId,afterId);}
            else {if(!spec.before().isBlank()){beforeId=resolve(read,spec.before());afterId=resolve(read,spec.after());}else if(spec.scope()!=Scope.WORKING)beforeId=before.snapshot().head().objectId();payload=diff(spec,read,beforeId,afterId);}
        }else payload=fileBytes(file,BYTES);
        if(payload.length==0||payload.length>BYTES)throw GitReadContext.invalid("Choose a nonempty patch within 16 MiB");String version=export(spec)?"absent":hash(payload);
        var parts=series(spec)?mailbox(read,payload):List.of(part(read,payload,List.of()));var paths=new LinkedHashSet<GitPath>();for(var part:parts)for(var c:part.changes()){paths.add(c.before());paths.add(c.after());}
        if(paths.size()>5000)throw GitReadContext.invalid("Patch affects more than 5000 paths");
        if(spec.action()==Action.APPLY_SERIES)protectCheckout(read,List.copyOf(paths));if(lease==null)lease=lease(before,List.copyOf(paths),stop);
        GitPreparedChange prepared=null;
        try {
            List<FileDiff> files;
            if(spec.action()==Action.IMPORT_PATCH){
                var observed=new LinkedHashSet<>(paths);for(var entry:before.snapshot().entries()){observed.add(entry.path());if(entry.originalPath()!=null)observed.add(entry.originalPath());}
                prepared=GitPreparedChange.prepare(process,read,paths,observed,timeout,sandbox->{
                    var applied=sandbox.run(payload,applyArgs(spec,false,false).toArray(String[]::new));
                    GitChangeSandbox.require(applied,"Patch is not applicable to "+spec.scope());
                    return new GitPreparedChange.Candidate("",false,spec.scope()==Scope.WORKING);
                });
                files=preparedPreview(spec,read,parts.getFirst(),prepared);
            }else files=preview(spec,read,parts,beforeId);
            current(lease,stop);if(!fileVersion(file,BYTES).equals(version))throw GitReadContext.changed("Patch file changed during Review");
            var details=new ArrayList<String>();details.add("File: "+file);details.add("Bytes: "+payload.length+" · SHA256 "+hash(payload));details.add(export(spec)?"Create this exact raw patch/mailbox file; preserve repository files and index":"Destination: "+spec.scope());details.add("Paths: "+paths.size());
            if(series(spec)){details.add("Commit messages: "+parts.size());for(int i=0;i<parts.size();i++){details.add("Message "+(i+1));details.addAll(parts.get(i).messages());}}
            return new Plan(spec,lease,payload,version,beforeId,afterId,version,series(spec)?parts.size():0,files,details,prepared);
        }catch(IOException|InterruptedException|RuntimeException failure){if(prepared!=null)prepared.close();throw failure;}
    }
    private List<FileDiff> preparedPreview(Spec spec,GitReadContext read,Part part,GitPreparedChange prepared)throws IOException,InterruptedException {
        var output=new ArrayList<FileDiff>();int rows=0,characters=0;
        for(var change:part.changes()){
            Data left,right;
            if(spec.scope()==Scope.INDEX){
                var old=prepared.before.index().entries().get(new GitChangeState.IndexKey(change.before(),0));
                var next=prepared.expected.index().entries().get(new GitChangeState.IndexKey(change.after(),0));
                left=old==null?new Data("",null):blob(read,old.object().value(),old.mode());
                var isolated=new GitReadContext(process.isolated(Path.of(URI.create(read.location().commonDirectory())).resolve("objects")),timeout,
                    new RepositorySnapshot.Location(prepared.objects.getParent().getParent().toUri().toString(),prepared.objects.getParent().toUri().toString(),prepared.objects.getParent().toUri().toString()),read.cancelled);
                right=next==null?new Data("",null):blob(isolated,next.object().value(),next.mode());
            }else {left=preparedFile(prepared.originalFiles,change.before());right=preparedFile(prepared.resultFiles,change.after());}
            var oldLines=left.absent()?List.<String>of():GitComparison.lines(left.bytes());var newLines=right.absent()?List.<String>of():GitComparison.lines(right.bytes());
            TextComparison text;
            if(left.mode().equals("120000")||right.mode().equals("120000")||oldLines==null||newLines==null)text=new TextComparison(List.of(new TextComparison.Row('h',-1,-1,-1,"Binary, symlink or non-UTF-8 content · exact prepared bytes retained")),List.of(),false,"Text preview unavailable");
            else text=UnifiedComparison.render("Before: "+change.before().label()+" ["+left.mode()+"]","After: "+change.after().label()+" ["+right.mode()+"]",oldLines,newLines,read.cancelled);
            rows+=text.rows().size();for(var row:text.rows())characters+=row.text().length();
            if(rows>ROWS||characters>CHARACTERS||output.size()>=FILES)throw GitReadContext.invalid("Patch text preview exceeds its review limit");
            output.add(new FileDiff(spec.context().location(),change.after(),change.before().equals(change.after())?null:change.before(),left.absent()?'A':right.absent()?'D':!change.before().equals(change.after())?'R':'M',"Patch preview",text.rows(),text.hunks(),text.detailLimited(),text.notice()));
        }
        return List.copyOf(output);
    }
    private Data preparedFile(GitChangeState.FilesState files,GitPath path)throws IOException {
        var file=files.entries().get(path);
        // A directory is absent from this file's comparison; its descendants have separate records.
        if(file==null||file.identity().kind()==GitChangeState.Kind.ABSENT||file.identity().kind()==GitChangeState.Kind.DIRECTORY)return new Data("",null);
        if(file.identity().kind()==GitChangeState.Kind.LINK)return new Data("120000",new byte[0]);
        if(file.identity().kind()!=GitChangeState.Kind.FILE)throw GitReadContext.invalid("Patch preview requires ordinary files");
        return new Data(file.identity().executable()?"100755":"100644",fileBytes(file.artifact(),BYTES));
    }

    @Override void validate(Plan plan,GitReadContext read,BooleanSupplier stop)throws IOException,InterruptedException {
        if(!fileVersion(external(plan.spec().file()),BYTES).equals(plan.fileVersion()))throw GitReadContext.changed("Patch input/output changed; Review again");
        if(plan.export()) {
            destination(plan.spec(),read);if(!plan.spec().before().isBlank()&&!resolve(read,plan.spec().before()).equals(plan.beforeId()))throw GitReadContext.changed("Export start moved; Review again");
            if(!plan.afterId().isBlank()&&!resolve(read,plan.spec().after().isBlank()?"HEAD":plan.spec().after()).equals(plan.afterId()))throw GitReadContext.changed("Export end moved; Review again");
        }else if(plan.spec().action()==Action.IMPORT_PATCH){if(!(plan.preparation() instanceof GitPreparedChange prepared))throw GitReadContext.changed("Review the patch again to prepare its result");prepared.validate(read);}else protectCheckout(read,plan.lease().paths());
    }
    @Override GitProcess.Output execute(Plan plan,GitReadContext read,long deadline,BooleanSupplier stop,RepositoryOperation.Monitor monitor)throws IOException,InterruptedException {
        if(plan.export()) {Path target=external(plan.spec().file()),temp=Files.createTempFile(target.getParent(),".tuink-patch-",".tmp");try {try(var output=Files.newOutputStream(temp)){byte[] bytes=plan.payload();for(int at=0;at<bytes.length;at+=32768){if(stop.getAsBoolean())throw new InterruptedException("Export stopped");output.write(bytes,at,Math.min(32768,bytes.length-at));}}if(stop.getAsBoolean())throw new InterruptedException("Export stopped");Files.createLink(target,temp);}finally{Files.deleteIfExists(temp);}return new GitProcess.Output(0,new byte[0],new byte[0]);}
        if(plan.spec().action()==Action.IMPORT_PATCH){
            if(!(plan.preparation() instanceof GitPreparedChange prepared))throw GitReadContext.changed("Review the patch again");
            var context=new GitReadContext(process,deadline-System.nanoTime(),read.location(),stop);
            var execution=new GitChangeExecutor(process,context,deadline,stop,monitor).publish(prepared,plan.label(),"",()->{current(plan.lease(),stop);validate(plan,context,stop);},()->{});
            return new GitProcess.Output(execution.verified()!=null?0:1,new byte[0],execution.message().getBytes(StandardCharsets.UTF_8));
        }
        return process.checkout(read,plan.lease().paths(),()->{current(plan.lease(),stop);validate(plan,read,stop);},List.of("-c","core.editor=true","-c","submodule.recurse=false","am","--3way","--keep-cr","--no-scissors","--whitespace=nowarn"),plan.payload(),deadline,stop,monitor);
    }
    @Override String domain(Plan plan,GitReadContext read)throws IOException {return fileVersion(external(plan.spec().file()),BYTES);}
    @Override boolean expected(Plan plan,Observed after)throws IOException,InterruptedException {
        var spec=plan.spec();var old=plan.lease().before();if(plan.export())return after.state().version().equals(old.version())&&after.working().equals(plan.lease().workingVersion())&&after.refs().equals(plan.lease().refs())&&after.domain().equals(hash(plan.payload()));
        var refs=new TreeMap<>(after.refs());var previous=new TreeMap<>(plan.lease().refs());
        if(spec.action()==Action.APPLY_SERIES) {
            if(after.state().snapshot().head().kind()!=plan.head().kind()||plan.head().kind()==RepositorySnapshot.HeadKind.BRANCH&&!after.state().snapshot().head().name().equals(plan.head().name()))return false;
            if(plan.head().kind()==RepositorySnapshot.HeadKind.BRANCH){String ref="refs/heads/"+plan.head().name();refs.remove(ref);previous.remove(ref);}if(!refs.equals(previous)||after.state().active()||after.state().snapshot().entries().stream().anyMatch(e->!e.untracked()))return false;
            var read=read(plan.location(),()->false);String count=GitReadContext.utf8(read.query(true,"rev-list","--first-parent","--count",plan.head().objectId()+".."+after.state().snapshot().head().objectId())).strip();
            return count.equals(Integer.toString(plan.commitCount()))&&read.run(true,"merge-base","--is-ancestor",plan.head().objectId(),after.state().snapshot().head().objectId()).exitCode()==0;
        }
        return plan.preparation() instanceof GitPreparedChange prepared&&prepared.currentResult(read(plan.location(),()->false));
    }
    @Override String description(Plan plan,Observed after){return plan.label()+" · "+(after.state().kind()==RepositoryMerge.Kind.AM?"Paused mail series · resolve conflicts, then Continue / Skip / Abort":plan.export()?"Raw bytes @"+after.domain():"HEAD @"+after.state().snapshot().head().objectId());}
}
