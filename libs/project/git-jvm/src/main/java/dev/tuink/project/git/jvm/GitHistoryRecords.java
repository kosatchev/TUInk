package dev.tuink.project.git.jvm;

import dev.tuink.project.git.RepositoryHistory.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Five NUL-terminated fields per commit; untrusted display metadata never supplies object identities. */
final class GitHistoryRecords {
    static Page filteredPage(PageRequest request,byte[] bytes,boolean shallow,String version,int maximum) throws IOException {
        int at=0,count=0;var matches=new ArrayList<Commit>();
        while(at<bytes.length){String[] fields=new String[6];int[] limits={64,65536,4096,4096,128,128*1024};
            for(int i=0;i<6;i++){int start=at;while(at<bytes.length&&bytes[at]!=0)at++;if(at==bytes.length||at-start>limits[i])throw GitReadContext.invalid("Invalid filtered history metadata");fields[i]=new String(bytes,start,at-start,StandardCharsets.UTF_8);at++;}
            if(++count>maximum+1)throw GitReadContext.invalid("Filtered history exceeds its scan budget");
            var commit=new Commit(fields[0],fields[1].isEmpty()?List.of():List.of(fields[1].split(" ")),fields[2],fields[4],fields[5].split("\n",2)[0],false,fields[5],fields[3]);
            if(count<=maximum&&request.target().filters().matches(commit))matches.add(commit);
        }
        int first=Math.min(request.offset(),matches.size()),last=Math.min(first+request.size(),matches.size());
        return new Page(request,matches.subList(first,last),last<matches.size(),shallow,version,count>maximum);
    }
    static Page page(PageRequest request, byte[] bytes, boolean shallow, String version) throws IOException {
        int at = 0, count = 0; var commits = new ArrayList<Commit>();
        while (at < bytes.length) {
            var fields = new String[5]; int[] limits = {64, 65536, 4096, 128, 16384};
            for (int i = 0; i < fields.length; i++) {
                int start = at; while (at < bytes.length && bytes[at] != 0) at++;
                if (at == bytes.length || at - start > limits[i]) throw GitReadContext.invalid("Invalid or oversized commit metadata");
                byte[] field = Arrays.copyOfRange(bytes, start, at++);
                fields[i] = i < 2 ? GitReadContext.utf8(field) : new String(field, StandardCharsets.UTF_8);
            }
            List<String> parents = fields[1].isEmpty() ? List.of() : List.of(fields[1].split(" ", -1));
            var commit = new Commit(fields[0], parents, fields[2], fields[3], fields[4]);
            if (count++ < request.size()) commits.add(commit);
            if (count > request.size() + 1) throw GitReadContext.invalid("Oversized history page");
        }
        return new Page(request, commits, count > request.size(), shallow, version);
    }
    static List<String> parents(byte[] commit) throws IOException {
        String text = new String(commit, StandardCharsets.UTF_8); int end = text.indexOf("\n\n");
        if (end < 0) throw GitReadContext.invalid("Incomplete commit headers");
        var parents = new ArrayList<String>(); boolean tree = false;
        for (String line : text.substring(0, end).split("\n")) {
            if (line.startsWith("tree ")) { objectId(line.substring(5)); tree = true; }
            if (line.startsWith("parent ")) { objectId(line.substring(7)); parents.add(line.substring(7)); }
        }
        if (!tree) throw GitReadContext.invalid("Commit has no tree");
        return List.copyOf(parents);
    }
    private static void objectId(String value) throws IOException {
        if (!value.matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw GitReadContext.invalid("Invalid commit tree or parent");
    }
}
