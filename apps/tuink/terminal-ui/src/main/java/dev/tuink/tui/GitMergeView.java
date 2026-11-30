package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import dev.tuiframe.cell.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.text.TerminalPlainText;
import dev.tuiframe.widget.*;
import java.util.*;

/** Read-only input previews above the ordinary Source editor; never owns Result text or Undo. */
final class GitMergeView {
    enum Layout { AUTO, SIDE_BY_SIDE, STACKED }
    enum Pane { CURRENT, INCOMING }
    RepositoryMerge.Conflict conflict;
    Layout layout=Layout.AUTO;
    boolean stale;
    int remaining;
    private long blocksRevision=Long.MIN_VALUE;
    private List<MergeMarkers.Block> cachedBlocks=List.of();
    List<MergeMarkers.Block> blocks(dev.tuink.core.TextModel model){if(blocksRevision!=model.revision()){cachedBlocks=MergeMarkers.blocks(model.snapshotLines());blocksRevision=model.revision();}return cachedBlocks;}
    ListView.State current=ListView.State.initial(),incoming=ListView.State.initial();
    Placement placement;
    GitMergeView(RepositoryMerge.Conflict conflict){this.conflict=conflict;}

    Placement place(Rect available){
        boolean parallel=layout==Layout.SIDE_BY_SIDE||layout==Layout.AUTO&&available.width()>=96;
        int height=Math.min(parallel?9:13,Math.max(0,(available.height()-4)/2));
        if(height<2)height=0;
        Rect bounds=new Rect(available.x(),available.y(),available.width(),height);
        var space=FocusSpace.root(bounds);var targets=new ArrayList<RoutedTarget<Pane,Runnable>>();var labels=new ArrayList<Label>();
        int body=Math.max(0,height-2),width=available.width();
        if(parallel){int left=Math.max(0,(width-1)/2);add(targets,labels,Pane.CURRENT,conflict.current(),new Rect(bounds.x(),bounds.y(),left,body),space);add(targets,labels,Pane.INCOMING,conflict.incoming(),new Rect(bounds.x()+left+1,bounds.y(),Math.max(0,width-left-1),body),space);}
        else{int top=(body+1)/2;add(targets,labels,Pane.CURRENT,conflict.current(),new Rect(bounds.x(),bounds.y(),width,top),space);add(targets,labels,Pane.INCOMING,conflict.incoming(),new Rect(bounds.x(),bounds.y()+top,width,body-top),space);}
        if(height>=2)labels.add(new Label(new Rect(bounds.x(),bounds.bottomExclusive()-2,width,1),UiSymbols.label("─ Result · ")+remaining+UiSymbols.label(" block(s) · shared Source / Undo · ")+(stale?UiSymbols.label("STALE snapshot · Refresh conflict"):"edit, Save, then Mark resolved")+UiSymbols.label(" ─")));
        if(height>=2)labels.add(new Label(new Rect(bounds.x(),bounds.bottomExclusive()-1,width,1),UiSymbols.label("F8 → Merge & conflicts · sides/Base open with Find/Copy · ")+conflict.path().label()));
        var ids=targets.stream().map(RoutedTarget::id).toList();var scope=new FocusScope<>(this,FocusResetPolicy.FIRST_FOCUSABLE,targets,ids,ids);
        placement=new Placement(bounds,scope,List.copyOf(labels));return height==0?null:placement;
    }
    private void add(List<RoutedTarget<Pane,Runnable>> targets,List<Label> labels,Pane pane,RepositoryMerge.Side side,Rect bounds,FocusSpace space){
        if(bounds.height()>0&&bounds.width()>0)labels.add(new Label(new Rect(bounds.x(),bounds.y(),bounds.width(),1),side.role()+" @"+(side.present()?side.objectId().substring(0,Math.min(12,side.objectId().length())):"absent")));
        List<String> lines=side.problem().isEmpty()?side.lines():List.of(side.problem());var state=pane==Pane.CURRENT?current:incoming;
        var list=ListView.text(lines.size(),i->TerminalPlainText.singleLine(lines.get(i)),state).layout(new Rect(bounds.x(),bounds.y()+1,bounds.width(),Math.max(0,bounds.height()-1)));
        if(pane==Pane.CURRENT)current=list.state();else incoming=list.state();
        targets.add(new RoutedTarget<>(pane,list.mapOutput(action->(Runnable)()->{if(action instanceof ListView.StateChanged changed){if(pane==Pane.CURRENT)current=changed.state();else incoming=changed.state();}}),space,false,bounds.height()>1&&bounds.width()>0));
    }
    private record Label(Rect bounds,String text){}
    record Placement(Rect bounds,FocusScope<Pane,Runnable> scope,List<Label> labels){
        void paint(Canvas canvas,Theme theme){
            for(var label:labels){var r=label.bounds();var style=theme.resolveStyle(WidgetThemeKeys.MODAL_TITLE);CellText.drawClipped(canvas,r.x(),r.y()," ".repeat(r.width()),style,r.width());CellText.drawClipped(canvas,r.x(),r.y(),TerminalPlainText.singleLine(label.text()),style,r.width());}
            for(var target:scope.targets())target.placement().paint(canvas,theme,WidgetState.NORMAL);
        }
        boolean input(PointerEvent event,WindowPointerCapture capture,Object window){
            if(!bounds.contains(event.column(),event.row()))return false;
            for(var target:scope.targets())if(target.placement().bounds().contains(event.column(),event.row())){
                var result=target.placement().handle(event,new FocusContext(false,true,target.space()));capture.observe(window,scope,target.id(),result);result.output().ifPresent(Runnable::run);break;
            }
            return true;
        }
    }
}
