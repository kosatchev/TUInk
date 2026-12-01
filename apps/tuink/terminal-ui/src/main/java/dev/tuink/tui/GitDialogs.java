package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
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
    enum Mode { COMMIT, IDENTITY, DIRTY, BATCH, REFS, REF_DIRTY, WRITE, WRITE_DIRTY, COMPARE, FILTERS, REMOTE, NETWORK, CREATE, AUTH, MERGE, STASH, REWRITE, RECOVERY, LOCAL_TOOLS, ADVANCED }
    enum Target { FILES, SUMMARY, DESCRIPTION, SCOPE, NAME, EMAIL, KIND, UPSTREAM, FORCE, SWITCH, APPLY, REFRESH, DETAILS, STOP, CANCEL, SAVE, SAVED, SAVE_COPY, SINCE, UNTIL, PATH, SECRET, EXTERNAL, UPSTREAM_NETWORK, OPEN_AFTER, SOURCE_PICKER, ALL_TAGS, STASH_UNTRACKED, STASH_KEEP_INDEX, STASH_RESTORE_INDEX, REWRITE_UP, REWRITE_DOWN, REWRITE_AUTOSQUASH, REWRITE_FLATTEN, ADVANCED_OPTION }
    enum Action { NONE, CANCEL, APPLY, REFRESH, OPEN_FILE, SCOPE, DETAILS, STOP, SAVE_AND_STAGE, STAGE_SAVED, SAVE_REF, COPY_REF, EXTERNAL, MOVE_UP, MOVE_DOWN, AUTOSQUASH }
    static final class State {
        final Mode mode;
        final RepositorySnapshot.Location location;
        final TextField summary=new TextField(), name=new TextField(), email=new TextField(), since=new TextField(), until=new TextField(), path=new TextField();
        final TextArea description=new TextArea();
        GitLocalToolsWorkflow.Draft local;
        GitAdvancedWorkflow.Draft advanced;
        DropDown<String> extraPicker;
        boolean recoveryReflog;
        RepositoryBranches.Request recoveryContext;
        RepositoryRecovery.Plan recoveryPlan;
        RepositoryRewrite.Mode rewriteMode;
        RepositoryMerge.Action rewriteControl;
        RepositoryMerge.State rewriteBefore;
        RepositoryRewrite.Draft rewriteDraft;
        RepositoryRewrite.Plan rewritePlan;
        List<RepositoryRewrite.Step> rewriteSteps=List.of();
        RepositoryBranches.Request rewriteContext;
        boolean rewriteFlatten;
        boolean rewriteMessageEditable=true;
        Target rewriteFocus;
        final FocusManager<Target> focus=new FocusManager<>();
        final DropDown<RepositoryIdentity.Scope> scopes=new DropDown<>(List.of(
            new DropDown.Option<>(RepositoryIdentity.Scope.REPOSITORY,"Repository"),
            new DropDown.Option<>(RepositoryIdentity.Scope.GLOBAL,"Global")),RepositoryIdentity.Scope.REPOSITORY);
        dev.tuink.project.git.RepositoryMerge.State mergeState;
        dev.tuink.project.git.RepositoryMerge.Plan mergePlan;
        RepositoryStash.Catalog stashCatalog;
        RepositoryStash.Entry stashEntry;
        RepositoryStash.Action stashAction;
        RepositoryStash.Plan stashPlan;
        void discardStashPlan(){if(stashPlan!=null){stashPlan.close();stashPlan=null;}}
        GitPath stashFile;
        boolean stashUntracked, stashKeepIndex, stashRestoreIndex;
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
        dev.tuink.project.git.RepositoryNetwork.Catalog networkCatalog;
        dev.tuink.project.git.RepositoryNetwork.ConfigAction remoteAction;
        dev.tuink.project.git.RepositoryNetwork.Action networkAction;
        dev.tuink.project.git.RepositoryNetwork.Plan networkPlan;
        dev.tuink.project.git.RepositoryNetwork.CreationKind creationKind;
        dev.tuink.project.git.RepositoryNetwork.Prompt authentication;
        final TextField secret=new TextField().secret(true);
        boolean networkUpstream,openAfter=true,allTags,tagsLimited;
        DropDown<String> sourcePicker;
        ListView.WrappedText authenticationText;
        String chosenTag="";
        java.util.List<String> availableTags=java.util.List.of();
        dev.tuink.project.git.RepositoryNetwork.Selection networkSelection(){return new dev.tuink.project.git.RepositoryNetwork.Selection(networkCatalog,networkAction,
            refPicker==null?"":refPicker.value(),name.text(),email.text(),networkUpstream,
            networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_TAGS?allTags?availableTags:java.util.List.of(path.text()):java.util.List.of());}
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
        State(Mode mode,RepositorySnapshot.Location location){this.mode=mode;this.location=Objects.requireNonNull(location);if(mode==Mode.COMMIT||mode==Mode.REFS)sourcePicker=GitAdvancedWorkflow.policyPicker("INHERIT");}
        RepositorySigning.Options signingOptions(){return mode==Mode.REFS&&refAction!=RepositoryRefs.Action.CREATE_TAG?RepositorySigning.Options.INHERIT:new RepositorySigning.Options(sourcePicker==null?RepositorySigning.Policy.INHERIT:RepositorySigning.Policy.valueOf(sourcePicker.value()),email.text());}
        TextField field(Target target){return target==null?null:switch(target){
            case SUMMARY->summary;case DESCRIPTION->description.buffer();case NAME->name;case EMAIL->email;case SINCE->since;case UNTIL->until;case PATH->path;case SECRET->secret;default->null;};}
        TextField focusedField(){return field(focus.focused().orElse(null));}
        boolean descriptionFocused(){return focus.focused().orElse(null)==Target.DESCRIPTION;}
        String message(){return summary.text().strip()+(description.text().isBlank()?"":"\n\n"+description.text())+"\n";}
        List<RepositorySnapshot.Entry> staged(){return preview==null?List.of():preview.files();}
        RepositorySnapshot.Entry selectedFile(){int index=files.selectedIndex();return index<0||index>=staged().size()?null:staged().get(index);}
        String validation(){
            if(mode==Mode.COMMIT||mode==Mode.REFS&&refAction==RepositoryRefs.Action.CREATE_TAG){try{var options=signingOptions();if(mode==Mode.REFS&&options.policy()==RepositorySigning.Policy.SIGN&&refPicker!=null&&!refPicker.value().equals("Annotated"))return "Signed tags must be annotated";}catch(IllegalArgumentException invalid){return invalid.getMessage();}}
            if(mode==Mode.ADVANCED)return GitAdvancedDialog.validation(this);
            if(mode==Mode.LOCAL_TOOLS)return GitLocalToolsDialog.validation(this);
            if(mode==Mode.RECOVERY)return GitRecoveryDialog.validation(this);
            if(mode==Mode.REWRITE)return GitRewriteDialog.validation(this);
            if(mode==Mode.STASH) {
                if(stashCatalog==null)return UiSymbols.label("Reading Stash…");
                if(stashAction!=RepositoryStash.Action.CREATE&&stashEntry==null)return "Select a stash entry";
                if(stashAction==RepositoryStash.Action.BRANCH&&!RepositoryRefs.validName(name.text()))return "Enter a valid new branch name";
                if(stashAction==RepositoryStash.Action.CREATE&&refPicker!=null&&refPicker.value().equals("Selected file")&&stashFile==null)return "No file selected in this repository";
                return "";
            }
            if(mode==Mode.MERGE)return mergeState==null?UiSymbols.label("Reading operation…"):mergeState.active()?"Finish the current operation before Merge":name.text().isBlank()?"Choose the incoming ref or commit":"";
            if(mode==Mode.COMPARE)return stale?UiSymbols.label("Comparison changed · open it again"):name.text().isBlank()||email.text().isBlank()?"Choose both commit trees":"";
            if(mode==Mode.FILTERS){try{filters();return "";}catch(RuntimeException invalid){return UiSymbols.label("Invalid filter · dates use YYYY-MM-DD; path is relative");}}
            if (mode==Mode.WRITE || mode==Mode.WRITE_DIRTY) return stale ? UiSymbols.label("Inputs changed · refresh Diff and choose the action again") : "";
            if(mode==Mode.AUTH)return secret.text().length()>4096?"Response exceeds 4096 characters":"";
            if(mode==Mode.CREATE){
                if(path.text().isBlank())return "Choose the destination directory";
                if(creationKind==dev.tuink.project.git.RepositoryNetwork.CreationKind.CLONE&&summary.text().isBlank())return "Enter the repository URL";
                if(creationKind==dev.tuink.project.git.RepositoryNetwork.CreationKind.INIT&&!RepositoryRefs.validName(name.text()))return "Enter a valid initial branch";
                return "";
            }
            if(mode==Mode.REMOTE){
                if(networkCatalog==null)return UiSymbols.label("Reading remotes…");
                if(!dev.tuink.project.git.RepositoryNetwork.validRemote(name.text()))return "Enter a valid remote name";
                if(remoteAction!=dev.tuink.project.git.RepositoryNetwork.ConfigAction.REMOVE&&summary.text().isBlank())return "Enter a fetch URL without credentials";
                return "";
            }
            if(mode==Mode.NETWORK){
                if(networkCatalog==null)return UiSymbols.label("Reading remotes…");
                if(networkAction!=dev.tuink.project.git.RepositoryNetwork.Action.FETCH_ALL&&(refPicker==null||refPicker.value().isEmpty()))return "Add a local remote first";
                if((networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH||networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE)&&!RepositoryRefs.validName(name.text().replaceFirst("^refs/heads/","")))return "Choose a local branch";
                if((networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH||networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE||networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PULL_FF||networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PULL_MERGE||networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PULL_REBASE||networkAction==dev.tuink.project.git.RepositoryNetwork.Action.DELETE_BRANCH||networkAction==dev.tuink.project.git.RepositoryNetwork.Action.DELETE_TAG)&&!RepositoryRefs.validName(email.text().replaceFirst("^refs/(heads|tags)/","")))return "Enter the destination branch or tag";
                if(networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_TAGS&&allTags&&(availableTags.isEmpty()||tagsLimited))return UiSymbols.label("Select one tag · the complete tag list is unavailable");
                if(networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_TAGS&&!allTags&&!RepositoryRefs.validName(path.text().replaceFirst("^refs/tags/","")))return "Choose a local tag";
                return "";
            }
            if(mode==Mode.REFS) {
                if(ref==null)return UiSymbols.label("Reading selected ref…");
                if(stale)return UiSymbols.label("Ref changed · close and select it again");
                var action=refAction;
                if((action==RepositoryRefs.Action.RENAME||action==RepositoryRefs.Action.DELETE_BRANCH)&&!ref.worktree().isEmpty())
                    return UiSymbols.label("Branch is checked out · switch away first");
                if(action==RepositoryRefs.Action.DELETE_BRANCH&&!ref.merged()&&!force)return UiSymbols.label("Not merged into HEAD · Force delete requires a choice");
                if((action==RepositoryRefs.Action.NEW_BRANCH||action==RepositoryRefs.Action.TRACK||action==RepositoryRefs.Action.RENAME||action==RepositoryRefs.Action.CREATE_TAG)
                        &&!RepositoryRefs.validName(name.text()))return "Enter a valid Git name";
                if(action==RepositoryRefs.Action.UPSTREAM&&upstreams.isEmpty())return UiSymbols.label("No remote-tracking branches · Fetch separately");
                if(action==RepositoryRefs.Action.CREATE_TAG&&refPicker!=null&&refPicker.value().equals("Annotated")&&description.text().isBlank())return "Enter the tag annotation";
                return "";
            }
            if(mode==Mode.COMMIT){
                if(preview==null)return UiSymbols.label("Reading staged files…");
                if(stale)return UiSymbols.label("Index or HEAD changed · Refresh to review");
                if(!preview.problem().isEmpty())return preview.problem();
                if(actualCommitMode()!=RepositoryCommit.Mode.AMEND_MESSAGE&&staged().isEmpty()&&preview.mergeHeads().isEmpty())return "No staged changes";
                if(commitMode!=RepositoryCommit.Mode.NORMAL&&commitTarget==null)return "Choose an existing commit";
                if(summary.text().isBlank())return "Enter a Summary";
                if(message().getBytes(StandardCharsets.UTF_8).length>64*1024)return "Commit message exceeds 64 KiB";
            }else if(mode==Mode.IDENTITY){
                if(identity==null)return UiSymbols.label("Reading Git identity…");
                if(!RepositoryIdentity.validName(name.text()))return "Enter an author name";
                if(!RepositoryIdentity.validEmail(email.text()))return "Enter a valid email";
            }
            return "";
        }
    }
    record Label(int y,String text){}
    private static String networkButtonLabel(State s) {
        if(s.networkPlan==null)return "Review";
        return switch(s.networkAction) {
            case PUSH_LEASE->"Push";
            case PULL_FF,PULL_MERGE,PULL_REBASE->"Pull";
            case DELETE_BRANCH,DELETE_TAG->"Delete";
            default->s.networkAction.label();
        };
    }
    private static String applyLabel(State s) {
        return switch (s.mode) {
            case COMMIT -> switch (s.commitMode) {
                case NORMAL -> "Commit";
                case FIXUP -> "Create fixup";
                case AMEND_MESSAGE, AMEND_STAGED -> "Amend";
            };
            case STASH -> s.stashPlan == null ? "Review" : switch (s.stashAction) {
                case CREATE -> "Create";
                case APPLY -> "Apply";
                case APPLY_DROP -> "Apply and drop";
                case DROP -> "Drop";
                case BRANCH -> "Create branch";
            };
            case MERGE -> s.mergePlan == null ? "Review" : "Merge";
            case CREATE -> "Create";
            case NETWORK -> networkButtonLabel(s);
            case REMOTE, IDENTITY -> "Apply";
            case REFS -> s.force ? "Force delete" : "Continue";
            case AUTH, BATCH, WRITE, COMPARE, FILTERS -> "Continue";
            default -> throw new IllegalArgumentException("No primary action for " + s.mode);
        };
    }

    private static List<FooterButton> footerActions(State s, boolean editable) {
        if (s.mode == Mode.DIRTY) {
            return List.of(new FooterButton(Target.SAVE, "Save and stage", editable),
                new FooterButton(Target.SAVED, "Stage saved version", editable));
        }
        if (s.mode == Mode.REF_DIRTY || s.mode == Mode.WRITE_DIRTY) {
            return List.of(new FooterButton(Target.SAVE, "Save", editable),
                new FooterButton(Target.SAVE_COPY, "Save copy...", editable));
        }
        var apply = new FooterButton(Target.APPLY, applyLabel(s), editable && s.validation().isEmpty());
        return switch (s.mode) {
            case COMMIT, IDENTITY, NETWORK, REMOTE, MERGE, STASH ->
                List.of(apply, new FooterButton(Target.REFRESH, "Refresh", editable));
            case AUTH -> List.of(new FooterButton(Target.EXTERNAL, UiSymbols.label("System prompt…"), editable), apply);
            default -> List.of(apply);
        };
    }

    static Placement place(State s,Rect viewport){
        if(s.mode==Mode.ADVANCED)return GitAdvancedDialog.place(s,viewport);
        if(s.mode==Mode.LOCAL_TOOLS)return GitLocalToolsDialog.place(s,viewport);
        if(s.mode==Mode.RECOVERY)return GitRecoveryDialog.place(s,viewport);
        if(s.mode==Mode.REWRITE)return GitRewriteDialog.place(s,viewport);
        int width=Math.min(76,viewport.width()),height=Math.min(s.mode==Mode.NETWORK||s.mode==Mode.MERGE||s.mode==Mode.STASH?24:s.mode==Mode.REMOTE?15:s.mode==Mode.CREATE?15:s.mode==Mode.AUTH?17:s.mode==Mode.COMMIT?24:s.mode==Mode.REFS?19:s.mode==Mode.IDENTITY?13:s.mode==Mode.REF_DIRTY||s.mode==Mode.WRITE_DIRTY?14:s.mode==Mode.WRITE||s.mode==Mode.COMPARE?14:s.mode==Mode.FILTERS?15:10,viewport.height());
        int minimum=s.mode==Mode.NETWORK||s.mode==Mode.MERGE||s.mode==Mode.STASH?17:s.mode==Mode.REMOTE||s.mode==Mode.CREATE?13:s.mode==Mode.AUTH?14:s.mode==Mode.FILTERS?15:s.mode==Mode.COMPARE?12:s.mode==Mode.COMMIT&&s.commitMode!=RepositoryCommit.Mode.NORMAL?16:s.mode==Mode.REF_DIRTY||s.mode==Mode.WRITE_DIRTY||s.mode==Mode.WRITE?14:s.mode==Mode.REFS&&s.refAction==RepositoryRefs.Action.CREATE_TAG?17:s.mode==Mode.COMMIT||s.mode==Mode.REFS?12:9;
        boolean compact=width<34||height<minimum;
        String title=switch(s.mode){case COMMIT->s.commitMode==RepositoryCommit.Mode.NORMAL?"Commit":s.commitMode==RepositoryCommit.Mode.FIXUP?"Create fixup commit":"Amend HEAD";case IDENTITY->"Git identity";case DIRTY->"Stage file";case BATCH->s.batch.label();case REFS->s.refAction.label();case REF_DIRTY->UiSymbols.label("Unsaved documents · Switch");case WRITE->s.pendingWrite.label();case WRITE_DIRTY->UiSymbols.label("Unsaved documents · ")+(s.pendingWrite==null?"Git":s.pendingWrite.label());case COMPARE->"Compare commit trees";case FILTERS->"History filters";case REMOTE->s.remoteAction==null?"Remote":s.remoteAction.name()+" remote";case NETWORK->s.networkAction.label();case CREATE->s.creationKind==dev.tuink.project.git.RepositoryNetwork.CreationKind.CLONE?"Clone repository":"Create repository";case AUTH->"Git authentication";case ADVANCED->"Advanced Git tools";case LOCAL_TOOLS->"Local Git tools";case RECOVERY->"History recovery";case REWRITE->"History replay";case MERGE->"Merge";case STASH->s.stashAction==null?"Stash":switch(s.stashAction){case CREATE->"Create stash";case APPLY->"Apply stash";case APPLY_DROP->"Apply and drop stash";case DROP->"Drop stash";case BRANCH->"Create branch from stash";};};
        var small=compact?CompactDialogView.place(viewport,title):null;
        var bounds=compact?small.bounds():new Rect(viewport.x()+(viewport.width()-width)/2,viewport.y()+(viewport.height()-height)/2,width,height);
        var frame=compact?small.frame():new Modal(width,height,title).layout(bounds);
        var space=FocusSpace.root(viewport);var targets=new ArrayList<RoutedTarget<Target,Runnable>>();var labels=new ArrayList<Label>();
        DropDown<RepositoryIdentity.Scope>.Placement scopePicker=null;
        DropDown<String>.Placement refPicker=null,sourcePicker=null;
        boolean editable=!s.loading&&!s.busy;int x=bounds.x()+2,y=bounds.y()+1,w=Math.max(0,width-4);
        if(compact){button(targets,Target.CANCEL,small.closeButton(),CompactDialogView.closeBounds(small.closeButton()),space,true);s.scopes.dismissPopup();if(s.refPicker!=null)s.refPicker.dismissPopup();if(s.sourcePicker!=null)s.sourcePicker.dismissPopup();}
        else {
            String branch=UiSymbols.label(" · ")+CellText.ellipsizeMiddle(s.branch,Math.min(18,Math.max(5,w/3)),6);
            String path=GitPath.display(java.nio.file.Path.of(java.net.URI.create(s.location.workTree())).toString());
            if(s.mode!=Mode.CREATE&&s.mode!=Mode.AUTH)labels.add(new Label(y++,"Repository: "+CellText.ellipsizeMiddle(path,Math.max(1,w-12-CellText.width(branch)),12)+branch));
            if(s.mode==Mode.STASH){
                if(s.stashEntry!=null) {
                    labels.add(new Label(y++,s.stashEntry.selector()+UiSymbols.label(" · ")+GitPath.display(s.stashEntry.message())));
                    labels.add(new Label(y++,"OID: "+s.stashEntry.objectId()));
                }
                if(s.stashAction==RepositoryStash.Action.CREATE) {
                    field(targets,labels,Target.SUMMARY,s.summary,"Message: ",x,y++,w,space,editable);
                    labels.add(new Label(y,"Scope:"));
                    refPicker=s.refPicker.layout(new Rect(x+7,y++,Math.max(1,Math.min(w-7,s.refPicker.width())),1),bounds);
                    targets.add(new RoutedTarget<>(Target.KIND,refPicker.mapOutput(v->(Runnable)s::discardStashPlan),space,true,editable));
                    check(targets,Target.STASH_UNTRACKED,"Include untracked",s.stashUntracked,v->{s.stashUntracked=v;s.discardStashPlan();},x,y++,w,space,editable);
                    check(targets,Target.STASH_KEEP_INDEX,"Keep index",s.stashKeepIndex,v->{s.stashKeepIndex=v;s.discardStashPlan();},x,y++,w,space,editable);
                    if(s.stashFile!=null&&s.refPicker.value().equals("Selected file"))labels.add(new Label(y++,s.stashFile.label()));
                }else if(s.stashAction==RepositoryStash.Action.BRANCH) {
                    field(targets,labels,Target.NAME,s.name,"New branch: ",x,y++,w,space,editable);
                    labels.add(new Label(y++,UiSymbols.label("Start at the recorded base · restore the saved index")));
                }else if(s.stashAction!=RepositoryStash.Action.DROP) {
                    check(targets,Target.STASH_RESTORE_INDEX,"Restore index",s.stashRestoreIndex,v->{s.stashRestoreIndex=v;s.discardStashPlan();},x,y++,w,space,editable);
                    labels.add(new Label(y++,s.stashAction==RepositoryStash.Action.APPLY_DROP?"Drop only after successful application":"Keep the stash entry after application"));
                }
                var info=new ArrayList<String>();
                if(s.stashAction==RepositoryStash.Action.CREATE&&s.refPicker.value().equals("Selected file"))
                    info.add("Only reviewed paths enter the stash; other working files and index entries stay unchanged.");
                if(s.stashPlan==null)info.add(s.stashAction==RepositoryStash.Action.DROP?UiSymbols.label("Review the exact entry · working files and index stay unchanged"):"Review checks the saved files, index, HEAD and stash list.");
                else {
                    info.add("HEAD: "+s.stashPlan.head().objectId());
                    if(!s.stashPlan.baseObject().isEmpty())info.add("Base: "+s.stashPlan.baseObject());
                    if(s.stashPlan.preparation()!=null&&!s.stashPlan.preparation().notice().isEmpty())info.add(s.stashPlan.preparation().notice());
                    info.add("Affected paths: "+s.stashPlan.paths().size());
                    for(var affected:s.stashPlan.paths().stream().limit(100).toList())info.add(affected.label());
                }
                var list=ListView.text(info.size(),info::get,s.files).layout(new Rect(x,y,w,Math.max(1,bounds.bottomExclusive()-4-y)));s.files=list.state();
                targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{if(a instanceof ListView.StateChanged c)s.files=c.state();}),space,true,editable));
            }else if(s.mode==Mode.MERGE){
                field(targets,labels,Target.NAME,s.name,"Incoming ref/commit: ",x,y++,w,space,editable);
                labels.add(new Label(y++,UiSymbols.label("Fast-forward allowed · true merges stop before the ordinary Commit")));
                var info=new ArrayList<String>();
                if(s.mergePlan!=null){info.add("HEAD: "+s.mergePlan.head().objectId());info.add("From: "+s.mergePlan.sourceRef());info.add("OID: "+s.mergePlan.sourceId());info.add("Affected paths: "+s.mergePlan.paths().size());for(var affected:s.mergePlan.paths().stream().limit(100).toList())info.add(affected.label());}
                else info.add("Review checks the exact incoming commit and saved working files.");
                var list=new ListView(info.size(),info::get,s.files).layout(new Rect(x,y,w,Math.max(1,bounds.bottomExclusive()-4-y)));s.files=list.state();
                targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{if(a instanceof ListView.StateChanged c)s.files=c.state();}),space,true,editable));
            }else if(s.mode==Mode.AUTH){
                var wrapped=s.authenticationText==null?ListView.wrappedText(List.of("Authentication request ended")):s.authenticationText;
                var prompt=wrapped.layout(new Rect(x,y,w,5),s.files);s.files=prompt.state();y+=5;
                targets.add(new RoutedTarget<>(Target.FILES,prompt.mapOutput(a->(Runnable)()->{if(a instanceof ListView.StateChanged changed)s.files=changed.state();}),space,true,true));
                labels.add(new Label(y++,s.authentication!=null&&s.authentication.confirmation()?"Enter yes only if you accept this server identity.":"Response is hidden and is not saved."));
                field(targets,labels,Target.SECRET,s.secret,"Response: ",x,++y,w,space,editable);
            }else if(s.mode==Mode.CREATE){
                if(s.creationKind==dev.tuink.project.git.RepositoryNetwork.CreationKind.CLONE)field(targets,labels,Target.SUMMARY,s.summary,"URL:       ",x,y++,w,space,editable);
                field(targets,labels,Target.PATH,s.path,"Directory: ",x,y++,w,space,editable);
                field(targets,labels,Target.NAME,s.name,s.creationKind==dev.tuink.project.git.RepositoryNetwork.CreationKind.CLONE?"Branch (optional): ":"Initial branch: ",x,y++,w,space,editable);
                check(targets,Target.OPEN_AFTER,"Open folder after success",s.openAfter,v->s.openAfter=v,x,++y,w,space,editable);
                labels.add(new Label(y+2,s.creationKind==dev.tuink.project.git.RepositoryNetwork.CreationKind.CLONE?"Clone requires an empty destination.":"Existing files are kept; an existing repository is not reinitialized."));
            }else if(s.mode==Mode.REMOTE){
                labels.add(new Label(y++,"Scope: Local repository configuration"));
                field(targets,labels,Target.NAME,s.name,"Name:      ",x,y++,w,space,editable&&s.remoteAction==dev.tuink.project.git.RepositoryNetwork.ConfigAction.ADD);
                if(s.remoteAction==dev.tuink.project.git.RepositoryNetwork.ConfigAction.REMOVE){labels.add(new Label(++y,"Remove only this local remote configuration."));labels.add(new Label(++y,"Local branches/tags and the server are kept."));}
                else {field(targets,labels,Target.SUMMARY,s.summary,"Fetch URL: ",x,y++,w,space,editable);field(targets,labels,Target.EMAIL,s.email,"Push URL:  ",x,y++,w,space,editable);labels.add(new Label(++y,"Empty Push URL uses Fetch URL. Use helpers for credentials."));}
            }else if(s.mode==Mode.NETWORK){
                if(s.networkAction!=dev.tuink.project.git.RepositoryNetwork.Action.FETCH_ALL&&s.refPicker!=null){
                    labels.add(new Label(y,"Remote: "));refPicker=s.refPicker.layout(new Rect(x+8,y++,Math.max(1,Math.min(w-8,s.refPicker.width())),1),bounds);
                    targets.add(new RoutedTarget<>(Target.KIND,refPicker.mapOutput(v->(Runnable)()->s.networkPlan=null),space,true,editable));
                }
                if((s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH||s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE)){
                    if(s.sourcePicker!=null){labels.add(new Label(y,"Local branch: "));sourcePicker=s.sourcePicker.layout(new Rect(x+14,y++,Math.max(1,Math.min(w-14,s.sourcePicker.width())),1),bounds);targets.add(new RoutedTarget<>(Target.SOURCE_PICKER,sourcePicker.mapOutput(v->(Runnable)()->{s.name.set(s.sourcePicker.value());s.networkPlan=null;}),space,true,editable));}
                    else field(targets,labels,Target.NAME,s.name,"Local branch:  ",x,y++,w,space,editable);field(targets,labels,Target.EMAIL,s.email,"Server branch: ",x,y++,w,space,editable);check(targets,Target.UPSTREAM_NETWORK,"Set upstream",s.networkUpstream,v->{s.networkUpstream=v;s.networkPlan=null;},x,y++,w,space,editable);}
                else if(s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_TAGS){
                    if(s.sourcePicker!=null){labels.add(new Label(y,"Local tag: "));sourcePicker=s.sourcePicker.layout(new Rect(x+11,y++,Math.max(1,Math.min(w-11,s.sourcePicker.width())),1),bounds);targets.add(new RoutedTarget<>(Target.SOURCE_PICKER,sourcePicker.mapOutput(v->(Runnable)()->{s.path.set(s.sourcePicker.value());s.networkPlan=null;}),space,true,editable&&!s.allTags));}
                    else field(targets,labels,Target.PATH,s.path,"Local tag: ",x,y++,w,space,editable&&!s.allTags);
                    check(targets,Target.ALL_TAGS,"All local tags",s.allTags,v->{s.allTags=v;s.networkPlan=null;},x,y++,w,space,editable&&!s.tagsLimited&&!s.availableTags.isEmpty());
                }
                else if(s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PULL_FF||s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PULL_MERGE||s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PULL_REBASE||s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.DELETE_BRANCH||s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.DELETE_TAG)field(targets,labels,Target.EMAIL,s.email,s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.DELETE_TAG?"Server tag:    ":"Server branch: ",x,y++,w,space,editable);
                if(s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE)labels.add(new Label(y++,"Advanced: replace history only at the reviewed server OID."));
                if(s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE)labels.add(new Label(y++,"Refresh captures a new expectation; Fetch keeps the reviewed OID."));
                if(s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PULL_FF)labels.add(new Label(y++,UiSymbols.label("Strategy: Fast-forward only · preview first fetches the upstream")));
                if(s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PULL_REBASE)labels.add(new Label(y++,UiSymbols.label("Strategy: Rebase · preview fetches upstream, then shows local replay order")));
                var info=new ArrayList<String>();
                if(s.networkPlan==null)info.add("Review prepares the exact destination and OIDs.");
                else {if(s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE&&!s.networkPlan.updates().isEmpty())info.add("Expected server OID: "+(s.networkPlan.updates().getFirst().before().isEmpty()?"absent":s.networkPlan.updates().getFirst().before()));info.add("Destination: "+s.networkPlan.destination());for(var update:s.networkPlan.updates()){info.add(update.source().isEmpty()?update.destination():update.source()+UiSymbols.label(" → ")+update.destination());info.add("  "+(update.before().isEmpty()?"absent":update.before())+UiSymbols.label(" → ")+(update.after().isEmpty()?"delete":update.after()));}info.addAll(s.networkPlan.commits());if(!s.networkPlan.paths().isEmpty())info.add("Affected files: "+s.networkPlan.paths().size());}
                int count=Math.max(1,bounds.bottomExclusive()-4-y);var list=new ListView(info.size(),info::get,s.files).layout(new Rect(x,y,w,count));s.files=list.state();
                targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{if(a instanceof ListView.StateChanged c)s.files=c.state();else if(a instanceof ListView.ItemPressed p)s.files=p.state();}),space,true,!s.busy));
            }else if(s.mode==Mode.COMMIT){
                labels.add(new Label(y,"Signing:"));sourcePicker=s.sourcePicker.layout(new Rect(x+10,y++,Math.min(w-10,22),1),bounds);targets.add(new RoutedTarget<>(Target.SOURCE_PICKER,sourcePicker.mapOutput(v->(Runnable)()->{}),space,true,editable));
                if(s.sourcePicker.value().equals("SIGN"))field(targets,labels,Target.EMAIL,s.email,"Key (blank = default): ",x,y++,w,space,editable);
                if(s.commitMode!=RepositoryCommit.Mode.NORMAL){
                    labels.add(new Label(y++,s.commitTarget==null?UiSymbols.label("Reading commit…"):(s.commitMode==RepositoryCommit.Mode.FIXUP?"Fixup target: ":"Replace HEAD: ")+s.commitTarget.commitId()));
                    if(s.commitMode!=RepositoryCommit.Mode.FIXUP&&s.refPicker!=null){
                        labels.add(new Label(y,"Mode: "));refPicker=s.refPicker.layout(new Rect(x+6,y++,Math.max(1,Math.min(w-6,s.refPicker.width())),1),bounds);
                        targets.add(new RoutedTarget<>(Target.KIND,refPicker.mapOutput(v->(Runnable)()->{}),space,true,editable));
                    }
                }
                labels.add(new Label(y++,(s.actualCommitMode()==RepositoryCommit.Mode.AMEND_MESSAGE?"Staged files kept (":"Staged files (")+s.staged().size()+UiSymbols.label(") · Enter: Diff")));
                int count=Math.max(1,Math.min(5,height-11));
                var list=new ListView(s.staged().size(),i->" "+s.staged().get(i).path().label(),s.files).layout(new Rect(x,y,w,count));s.files=list.state();
                targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{
                    if(a instanceof ListView.StateChanged c)s.files=c.state();else if(a instanceof ListView.ItemPressed p)s.files=p.state();
                }),space,true,editable&&!s.staged().isEmpty()));y+=count;
                field(targets,labels,Target.SUMMARY,s.summary,"Summary: ",x,y++,w,space,editable&&s.commitMode!=RepositoryCommit.Mode.FIXUP);
                labels.add(new Label(y++,UiSymbols.label("Description · Enter: new line")));
                targets.add(new RoutedTarget<>(Target.DESCRIPTION,s.description.layout(new Rect(x,y,w,Math.max(1,bounds.bottomExclusive()-4-y)))
                    .mapOutput(a->(Runnable)()->{if(a==TextField.Action.INPUT_REJECTED)s.error="Text input was rejected";}),space,true,editable&&s.commitMode!=RepositoryCommit.Mode.FIXUP));
            }else if(s.mode==Mode.COMPARE){
                field(targets,labels,Target.NAME,s.name,"Before: ",x,++y,w,space,editable);
                field(targets,labels,Target.EMAIL,s.email,"After:  ",x,++y,w,space,editable);
                labels.add(new Label(y+2,UiSymbols.label("Committed trees only · OID or branch/tag name")));
            }else if(s.mode==Mode.FILTERS){
                field(targets,labels,Target.SUMMARY,s.summary,"Text/hash: ",x,y++,w,space,editable);
                field(targets,labels,Target.NAME,s.name,"Author:    ",x,y++,w,space,editable);
                field(targets,labels,Target.SINCE,s.since,"From:      ",x,y++,w,space,editable);
                field(targets,labels,Target.UNTIL,s.until,"Through:   ",x,y++,w,space,editable);
                field(targets,labels,Target.PATH,s.path,"Path:      ",x,y++,w,space,editable);
                labels.add(new Label(y++,UiSymbols.label("Author dates: YYYY-MM-DD · literal relative path")));
            }else if(s.mode==Mode.IDENTITY){
                labels.add(new Label(y,"Scope: "));
                scopePicker=s.scopes.layout(new Rect(x+7,y++,Math.min(w-7,s.scopes.width()),1),bounds);
                targets.add(new RoutedTarget<>(Target.SCOPE,scopePicker.mapOutput(a->(Runnable)()->{}),space,true,editable));
                field(targets,labels,Target.NAME,s.name,"Name:  ",x,++y,w,space,editable);
                field(targets,labels,Target.EMAIL,s.email,"Email: ",x,++y,w,space,editable);
                if(s.identity!=null)labels.add(new Label(++y,"Effective: "+s.identity.effectiveName()+" <"+s.identity.effectiveEmail()+">"));
            }else if(s.mode==Mode.DIRTY){
                labels.add(new Label(++y,s.stage.target()));labels.add(new Label(++y,"This document has unsaved changes."));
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
                        labels.add(new Label(y,"Signing:"));sourcePicker=s.sourcePicker.layout(new Rect(x+10,y++,Math.min(w-10,22),1),bounds);targets.add(new RoutedTarget<>(Target.SOURCE_PICKER,sourcePicker.mapOutput(v->(Runnable)()->{}),space,true,editable));
                        if(s.sourcePicker.value().equals("SIGN"))field(targets,labels,Target.EMAIL,s.email,"Key (blank = default): ",x,y++,w,space,editable);
                        labels.add(new Label(y++,"Annotation message:"));
                        targets.add(new RoutedTarget<>(Target.DESCRIPTION,s.description.layout(new Rect(x,y,w,Math.max(1,bounds.bottomExclusive()-5-y))).mapOutput(v->(Runnable)()->{}),space,true,editable&&s.refPicker.value().equals("Annotated")));
                    }else if(a==RepositoryRefs.Action.DELETE_BRANCH) {
                        labels.add(new Label(y++,s.ref.merged()?"Merged into current HEAD":"Not merged into current HEAD"));
                        check(targets,Target.FORCE,"Force delete local branch",s.force,value->s.force=value,x,y++,w,space,editable);
                    }else if(a==RepositoryRefs.Action.NEW_BRANCH||a==RepositoryRefs.Action.TRACK) {
                        check(targets,Target.SWITCH,"Switch after creation",s.switchAfter,value->s.switchAfter=value,x,y++,w,space,editable);
                    }else if(a==RepositoryRefs.Action.DELETE_TAG)labels.add(new Label(y++,UiSymbols.label("Delete LOCAL tag only · server tag stays unchanged")));
                    else if(a==RepositoryRefs.Action.SWITCH)labels.add(new Label(y++,"Saved local changes are preserved; Git may refuse."));
                }
            }else if(s.mode==Mode.WRITE || s.mode==Mode.WRITE_DIRTY) {
                int bottom=bounds.bottomExclusive();
                int listBottom=bottom-(s.mode==Mode.WRITE_DIRTY?5:4);
                var list=ListView.text(s.confirmation.size(),s.confirmation::get,s.files)
                    .layout(new Rect(x,y,w,Math.max(1,listBottom-y)));s.files=list.state();
                targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{if(a instanceof ListView.StateChanged changed)s.files=changed.state();}),space,true,editable));
                if(s.mode==Mode.WRITE_DIRTY) {
                    labels.add(new Label(listBottom,"Save unsaved text before changing the working file."));
                }
            }else if(s.mode==Mode.REF_DIRTY) {
                labels.add(new Label(y++,"Save each unsaved document before switching."));
                for(var dirtyPath:s.dirtyPaths.stream().limit(3).toList())labels.add(new Label(y++,dirtyPath));
                labels.add(new Label(y++,s.dirtyPaths.size()+UiSymbols.label(" document(s) · Save copy uses Save As")));
            }else if(s.mode==Mode.BATCH){
                labels.add(new Label(++y,s.batch.files().size()+UiSymbols.label(" saved file(s) · ")+s.dirtyCount+" unsaved document(s)"));
                labels.add(new Label(++y,s.batch.action()==RepositoryStage.Action.STAGE?"Only saved bytes will be staged.":"Files and editor text stay unchanged."));
            }
            footer(targets, bounds, space, s, footerActions(s, editable));
        }
        var ids=targets.stream().map(RoutedTarget::id).toList();var scope=new FocusScope<>(s,FocusResetPolicy.FIRST_FOCUSABLE,targets,ids,ids);
        var preferred=compact?Target.CANCEL:s.mode==Mode.STASH?s.stashPlan!=null?Target.APPLY:s.stashAction==RepositoryStash.Action.CREATE?Target.SUMMARY:s.stashAction==RepositoryStash.Action.BRANCH?Target.NAME:s.stashAction==RepositoryStash.Action.DROP?Target.APPLY:Target.STASH_RESTORE_INDEX:s.mode==Mode.MERGE?s.mergePlan==null?Target.NAME:Target.APPLY:s.mode==Mode.AUTH?Target.SECRET:s.mode==Mode.CREATE?s.creationKind==dev.tuink.project.git.RepositoryNetwork.CreationKind.CLONE?Target.SUMMARY:Target.PATH:s.mode==Mode.REMOTE?s.remoteAction==dev.tuink.project.git.RepositoryNetwork.ConfigAction.ADD?Target.NAME:s.remoteAction==dev.tuink.project.git.RepositoryNetwork.ConfigAction.EDIT?Target.SUMMARY:Target.APPLY:s.mode==Mode.NETWORK?s.networkPlan!=null||s.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.FETCH_ALL?Target.APPLY:Target.KIND:s.mode==Mode.COMMIT?s.commitMode==RepositoryCommit.Mode.FIXUP?Target.APPLY:Target.SUMMARY:s.mode==Mode.FILTERS?Target.SUMMARY:s.mode==Mode.COMPARE?Target.NAME:s.mode==Mode.IDENTITY?Target.SCOPE:s.mode==Mode.DIRTY||s.mode==Mode.REF_DIRTY||s.mode==Mode.WRITE_DIRTY?Target.SAVE:s.mode==Mode.REFS&&targets.stream().anyMatch(t->t.id()==Target.NAME)?Target.NAME:Target.APPLY;
        if(s.focusRequested){
            var initial=scope.target(preferred).map(RoutedTarget::focusEligible).orElse(false)?preferred:Target.CANCEL;
            s.focus.focus(scope,initial);
            // Resolve a disabled initial action once; enabling it later must not steal focus.
            if(!s.loading)s.focusRequested=false;
        }else s.focus.context(scope,preferred);
        return new Placement(s,frame,scope,List.copyOf(labels),small,scopePicker,refPicker,sourcePicker);
    }

    record FooterButton(Target id, Button control, boolean enabled) {
        FooterButton(Target id, String label, boolean enabled) {
            this(id, new Button(label), enabled);
        }
    }

    static void footer(List<RoutedTarget<Target, Runnable>> targets, Rect bounds, FocusSpace space,
                       State state, List<FooterButton> actions) {
        var buttons = new ArrayList<>(actions);
        if (state.details) buttons.add(new FooterButton(Target.DETAILS, "Details", true));
        if (state.canStop) buttons.add(new FooterButton(Target.STOP, "Stop", true));
        var main = new ArrayList<FooterButton>();
        var extra = new ArrayList<FooterButton>();
        for (var action : buttons) {
            if (action.id() == Target.APPLY || action.id() == Target.SAVE) main.add(action);
            else extra.add(action);
        }
        main.add(new FooterButton(Target.CANCEL, "Cancel", !state.busy));
        var positions = DialogActions.layout(bounds, extra.stream().map(FooterButton::control).toList(),
            main.stream().map(FooterButton::control).toList());
        var layoutOrder = new ArrayList<>(extra);
        layoutOrder.addAll(main);
        var byId = new EnumMap<Target, Rect>(Target.class);
        for (int i = 0; i < layoutOrder.size(); i++) byId.put(layoutOrder.get(i).id(), positions.get(i));
        // Relocation must not put Refresh before Apply in keyboard form submission.
        for (var action : buttons)
            button(targets, action.id(), action.control(), byId.get(action.id()), space, action.enabled());
        var dismiss = main.get(main.size() - 1);
        button(targets, dismiss.id(), dismiss.control(), byId.get(dismiss.id()), space, dismiss.enabled());
    }

    static void field(List<RoutedTarget<Target,Runnable>> targets,List<Label> labels,Target id,TextField field,String label,int x,int y,int width,FocusSpace space,boolean enabled){
        labels.add(new Label(y,label));int indent=CellText.width(label);
        targets.add(new RoutedTarget<>(id,field.layout(new Rect(x+indent,y,Math.max(0,width-indent),1)).mapOutput(a->(Runnable)()->{}),space,true,enabled));
    }
    static void button(List<RoutedTarget<Target,Runnable>> targets,Target id,String text,int x,int y,FocusSpace space,boolean enabled){
        var b=new Button(text);button(targets,id,b,new Rect(x,y,b.width(),1),space,enabled);
    }
    static void button(List<RoutedTarget<Target,Runnable>> targets,Target id,Button b,Rect bounds,FocusSpace space,boolean enabled){
        targets.add(new RoutedTarget<>(id,b.layout(bounds).mapOutput(a->(Runnable)()->{}),space,true,enabled));
    }
    static void check(List<RoutedTarget<Target,Runnable>> targets,Target id,String label,boolean value,java.util.function.Consumer<Boolean> changed,int x,int y,int w,FocusSpace space,boolean enabled) {
        var button=new CheckButton(label,value);targets.add(new RoutedTarget<>(id,button.layout(new Rect(x,y,Math.min(w,button.width()),1)).mapOutput(v->(Runnable)()->changed.accept(v)),space,true,enabled));
    }
    record Placement(State state,PlacedModal frame,FocusScope<Target,Runnable> scope,List<Label> labels,
                     CompactDialogView.Placement compact,DropDown<RepositoryIdentity.Scope>.Placement picker,DropDown<String>.Placement refPicker,DropDown<String>.Placement sourcePicker,DropDown<String>.Placement extraPicker){
        Placement(State state,PlacedModal frame,FocusScope<Target,Runnable> scope,List<Label> labels,CompactDialogView.Placement compact,DropDown<RepositoryIdentity.Scope>.Placement picker,DropDown<String>.Placement refPicker,DropDown<String>.Placement sourcePicker){this(state,frame,scope,labels,compact,picker,refPicker,sourcePicker,null);}
        Rect bounds(){return frame.bounds();}
        boolean popupOpen(){return picker!=null&&picker.popupOpen()||refPicker!=null&&refPicker.popupOpen()||sourcePicker!=null&&sourcePicker.popupOpen()||extraPicker!=null&&extraPicker.popupOpen();}
        Optional<Point> cursor(){
            if(popupOpen())return Optional.empty();var id=state.focus.focused().orElse(null);if(id==null)return Optional.empty();
            var target=scope.target(id).orElse(null);var context=state.focus.peekContext(scope,id).orElse(null);
            return target==null||context==null||!(target.placement() instanceof PlacedCursorSource source)?Optional.empty():source.cursorPosition(context).flatMap(context.space()::terminalPoint);
        }
        Action handle(TuiInputEvent event,WindowPointerCapture capture,Object surface){
            if(popupOpen()){
                if(state.mode==Mode.ADVANCED)return GitAdvancedDialog.popup(this,event);
                if(state.mode==Mode.LOCAL_TOOLS)return GitLocalToolsDialog.popup(this,event);
                if(state.mode==Mode.RECOVERY)return GitRecoveryDialog.popup(this,event);
                if(state.mode==Mode.REWRITE)return GitRewriteDialog.popup(this,event);
                if(sourcePicker!=null&&sourcePicker.popupOpen()){sourcePicker.handle(event,new FocusContext(true,true,FocusSpace.root(bounds())));state.networkPlan=null;if(state.mode==Mode.COMMIT||state.mode==Mode.REFS)return Action.NONE;if((state.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH||state.networkAction==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE))state.name.set(state.sourcePicker.value());else state.path.set(state.sourcePicker.value());return Action.NONE;}
                if(refPicker!=null&&refPicker.popupOpen()){refPicker.handle(event,new FocusContext(true,true,FocusSpace.root(bounds())));if(state.mode==Mode.NETWORK)state.networkPlan=null;if(state.mode==Mode.STASH)state.discardStashPlan();return Action.NONE;}
                var result=picker.handle(event,new FocusContext(true,true,FocusSpace.root(bounds())));
                return result.output().orElse(null)==DropDown.Action.VALUE_CHANGED?Action.SCOPE:Action.NONE;
            }
            if(event instanceof KeyStroke key&&key.key()==KeyStroke.Key.ESCAPE)return state.busy?Action.NONE:Action.CANCEL;
            if(state.mode==Mode.REWRITE&&!state.loading&&!state.busy&&event instanceof KeyStroke key&&key.modifiers().contains(KeyStroke.Modifier.ALT)) {
                if(key.key()==KeyStroke.Key.ARROW_UP)return Action.MOVE_UP;
                if(key.key()==KeyStroke.Key.ARROW_DOWN)return Action.MOVE_DOWN;
            }
            if(event instanceof PointerEvent p&&p.kind()==PointerEvent.Kind.PRESS&&p.button()==PointerEvent.Button.LEFT&&frame.closeHit(p.row(),p.column()))return state.busy?Action.NONE:Action.CANCEL;
            var route=state.focus.route(scope,event);if(route.navigationConsumed()||route.target().isEmpty())return Action.NONE;
            var target=route.target().orElseThrow();String before=state.focusedField()==null?"":state.focusedField().text();
            var result=FieldInputDispatcher.event(state.field(target.id()),event,64*1024,input->target.placement().handle(input,route.context().orElseThrow()),(Runnable)()->state.error="Text input exceeds 64 KiB");
            state.focus.apply(scope,target.id(),result.focusRequest());result.output().ifPresent(Runnable::run);
            if(capture!=null)capture.observe(surface,scope,target.id(),result);
            if(!before.equals(state.focusedField()==null?"":state.focusedField().text())){state.error="";state.networkPlan=null;state.mergePlan=null;state.discardStashPlan();state.rewritePlan=null;state.recoveryPlan=null;if(state.local!=null)state.local.edited();if(state.advanced!=null)state.advanced.edited();if(state.mode==Mode.REWRITE)GitRewriteDialog.edited(state,target.id());}
            if(result.output().isPresent())return switch(target.id()){
                case APPLY->Action.APPLY;case EXTERNAL->Action.EXTERNAL;case SECRET->event instanceof KeyStroke key&&key.key()==KeyStroke.Key.ENTER?Action.APPLY:Action.NONE;case CANCEL->Action.CANCEL;case REFRESH->Action.REFRESH;case DETAILS->Action.DETAILS;case STOP->Action.STOP;
                case SAVE->state.mode==Mode.REF_DIRTY||state.mode==Mode.WRITE_DIRTY?Action.SAVE_REF:Action.SAVE_AND_STAGE;case SAVED->Action.STAGE_SAVED;case SAVE_COPY->Action.COPY_REF;
                case SCOPE->state.identity!=null&&state.identity.scope()!=state.scopes.value()?Action.SCOPE:Action.NONE;
                case FILES->event instanceof KeyStroke key&&key.key()==KeyStroke.Key.ENTER?Action.OPEN_FILE:Action.NONE;
                case REWRITE_UP->Action.MOVE_UP;case REWRITE_DOWN->Action.MOVE_DOWN;case REWRITE_AUTOSQUASH->Action.AUTOSQUASH;
                case NAME,EMAIL->(state.mode==Mode.REWRITE||state.mode==Mode.RECOVERY||state.mode==Mode.LOCAL_TOOLS)&&event instanceof KeyStroke key&&key.key()==KeyStroke.Key.ENTER?Action.APPLY:Action.NONE;
                default->Action.NONE;
            };return Action.NONE;
        }
        void paint(Canvas canvas,Theme theme){
            if(compact!=null){compact.paint(canvas,theme,WidgetState.NORMAL);return;}
            frame.paint(canvas,theme,WidgetState.NORMAL);var body=theme.resolveStyle(WidgetThemeKeys.MODAL_BODY);
            for(var label:labels)CellText.drawClipped(canvas,bounds().x()+2,label.y(),TerminalPlainText.singleLine(label.text()),body,Math.max(0,bounds().width()-4));
            String status=state.busy?UiSymbols.label("Working… · Details shows Git output"):state.loading?UiSymbols.label("Reading Git…"):!state.error.isEmpty()?state.error:state.validation();
            DialogMessage.paint(canvas,theme,new Rect(bounds().x()+2,bounds().bottomExclusive()-4,Math.max(0,bounds().width()-4),1),status,!state.busy&&!state.loading&&(!state.error.isEmpty()||!state.validation().isEmpty()));
            for(var target:scope.targets())target.placement().paint(canvas,theme,state.focus.peekContext(scope,target.id()).orElseThrow().widgetState());
            if(picker!=null)picker.paintPopup(canvas,theme,WidgetState.FOCUSED);
            if(refPicker!=null)refPicker.paintPopup(canvas,theme,WidgetState.FOCUSED);
            if(sourcePicker!=null)sourcePicker.paintPopup(canvas,theme,WidgetState.FOCUSED);
            if(extraPicker!=null)extraPicker.paintPopup(canvas,theme,WidgetState.FOCUSED);
        }
    }
}
