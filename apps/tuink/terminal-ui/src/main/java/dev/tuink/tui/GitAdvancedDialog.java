package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import static dev.tuink.tui.GitDialogs.*;
import dev.tuink.project.git.*;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Shared fields, dropdowns and list focus; no repository I/O occurs in placement or paint. */
final class GitAdvancedDialog {
    private GitAdvancedDialog(){}
    static String directory(State s){if(s.field(GitDialogs.Target.PATH).text().isBlank())return "";Path path=Path.of(s.field(GitDialogs.Target.PATH).text());if(!path.isAbsolute())path=Path.of(URI.create(s.location.workTree())).resolve(path);return path.toAbsolutePath().normalize().toUri().toString();}
    static String validation(State s){var d=s.advanced().draft;
        if(d.tool==GitAdvancedWorkflow.Tool.SUBMODULE){if(d.modules==null)return UiSymbols.label("Reading submodules…");if(s.sourcePicker==null||s.sourcePicker.value().isBlank())return "Choose a submodule";}
        if(d.tool==GitAdvancedWorkflow.Tool.LFS){if(d.lfs==null)return UiSymbols.label("Reading Git LFS…");if(!d.lfs.installed())return d.lfs.message();if(s.field(GitDialogs.Target.NAME).text().isBlank())return "Choose a pattern or remote";}
        if(d.tool==GitAdvancedWorkflow.Tool.SIGNING&&d.signing==null)return UiSymbols.label("Reading signing configuration…");
        if(d.tool==GitAdvancedWorkflow.Tool.SEARCH||d.tool==GitAdvancedWorkflow.Tool.BISECT_RUN){if(s.field(GitDialogs.Target.SUMMARY).text().isBlank())return d.tool==GitAdvancedWorkflow.Tool.SEARCH?"Enter the changed text":"Enter the test command";try{int first=Integer.parseInt(s.field(GitDialogs.Target.SINCE).text()),second=Integer.parseInt(s.field(GitDialogs.Target.UNTIL).text());if(first<1||first>(d.tool==GitAdvancedWorkflow.Tool.SEARCH?2000:600)||second<1||second>(d.tool==GitAdvancedWorkflow.Tool.SEARCH?500:256))return "Choose limits within the shown ranges";}catch(NumberFormatException invalid){return "Enter positive whole-number limits";}}
        if(d.tool==GitAdvancedWorkflow.Tool.BISECT_RUN){if(d.bisect==null||!d.bisect.active()||!d.bisect.found().isBlank())return "Start a manual Bisect before running tests";try{directory(s);}catch(RuntimeException invalid){return "Choose a valid test folder";}}
        return "";
    }
    static Action popup(Placement p,TuiInputEvent event){var s=p.state();var context=new FocusContext(true,true,FocusSpace.root(p.bounds()));String previous=GitAdvancedWorkflow.key(s);
        if(p.extraPicker()!=null&&p.extraPicker().popupOpen())p.extraPicker().handle(event,context);else if(p.sourcePicker()!=null&&p.sourcePicker().popupOpen())p.sourcePicker().handle(event,context);else if(p.refPicker()!=null)p.refPicker().handle(event,context);
        if(!previous.equals(GitAdvancedWorkflow.key(s)))s.advanced().draft.edited();return Action.NONE;
    }
    static Placement place(State s,Rect viewport){int width=Math.min(88,viewport.width()),height=Math.min(26,viewport.height());boolean compact=width<56||height<18;var d=s.advanced().draft;
        var small=compact?CompactDialogView.place(viewport,d.title()):null;var bounds=compact?small.bounds():new Rect(viewport.x()+(viewport.width()-width)/2,viewport.y()+(viewport.height()-height)/2,width,height);
        var frame=compact?small.frame():new Modal(width,height,d.title()).layout(bounds);var space=FocusSpace.root(viewport);var targets=new ArrayList<RoutedTarget<Target,Runnable>>();var labels=new ArrayList<Label>();
        DropDown<String>.Placement modes=null,entries=null,extra=null;boolean editable=!s.loading&&!s.busy;int x=bounds.x()+2,y=bounds.y()+1,w=Math.max(0,width-4),bottom=bounds.bottomExclusive();
        if(compact){button(targets,Target.CANCEL,small.closeButton(),CompactDialogView.closeBounds(small.closeButton()),space,!s.busy);if(s.refPicker!=null)s.refPicker.dismissPopup();if(s.sourcePicker!=null)s.sourcePicker.dismissPopup();if(s.advanced().extraPicker!=null)s.advanced().extraPicker.dismissPopup();}
        else {
            labels.add(new Label(y++,CellText.ellipsizeMiddle(GitPath.display(Path.of(URI.create(s.location.workTree())).toString())+UiSymbols.label(" · ")+s.branch,w,12)));
            switch(d.tool){
                case SUBMODULE->{if(s.sourcePicker!=null){labels.add(new Label(y,"Submodule:"));entries=s.sourcePicker.layout(new Rect(x+12,y++,w-12,1),bounds);targets.add(new RoutedTarget<>(Target.SOURCE_PICKER,entries.mapOutput(a->(Runnable)d::edited),space,true,editable));}}
                case LFS->field(targets,labels,Target.NAME,s.field(GitDialogs.Target.NAME),d.action==RepositoryLfs.Action.FETCH||d.action==RepositoryLfs.Action.PULL?"Remote: ":"Pattern: ",x,y++,w,space,editable);
                case SIGNING->{if(s.refPicker!=null){labels.add(new Label(y,"Format:"));modes=s.refPicker.layout(new Rect(x+10,y++,w-10,1),bounds);targets.add(new RoutedTarget<>(Target.KIND,modes.mapOutput(a->(Runnable)d::edited),space,true,editable));
                    field(targets,labels,Target.NAME,s.field(GitDialogs.Target.NAME),"Key (blank = inherit): ",x,y++,w,space,editable);
                    labels.add(new Label(y,"Commits:"));entries=s.sourcePicker.layout(new Rect(x+10,y++,w-10,1),bounds);targets.add(new RoutedTarget<>(Target.SOURCE_PICKER,entries.mapOutput(a->(Runnable)d::edited),space,true,editable));
                    labels.add(new Label(y,"Tags:"));extra=s.advanced().extraPicker.layout(new Rect(x+10,y++,w-10,1),bounds);targets.add(new RoutedTarget<>(Target.ADVANCED_OPTION,extra.mapOutput(a->(Runnable)d::edited),space,true,editable));}}
                case BISECT_RUN->{field(targets,labels,Target.SUMMARY,s.field(GitDialogs.Target.SUMMARY),"Command: ",x,y++,w,space,editable);field(targets,labels,Target.PATH,s.field(GitDialogs.Target.PATH),"Folder: ",x,y++,w,space,editable);field(targets,labels,Target.SINCE,s.field(GitDialogs.Target.SINCE),UiSymbols.label("Seconds per test (1–600): "),x,y++,w,space,editable);field(targets,labels,Target.UNTIL,s.field(GitDialogs.Target.UNTIL),UiSymbols.label("Maximum steps (1–256): "),x,y++,w,space,editable);}
                case SEARCH->{field(targets,labels,Target.SUMMARY,s.field(GitDialogs.Target.SUMMARY),"Changed text: ",x,y++,w,space,editable);field(targets,labels,Target.NAME,s.field(GitDialogs.Target.NAME),"After (excluded): ",x,y++,w,space,editable);field(targets,labels,Target.EMAIL,s.field(GitDialogs.Target.EMAIL),"Through (included): ",x,y++,w,space,editable);field(targets,labels,Target.PATH,s.field(GitDialogs.Target.PATH),"Only path: ",x,y++,w,space,editable);field(targets,labels,Target.SINCE,s.field(GitDialogs.Target.SINCE),UiSymbols.label("Examine commits (1–2000): "),x,y++,w,space,editable);field(targets,labels,Target.UNTIL,s.field(GitDialogs.Target.UNTIL),UiSymbols.label("Maximum results (1–500): "),x,y++,w,space,editable);}
            }
            var details=d.tool==GitAdvancedWorkflow.Tool.SEARCH?List.of(UiSymbols.label("Literal additions/removals · first-parent Diff for merge commits"),"Enter on a result opens the common Unified/Parallel Diff"):d.details();
            var list=new ListView(details.size(),i->GitPath.display(details.get(i)),s.files).layout(new Rect(x,y,w,Math.max(1,bottom-6-y)));s.files=list.state();targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{if(a instanceof ListView.StateChanged c)s.files=c.state();}),space,true,editable));
            String apply = d.tool == GitAdvancedWorkflow.Tool.SEARCH ? "Search" : d.plan == null ? "Review"
                : d.tool == GitAdvancedWorkflow.Tool.BISECT_RUN ? "Run tests" : "Apply";
            footer(targets, bounds, space, s, List.of(
                new FooterButton(Target.APPLY, apply, editable && validation(s).isEmpty()),
                new FooterButton(Target.REFRESH, "Refresh", editable)));
        }
        var ids=targets.stream().map(RoutedTarget::id).toList();var scope=new FocusScope<>(s,FocusResetPolicy.FIRST_FOCUSABLE,targets,ids,ids);Target preferred=compact?Target.CANCEL:d.plan!=null?Target.APPLY:targets.stream().map(RoutedTarget::id).filter(t->t!=Target.FILES).findFirst().orElse(Target.CANCEL);
        if(s.focusRequested){s.focus.context(scope,preferred);s.focus.focus(scope,preferred);if(!s.loading)s.focusRequested=false;}else s.focus.context(scope,preferred);
        return new Placement(s,frame,scope,List.copyOf(labels),small,null,modes,entries,extra);
    }
}
