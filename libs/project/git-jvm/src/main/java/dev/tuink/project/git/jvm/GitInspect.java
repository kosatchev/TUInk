package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryInspect.*;
import dev.tuink.diff.jgit.JgitLineDiff;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;

/** Inspection operates on immutable objects and revalidates the selected ref leases. */
final class GitInspect {
    private final GitReadContext read;
    private final int limit;
    static final class BlameCache {volatile Base base;}
    private record Base(RepositorySnapshot.Location location,String head,GitPath path,String version,List<String> text,List<Line> authors) {}
    private final BlameCache cache;
    GitInspect(GitReadContext read,int limit){this(read,limit,null);}
    GitInspect(GitReadContext read,int limit,BlameCache cache){this.read=read;this.limit=limit;this.cache=cache;}
    void verify(RepositoryRefs.Target target) throws IOException,InterruptedException {
        read.verify(target.head());
        if(target.tag())read.verifyTag(target.ref(),target.objectId());
        else if(!target.ref().isEmpty())read.verifyRef(target.ref(),target.commitId());
        if(read.run(true,"cat-file","-e",target.commitId()+"^{commit}").exitCode()!=0)throw GitReadContext.invalid("Commit object is unavailable (shallow history or missing object)");
    }
    Details details(RepositoryRefs.Target target) throws IOException,InterruptedException {
        verify(target);
        byte[] raw=read.object("commit",target.commitId(),128*1024);
        String headers=new String(raw,StandardCharsets.UTF_8);int end=headers.indexOf("\n\n");
        if(end<0)throw GitReadContext.invalid("Invalid commit headers");
        String signature=headers.substring(0,end).contains("\ngpgsig ")?"Signature present · not verified":"Unsigned";
        byte[] bytes=read.query(true,"show","--no-patch","--no-show-signature","--no-notes","--no-decorate","--no-color","--encoding=UTF-8",
            "--format=format:%H%x00%T%x00%P%x00%an%x00%ae%x00%aI%x00%cn%x00%ce%x00%cI%x00%B",target.commitId(),"--");
        String text=new String(bytes,StandardCharsets.UTF_8);String[] f=text.split("\u0000",10);
        if(f.length!=10||!f[0].equals(target.commitId())||!f[1].matches("[0-9a-f]{40}|[0-9a-f]{64}")||f[9].indexOf('\0')>=0)throw GitReadContext.invalid("Invalid commit details");
        var refs=new ArrayList<String>();
        var cursor=new GitBranchRecords.Cursor(read.query(true,"for-each-ref","--count=513","--sort=refname","--format=%(refname)%00%(objectname)%00%(*objectname)%00","refs/heads/","refs/remotes/","refs/tags/"));
        int count=0;
        while(cursor.more()) {String ref=GitReadContext.utf8(cursor.field()),object=GitBranchRecords.ascii(cursor.field()),peeled=GitBranchRecords.ascii(cursor.field());cursor.newline();
            if(++count>512){refs.add("Reference list limited to 512");break;}if(object.equals(f[0])||peeled.equals(f[0]))refs.add(ref+(peeled.isEmpty()?"":" (annotated)"));}
        verify(target);
        return new Details(target,f[1],GitHistoryRecords.parents(raw),new Person(f[3],f[4],f[5]),new Person(f[6],f[7],f[8]),f[9],refs,signature);
    }
    RepositoryRefs.Target resolve(RepositoryBranches.Request context,String spec) throws IOException,InterruptedException {
        read.verify(context.head());
        if(spec.isBlank()||spec.length()>1024||spec.startsWith("-")||spec.indexOf('\0')>=0||spec.indexOf('\n')>=0||spec.indexOf('\r')>=0
                ||spec.indexOf(':')>=0||spec.indexOf('~')>=0||spec.indexOf('^')>=0||spec.indexOf('@')>=0)
            throw GitReadContext.invalid("Enter a commit OID or a branch/tag name");
        var output=read.run(true,"rev-parse","--verify","--end-of-options",spec+"^{commit}");
        if(output.exitCode()!=0)throw GitReadContext.invalid("Commit is missing or ambiguous: "+GitPath.display(spec));
        String oid=GitReadContext.utf8(output.stdout()).strip();
        var symbolic=read.run(true,"rev-parse","--symbolic-full-name","--verify","--end-of-options",spec);
        String ref=symbolic.exitCode()==0?GitReadContext.utf8(symbolic.stdout()).strip():"";
        if(!ref.startsWith("refs/heads/")&&!ref.startsWith("refs/remotes/")&&!ref.startsWith("refs/tags/"))ref="";
        String object=ref.startsWith("refs/tags/")?GitReadContext.utf8(read.query(true,"rev-parse","--verify","--end-of-options",ref)).strip():oid;
        var target=new RepositoryRefs.Target(context.location(),context.head(),ref,object,oid);verify(target);return target;
    }
    Trees compare(Compare request) throws IOException,InterruptedException {
        var before=request.before().isBlank()?null:resolve(request.context(),request.before());var after=resolve(request.context(),request.after());
        if(request.beforeLease()!=null)before=lease(request.beforeLease(),before,request.context());
        if(request.afterLease()!=null)after=lease(request.afterLease(),after,request.context());
        var changes=GitTreeReader.changes(read,before==null?"":before.commitId(),after.commitId(),limit);if(before!=null)verify(before);verify(after);
        return new Trees(request,before,after,changes.changes(),changes.truncated());
    }
    private RepositoryRefs.Target lease(RepositoryRefs.Target expected,RepositoryRefs.Target resolved,RepositoryBranches.Request context)throws IOException,InterruptedException {
        if(!expected.location().equals(context.location())||!expected.head().equals(context.head())||!expected.commitId().equals(resolved.commitId()))throw GitReadContext.changed("Marked comparison target changed; select A/B again");
        verify(expected);return expected;
    }
    FileDiff file(TreeFile request) throws IOException,InterruptedException {
        if(request.trees().before()!=null)verify(request.trees().before());verify(request.trees().after());
        var changes=GitTreeReader.changes(read,request.trees().before()==null?"":request.trees().before().commitId(),request.trees().after().commitId(),limit);
        if(!changes.changes().contains(request.change()))throw GitReadContext.changed("Compared file changed; reopen the tree comparison");
        var text=GitTreeReader.text(read,request.change(),request.trees().before()==null?"Empty tree":"Before @"+request.trees().before().commitId().substring(0,12),"After @"+request.trees().after().commitId().substring(0,12));
        if(request.trees().before()!=null)verify(request.trees().before());verify(request.trees().after());return new FileDiff(request,text);
    }
    Version version(VersionRequest request)throws IOException,InterruptedException {
        verify(request.target());String entry=GitStage.headEntry(read,request.target().commitId(),request.path());
        if(entry.isEmpty())throw GitReadContext.invalid("No file version exists before this change (root, addition or shallow boundary)");
        String[] fields=entry.split(" ");var lines=GitComparison.lines(read.blob(fields[1]));
        verify(request.target());return new Version(request,fields[1],fields[0],lines==null?List.of():lines,lines==null?"Binary or non-UTF-8 revision: text is unavailable":"");
    }
    HeadFileResult headFile(RepositoryBranches.Request context, GitPath path) throws IOException, InterruptedException {
        read.verify(context.head());
        String entry = GitStage.headEntry(read, context.head().objectId(), path);
        HeadFileResult result = entry.isEmpty() ? new NoHeadFile() : new HeadBlob(read.blob(entry.split(" ")[1]));
        read.verify(context.head());
        return result;
    }
    Blame blame(BlameRequest request) throws IOException,InterruptedException {
        read.verify(request.context().head());
        if(request.context().head().objectId().isEmpty())throw GitReadContext.invalid("Blame needs a committed file");
        String version=read.historyVersion();
        var cached=cache==null?null:cache.base;
        if(cached!=null&&cached.location().equals(request.context().location())&&cached.head().equals(request.context().head().objectId())&&cached.path().equals(request.path())&&cached.version().equals(version)) {
            var mapped=map(request,cached.text(),cached.authors());read.verify(request.context().head());if(!version.equals(read.historyVersion()))throw GitReadContext.changed("Blame boundary changed; refresh");return mapped;
        }
        String entry=GitStage.headEntry(read,request.context().head().objectId(),request.path());
        if(entry.isEmpty())throw GitReadContext.invalid("No committed version of this file is available");
        var canonical=GitComparison.lines(read.blob(entry.split(" ")[1]));
        if(canonical==null)throw GitReadContext.invalid("Blame requires UTF-8 text; binary and other encodings are unavailable");
        String path=request.path().utf8().orElseThrow(()->GitReadContext.invalid("Blame requires a UTF-8 file name"));
        // HEAD attribution never reads an editor buffer or changes the index. The second pass maps only equal lines.
        var output=read.run(true,"-c","blame.blankBoundary=false","blame","--root","--line-porcelain",request.context().head().objectId(),"--",path);
        if(output.exitCode()!=0)throw GitReadContext.invalid("Blame is unavailable for this file or local history boundary");
        var annotations=new ArrayList<Line>();var original=new ArrayList<String>();var shallow=read.shallowRoots();
        String[] records=new String(output.stdout(),StandardCharsets.UTF_8).split("\n",-1);int at=0;
        while(at<records.length&&!records[at].isEmpty()) {
            String[] header=records[at++].split(" ");
            if(header.length<3||!header[0].matches("[0-9a-f]{40}|[0-9a-f]{64}"))throw GitReadContext.invalid("Invalid blame record");
            int line;try{line=Integer.parseInt(header[1])-1;}catch(NumberFormatException invalid){throw GitReadContext.invalid("Invalid blame line");}
            var meta=new HashMap<String,String>();boolean boundary=shallow.contains(header[0]);
            while(at<records.length&&!records[at].startsWith("\t")) {
                String item=records[at++];if(item.equals("boundary"))boundary=true;
                int space=item.indexOf(' ');if(space>0)meta.put(item.substring(0,space),item.substring(space+1));
            }
            if(at>=records.length)throw GitReadContext.invalid("Incomplete blame record");
            String content=records[at++].substring(1);if(content.endsWith("\r"))content=content.substring(0,content.length()-1);
            if(original.isEmpty()&&content.startsWith("\ufeff"))content=content.substring(1);
            if(content.indexOf('\0')>=0||content.length()>RepositoryFileHistory.MAX_LINE)throw GitReadContext.invalid("Blame requires bounded UTF-8 text");
            original.add(content);if(original.size()>RepositoryFileHistory.MAX_LINES)throw GitReadContext.invalid("Blame supports at most 12000 lines");
            String previous=meta.getOrDefault("previous","");int space=previous.indexOf(' ');String previousOid=space<0?"":previous.substring(0,space);
            if(!previousOid.isEmpty()&&!previousOid.matches("[0-9a-f]{40}|[0-9a-f]{64}"))throw GitReadContext.invalid("Invalid previous blame object");
            String date="";try{date=Instant.ofEpochSecond(Long.parseLong(meta.getOrDefault("author-time","0"))).toString();}catch(RuntimeException invalid){throw GitReadContext.invalid("Invalid blame date");}
            annotations.add(new Line(header[0],line,blamePath(meta.getOrDefault("filename",path)),meta.getOrDefault("author",""),meta.getOrDefault("author-mail",""),date,
                meta.getOrDefault("summary",""),boundary,previousOid,space<0?null:blamePath(previous.substring(space+1))));
        }
        read.verify(request.context().head());if(!version.equals(read.historyVersion()))throw GitReadContext.changed("Blame boundary changed; refresh");
        if(cache!=null)cache.base=new Base(request.context().location(),request.context().head().objectId(),request.path(),version,List.copyOf(original),List.copyOf(annotations));
        return map(request,original,annotations);
    }
    private Blame map(BlameRequest request,List<String> original,List<Line> annotations)throws IOException,InterruptedException {
        int[] mapping=new int[request.lines().size()];Arrays.fill(mapping,-1);
        var edits=new JgitLineDiff().compareSaved(original,request.lines()).edits();int a=0,b=0;
        for(var edit:edits){while(a<edit.beforeStart()&&b<edit.afterStart()){if(original.get(a).equals(request.lines().get(b)))mapping[b]=a;a++;b++;}a=edit.beforeEnd();b=edit.afterEnd();}
        while(a<original.size()&&b<request.lines().size()){if(original.get(a).equals(request.lines().get(b)))mapping[b]=a;a++;b++;}
        var result=new ArrayList<Line>();for(int i:mapping)result.add(i<0?Line.uncommitted(request.path()):annotations.get(i));
        return new Blame(request,result,annotations.stream().anyMatch(Line::boundary)?"Shallow/boundary attribution · older authorship may be unavailable":"");
    }
    private static GitPath blamePath(String value) throws IOException {
        if(!value.startsWith("\""))return new GitPath(value.getBytes(StandardCharsets.UTF_8));
        if(!value.endsWith("\""))throw GitReadContext.invalid("Invalid quoted blame path");
        var out=new ByteArrayOutputStream();
        for(int i=1;i<value.length()-1;i++) {
            char c=value.charAt(i);if(c!='\\'){int next=i+1;while(next<value.length()-1&&value.charAt(next)!='\\')next++;out.writeBytes(value.substring(i,next).getBytes(StandardCharsets.UTF_8));i=next-1;continue;}
            if(++i>=value.length()-1)throw GitReadContext.invalid("Invalid blame path escape");c=value.charAt(i);
            if(c>='0'&&c<='7'){int n=c-'0';for(int k=0;k<2&&i+1<value.length()-1&&value.charAt(i+1)>='0'&&value.charAt(i+1)<='7';k++)n=n*8+value.charAt(++i)-'0';out.write(n);}
            else out.write(switch(c){case 'n'->'\n';case 'r'->'\r';case 't'->'\t';case 'b'->'\b';case 'f'->'\f';case 'v'->11;case 'a'->7;case '\\'->'\\';case '"'->'"';default->throw GitReadContext.invalid("Unsupported blame path escape");});
        }
        return new GitPath(out.toByteArray());
    }
}
