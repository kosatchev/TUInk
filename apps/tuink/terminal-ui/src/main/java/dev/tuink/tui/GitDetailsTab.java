package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import java.util.*;
import java.nio.file.Path;
import java.net.URI;
import java.util.function.Consumer;

/** Metadata uses the normal read-only text surface, including Find, selection and plain-text Copy. */
final class GitDetailsTab extends GitFileTab {
    final RepositoryRefs.Target target;
    private final String title;
    GitDetailsTab(String title,RepositoryRefs.Target target,List<String> text,Path directory,Consumer<String> copy){
        super(List.of(title,""),text.stream().map(line->line+"\n").toList(),"",-1,copy);this.target=target;this.title=title;repositoryDirectory=directory;
    }
    static GitDetailsTab commit(RepositoryInspect.Details d,List<String> prefix,Consumer<String> copy){
        var lines=new ArrayList<String>(prefix);
        lines.add("Commit: "+d.target().commitId());lines.add("Tree: "+d.tree());
        lines.add("Author: "+d.author().name()+" <"+d.author().email()+">");lines.add("Author date: "+d.author().date());
        lines.add("Committer: "+d.committer().name()+" <"+d.committer().email()+">");lines.add("Commit date: "+d.committer().date());
        lines.add("Signature: "+d.signature());lines.add("Parents: "+(d.parents().isEmpty()?UiSymbols.label("none · root commit"):String.join(" ",d.parents())));
        lines.add("Refs: "+(d.refs().isEmpty()?"none":String.join(", ",d.refs())));lines.add("");lines.addAll(Arrays.asList(d.message().split("\n",-1)));
        return new GitDetailsTab("Commit @"+d.target().commitId().substring(0,12),d.target(),lines,Path.of(URI.create(d.target().location().workTree())),copy);
    }
    @Override public String qualifier(){return title;}
    @Override public Path captionPath(){return null;}
    @Override String status(){return title+UiSymbols.label(" · read only · ")+positionStatus()+UiSymbols.label(" · Ctrl+F Find · Ctrl+C Copy");}
}
