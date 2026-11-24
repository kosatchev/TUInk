package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryChangedText.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Bound the revision walk before running native pickaxe; search never runs a filter. */
final class GitChangedText {
    static Page search(GitProcess process,long timeout,Request request,BooleanSupplier stop)
            throws IOException,InterruptedException {
        if(request.text().isBlank()||request.text().length()>1024||request.text().codePoints().anyMatch(Character::isISOControl))
            throw GitReadContext.invalid("Enter one line of changed text, up to 1024 characters");
        if(request.maximumCommits()<1||request.maximumCommits()>2000||request.maximumResults()<1||request.maximumResults()>500)
            throw GitReadContext.invalid("Search supports 1–2000 examined commits and 1–500 results");
        var read=new GitReadContext(process,timeout,request.context().location(),stop);
        read.verify(request.context().head());String history=read.historyVersion();var refs=GitLocalOperation.refs(read);
        String through=resolve(read,request.through().isBlank()?"HEAD":request.through());
        String after=request.after().isBlank()?"":resolve(read,request.after());
        var walk=new ArrayList<>(List.of("rev-list","--topo-order","--max-count="+(request.maximumCommits()+1),through));
        if(!after.isEmpty())walk.add("^"+after);walk.add("--");
        String path="";
        if(request.path()!=null){GitLocalOperation.path(read,request.path());path=request.path().utf8().orElseThrow();walk.add(path);}
        var ids=new ArrayList<>(GitReadContext.utf8(read.query(true,walk.toArray(String[]::new))).lines().toList());
        boolean limited=ids.size()>request.maximumCommits();if(limited)ids.removeLast();
        var hits=new ArrayList<Hit>();
        if(!ids.isEmpty()) {
            String regex=request.text().replaceAll("([\\\\.\\[\\]{}()*+?^$|])","\\\\$1");
            var args=new ArrayList<>(List.of("--literal-pathspecs","--no-replace-objects","log","--stdin","--no-walk=unsorted",
                "--no-show-signature","--no-ext-diff","--no-textconv","--no-renames","--diff-merges=first-parent","--no-patch",
                "--encoding=UTF-8","-z","--format=%H%x00%P%x00%s%x00%an%x00%aI","-G",regex,"--"));
            if(!path.isEmpty())args.add(path);
            var output=process.readInput(read.root(),args,(String.join("\n",ids)+"\n").getBytes(StandardCharsets.US_ASCII),System.nanoTime()+timeout,stop);
            if(output.exitCode()!=0)throw GitReadContext.invalid("Native changed-text search failed");
            var fields=GitLocalOperation.zeros(output.stdout());
            if(fields.size()%5!=0)throw GitReadContext.invalid("Invalid changed-text response");
            for(int i=0;i<fields.size();i+=5) {
                if(hits.size()==request.maximumResults()){limited=true;break;}
                String parent=fields.get(i+1).split(" ")[0];
                hits.add(new Hit(fields.get(i),parent,fields.get(i+2),fields.get(i+3),fields.get(i+4)));
            }
        }
        read.verify(request.context().head());
        if(!history.equals(read.historyVersion())||!refs.equals(GitLocalOperation.refs(read)))throw GitReadContext.changed("History changed during search; search again");
        return new Page(request,hits,ids.size(),limited,GitLocalOperation.hash(history+refs+through+after));
    }
    private static String resolve(GitReadContext read,String value)throws IOException,InterruptedException {
        if(value.startsWith("-")||value.length()>4096||value.codePoints().anyMatch(Character::isISOControl))throw GitReadContext.invalid("Choose one revision");
        return GitReadContext.utf8(read.query(true,"rev-parse","--verify","--end-of-options",value+"^{commit}")).strip();
    }
}
