package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import static dev.tuink.tui.GitDialogs.*;
import dev.tuink.project.git.*;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.*;
import java.util.*;

/** Local tools compose the existing modal, dropdown, list and field widgets. */
final class GitLocalToolsDialog {
    private GitLocalToolsDialog(){}
    static String validation(State s){
        var d=s.local().draft;
        if(d.tool==GitLocalToolsWorkflow.Tool.WORKTREE){if(d.catalog==null)return UiSymbols.label("Reading worktrees…");if(d.action!=RepositoryWorktrees.Action.CREATE&&d.action!=RepositoryWorktrees.Action.PRUNE&&(s.sourcePicker==null||s.sourcePicker.value().isBlank()))return "Select a linked worktree";if(d.action==RepositoryWorktrees.Action.CREATE&&s.field(GitDialogs.Target.NAME).text().isBlank())return "Choose the source branch or commit";}
        boolean path=d.tool==GitLocalToolsWorkflow.Tool.PATCH||d.tool==GitLocalToolsWorkflow.Tool.IGNORE||d.tool==GitLocalToolsWorkflow.Tool.WORKTREE&&Set.of(RepositoryWorktrees.Action.CREATE,RepositoryWorktrees.Action.MOVE,RepositoryWorktrees.Action.REPAIR).contains(d.action);
        if(path){if(s.field(GitDialogs.Target.PATH).text().isBlank())return "Choose the path";try{GitLocalToolsWorkflow.uri(s);}catch(RuntimeException invalid){return "Invalid path";}}
        if(d.tool==GitLocalToolsWorkflow.Tool.IGNORE&&s.field(GitDialogs.Target.NAME).text().isBlank())return "Choose the repository-relative path to ignore";
        if(d.tool==GitLocalToolsWorkflow.Tool.BISECT&&d.action==RepositoryBisect.Action.START&&(s.field(GitDialogs.Target.NAME).text().isBlank()||s.field(GitDialogs.Target.EMAIL).text().isBlank()))return "Choose good and bad revisions";
        if(d.tool==GitLocalToolsWorkflow.Tool.PATCH&&d.action==RepositoryPatchTransfer.Action.EXPORT_COMMITS&&(s.field(GitDialogs.Target.NAME).text().isBlank()||s.field(GitDialogs.Target.EMAIL).text().isBlank()))return "Choose the exclusive start and inclusive end of the series";
        return "";
    }
    static Action popup(Placement p,TuiInputEvent event){var s=p.state();var context=new FocusContext(true,true,FocusSpace.root(p.bounds()));String previous=GitLocalToolsWorkflow.key(s);if(p.sourcePicker()!=null&&p.sourcePicker().popupOpen())p.sourcePicker().handle(event,context);else if(p.refPicker()!=null)p.refPicker().handle(event,context);if(!previous.equals(GitLocalToolsWorkflow.key(s)))s.local().draft.edited();return Action.NONE;}
    static Placement place(State s,Rect viewport){
        int width=Math.min(84,viewport.width()),height=Math.min(24,viewport.height());boolean compact=width<56||height<18;var d=s.local().draft;String title=d.title();
        var small=compact?CompactDialogView.place(viewport,title):null;var bounds=compact?small.bounds():new Rect(viewport.x()+(viewport.width()-width)/2,viewport.y()+(viewport.height()-height)/2,width,height);
        var frame=compact?small.frame():new Modal(width,height,title).layout(bounds);var space=FocusSpace.root(viewport);var targets=new ArrayList<RoutedTarget<Target,Runnable>>();var labels=new ArrayList<Label>();DropDown<String>.Placement modes=null,entries=null;
        boolean editable=!s.loading&&!s.busy;int x=bounds.x()+2,y=bounds.y()+1,w=Math.max(0,width-4),bottom=bounds.bottomExclusive();
        if(compact){button(targets,Target.CANCEL,small.closeButton(),CompactDialogView.closeBounds(small.closeButton()),space,!s.busy);if(s.refPicker!=null)s.refPicker.dismissPopup();if(s.sourcePicker!=null)s.sourcePicker.dismissPopup();}
        else {
            labels.add(new Label(y++,CellText.ellipsizeMiddle(GitPath.display(java.nio.file.Path.of(java.net.URI.create(s.location.workTree())).toString())+UiSymbols.label(" · ")+s.branch,w,12)));
            if(d.tool==GitLocalToolsWorkflow.Tool.WORKTREE){
                if(s.sourcePicker!=null){labels.add(new Label(y,"Worktree:"));entries=s.sourcePicker.layout(new Rect(x+10,y++,w-10,1),bounds);targets.add(new RoutedTarget<>(Target.SOURCE_PICKER,entries.mapOutput(a->(Runnable)d::edited),space,true,editable));}
                if(Set.of(RepositoryWorktrees.Action.CREATE,RepositoryWorktrees.Action.MOVE,RepositoryWorktrees.Action.REPAIR).contains(d.action))field(targets,labels,Target.PATH,s.field(GitDialogs.Target.PATH),d.action==RepositoryWorktrees.Action.REPAIR?"Actual folder: ":"Destination: ",x,y++,w,space,editable);
                if(d.action==RepositoryWorktrees.Action.CREATE){field(targets,labels,Target.NAME,s.field(GitDialogs.Target.NAME),"Source: ",x,y++,w,space,editable);field(targets,labels,Target.EMAIL,s.field(GitDialogs.Target.EMAIL),"New branch: ",x,y++,w,space,editable);labels.add(new Label(y++,"Leave New branch empty to use an existing local branch."));}
                if(d.action==RepositoryWorktrees.Action.LOCK)field(targets,labels,Target.SUMMARY,s.field(GitDialogs.Target.SUMMARY),"Reason: ",x,y++,w,space,editable);
            } else if(d.tool==GitLocalToolsWorkflow.Tool.PATCH){
                field(targets,labels,Target.PATH,s.field(GitDialogs.Target.PATH),"Patch file: ",x,y++,w,space,editable);
                boolean series=d.action==RepositoryPatchTransfer.Action.EXPORT_COMMITS||d.action==RepositoryPatchTransfer.Action.APPLY_SERIES;
                if(!series){labels.add(new Label(y,"Target:"));modes=s.refPicker.layout(new Rect(x+9,y++,Math.min(24,w-9),1),bounds);targets.add(new RoutedTarget<>(Target.KIND,modes.mapOutput(a->(Runnable)d::edited),space,true,editable));}
                if(d.action==RepositoryPatchTransfer.Action.EXPORT_DIFF)field(targets,labels,Target.SUMMARY,s.field(GitDialogs.Target.SUMMARY),"Only path: ",x,y++,w,space,editable);
                if(d.action==RepositoryPatchTransfer.Action.EXPORT_COMMITS){field(targets,labels,Target.NAME,s.field(GitDialogs.Target.NAME),"After: ",x,y++,w,space,editable);field(targets,labels,Target.EMAIL,s.field(GitDialogs.Target.EMAIL),"Through: ",x,y++,w,space,editable);labels.add(new Label(y++,UiSymbols.label("Linear series · start excluded · end included")));}
                if(d.action==RepositoryPatchTransfer.Action.APPLY_SERIES)labels.add(new Label(y++,UiSymbols.label("Mailbox commits · authors/messages retained · conflicts use Current operation")));
            } else if(d.tool==GitLocalToolsWorkflow.Tool.IGNORE){field(targets,labels,Target.NAME,s.field(GitDialogs.Target.NAME),"Ignore path: ",x,y++,w,space,editable);field(targets,labels,Target.PATH,s.field(GitDialogs.Target.PATH),"Rules file: ",x,y++,w,space,editable);labels.add(new Label(y++,UiSymbols.label("Literal path relative to the repository · chosen .gitignore in an ancestor")));}
            else if(d.action==RepositoryBisect.Action.START){field(targets,labels,Target.NAME,s.field(GitDialogs.Target.NAME),"Good: ",x,y++,w,space,editable);field(targets,labels,Target.EMAIL,s.field(GitDialogs.Target.EMAIL),"Bad: ",x,y++,w,space,editable);}
            var details=d.details();var list=new ListView(details.size(),i->GitPath.display(details.get(i)),s.files).layout(new Rect(x,y,w,Math.max(1,bottom-6-y)));s.files=list.state();targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{if(a instanceof ListView.StateChanged c)s.files=c.state();}),space,true,editable));
            String apply = d.rule != null ? "Edit document" : d.plan == null ? "Review"
                : d.plan instanceof RepositoryPatchTransfer.Plan patch && patch.export() ? "Export" : "Apply";
            var actions = new ArrayList<FooterButton>();
            actions.add(new FooterButton(Target.APPLY, apply, editable && validation(s).isEmpty()));
            actions.add(new FooterButton(Target.REFRESH, "Refresh", editable));
            if (d.plan instanceof RepositoryPatchTransfer.Plan) {
                actions.add(new FooterButton(Target.EXTERNAL, "Preview Diff", editable));
            }
            footer(targets, bounds, space, s, actions);
        }
        var ids=targets.stream().map(RoutedTarget::id).toList();var scope=new FocusScope<>(s,FocusResetPolicy.FIRST_FOCUSABLE,targets,ids,ids);Target preferred=compact?Target.CANCEL:d.plan!=null||d.rule!=null?Target.APPLY:targets.stream().map(RoutedTarget::id).filter(t->t!=Target.FILES).findFirst().orElse(Target.APPLY);
        if(s.focusRequested){s.focus.context(scope,preferred);s.focus.focus(scope,preferred);if(!s.loading)s.focusRequested=false;}else s.focus.context(scope,preferred);
        return new Placement(s,frame,scope,List.copyOf(labels),small,null,modes,entries);
    }
}
