package dev.tuink.tui;

import static dev.tuink.tui.GitDialogs.*;
import dev.tuink.project.git.*;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.*;
import java.util.*;

/** Replay drafts use the same modal, ListView, DropDown and TextArea as other Git forms. */
final class GitRewriteDialog {
    private GitRewriteDialog() {}
    static RepositoryRewrite.Spec spec(State s) {
        return new RepositoryRewrite.Spec(s.rewriteContext,s.rewriteMode,s.rewriteMode.rebase()?"":s.name.text(),
            s.rewriteMode.rebase()?s.name.text():"",s.rewriteMode.rebase()?s.email.text():"",
            s.sourcePicker==null?0:Integer.parseInt(s.sourcePicker.value()),s.rewriteFlatten);
    }
    static String validation(State s) {
        if(s.rewriteControl!=null)return s.rewriteMessageEditable&&s.rewriteControl==RepositoryMerge.Action.CONTINUE&&s.description.text().isBlank()?"Enter the pending commit message":"";
        if(s.name.text().isBlank())return s.rewriteMode.rebase()?"Choose upstream":"Choose a source ref or commit";
        if(s.rewriteDraft==null)return "";
        var captured=s.rewriteDraft.spec();
        if(s.rewriteMode.rebase()? !s.name.text().equals(captured.upstream())||!s.email.text().equals(captured.onto())||s.rewriteFlatten!=captured.flatten():!s.name.text().equals(captured.source()))return "";
        if(!s.rewriteMode.rebase()&&s.rewriteDraft.commits().getFirst().parents().size()>1&&(s.sourcePicker==null||s.sourcePicker.value().equals("0")))return "Select the merge parent explicitly";
        return RepositoryRewrite.validate(s.rewriteDraft,s.rewriteSteps);
    }
    static void seed(State s,RepositoryRewrite.Draft draft,boolean preserve) {
        var old=s.rewriteSteps;s.rewriteDraft=draft;s.rewriteContext=draft.spec().context();
        s.rewriteSteps=preserve&&old.stream().map(RepositoryRewrite.Step::commit).collect(java.util.stream.Collectors.toSet()).equals(new HashSet<>(draft.commits()))?old:draft.steps();
        s.files=new ListView.State(Math.min(Math.max(0,s.files.selectedIndex()),Math.max(0,s.rewriteSteps.size()-1)),s.files.firstVisibleIndex());
        if(!draft.spec().mode().rebase()&&draft.commits().getFirst().parents().size()>1) {
            var options=new ArrayList<DropDown.Option<String>>();options.add(new DropDown.Option<>("0","Choose parent"));
            var parents=draft.commits().getFirst().parents();for(int i=0;i<parents.size();i++)options.add(new DropDown.Option<>(Integer.toString(i+1),"Parent "+(i+1)+" · "+parents.get(i).substring(0,12)));
            s.sourcePicker=new DropDown<>(options,Integer.toString(draft.spec().mainline()));
        } else s.sourcePicker=null;
        selected(s);
    }
    static void selected(State s) {
        int index=s.files.selectedIndex();if(index<0||index>=s.rewriteSteps.size())return;
        var step=s.rewriteSteps.get(index);
        s.refPicker=new DropDown<>(Arrays.stream(RepositoryRewrite.Action.values()).map(a->new DropDown.Option<>(a.name(),a.label())).toList(),step.action().name());
        s.description.set(step.message());
    }
    static void edited(State s,Target target) {
        if(target!=Target.DESCRIPTION||s.rewriteControl!=null)return;
        int at=s.files.selectedIndex();if(at<0||at>=s.rewriteSteps.size())return;
        var step=s.rewriteSteps.get(at);if(step.action()!=RepositoryRewrite.Action.REWORD&&step.action()!=RepositoryRewrite.Action.SQUASH)return;
        var rows=new ArrayList<>(s.rewriteSteps);rows.set(at,step.message(s.description.text()));s.rewriteSteps=List.copyOf(rows);
    }
    private static void actionChanged(State s) {
        int at=s.files.selectedIndex();if(at<0||at>=s.rewriteSteps.size()||s.refPicker==null)return;
        var action=RepositoryRewrite.Action.valueOf(s.refPicker.value());var old=s.rewriteSteps.get(at);if(old.action()==action)return;
        String message=action==RepositoryRewrite.Action.SQUASH?"":old.commit().message();
        if(action==RepositoryRewrite.Action.SQUASH) {
            String base="";for(int i=0;i<at;i++) {var row=s.rewriteSteps.get(i);if(row.action()==RepositoryRewrite.Action.DROP)continue;
                if(row.action()==RepositoryRewrite.Action.PICK||row.action()==RepositoryRewrite.Action.REWORD)base=row.action()==RepositoryRewrite.Action.REWORD?row.message():row.commit().message();
                else if(row.action()==RepositoryRewrite.Action.SQUASH)base=row.message().isBlank()?base.stripTrailing()+"\n\n"+row.commit().message():row.message();
            }
            message=base.stripTrailing()+"\n\n"+old.commit().message();
        }
        var rows=new ArrayList<>(s.rewriteSteps);rows.set(at,new RepositoryRewrite.Step(old.commit(),action,message));s.rewriteSteps=List.copyOf(rows);s.description.set(message);s.rewritePlan=null;s.error="";
    }
    static Action popup(Placement placed,TuiInputEvent event) {
        var s=placed.state();
        if(placed.refPicker()!=null&&placed.refPicker().popupOpen()) {
            placed.refPicker().handle(event,new FocusContext(true,true,FocusSpace.root(placed.bounds())));actionChanged(s);
        } else if(placed.sourcePicker()!=null&&placed.sourcePicker().popupOpen()) {
            placed.sourcePicker().handle(event,new FocusContext(true,true,FocusSpace.root(placed.bounds())));s.rewritePlan=null;
        }
        return Action.NONE;
    }
    static Placement place(State s,Rect viewport) {
        int width=Math.min(88,viewport.width()),height=Math.min(32,viewport.height());boolean compact=width<38||height<20;
        String title=s.rewriteControl==null?s.rewriteMode.label():"Continue "+(s.rewriteBefore==null?"operation":s.rewriteBefore.label());
        var small=compact?CompactDialogView.place(viewport,title):null;
        var bounds=compact?small.bounds():new Rect(viewport.x()+(viewport.width()-width)/2,viewport.y()+(viewport.height()-height)/2,width,height);
        var frame=compact?small.frame():new Modal(width,height,title).layout(bounds);var space=FocusSpace.root(viewport);
        var targets=new ArrayList<RoutedTarget<Target,Runnable>>();var labels=new ArrayList<Label>();
        DropDown<String>.Placement actionPicker=null,parentPicker=null;
        boolean editable=!s.loading&&!s.busy;int x=bounds.x()+2,y=bounds.y()+1,w=Math.max(0,width-4),bottom=bounds.bottomExclusive();
        if(compact) {
            button(targets,Target.CANCEL,small.closeButton(),CompactDialogView.closeBounds(small.closeButton()),space,!s.busy);
            if(s.refPicker!=null)s.refPicker.dismissPopup();if(s.sourcePicker!=null)s.sourcePicker.dismissPopup();
        } else {
            String path=java.nio.file.Path.of(java.net.URI.create(s.location.workTree())).toString();
            labels.add(new Label(y++,CellText.ellipsizeMiddle(GitPath.display(path)+" · "+s.branch,w,12)));
            if(s.rewriteControl!=null) {
                if(s.rewriteBefore!=null) {labels.add(new Label(y++,"Paused: "+s.rewriteBefore.label()+" · "+s.rewriteBefore.incoming()));labels.add(new Label(y++,"Original: "+s.rewriteBefore.originalRef()+" @"+s.rewriteBefore.originalHead()));}
                if(!s.rewriteMessageEditable)labels.add(new Label(y++,"Index clean: Continue advances Git; Skip discards the step."));
                labels.add(new Label(y++,s.rewriteMessageEditable?"Commit message (saved editor input survives a restart):":"Current HEAD message (read-only; no staged message to edit):"));
                targets.add(new RoutedTarget<>(Target.DESCRIPTION,s.description.layout(new Rect(x,y,w,Math.max(1,bottom-5-y))).mapOutput(a->(Runnable)()->{}),space,true,editable&&s.rewriteMessageEditable));
            } else {
                field(targets,labels,Target.NAME,s.name,s.rewriteMode.rebase()?"Upstream: ":"Commit/ref: ",x,y++,w,space,editable);
                if(s.rewriteMode.rebase()) {
                    field(targets,labels,Target.EMAIL,s.email,"Onto: ",x,y++,w,space,editable);
                    if(s.rewriteMode==RepositoryRewrite.Mode.PRESERVE)labels.add(new Label(y++,"Preserve ordered merge parents · native rebase-merges plan"));
                    else check(targets,Target.REWRITE_FLATTEN,"Flatten merges (explicit)",s.rewriteFlatten,v->{s.rewriteFlatten=v;s.rewritePlan=null;},x,y++,w,space,editable);
                } else if(s.sourcePicker!=null) {
                    labels.add(new Label(y,"Mainline:"));parentPicker=s.sourcePicker.layout(new Rect(x+10,y++,Math.max(1,Math.min(w-10,s.sourcePicker.width())),1),bounds);
                    targets.add(new RoutedTarget<>(Target.SOURCE_PICKER,parentPicker.mapOutput(a->(Runnable)()->s.rewritePlan=null),space,true,editable));
                }
                if(s.rewriteDraft!=null) {
                    var draft=s.rewriteDraft;
                    labels.add(new Label(y++,s.rewriteMode.rebase()?"Onto @"+draft.ontoId().substring(0,12)+" · "+s.rewriteSteps.size()+" commits · "+(s.rewriteMode==RepositoryRewrite.Mode.PRESERVE?draft.commits().stream().filter(c->c.parents().size()>1).count()+" merges preserved":draft.flattened().size()+" merges omitted"):"Source @"+draft.sourceId().substring(0,12)+" · "+draft.commits().getFirst().parents().size()+" parent(s)"));
                    boolean interactive=s.rewriteMode==RepositoryRewrite.Mode.INTERACTIVE;
                    int listHeight=interactive?Math.min(Math.max(3,s.rewriteSteps.size()),Math.max(3,bottom-5-y-6)):Math.max(1,bottom-5-y);
                    var list=new ListView(s.rewriteSteps.size(),i->s.rewriteSteps.get(i).label(),s.files).layout(new Rect(x,y,w,listHeight));s.files=list.state();y+=listHeight;
                    targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{var next=a instanceof ListView.StateChanged c?c.state():a instanceof ListView.ItemPressed p?p.state():null;if(next!=null){int old=s.files.selectedIndex();s.files=next;if(old!=s.files.selectedIndex())selected(s);}}),space,true,editable));
                    if(interactive&&s.refPicker!=null) {
                        labels.add(new Label(y,"Action:"));actionPicker=s.refPicker.layout(new Rect(x+8,y++,Math.min(19,w-8),1),bounds);
                        targets.add(new RoutedTarget<>(Target.KIND,actionPicker.mapOutput(a->(Runnable)()->actionChanged(s)),space,true,editable));
                        int at=s.files.selectedIndex();button(targets,Target.REWRITE_UP,"Up",x,y,space,editable&&at>0);button(targets,Target.REWRITE_DOWN,"Down",x+6,y,space,editable&&at>=0&&at<s.rewriteSteps.size()-1);button(targets,Target.REWRITE_AUTOSQUASH,"Autosquash",x+14,y++,space,editable);
                        labels.add(new Label(y++,"Message · Alt+↑/↓ moves the selected commit"));
                        boolean message=at>=0&&at<s.rewriteSteps.size()&&(s.rewriteSteps.get(at).action()==RepositoryRewrite.Action.REWORD||s.rewriteSteps.get(at).action()==RepositoryRewrite.Action.SQUASH);
                        targets.add(new RoutedTarget<>(Target.DESCRIPTION,s.description.layout(new Rect(x,y,w,Math.max(1,bottom-5-y))).mapOutput(a->(Runnable)()->{}),space,true,editable&&message));
                    }
                } else labels.add(new Label(y++,"Review loads the exact commits; nothing is written yet."));
            }
            button(targets,Target.APPLY,s.rewritePlan==null?"Review":s.rewriteControl!=null?"Continue":"Start",x,bottom-3,space,editable&&validation(s).isEmpty());
            button(targets,Target.REFRESH,"Refresh",x+12,bottom-3,space,editable);
            button(targets,Target.CANCEL,"Cancel",bounds.rightExclusive()-10,bottom-2,space,!s.busy);
            if(s.details)button(targets,Target.DETAILS,"Details",x,bottom-2,space,true);
            if(s.canStop)button(targets,Target.STOP,"Stop",x+12,bottom-2,space,true);
        }
        var ids=targets.stream().map(RoutedTarget::id).toList();var scope=new FocusScope<>(s,FocusResetPolicy.FIRST_FOCUSABLE,targets,ids,ids);
        Target preferred=compact?Target.CANCEL:s.rewritePlan!=null?Target.APPLY:s.rewriteFocus!=null?s.rewriteFocus:s.rewriteControl!=null?s.rewriteMessageEditable?Target.DESCRIPTION:Target.APPLY:s.rewriteDraft!=null?Target.FILES:Target.NAME;
        if(s.focusRequested) {s.focus.context(scope,preferred);s.focus.focus(scope,preferred);if(!s.loading){s.focusRequested=false;s.rewriteFocus=null;}}else s.focus.context(scope,preferred);
        return new Placement(s,frame,scope,List.copyOf(labels),small,null,actionPicker,parentPicker);
    }
}
