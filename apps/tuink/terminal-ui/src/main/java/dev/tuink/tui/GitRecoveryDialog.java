package dev.tuink.tui;

import static dev.tuink.tui.GitDialogs.*;
import dev.tuink.project.git.*;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.*;
import java.util.*;

/** Recovery forms compose existing modal, input, dropdown and list controls. */
final class GitRecoveryDialog {
    private GitRecoveryDialog() {}
    static String validation(State s) { return s.name.text().isBlank()?s.recoveryReflog?"Choose HEAD or a ref":"Choose the reset target":""; }
    static RepositoryRecovery.Spec spec(State s) { return new RepositoryRecovery.Spec(s.recoveryContext,RepositoryRecovery.Mode.valueOf(s.refPicker.value()),s.name.text()); }
    static Action popup(Placement placed,TuiInputEvent event) {
        var s=placed.state();String previous=s.refPicker.value();placed.refPicker().handle(event,new FocusContext(true,true,FocusSpace.root(placed.bounds())));
        if(!previous.equals(s.refPicker.value()))s.recoveryPlan=null;return Action.NONE;
    }
    static Placement place(State s,Rect viewport) {
        int width=Math.min(80,viewport.width()),height=Math.min(s.recoveryReflog?10:22,viewport.height());boolean compact=width<38||height<(s.recoveryReflog?9:17);
        String title=s.recoveryReflog?"Reflog":"Reset HEAD";var small=compact?CompactDialogView.place(viewport,title):null;
        var bounds=compact?small.bounds():new Rect(viewport.x()+(viewport.width()-width)/2,viewport.y()+(viewport.height()-height)/2,width,height);
        var frame=compact?small.frame():new Modal(width,height,title).layout(bounds);var space=FocusSpace.root(viewport);var targets=new ArrayList<RoutedTarget<Target,Runnable>>();var labels=new ArrayList<Label>();
        DropDown<String>.Placement modes=null;boolean editable=!s.loading&&!s.busy;int x=bounds.x()+2,y=bounds.y()+1,w=Math.max(0,width-4),bottom=bounds.bottomExclusive();
        if(compact) { button(targets,Target.CANCEL,small.closeButton(),CompactDialogView.closeBounds(small.closeButton()),space,!s.busy);if(s.refPicker!=null)s.refPicker.dismissPopup(); }
        else {
            labels.add(new Label(y++,CellText.ellipsizeMiddle(GitPath.display(java.nio.file.Path.of(java.net.URI.create(s.location.workTree())).toString())+" · "+s.branch,w,12)));
            field(targets,labels,Target.NAME,s.name,s.recoveryReflog?"Ref: ":"Target: ",x,y++,w,space,editable);
            if(s.recoveryReflog)labels.add(new Label(y++,"HEAD or a local/remote ref · event time and immutable commit OID"));
            else {
                labels.add(new Label(y,"Mode:"));modes=s.refPicker.layout(new Rect(x+7,y++,Math.min(18,w-7),1),bounds);targets.add(new RoutedTarget<>(Target.KIND,modes.mapOutput(a->(Runnable)()->s.recoveryPlan=null),space,true,editable));
                var mode=RepositoryRecovery.Mode.valueOf(s.refPicker.value());labels.add(new Label(y++,"HEAD → selected commit"));labels.add(new Label(y++,mode==RepositoryRecovery.Mode.SOFT?"Index: preserved":"Index → selected commit tree"));labels.add(new Label(y++,mode==RepositoryRecovery.Mode.HARD?"Working files → selected commit tree":"Working files and editor text: preserved"));
                if(s.recoveryPlan!=null) {
                    labels.add(new Label(y++,"Target @"+s.recoveryPlan.targetId()));labels.add(new Label(y++,"Before @"+s.recoveryPlan.head().objectId()));
                    var plan=s.recoveryPlan;int count=Math.max(1,plan.paths().size());var list=new ListView(count,i->plan.paths().isEmpty()?"No saved paths differ":plan.paths().get(i).label(),s.files).layout(new Rect(x,y,w,Math.max(1,bottom-5-y)));s.files=list.state();
                    targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{if(a instanceof ListView.StateChanged c)s.files=c.state();}),space,true,editable));
                } else labels.add(new Label(y++,"Review captures HEAD, index, working bytes and the target OID."));
            }
            button(targets,Target.APPLY,s.recoveryReflog?"Open":s.recoveryPlan==null?"Review":"Reset",x,bottom-3,space,editable&&validation(s).isEmpty());
            if(!s.recoveryReflog)button(targets,Target.REFRESH,"Refresh",x+12,bottom-3,space,editable);
            button(targets,Target.CANCEL,"Cancel",bounds.rightExclusive()-10,bottom-2,space,!s.busy);
            if(s.details)button(targets,Target.DETAILS,"Details",x,bottom-2,space,true);if(s.canStop)button(targets,Target.STOP,"Stop",x+12,bottom-2,space,true);
        }
        var ids=targets.stream().map(RoutedTarget::id).toList();var scope=new FocusScope<>(s,FocusResetPolicy.FIRST_FOCUSABLE,targets,ids,ids);Target preferred=compact?Target.CANCEL:s.recoveryPlan!=null?Target.APPLY:Target.NAME;
        if(s.focusRequested) {s.focus.context(scope,preferred);s.focus.focus(scope,preferred);if(!s.loading)s.focusRequested=false;}else s.focus.context(scope,preferred);
        return new Placement(s,frame,scope,List.copyOf(labels),small,null,modes,null);
    }
}
