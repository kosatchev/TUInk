package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import dev.tuiframe.geometry.Rect;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

/** A bounded reflog snapshot using the ordinary readonly text surface. */
final class GitReflogTab extends GitTextTab {
    RepositoryRecovery.Catalog catalog;
    private final Consumer<RepositoryRefs.Target> open;
    private final Consumer<GitReflogTab> more;
    private List<String> lines=List.of();
    private GitTextContent content;
    GitReflogTab(RepositoryRecovery.Catalog catalog,Consumer<RepositoryRefs.Target> open,Consumer<GitReflogTab> more,Consumer<String> copy) {
        super(-1,copy);this.open=open;this.more=more;adopt(catalog);
    }
    void adopt(RepositoryRecovery.Catalog next) {
        int previousRow=selectedIndex();boolean older=catalog!=null&&previousRow==catalog.entries().size()+2;
        var selected=catalog==null?null:selectedEntry();if(content!=null)content.close();content=null;catalog=next;
        var values=new ArrayList<String>();
        for(var entry:next.entries())values.add(entry.objectId().substring(0,12)+UiSymbols.label(" · ")+Instant.ofEpochSecond(entry.timestamp())+UiSymbols.label(" · ")+GitPath.display(entry.message())+UiSymbols.label(" · ")+GitPath.display(entry.name()));
        if(next.truncated())values.add(next.limit()<5000?UiSymbols.label("Load older entries…"):"Reflog view limited to 5000 entries");
        if(values.isEmpty())values.add("No reflog entries for "+GitPath.display(next.ref()));lines=List.copyOf(values);
        repositoryDirectory=Path.of(URI.create(next.snapshot().location().workTree()));contextCurrent=true;repositoryInvalidated=false;
        int index=selected==null?-1:next.entries().indexOf(selected);int row=index>=0?index+2:older&&previousRow<2+next.entries().size()?previousRow:2;resetRows(row);if(row>2)select(row);
    }
    RepositoryRecovery.Entry selectedEntry() { int at=selectedIndex()-2;return at>=0&&at<catalog.entries().size()?catalog.entries().get(at):null; }
    RepositoryRefs.Target target() { var entry=selectedEntry();return entry==null?null:new RepositoryRefs.Target(catalog.snapshot().location(),catalog.snapshot().head(),"",entry.objectId(),entry.objectId()); }
    @Override public String qualifier() { return UiSymbols.label("Reflog · ")+catalog.ref(); }
    @Override public Path captionPath() { return repositoryDirectory; }
    @Override boolean initialTextCaret() { return true; }
    @Override int rowCount() { return 2+lines.size(); }
    @Override String rowLabel(int row) {
        if(row==0)return UiSymbols.label("Reflog · ")+GitPath.display(catalog.ref())+UiSymbols.label(" · ")+catalog.entries().size()+" entries";
        if(row==1)return UiSymbols.label("Enter View · F8 Compare / Create branch / Reset · Ctrl+F Find");
        return textOptions().lineNumbers()?String.format("%5d  ",row-1):"";
    }
    @Override String copyRow(int row) { return row>=2&&row<rowCount()?lines.get(row-2):rowLabel(row); }
    @Override GitTextContent textContent(int row,boolean before) {
        if(closed()||row<2||row>=rowCount())return null;
        if(content==null)content=new GitTextContent(lines,Collections.nCopies(lines.size(),"\n"),renderBudget);
        content.surface.tabWidth(tabWidth());return content;
    }
    @Override int textLine(GitTextContent value,int row) { return value==content&&row>=2&&row<rowCount()?row-2:-1; }
    @Override int textRow(GitTextContent value,int line) { return line+2; }
    @Override boolean valid(GitTextContent value) { return !closed()&&value==content&&value.open(); }
    @Override boolean sameFile(GitTextContent value,int row) { return textLine(value,row)>=0; }
    @Override Rect textPane(GitTextContent value) { int gutter=textOptions().lineNumbers()?7:0;return new Rect(gutter,0,Math.max(0,contentWidth()-gutter),1); }
    @Override boolean canActivate() { return selectedEntry()!=null||catalog.truncated()&&catalog.limit()<5000&&selectedIndex()==catalog.entries().size()+2; }
    @Override void activate(int row) { var entry=selectedEntry();if(entry!=null)open.accept(target());else if(canActivate())more.accept(this); }
    @Override String status() { return UiSymbols.label("Reflog snapshot · ")+catalog.ref()+UiSymbols.label(" · ")+positionStatus()+UiSymbols.label(" · Enter View · F8 actions"); }
    @Override public void close() { super.close();if(content!=null)content.close();content=null; }
}
