package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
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
    static String validation(State s) { return s.recovery().sourceRef.text().isBlank()?s.recovery().reflog?"Choose HEAD or a ref":"Choose the reset target":""; }
    static RepositoryRecovery.Spec spec(State s) { return new RepositoryRecovery.Spec(s.recovery().context,RepositoryRecovery.Mode.valueOf(s.refPicker.value()),s.recovery().sourceRef.text()); }
    static Action popup(Placement placed,TuiInputEvent event) {
        var s=placed.state();String previous=s.refPicker.value();placed.refPicker().handle(event,new FocusContext(true,true,FocusSpace.root(placed.bounds())));
        if(!previous.equals(s.refPicker.value()))s.recovery().plan=null;return Action.NONE;
    }
    static Placement place(State s,Rect viewport) {
        int width=Math.min(80,viewport.width()),height=Math.min(s.recovery().reflog?10:22,viewport.height());boolean compact=width<38||height<(s.recovery().reflog?9:17);
        String title=s.recovery().reflog?"Reflog":"Reset HEAD";var small=compact?CompactDialogView.place(viewport,title):null;
        var bounds=compact?small.bounds():new Rect(viewport.x()+(viewport.width()-width)/2,viewport.y()+(viewport.height()-height)/2,width,height);
        var frame=compact?small.frame():new Modal(width,height,title).layout(bounds);var space=FocusSpace.root(viewport);var targets=new ArrayList<RoutedTarget<Target,Runnable>>();var labels=new ArrayList<Label>();
        DropDown<String>.Placement modes=null;boolean editable=!s.loading&&!s.busy;int x=bounds.x()+2,y=bounds.y()+1,w=Math.max(0,width-4),bottom=bounds.bottomExclusive();
        if(compact) { button(targets,Target.CANCEL,small.closeButton(),CompactDialogView.closeBounds(small.closeButton()),space,!s.busy);if(s.refPicker!=null)s.refPicker.dismissPopup(); }
        else {
            labels.add(new Label(y++,CellText.ellipsizeMiddle(GitPath.display(java.nio.file.Path.of(java.net.URI.create(s.location.workTree())).toString())+UiSymbols.label(" · ")+s.branch,w,12)));
            field(targets,labels,Target.NAME,s.recovery().sourceRef,s.recovery().reflog?"Ref: ":"Target: ",x,y++,w,space,editable);
            if(s.recovery().reflog)labels.add(new Label(y++,UiSymbols.label("HEAD or a local/remote ref · event time and immutable commit OID")));
            else {
                labels.add(new Label(y,"Mode:"));modes=s.refPicker.layout(new Rect(x+7,y++,Math.min(18,w-7),1),bounds);targets.add(new RoutedTarget<>(Target.KIND,modes.mapOutput(a->(Runnable)()->s.recovery().plan=null),space,true,editable));
                var mode=RepositoryRecovery.Mode.valueOf(s.refPicker.value());labels.add(new Label(y++,UiSymbols.label("HEAD → selected commit")));labels.add(new Label(y++,mode==RepositoryRecovery.Mode.SOFT?"Index: preserved":UiSymbols.label("Index → selected commit tree")));labels.add(new Label(y++,mode==RepositoryRecovery.Mode.HARD?UiSymbols.label("Working files → selected commit tree"):"Working files and editor text: preserved"));
                if(s.recovery().plan!=null) {
                    labels.add(new Label(y++,"Target @"+s.recovery().plan.targetId()));labels.add(new Label(y++,"Before @"+s.recovery().plan.head().objectId()));
                    var plan=s.recovery().plan;int count=Math.max(1,plan.paths().size());var list=new ListView(count,i->plan.paths().isEmpty()?"No saved paths differ":plan.paths().get(i).label(),s.files).layout(new Rect(x,y,w,Math.max(1,bottom-5-y)));s.files=list.state();
                    targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{if(a instanceof ListView.StateChanged c)s.files=c.state();}),space,true,editable));
                } else labels.add(new Label(y++,"Review captures HEAD, index, working bytes and the target OID."));
            }
            var apply = new FooterButton(Target.APPLY, s.recovery().reflog ? "Open" : s.recovery().plan == null ? "Review" : "Reset",
                editable && validation(s).isEmpty());
            footer(targets, bounds, space, s, s.recovery().reflog ? List.of(apply)
                : List.of(apply, new FooterButton(Target.REFRESH, "Refresh", editable)));
        }
        var ids=targets.stream().map(RoutedTarget::id).toList();var scope=new FocusScope<>(s,FocusResetPolicy.FIRST_FOCUSABLE,targets,ids,ids);Target preferred=compact?Target.CANCEL:s.recovery().plan!=null?Target.APPLY:Target.NAME;
        if(s.focusRequested) {s.focus.context(scope,preferred);s.focus.focus(scope,preferred);if(!s.loading)s.focusRequested=false;}else s.focus.context(scope,preferred);
        return new Placement(s,frame,scope,List.copyOf(labels),small,null,modes,null);
    }
}
