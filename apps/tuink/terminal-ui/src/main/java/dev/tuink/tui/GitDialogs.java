package dev.tuink.tui;

import dev.tuink.project.git.*;
import dev.tuiframe.cell.*;
import dev.tuiframe.geometry.*;
import dev.tuiframe.input.*;
import dev.tuiframe.text.TerminalPlainText;
import dev.tuiframe.widget.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Retained, repository-scoped drafts. Placements use the ordinary modal/focus/capture protocol. */
final class GitDialogs {
    enum Mode { COMMIT, IDENTITY, DIRTY, BATCH, REFS, REF_DIRTY, WRITE, WRITE_DIRTY, COMPARE, FILTERS }
    enum Target { FILES, SUMMARY, DESCRIPTION, SCOPE, NAME, EMAIL, KIND, UPSTREAM, FORCE, SWITCH, APPLY, REFRESH, DETAILS, STOP, CANCEL, SAVE, SAVED, SAVE_COPY, SINCE, UNTIL, PATH }
    enum Action { NONE, CANCEL, APPLY, REFRESH, OPEN_FILE, SCOPE, DETAILS, STOP, SAVE_AND_STAGE, STAGE_SAVED, SAVE_REF, COPY_REF }
    static final class State {
        final Mode mode;
        final RepositorySnapshot.Location location;
        final TextField summary=new TextField(), name=new TextField(), email=new TextField(), since=new TextField(), until=new TextField(), path=new TextField();
        final TextArea description=new TextArea();
        final FocusManager<Target> focus=new FocusManager<>();
        final DropDown<RepositoryIdentity.Scope> scopes=new DropDown<>(List.of(
            new DropDown.Option<>(RepositoryIdentity.Scope.REPOSITORY,"Repository"),
            new DropDown.Option<>(RepositoryIdentity.Scope.GLOBAL,"Global")),RepositoryIdentity.Scope.REPOSITORY);
        RepositoryCommit.Mode commitMode=RepositoryCommit.Mode.NORMAL;
        RepositoryRefs.Target commitTarget;
        RepositoryInspect.Details commitDetails;
        String seededCommit="";
        RepositoryBranches.Request comparisonContext;
        RepositoryRefs.Target beforeLease,afterLease;
        java.util.function.Consumer<RepositoryHistory.Filters> acceptFilters;
        RepositoryCommit.Mode actualCommitMode(){return commitMode==RepositoryCommit.Mode.AMEND_MESSAGE||commitMode==RepositoryCommit.Mode.AMEND_STAGED
            ? refPicker!=null&&refPicker.value().equals("Message and staged changes")?RepositoryCommit.Mode.AMEND_STAGED:RepositoryCommit.Mode.AMEND_MESSAGE:commitMode;}
        RepositoryHistory.Filters filters(){return new RepositoryHistory.Filters(summary.text(),name.text(),since.text(),until.text(),path.text());}
        RepositoryCommit.Preview preview;
        RepositoryIdentity.Snapshot identity;
        RepositoryStage.Request stage;
        RepositoryStage.Batch batch;
        RepositoryRefs.Preview ref;
        RepositoryRefs.Action refAction;
        RepositoryRefs.Change pendingRef;
        RepositoryWrite.Request pendingWrite;
        List<String> confirmation=List.of();
        DropDown<String> refPicker;
        List<RepositoryRefs.Target> upstreams=List.of();
        List<String> dirtyPaths=List.of();
        boolean force, switchAfter;
        ListView.State files=ListView.State.initial();
        boolean loading, busy, stale, canStop, details, focusRequested=true;
        int dirtyCount;
        String error="", branch="", operationId="";
        State(Mode mode,RepositorySnapshot.Location location){this.mode=mode;this.location=Objects.requireNonNull(location);}
        TextField field(Target target){return target==null?null:switch(target){
            case SUMMARY->summary;case DESCRIPTION->description.buffer();case NAME->name;case EMAIL->email;case SINCE->since;case UNTIL->until;case PATH->path;default->null;};}
        TextField focusedField(){return field(focus.focused().orElse(null));}
        boolean descriptionFocused(){return focus.focused().orElse(null)==Target.DESCRIPTION;}
        String message(){return summary.text().strip()+(description.text().isBlank()?"":"\n\n"+description.text())+"\n";}
        List<RepositorySnapshot.Entry> staged(){return preview==null?List.of():preview.files();}
        RepositorySnapshot.Entry selectedFile(){int index=files.selectedIndex();return index<0||index>=staged().size()?null:staged().get(index);}
        String validation(){
            if(mode==Mode.COMPARE)return stale?"Comparison changed · open it again":name.text().isBlank()||email.text().isBlank()?"Choose both commit trees":"";
            if(mode==Mode.FILTERS){try{filters();return "";}catch(RuntimeException invalid){return "Invalid filter · dates use YYYY-MM-DD; path is relative";}}
            if (mode==Mode.WRITE || mode==Mode.WRITE_DIRTY) return stale ? "Inputs changed · refresh Diff and choose the action again" : "";
            if(mode==Mode.REFS) {
                if(ref==null)return "Reading selected ref…";
                if(stale)return "Ref changed · close and select it again";
                var action=refAction;
                if((action==RepositoryRefs.Action.RENAME||action==RepositoryRefs.Action.DELETE_BRANCH)&&!ref.worktree().isEmpty())
                    return "Branch is checked out · switch away first";
                if(action==RepositoryRefs.Action.DELETE_BRANCH&&!ref.merged()&&!force)return "Not merged into HEAD · Force delete requires a choice";
                if((action==RepositoryRefs.Action.NEW_BRANCH||action==RepositoryRefs.Action.TRACK||action==RepositoryRefs.Action.RENAME||action==RepositoryRefs.Action.CREATE_TAG)
                        &&!RepositoryRefs.validName(name.text()))return "Enter a valid Git name";
                if(action==RepositoryRefs.Action.UPSTREAM&&upstreams.isEmpty())return "No remote-tracking branches · Fetch separately";
                if(action==RepositoryRefs.Action.CREATE_TAG&&refPicker!=null&&refPicker.value().equals("Annotated")&&description.text().isBlank())return "Enter the tag annotation";
                return "";
            }
            if(mode==Mode.COMMIT){
                if(preview==null)return "Reading staged files…";
                if(stale)return "Index or HEAD changed · Refresh to review";
                if(!preview.problem().isEmpty())return preview.problem();
                if(actualCommitMode()!=RepositoryCommit.Mode.AMEND_MESSAGE&&staged().isEmpty())return "No staged changes";
                if(commitMode!=RepositoryCommit.Mode.NORMAL&&commitTarget==null)return "Choose an existing commit";
                if(summary.text().isBlank())return "Enter a Summary";
                if(message().getBytes(StandardCharsets.UTF_8).length>64*1024)return "Commit message exceeds 64 KiB";
            }else if(mode==Mode.IDENTITY){
                if(identity==null)return "Reading Git identity…";
                if(!RepositoryIdentity.validName(name.text()))return "Enter an author name";
                if(!RepositoryIdentity.validEmail(email.text()))return "Enter a valid email";
            }
            return "";
        }
    }
    record Label(int y,String text){}
    static Placement place(State s,Rect viewport){
        int width=Math.min(76,viewport.width()),height=Math.min(s.mode==Mode.COMMIT?24:s.mode==Mode.REFS?19:s.mode==Mode.IDENTITY?13:s.mode==Mode.REF_DIRTY||s.mode==Mode.WRITE_DIRTY?14:s.mode==Mode.WRITE||s.mode==Mode.COMPARE?14:s.mode==Mode.FILTERS?15:10,viewport.height());
        int minimum=s.mode==Mode.FILTERS?15:s.mode==Mode.COMPARE?12:s.mode==Mode.COMMIT&&s.commitMode!=RepositoryCommit.Mode.NORMAL?16:s.mode==Mode.REF_DIRTY||s.mode==Mode.WRITE_DIRTY||s.mode==Mode.WRITE?14:s.mode==Mode.REFS&&s.refAction==RepositoryRefs.Action.CREATE_TAG?17:s.mode==Mode.COMMIT||s.mode==Mode.REFS?12:9;
        boolean compact=width<34||height<minimum;
        String title=switch(s.mode){case COMMIT->s.commitMode==RepositoryCommit.Mode.NORMAL?"Commit":s.commitMode==RepositoryCommit.Mode.FIXUP?"Create fixup commit":"Amend HEAD";case IDENTITY->"Git identity";case DIRTY->"Stage file";case BATCH->s.batch.label();case REFS->s.refAction.label();case REF_DIRTY->"Unsaved documents · Switch";case WRITE->s.pendingWrite.label();case WRITE_DIRTY->"Unsaved document · Restore";case COMPARE->"Compare commit trees";case FILTERS->"History filters";};
        var small=compact?CompactDialogView.place(viewport,title):null;
        var bounds=compact?small.bounds():new Rect(viewport.x()+(viewport.width()-width)/2,viewport.y()+(viewport.height()-height)/2,width,height);
        var frame=compact?small.frame():new Modal(width,height,title).layout(bounds);
        var space=FocusSpace.root(viewport);var targets=new ArrayList<RoutedTarget<Target,Runnable>>();var labels=new ArrayList<Label>();
        DropDown<RepositoryIdentity.Scope>.Placement scopePicker=null;
        DropDown<String>.Placement refPicker=null;
        boolean editable=!s.loading&&!s.busy;int x=bounds.x()+2,y=bounds.y()+1,w=Math.max(0,width-4);
        if(compact){button(targets,Target.CANCEL,small.closeButton(),CompactDialogView.closeBounds(small.closeButton()),space,true);s.scopes.dismissPopup();if(s.refPicker!=null)s.refPicker.dismissPopup();}
        else {
            String branch=" · "+CellText.ellipsizeMiddle(s.branch,Math.min(18,Math.max(5,w/3)),6);
            String path=GitPath.display(java.nio.file.Path.of(java.net.URI.create(s.location.workTree())).toString());
            labels.add(new Label(y++,"Repository: "+CellText.ellipsizeMiddle(path,Math.max(1,w-12-CellText.width(branch)),12)+branch));
            if(s.mode==Mode.COMMIT){
                if(s.commitMode!=RepositoryCommit.Mode.NORMAL){
                    labels.add(new Label(y++,s.commitTarget==null?"Reading commit…":(s.commitMode==RepositoryCommit.Mode.FIXUP?"Fixup target: ":"Replace HEAD: ")+s.commitTarget.commitId()));
                    if(s.commitMode!=RepositoryCommit.Mode.FIXUP&&s.refPicker!=null){
                        labels.add(new Label(y,"Mode: "));refPicker=s.refPicker.layout(new Rect(x+6,y++,Math.max(1,Math.min(w-6,s.refPicker.width())),1),bounds);
                        targets.add(new RoutedTarget<>(Target.KIND,refPicker.mapOutput(v->(Runnable)()->{}),space,true,editable));
                    }
                }
                labels.add(new Label(y++,(s.actualCommitMode()==RepositoryCommit.Mode.AMEND_MESSAGE?"Staged files kept (":"Staged files (")+s.staged().size()+") · Enter: Diff"));
                int count=Math.max(1,Math.min(5,height-11));
                var list=new ListView(s.staged().size(),i->" "+s.staged().get(i).path().label(),s.files).layout(new Rect(x,y,w,count));s.files=list.state();
                targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{
                    if(a instanceof ListView.StateChanged c)s.files=c.state();else if(a instanceof ListView.ItemPressed p)s.files=p.state();
                }),space,true,editable&&!s.staged().isEmpty()));y+=count;
                field(targets,labels,Target.SUMMARY,s.summary,"Summary: ",x,y++,w,space,editable&&s.commitMode!=RepositoryCommit.Mode.FIXUP);
                labels.add(new Label(y++,"Description · Enter: new line"));
                targets.add(new RoutedTarget<>(Target.DESCRIPTION,s.description.layout(new Rect(x,y,w,Math.max(1,bounds.bottomExclusive()-4-y)))
                    .mapOutput(a->(Runnable)()->{if(a==TextField.Action.INPUT_REJECTED)s.error="Text input was rejected";}),space,true,editable&&s.commitMode!=RepositoryCommit.Mode.FIXUP));
            }else if(s.mode==Mode.COMPARE){
                field(targets,labels,Target.NAME,s.name,"Before: ",x,++y,w,space,editable);
                field(targets,labels,Target.EMAIL,s.email,"After:  ",x,++y,w,space,editable);
                labels.add(new Label(y+2,"Committed trees only · OID or branch/tag name"));
            }else if(s.mode==Mode.FILTERS){
                field(targets,labels,Target.SUMMARY,s.summary,"Text/hash: ",x,y++,w,space,editable);
                field(targets,labels,Target.NAME,s.name,"Author:    ",x,y++,w,space,editable);
                field(targets,labels,Target.SINCE,s.since,"From:      ",x,y++,w,space,editable);
                field(targets,labels,Target.UNTIL,s.until,"Through:   ",x,y++,w,space,editable);
                field(targets,labels,Target.PATH,s.path,"Path:      ",x,y++,w,space,editable);
                labels.add(new Label(y++,"Author dates: YYYY-MM-DD · literal relative path"));
            }else if(s.mode==Mode.IDENTITY){
                labels.add(new Label(y,"Scope: "));
                scopePicker=s.scopes.layout(new Rect(x+7,y++,Math.min(w-7,s.scopes.width()),1),bounds);
                targets.add(new RoutedTarget<>(Target.SCOPE,scopePicker.mapOutput(a->(Runnable)()->{}),space,true,editable));
                field(targets,labels,Target.NAME,s.name,"Name:  ",x,++y,w,space,editable);
                field(targets,labels,Target.EMAIL,s.email,"Email: ",x,++y,w,space,editable);
                if(s.identity!=null)labels.add(new Label(++y,"Effective: "+s.identity.effectiveName()+" <"+s.identity.effectiveEmail()+">"));
            }else if(s.mode==Mode.DIRTY){
                labels.add(new Label(++y,s.stage.target()));labels.add(new Label(++y,"This document has unsaved changes."));
                button(targets,Target.SAVE,"Save and stage",x,++y,space,editable);
                button(targets,Target.SAVED,"Stage saved version",x,++y,space,editable);
            }else if(s.mode==Mode.REFS) {
                if(s.ref!=null) {
                    labels.add(new Label(y++,"Target: "+s.ref.target().label()));
                    labels.add(new Label(y++,s.ref.target().ref().isEmpty()?"Immutable commit":s.ref.target().ref()));
                    if(!s.ref.worktree().isEmpty())labels.add(new Label(y++,"Worktree: "+GitPath.display(s.ref.worktree())));
                    if(s.ref.target().local())labels.add(new Label(y++,"Upstream: "+(s.ref.upstream().isEmpty()?"none":s.ref.upstream())));
                    var a=s.refAction;
                    if(a==RepositoryRefs.Action.NEW_BRANCH||a==RepositoryRefs.Action.TRACK||a==RepositoryRefs.Action.RENAME||a==RepositoryRefs.Action.CREATE_TAG)
                        field(targets,labels,Target.NAME,s.name,"Name: ",x,y++,w,space,editable);
                    if(s.refPicker!=null) {
                        labels.add(new Label(y,a==RepositoryRefs.Action.UPSTREAM?"Upstream:":"Type:"));
                        int indent=a==RepositoryRefs.Action.UPSTREAM?10:6;
                        refPicker=s.refPicker.layout(new Rect(x+indent,y++,Math.max(1,Math.min(w-indent,s.refPicker.width())),1),bounds);
                        targets.add(new RoutedTarget<>(a==RepositoryRefs.Action.UPSTREAM?Target.UPSTREAM:Target.KIND,refPicker.mapOutput(v->(Runnable)()->{}),space,true,editable));
                    }
                    if(a==RepositoryRefs.Action.CREATE_TAG) {
                        labels.add(new Label(y++,"Annotation · configured Git signing is inherited"));
                        targets.add(new RoutedTarget<>(Target.DESCRIPTION,s.description.layout(new Rect(x,y,w,Math.max(1,bounds.bottomExclusive()-5-y))).mapOutput(v->(Runnable)()->{}),space,true,editable&&s.refPicker.value().equals("Annotated")));
                    }else if(a==RepositoryRefs.Action.DELETE_BRANCH) {
                        labels.add(new Label(y++,s.ref.merged()?"Merged into current HEAD":"Not merged into current HEAD"));
                        check(targets,Target.FORCE,"Force delete local branch",s.force,value->s.force=value,x,y++,w,space,editable);
                    }else if(a==RepositoryRefs.Action.NEW_BRANCH||a==RepositoryRefs.Action.TRACK) {
                        check(targets,Target.SWITCH,"Switch after creation",s.switchAfter,value->s.switchAfter=value,x,y++,w,space,editable);
                    }else if(a==RepositoryRefs.Action.DELETE_TAG)labels.add(new Label(y++,"Delete LOCAL tag only · server tag stays unchanged"));
                    else if(a==RepositoryRefs.Action.SWITCH)labels.add(new Label(y++,"Saved local changes are preserved; Git may refuse."));
                }
            }else if(s.mode==Mode.WRITE || s.mode==Mode.WRITE_DIRTY) {
                for(var line:s.confirmation) labels.add(new Label(y++,line));
                if(s.mode==Mode.WRITE_DIRTY) {
                    labels.add(new Label(y++,"Save unsaved text before restoring the working file."));
                    button(targets,Target.SAVE,"Save",x,y++,space,editable);
                    button(targets,Target.SAVE_COPY,"Save copy...",x,y,space,editable);
                }
            }else if(s.mode==Mode.REF_DIRTY) {
                labels.add(new Label(y++,"Save each unsaved document before switching."));
                for(var dirtyPath:s.dirtyPaths.stream().limit(3).toList())labels.add(new Label(y++,dirtyPath));
                labels.add(new Label(y++,s.dirtyPaths.size()+" document(s) · Save copy uses Save As"));
                button(targets,Target.SAVE,"Save",x,y++,space,editable);
                button(targets,Target.SAVE_COPY,"Save copy...",x,y,space,editable);
            }else {
                labels.add(new Label(++y,s.batch.files().size()+" saved file(s) · "+s.dirtyCount+" unsaved document(s)"));
                labels.add(new Label(++y,s.batch.action()==RepositoryStage.Action.STAGE?"Only saved bytes will be staged.":"Files and editor text stay unchanged."));
            }
            int bottom=bounds.bottomExclusive();
            if(s.mode==Mode.COMMIT||s.mode==Mode.IDENTITY||s.mode==Mode.BATCH||s.mode==Mode.REFS||s.mode==Mode.WRITE||s.mode==Mode.COMPARE||s.mode==Mode.FILTERS)
                button(targets,Target.APPLY,s.mode==Mode.COMMIT?s.commitMode==RepositoryCommit.Mode.NORMAL?"Commit":s.commitMode==RepositoryCommit.Mode.FIXUP?"Create fixup":"Amend":s.mode==Mode.IDENTITY?"Apply":s.mode==Mode.REFS&&s.force?"Force delete":"Continue",x,bottom-3,space,editable&&s.validation().isEmpty());
            if(s.mode==Mode.COMMIT||s.mode==Mode.IDENTITY)button(targets,Target.REFRESH,"Refresh",x+12,bottom-3,space,editable);
            button(targets,Target.CANCEL,"Cancel",Math.max(x,bounds.rightExclusive()-12),bottom-2,space,!s.busy);
            if(s.details)button(targets,Target.DETAILS,"Details",x,bottom-2,space,true);
            if(s.canStop)button(targets,Target.STOP,"Stop",x+12,bottom-2,space,true);
        }
        var ids=targets.stream().map(RoutedTarget::id).toList();var scope=new FocusScope<>(s,FocusResetPolicy.FIRST_FOCUSABLE,targets,ids,ids);
        var preferred=compact?Target.CANCEL:s.mode==Mode.COMMIT?s.commitMode==RepositoryCommit.Mode.FIXUP?Target.APPLY:Target.SUMMARY:s.mode==Mode.FILTERS?Target.SUMMARY:s.mode==Mode.COMPARE?Target.NAME:s.mode==Mode.IDENTITY?Target.SCOPE:s.mode==Mode.DIRTY||s.mode==Mode.REF_DIRTY||s.mode==Mode.WRITE_DIRTY?Target.SAVE:s.mode==Mode.REFS&&targets.stream().anyMatch(t->t.id()==Target.NAME)?Target.NAME:Target.APPLY;
        if(s.focusRequested){
            var initial=scope.target(preferred).map(RoutedTarget::focusEligible).orElse(false)?preferred:Target.CANCEL;
            s.focus.focus(scope,initial);
            // Resolve a disabled initial action once; enabling it later must not steal focus.
            if(!s.loading)s.focusRequested=false;
        }else s.focus.context(scope,preferred);
        return new Placement(s,frame,scope,List.copyOf(labels),small,scopePicker,refPicker);
    }
    private static void field(List<RoutedTarget<Target,Runnable>> targets,List<Label> labels,Target id,TextField field,String label,int x,int y,int width,FocusSpace space,boolean enabled){
        labels.add(new Label(y,label));int indent=CellText.width(label);
        targets.add(new RoutedTarget<>(id,field.layout(new Rect(x+indent,y,Math.max(0,width-indent),1)).mapOutput(a->(Runnable)()->{}),space,true,enabled));
    }
    private static void button(List<RoutedTarget<Target,Runnable>> targets,Target id,String text,int x,int y,FocusSpace space,boolean enabled){
        var b=new Button(text);button(targets,id,b,new Rect(x,y,b.width(),1),space,enabled);
    }
    private static void button(List<RoutedTarget<Target,Runnable>> targets,Target id,Button b,Rect bounds,FocusSpace space,boolean enabled){
        targets.add(new RoutedTarget<>(id,b.layout(bounds).mapOutput(a->(Runnable)()->{}),space,true,enabled));
    }
    private static void check(List<RoutedTarget<Target,Runnable>> targets,Target id,String label,boolean value,java.util.function.Consumer<Boolean> changed,int x,int y,int w,FocusSpace space,boolean enabled) {
        var button=new CheckButton(label,value);targets.add(new RoutedTarget<>(id,button.layout(new Rect(x,y,Math.min(w,button.width()),1)).mapOutput(v->(Runnable)()->changed.accept(v)),space,true,enabled));
    }
    record Placement(State state,PlacedModal frame,FocusScope<Target,Runnable> scope,List<Label> labels,
                     CompactDialogView.Placement compact,DropDown<RepositoryIdentity.Scope>.Placement picker,DropDown<String>.Placement refPicker){
        Rect bounds(){return frame.bounds();}
        boolean popupOpen(){return picker!=null&&picker.popupOpen()||refPicker!=null&&refPicker.popupOpen();}
        Optional<Point> cursor(){
            if(popupOpen())return Optional.empty();var id=state.focus.focused().orElse(null);if(id==null)return Optional.empty();
            var target=scope.target(id).orElse(null);var context=state.focus.peekContext(scope,id).orElse(null);
            return target==null||context==null||!(target.placement() instanceof PlacedCursorSource source)?Optional.empty():source.cursorPosition(context).flatMap(context.space()::terminalPoint);
        }
        Action handle(TuiInputEvent event,WindowPointerCapture capture,Object surface){
            if(popupOpen()){
                if(refPicker!=null&&refPicker.popupOpen()){refPicker.handle(event,new FocusContext(true,true,FocusSpace.root(bounds())));return Action.NONE;}
                var result=picker.handle(event,new FocusContext(true,true,FocusSpace.root(bounds())));
                return result.output().orElse(null)==DropDown.Action.VALUE_CHANGED?Action.SCOPE:Action.NONE;
            }
            if(event instanceof KeyStroke key&&key.key()==KeyStroke.Key.ESCAPE)return state.busy?Action.NONE:Action.CANCEL;
            if(event instanceof PointerEvent p&&p.kind()==PointerEvent.Kind.PRESS&&p.button()==PointerEvent.Button.LEFT&&frame.closeHit(p.row(),p.column()))return state.busy?Action.NONE:Action.CANCEL;
            var route=state.focus.route(scope,event);if(route.navigationConsumed()||route.target().isEmpty())return Action.NONE;
            var target=route.target().orElseThrow();String before=state.focusedField()==null?"":state.focusedField().text();
            var result=FieldInputDispatcher.event(state.field(target.id()),event,64*1024,input->target.placement().handle(input,route.context().orElseThrow()),(Runnable)()->state.error="Text input exceeds 64 KiB");
            state.focus.apply(scope,target.id(),result.focusRequest());result.output().ifPresent(Runnable::run);
            if(capture!=null)capture.observe(surface,scope,target.id(),result);
            if(!before.equals(state.focusedField()==null?"":state.focusedField().text()))state.error="";
            if(result.output().isPresent())return switch(target.id()){
                case APPLY->Action.APPLY;case CANCEL->Action.CANCEL;case REFRESH->Action.REFRESH;case DETAILS->Action.DETAILS;case STOP->Action.STOP;
                case SAVE->state.mode==Mode.REF_DIRTY||state.mode==Mode.WRITE_DIRTY?Action.SAVE_REF:Action.SAVE_AND_STAGE;case SAVED->Action.STAGE_SAVED;case SAVE_COPY->Action.COPY_REF;
                case SCOPE->state.identity!=null&&state.identity.scope()!=state.scopes.value()?Action.SCOPE:Action.NONE;
                case FILES->event instanceof KeyStroke key&&key.key()==KeyStroke.Key.ENTER?Action.OPEN_FILE:Action.NONE;
                default->Action.NONE;
            };return Action.NONE;
        }
        void paint(Canvas canvas,Theme theme){
            if(compact!=null){compact.paint(canvas,theme,WidgetState.NORMAL);return;}
            frame.paint(canvas,theme,WidgetState.NORMAL);var body=theme.resolveStyle(WidgetThemeKeys.MODAL_BODY);
            for(var label:labels)CellText.drawClipped(canvas,bounds().x()+2,label.y(),TerminalPlainText.singleLine(label.text()),body,Math.max(0,bounds().width()-4));
            String status=state.busy?"Working… · Details shows Git output":state.loading?"Reading Git…":!state.error.isEmpty()?state.error:state.validation();
            CellText.drawClipped(canvas,bounds().x()+2,bounds().bottomExclusive()-4,TerminalPlainText.singleLine(status),body,Math.max(0,bounds().width()-4));
            for(var target:scope.targets())target.placement().paint(canvas,theme,state.focus.peekContext(scope,target.id()).orElseThrow().widgetState());
            if(picker!=null)picker.paintPopup(canvas,theme,WidgetState.FOCUSED);
            if(refPicker!=null)refPicker.paintPopup(canvas,theme,WidgetState.FOCUSED);
        }
    }
}
