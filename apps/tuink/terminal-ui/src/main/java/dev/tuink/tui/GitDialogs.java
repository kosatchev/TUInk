package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.core.EditorClipboard;
import dev.tuink.tui.command.TuinkCommand;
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
    private static final int MAX_FIELD_UNITS = 64 * 1024;
    enum Mode { COMMIT, IDENTITY, DIRTY, BATCH, REFS, REF_DIRTY, WRITE, WRITE_DIRTY, COMPARE, FILTERS, REMOTE, NETWORK, CREATE, AUTH, MERGE, STASH, REWRITE, RECOVERY, LOCAL_TOOLS, ADVANCED }
    enum Target { FILES, SUMMARY, DESCRIPTION, SCOPE, NAME, EMAIL, KIND, UPSTREAM, FORCE, SWITCH, APPLY, REFRESH, DETAILS, STOP, CANCEL, SAVE, SAVED, SAVE_COPY, SINCE, UNTIL, PATH, SECRET, EXTERNAL, UPSTREAM_NETWORK, OPEN_AFTER, SOURCE_PICKER, ALL_TAGS, STASH_UNTRACKED, STASH_KEEP_INDEX, STASH_RESTORE_INDEX, REWRITE_UP, REWRITE_DOWN, REWRITE_AUTOSQUASH, REWRITE_FLATTEN, ADVANCED_OPTION }
    enum Action { NONE, CANCEL, APPLY, REFRESH, OPEN_FILE, SCOPE, DETAILS, STOP, SAVE_AND_STAGE, STAGE_SAVED, SAVE_REF, COPY_REF, EXTERNAL, MOVE_UP, MOVE_DOWN, AUTOSQUASH }
    static final class State {
        final Mode mode;
        final RepositorySnapshot.Location location;
        private final GitDialogDrafts.Draft draft;
        private final EnumSet<Target> rejectedFields = EnumSet.noneOf(Target.class);
        final FocusManager<Target> focus = new FocusManager<>();
        final DropDown<RepositoryIdentity.Scope> scopes = new DropDown<>(List.of(
            new DropDown.Option<>(RepositoryIdentity.Scope.REPOSITORY, "Repository"),
            new DropDown.Option<>(RepositoryIdentity.Scope.GLOBAL, "Global")), RepositoryIdentity.Scope.REPOSITORY);
        DropDown<String> sourcePicker, refPicker;
        List<String> dirtyPaths = List.of();
        ListView.State files = ListView.State.initial();
        boolean loading, busy, stale, canStop, details, focusRequested = true;
        int dirtyCount;
        String error = "", branch = "", operationId = "";
        GitDialogDrafts.Commit commit() { return (GitDialogDrafts.Commit) draft; }
        GitDialogDrafts.Identity identity() { return (GitDialogDrafts.Identity) draft; }
        GitDialogDrafts.Refs refs() { return (GitDialogDrafts.Refs) draft; }
        GitDialogDrafts.Write write() { return (GitDialogDrafts.Write) draft; }
        GitDialogDrafts.Stage stage() { return (GitDialogDrafts.Stage) draft; }
        GitDialogDrafts.Batch batch() { return (GitDialogDrafts.Batch) draft; }
        GitDialogDrafts.Comparison comparison() { return (GitDialogDrafts.Comparison) draft; }
        GitDialogDrafts.Filters filtersDraft() { return (GitDialogDrafts.Filters) draft; }
        GitDialogDrafts.Network network() { return (GitDialogDrafts.Network) draft; }
        GitDialogDrafts.Remote remote() { return (GitDialogDrafts.Remote) draft; }
        GitDialogDrafts.Creation creation() { return (GitDialogDrafts.Creation) draft; }
        GitDialogDrafts.Authentication authentication() { return (GitDialogDrafts.Authentication) draft; }
        RepositoryNetwork.Catalog networkCatalog() { return mode == Mode.REMOTE ? remote().catalog : network().catalog; }
        void networkCatalog(RepositoryNetwork.Catalog catalog) {
            if (mode == Mode.REMOTE) remote().catalog = catalog;
            else network().catalog = catalog;
        }
        TextArea description() { return draft.description(); }

        GitDialogDrafts.Merge merge() { return (GitDialogDrafts.Merge) draft; }
        GitDialogDrafts.Stash stash() { return (GitDialogDrafts.Stash) draft; }
        GitDialogDrafts.Rewrite rewrite() { return (GitDialogDrafts.Rewrite) draft; }
        GitDialogDrafts.Recovery recovery() { return (GitDialogDrafts.Recovery) draft; }
        GitDialogDrafts.Local local() { return (GitDialogDrafts.Local) draft; }
        GitDialogDrafts.Advanced advanced() { return (GitDialogDrafts.Advanced) draft; }
        RepositoryWrite.Request writeRequest() { return draft instanceof GitDialogDrafts.Write value ? value.request : null; }
        void writeRequest(RepositoryWrite.Request request) {
            if (draft instanceof GitDialogDrafts.Write value) value.request = request;
            else if (request != null) throw new IllegalStateException("This dialog does not own a write request");
        }
        void discardStashPlan() { stash().edited(); }
        void fieldAction(Target target, TextField.Action action) {
            if (action == TextField.Action.INPUT_REJECTED) {
                reject(target, "Text input was rejected");
            } else if (action == TextField.Action.VALUE_CHANGED) {
                rejectedFields.remove(target);
                edited(target);
            }
        }
        void reject(Target target, String message) {
            rejectedFields.add(target);
            error = message;
        }
        void edited(Target target) {
            error = ""; draft.edited();
            if (mode == Mode.REWRITE) GitRewriteDialog.edited(this, target);
        }
        RepositoryCommit.Mode actualCommitMode(){return commit().mode==RepositoryCommit.Mode.AMEND_MESSAGE||commit().mode==RepositoryCommit.Mode.AMEND_STAGED
            ? refPicker!=null&&refPicker.value().equals("Message and staged changes")?RepositoryCommit.Mode.AMEND_STAGED:RepositoryCommit.Mode.AMEND_MESSAGE:commit().mode;}
        RepositoryHistory.Filters filters(){return new RepositoryHistory.Filters(field(Target.SUMMARY).text(),field(Target.NAME).text(),field(Target.SINCE).text(),field(Target.UNTIL).text(),field(Target.PATH).text());}
        dev.tuink.project.git.RepositoryNetwork.Selection networkSelection(){return new dev.tuink.project.git.RepositoryNetwork.Selection(network().catalog,network().action,
            refPicker==null?"":refPicker.value(),field(Target.NAME).text(),field(Target.EMAIL).text(),network().upstream,
            network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_TAGS?network().allTags?network().availableTags:java.util.List.of(field(Target.PATH).text()):java.util.List.of());}
        State(Mode mode,RepositorySnapshot.Location location){this.mode=mode;this.draft=GitDialogDrafts.create(mode);this.location=Objects.requireNonNull(location);if(mode==Mode.COMMIT||mode==Mode.REFS)sourcePicker=GitAdvancedWorkflow.policyPicker("INHERIT");}
        RepositorySigning.Options signingOptions(){return mode==Mode.REFS&&refs().action!=RepositoryRefs.Action.CREATE_TAG?RepositorySigning.Options.INHERIT:new RepositorySigning.Options(sourcePicker==null?RepositorySigning.Policy.INHERIT:RepositorySigning.Policy.valueOf(sourcePicker.value()),field(Target.EMAIL).text());}
        TextField field(Target target) {
            if (target == null) return null;
            return target == Target.DESCRIPTION ? description().buffer() : draft.field(target);
        }
        TextField focusedField(){return field(focus.focused().orElse(null));}
        boolean descriptionFocused(){return focus.focused().orElse(null)==Target.DESCRIPTION;}
        String message(){return field(Target.SUMMARY).text().strip()+(description().text().isBlank()?"":"\n\n"+description().text())+"\n";}
        List<RepositorySnapshot.Entry> staged() {
            return draft instanceof GitDialogDrafts.Commit commit && commit.preview != null
                ? commit.preview.files() : List.of();
        }
        RepositorySnapshot.Entry selectedFile(){int index=files.selectedIndex();return index<0||index>=staged().size()?null:staged().get(index);}
        String validation(){
            if (!rejectedFields.isEmpty()) return "Input rejected. Edit the field or reopen the dialog";
            if(mode==Mode.COMMIT||mode==Mode.REFS&&refs().action==RepositoryRefs.Action.CREATE_TAG){try{var options=signingOptions();if(mode==Mode.REFS&&options.policy()==RepositorySigning.Policy.SIGN&&refPicker!=null&&!refPicker.value().equals("Annotated"))return "Signed tags must be annotated";}catch(IllegalArgumentException invalid){return invalid.getMessage();}}
            if(mode==Mode.ADVANCED)return GitAdvancedDialog.validation(this);
            if(mode==Mode.LOCAL_TOOLS)return GitLocalToolsDialog.validation(this);
            if(mode==Mode.RECOVERY)return GitRecoveryDialog.validation(this);
            if(mode==Mode.REWRITE)return GitRewriteDialog.validation(this);
            if(mode==Mode.STASH) {
                if(stash().catalog==null)return UiSymbols.label("Reading Stash…");
                if(stash().action!=RepositoryStash.Action.CREATE&&stash().entry==null)return "Select a stash entry";
                if(stash().action==RepositoryStash.Action.BRANCH&&!RepositoryRefs.validName(field(Target.NAME).text()))return "Enter a valid new branch name";
                if(stash().action==RepositoryStash.Action.CREATE&&refPicker!=null&&refPicker.value().equals("Selected file")&&stash().file==null)return "No file selected in this repository";
                return "";
            }
            if(mode==Mode.MERGE)return merge().state==null?UiSymbols.label("Reading operation…"):merge().state.active()?"Finish the current operation before Merge":field(Target.NAME).text().isBlank()?"Choose the incoming ref or commit":"";
            if(mode==Mode.COMPARE)return stale?UiSymbols.label("Comparison changed · open it again"):field(Target.NAME).text().isBlank()||field(Target.EMAIL).text().isBlank()?"Choose both commit trees":"";
            if(mode==Mode.FILTERS){try{filters();return "";}catch(RuntimeException invalid){return UiSymbols.label("Invalid filter · dates use YYYY-MM-DD; path is relative");}}
            if (mode==Mode.WRITE || mode==Mode.WRITE_DIRTY) return stale ? UiSymbols.label("Inputs changed · refresh Diff and choose the action again") : "";
            if(mode==Mode.AUTH)return field(Target.SECRET).text().length()>4096?"Response exceeds 4096 characters":"";
            if(mode==Mode.CREATE){
                if(field(Target.PATH).text().isBlank())return "Choose the destination directory";
                if(creation().kind==dev.tuink.project.git.RepositoryNetwork.CreationKind.CLONE&&field(Target.SUMMARY).text().isBlank())return "Enter the repository URL";
                if(creation().kind==dev.tuink.project.git.RepositoryNetwork.CreationKind.INIT&&!RepositoryRefs.validName(field(Target.NAME).text()))return "Enter a valid initial branch";
                return "";
            }
            if(mode==Mode.REMOTE){
                if(remote().catalog==null)return UiSymbols.label("Reading remotes…");
                if(!dev.tuink.project.git.RepositoryNetwork.validRemote(field(Target.NAME).text()))return "Enter a valid remote name";
                if(remote().action!=dev.tuink.project.git.RepositoryNetwork.ConfigAction.REMOVE&&field(Target.SUMMARY).text().isBlank())return "Enter a fetch URL without credentials";
                return "";
            }
            if(mode==Mode.NETWORK){
                if(network().catalog==null)return UiSymbols.label("Reading remotes…");
                if(network().action!=dev.tuink.project.git.RepositoryNetwork.Action.FETCH_ALL&&(refPicker==null||refPicker.value().isEmpty()))return "Add a local remote first";
                if((network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH||network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE)&&!RepositoryRefs.validName(field(Target.NAME).text().replaceFirst("^refs/heads/","")))return "Choose a local branch";
                if((network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH||network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE||network().action==dev.tuink.project.git.RepositoryNetwork.Action.PULL_FF||network().action==dev.tuink.project.git.RepositoryNetwork.Action.PULL_MERGE||network().action==dev.tuink.project.git.RepositoryNetwork.Action.PULL_REBASE||network().action==dev.tuink.project.git.RepositoryNetwork.Action.DELETE_BRANCH||network().action==dev.tuink.project.git.RepositoryNetwork.Action.DELETE_TAG)&&!RepositoryRefs.validName(field(Target.EMAIL).text().replaceFirst("^refs/(heads|tags)/","")))return "Enter the destination branch or tag";
                if(network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_TAGS&&network().allTags&&(network().availableTags.isEmpty()||network().tagsLimited))return UiSymbols.label("Select one tag · the complete tag list is unavailable");
                if(network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_TAGS&&!network().allTags&&!RepositoryRefs.validName(field(Target.PATH).text().replaceFirst("^refs/tags/","")))return "Choose a local tag";
                return "";
            }
            if(mode==Mode.REFS) {
                if(refs().preview==null)return UiSymbols.label("Reading selected ref…");
                if(stale)return UiSymbols.label("Ref changed · close and select it again");
                var action=refs().action;
                if((action==RepositoryRefs.Action.RENAME||action==RepositoryRefs.Action.DELETE_BRANCH)&&!refs().preview.worktree().isEmpty())
                    return UiSymbols.label("Branch is checked out · switch away first");
                if(action==RepositoryRefs.Action.DELETE_BRANCH&&!refs().preview.merged()&&!refs().force)return UiSymbols.label("Not merged into HEAD · Force delete requires a choice");
                if((action==RepositoryRefs.Action.NEW_BRANCH||action==RepositoryRefs.Action.TRACK||action==RepositoryRefs.Action.RENAME||action==RepositoryRefs.Action.CREATE_TAG)
                        &&!RepositoryRefs.validName(field(Target.NAME).text()))return "Enter a valid Git name";
                if(action==RepositoryRefs.Action.UPSTREAM&&refs().upstreams.isEmpty())return UiSymbols.label("No remote-tracking branches · Fetch separately");
                if(action==RepositoryRefs.Action.CREATE_TAG&&refPicker!=null&&refPicker.value().equals("Annotated")&&description().text().isBlank())return "Enter the tag annotation";
                return "";
            }
            if(mode==Mode.COMMIT){
                if(commit().preview==null)return UiSymbols.label("Reading staged files…");
                if(stale)return UiSymbols.label("Index or HEAD changed · Refresh to review");
                if(!commit().preview.problem().isEmpty())return commit().preview.problem();
                if(actualCommitMode()!=RepositoryCommit.Mode.AMEND_MESSAGE&&staged().isEmpty()&&commit().preview.mergeHeads().isEmpty())return "No staged changes";
                if(commit().mode!=RepositoryCommit.Mode.NORMAL&&commit().target==null)return "Choose an existing commit";
                if(field(Target.SUMMARY).text().isBlank())return "Enter a Summary";
                if(message().getBytes(StandardCharsets.UTF_8).length>64*1024)return "Commit message exceeds 64 KiB";
            }else if(mode==Mode.IDENTITY){
                if(identity().snapshot==null)return UiSymbols.label("Reading Git identity…");
                if(!RepositoryIdentity.validName(field(Target.NAME).text()))return "Enter an author name";
                if(!RepositoryIdentity.validEmail(field(Target.EMAIL).text()))return "Enter a valid email";
            }
            return "";
        }
    }
    record Label(int y,String text){}
    private static String networkButtonLabel(State s) {
        if(s.network().plan==null)return "Review";
        return switch(s.network().action) {
            case PUSH_LEASE->"Push";
            case PULL_FF,PULL_MERGE,PULL_REBASE->"Pull";
            case DELETE_BRANCH,DELETE_TAG->"Delete";
            default->s.network().action.label();
        };
    }
    private static String applyLabel(State s) {
        return switch (s.mode) {
            case COMMIT -> switch (s.commit().mode) {
                case NORMAL -> "Commit";
                case FIXUP -> "Create fixup";
                case AMEND_MESSAGE, AMEND_STAGED -> "Amend";
            };
            case STASH -> s.stash().plan == null ? "Review" : switch (s.stash().action) {
                case CREATE -> "Create";
                case APPLY -> "Apply";
                case APPLY_DROP -> "Apply and drop";
                case DROP -> "Drop";
                case BRANCH -> "Create branch";
            };
            case MERGE -> s.merge().plan == null ? "Review" : "Merge";
            case CREATE -> "Create";
            case NETWORK -> networkButtonLabel(s);
            case REMOTE, IDENTITY -> "Apply";
            case REFS -> s.refs().force ? "Force delete" : "Continue";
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
        int minimum=s.mode==Mode.NETWORK||s.mode==Mode.MERGE||s.mode==Mode.STASH?17:s.mode==Mode.REMOTE||s.mode==Mode.CREATE?13:s.mode==Mode.AUTH?14:s.mode==Mode.FILTERS?15:s.mode==Mode.COMPARE?12:s.mode==Mode.COMMIT&&s.commit().mode!=RepositoryCommit.Mode.NORMAL?16:s.mode==Mode.REF_DIRTY||s.mode==Mode.WRITE_DIRTY||s.mode==Mode.WRITE?14:s.mode==Mode.REFS&&s.refs().action==RepositoryRefs.Action.CREATE_TAG?17:s.mode==Mode.COMMIT||s.mode==Mode.REFS?12:9;
        boolean compact=width<34||height<minimum;
        String title=switch(s.mode){case COMMIT->s.commit().mode==RepositoryCommit.Mode.NORMAL?"Commit":s.commit().mode==RepositoryCommit.Mode.FIXUP?"Create fixup commit":"Amend HEAD";case IDENTITY->"Git identity";case DIRTY->"Stage file";case BATCH->s.batch().request.label();case REFS->s.refs().action.label();case REF_DIRTY->UiSymbols.label("Unsaved documents · Switch");case WRITE->s.write().request.label();case WRITE_DIRTY->UiSymbols.label("Unsaved documents · ")+(s.write().request==null?"Git":s.write().request.label());case COMPARE->"Compare commit trees";case FILTERS->"History filters";case REMOTE->s.remote().action==null?"Remote":s.remote().action.name()+" remote";case NETWORK->s.network().action.label();case CREATE->s.creation().kind==dev.tuink.project.git.RepositoryNetwork.CreationKind.CLONE?"Clone repository":"Create repository";case AUTH->"Git authentication";case ADVANCED->"Advanced Git tools";case LOCAL_TOOLS->"Local Git tools";case RECOVERY->"History recovery";case REWRITE->"History replay";case MERGE->"Merge";case STASH->s.stash().action==null?"Stash":switch(s.stash().action){case CREATE->"Create stash";case APPLY->"Apply stash";case APPLY_DROP->"Apply and drop stash";case DROP->"Drop stash";case BRANCH->"Create branch from stash";};};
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
                if(s.stash().entry!=null) {
                    labels.add(new Label(y++,s.stash().entry.selector()+UiSymbols.label(" · ")+GitPath.display(s.stash().entry.message())));
                    labels.add(new Label(y++,"OID: "+s.stash().entry.objectId()));
                }
                if(s.stash().action==RepositoryStash.Action.CREATE) {
                    field(s,targets,labels,Target.SUMMARY,"Message: ",x,y++,w,space,editable);
                    labels.add(new Label(y,"Scope:"));
                    refPicker=s.refPicker.layout(new Rect(x+7,y++,Math.max(1,Math.min(w-7,s.refPicker.width())),1),bounds);
                    targets.add(new RoutedTarget<>(Target.KIND,refPicker.mapOutput(v->(Runnable)s::discardStashPlan),space,true,editable));
                    check(targets,Target.STASH_UNTRACKED,"Include untracked",s.stash().untracked,v->{s.stash().untracked=v;s.discardStashPlan();},x,y++,w,space,editable);
                    check(targets,Target.STASH_KEEP_INDEX,"Keep index",s.stash().keepIndex,v->{s.stash().keepIndex=v;s.discardStashPlan();},x,y++,w,space,editable);
                    if(s.stash().file!=null&&s.refPicker.value().equals("Selected file"))labels.add(new Label(y++,s.stash().file.label()));
                }else if(s.stash().action==RepositoryStash.Action.BRANCH) {
                    field(s,targets,labels,Target.NAME,"New branch: ",x,y++,w,space,editable);
                    labels.add(new Label(y++,UiSymbols.label("Start at the recorded base · restore the saved index")));
                }else if(s.stash().action!=RepositoryStash.Action.DROP) {
                    check(targets,Target.STASH_RESTORE_INDEX,"Restore index",s.stash().restoreIndex,v->{s.stash().restoreIndex=v;s.discardStashPlan();},x,y++,w,space,editable);
                    labels.add(new Label(y++,s.stash().action==RepositoryStash.Action.APPLY_DROP?"Drop only after successful application":"Keep the stash entry after application"));
                }
                var info=new ArrayList<String>();
                if(s.stash().action==RepositoryStash.Action.CREATE&&s.refPicker.value().equals("Selected file"))
                    info.add("Only reviewed paths enter the stash; other working files and index entries stay unchanged.");
                if(s.stash().plan==null)info.add(s.stash().action==RepositoryStash.Action.DROP?UiSymbols.label("Review the exact entry · working files and index stay unchanged"):"Review checks the saved files, index, HEAD and stash list.");
                else {
                    info.add("HEAD: "+s.stash().plan.head().objectId());
                    if(!s.stash().plan.baseObject().isEmpty())info.add("Base: "+s.stash().plan.baseObject());
                    if(s.stash().plan.preparation()!=null&&!s.stash().plan.preparation().notice().isEmpty())info.add(s.stash().plan.preparation().notice());
                    info.add("Affected paths: "+s.stash().plan.paths().size());
                    for(var affected:s.stash().plan.paths().stream().limit(100).toList())info.add(affected.label());
                }
                var list=ListView.text(info.size(),info::get,s.files).layout(new Rect(x,y,w,Math.max(1,bounds.bottomExclusive()-4-y)));s.files=list.state();
                targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{if(a instanceof ListView.StateChanged c)s.files=c.state();}),space,true,editable));
            }else if(s.mode==Mode.MERGE){
                field(s,targets,labels,Target.NAME,"Incoming ref/commit: ",x,y++,w,space,editable);
                labels.add(new Label(y++,UiSymbols.label("Fast-forward allowed · true merges stop before the ordinary Commit")));
                var info=new ArrayList<String>();
                if(s.merge().plan!=null){info.add("HEAD: "+s.merge().plan.head().objectId());info.add("From: "+s.merge().plan.sourceRef());info.add("OID: "+s.merge().plan.sourceId());info.add("Affected paths: "+s.merge().plan.paths().size());for(var affected:s.merge().plan.paths().stream().limit(100).toList())info.add(affected.label());}
                else info.add("Review checks the exact incoming commit and saved working files.");
                var list=new ListView(info.size(),info::get,s.files).layout(new Rect(x,y,w,Math.max(1,bounds.bottomExclusive()-4-y)));s.files=list.state();
                targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{if(a instanceof ListView.StateChanged c)s.files=c.state();}),space,true,editable));
            }else if(s.mode==Mode.AUTH){
                var wrapped=s.authentication().text==null?ListView.wrappedText(List.of("Authentication request ended")):s.authentication().text;
                var prompt=wrapped.layout(new Rect(x,y,w,5),s.files);s.files=prompt.state();y+=5;
                targets.add(new RoutedTarget<>(Target.FILES,prompt.mapOutput(a->(Runnable)()->{if(a instanceof ListView.StateChanged changed)s.files=changed.state();}),space,true,true));
                labels.add(new Label(y++,s.authentication().prompt!=null&&s.authentication().prompt.confirmation()?"Enter yes only if you accept this server identity.":"Response is hidden and is not saved."));
                field(s,targets,labels,Target.SECRET,"Response: ",x,++y,w,space,editable);
            }else if(s.mode==Mode.CREATE){
                if(s.creation().kind==dev.tuink.project.git.RepositoryNetwork.CreationKind.CLONE)field(s,targets,labels,Target.SUMMARY,"URL:       ",x,y++,w,space,editable);
                field(s,targets,labels,Target.PATH,"Directory: ",x,y++,w,space,editable);
                field(s,targets,labels,Target.NAME,s.creation().kind==dev.tuink.project.git.RepositoryNetwork.CreationKind.CLONE?"Branch (optional): ":"Initial branch: ",x,y++,w,space,editable);
                check(targets,Target.OPEN_AFTER,"Open folder after success",s.creation().openAfter,v->s.creation().openAfter=v,x,++y,w,space,editable);
                labels.add(new Label(y+2,s.creation().kind==dev.tuink.project.git.RepositoryNetwork.CreationKind.CLONE?"Clone requires an empty destination.":"Existing files are kept; an existing repository is not reinitialized."));
            }else if(s.mode==Mode.REMOTE){
                labels.add(new Label(y++,"Scope: Local repository configuration"));
                field(s,targets,labels,Target.NAME,"Name:      ",x,y++,w,space,editable&&s.remote().action==dev.tuink.project.git.RepositoryNetwork.ConfigAction.ADD);
                if(s.remote().action==dev.tuink.project.git.RepositoryNetwork.ConfigAction.REMOVE){labels.add(new Label(++y,"Remove only this local remote configuration."));labels.add(new Label(++y,"Local branches/tags and the server are kept."));}
                else {field(s,targets,labels,Target.SUMMARY,"Fetch URL: ",x,y++,w,space,editable);field(s,targets,labels,Target.EMAIL,"Push URL:  ",x,y++,w,space,editable);labels.add(new Label(++y,"Empty Push URL uses Fetch URL. Use helpers for credentials."));}
            }else if(s.mode==Mode.NETWORK){
                if(s.network().action!=dev.tuink.project.git.RepositoryNetwork.Action.FETCH_ALL&&s.refPicker!=null){
                    labels.add(new Label(y,"Remote: "));refPicker=s.refPicker.layout(new Rect(x+8,y++,Math.max(1,Math.min(w-8,s.refPicker.width())),1),bounds);
                    targets.add(new RoutedTarget<>(Target.KIND,refPicker.mapOutput(v->(Runnable)()->s.network().plan=null),space,true,editable));
                }
                if((s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH||s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE)){
                    if(s.sourcePicker!=null){labels.add(new Label(y,"Local branch: "));sourcePicker=s.sourcePicker.layout(new Rect(x+14,y++,Math.max(1,Math.min(w-14,s.sourcePicker.width())),1),bounds);targets.add(new RoutedTarget<>(Target.SOURCE_PICKER,sourcePicker.mapOutput(v->(Runnable)()->{s.field(GitDialogs.Target.NAME).set(s.sourcePicker.value());s.network().plan=null;}),space,true,editable));}
                    else field(s,targets,labels,Target.NAME,"Local branch:  ",x,y++,w,space,editable);field(s,targets,labels,Target.EMAIL,"Server branch: ",x,y++,w,space,editable);check(targets,Target.UPSTREAM_NETWORK,"Set upstream",s.network().upstream,v->{s.network().upstream=v;s.network().plan=null;},x,y++,w,space,editable);}
                else if(s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_TAGS){
                    if(s.sourcePicker!=null){labels.add(new Label(y,"Local tag: "));sourcePicker=s.sourcePicker.layout(new Rect(x+11,y++,Math.max(1,Math.min(w-11,s.sourcePicker.width())),1),bounds);targets.add(new RoutedTarget<>(Target.SOURCE_PICKER,sourcePicker.mapOutput(v->(Runnable)()->{s.field(GitDialogs.Target.PATH).set(s.sourcePicker.value());s.network().plan=null;}),space,true,editable&&!s.network().allTags));}
                    else field(s,targets,labels,Target.PATH,"Local tag: ",x,y++,w,space,editable&&!s.network().allTags);
                    check(targets,Target.ALL_TAGS,"All local tags",s.network().allTags,v->{s.network().allTags=v;s.network().plan=null;},x,y++,w,space,editable&&!s.network().tagsLimited&&!s.network().availableTags.isEmpty());
                }
                else if(s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.PULL_FF||s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.PULL_MERGE||s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.PULL_REBASE||s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.DELETE_BRANCH||s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.DELETE_TAG)field(s,targets,labels,Target.EMAIL,s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.DELETE_TAG?"Server tag:    ":"Server branch: ",x,y++,w,space,editable);
                if(s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE)labels.add(new Label(y++,"Advanced: replace history only at the reviewed server OID."));
                if(s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE)labels.add(new Label(y++,"Refresh captures a new expectation; Fetch keeps the reviewed OID."));
                if(s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.PULL_FF)labels.add(new Label(y++,UiSymbols.label("Strategy: Fast-forward only · preview first fetches the upstream")));
                if(s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.PULL_REBASE)labels.add(new Label(y++,UiSymbols.label("Strategy: Rebase · preview fetches upstream, then shows local replay order")));
                var info=new ArrayList<String>();
                if(s.network().plan==null)info.add("Review prepares the exact destination and OIDs.");
                else {if(s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE&&!s.network().plan.updates().isEmpty())info.add("Expected server OID: "+(s.network().plan.updates().getFirst().before().isEmpty()?"absent":s.network().plan.updates().getFirst().before()));info.add("Destination: "+s.network().plan.destination());for(var update:s.network().plan.updates()){info.add(update.source().isEmpty()?update.destination():update.source()+UiSymbols.label(" → ")+update.destination());info.add("  "+(update.before().isEmpty()?"absent":update.before())+UiSymbols.label(" → ")+(update.after().isEmpty()?"delete":update.after()));}info.addAll(s.network().plan.commits());if(!s.network().plan.paths().isEmpty())info.add("Affected files: "+s.network().plan.paths().size());}
                int count=Math.max(1,bounds.bottomExclusive()-4-y);var list=new ListView(info.size(),info::get,s.files).layout(new Rect(x,y,w,count));s.files=list.state();
                targets.add(new RoutedTarget<>(Target.FILES,list.mapOutput(a->(Runnable)()->{if(a instanceof ListView.StateChanged c)s.files=c.state();else if(a instanceof ListView.ItemPressed p)s.files=p.state();}),space,true,!s.busy));
            }else if(s.mode==Mode.COMMIT){
                labels.add(new Label(y,"Signing:"));sourcePicker=s.sourcePicker.layout(new Rect(x+10,y++,Math.min(w-10,22),1),bounds);targets.add(new RoutedTarget<>(Target.SOURCE_PICKER,sourcePicker.mapOutput(v->(Runnable)()->{}),space,true,editable));
                if(s.sourcePicker.value().equals("SIGN"))field(s,targets,labels,Target.EMAIL,"Key (blank = default): ",x,y++,w,space,editable);
                if(s.commit().mode!=RepositoryCommit.Mode.NORMAL){
                    labels.add(new Label(y++,s.commit().target==null?UiSymbols.label("Reading commit…"):(s.commit().mode==RepositoryCommit.Mode.FIXUP?"Fixup target: ":"Replace HEAD: ")+s.commit().target.commitId()));
                    if(s.commit().mode!=RepositoryCommit.Mode.FIXUP&&s.refPicker!=null){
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
                field(s,targets,labels,Target.SUMMARY,"Summary: ",x,y++,w,space,editable&&s.commit().mode!=RepositoryCommit.Mode.FIXUP);
                labels.add(new Label(y++,UiSymbols.label("Description · Enter: new line")));
                targets.add(new RoutedTarget<>(Target.DESCRIPTION,s.description().layout(new Rect(x,y,w,Math.max(1,bounds.bottomExclusive()-4-y)))
                    .mapOutput(edit -> (Runnable) () -> s.fieldAction(Target.DESCRIPTION, edit)),space,true,editable&&s.commit().mode!=RepositoryCommit.Mode.FIXUP));
            }else if(s.mode==Mode.COMPARE){
                field(s,targets,labels,Target.NAME,"Before: ",x,++y,w,space,editable);
                field(s,targets,labels,Target.EMAIL,"After:  ",x,++y,w,space,editable);
                labels.add(new Label(y+2,UiSymbols.label("Committed trees only · OID or branch/tag name")));
            }else if(s.mode==Mode.FILTERS){
                field(s,targets,labels,Target.SUMMARY,"Text/hash: ",x,y++,w,space,editable);
                field(s,targets,labels,Target.NAME,"Author:    ",x,y++,w,space,editable);
                field(s,targets,labels,Target.SINCE,"From:      ",x,y++,w,space,editable);
                field(s,targets,labels,Target.UNTIL,"Through:   ",x,y++,w,space,editable);
                field(s,targets,labels,Target.PATH,"Path:      ",x,y++,w,space,editable);
                labels.add(new Label(y++,UiSymbols.label("Author dates: YYYY-MM-DD · literal relative path")));
            }else if(s.mode==Mode.IDENTITY){
                labels.add(new Label(y,"Scope: "));
                scopePicker=s.scopes.layout(new Rect(x+7,y++,Math.min(w-7,s.scopes.width()),1),bounds);
                targets.add(new RoutedTarget<>(Target.SCOPE,scopePicker.mapOutput(a->(Runnable)()->{}),space,true,editable));
                field(s,targets,labels,Target.NAME,"Name:  ",x,++y,w,space,editable);
                field(s,targets,labels,Target.EMAIL,"Email: ",x,++y,w,space,editable);
                if(s.identity().snapshot!=null)labels.add(new Label(++y,"Effective: "+s.identity().snapshot.effectiveName()+" <"+s.identity().snapshot.effectiveEmail()+">"));
            }else if(s.mode==Mode.DIRTY){
                labels.add(new Label(++y,s.stage().request.target()));labels.add(new Label(++y,"This document has unsaved changes."));
            }else if(s.mode==Mode.REFS) {
                if(s.refs().preview!=null) {
                    labels.add(new Label(y++,"Target: "+s.refs().preview.target().label()));
                    labels.add(new Label(y++,s.refs().preview.target().ref().isEmpty()?"Immutable commit":s.refs().preview.target().ref()));
                    if(!s.refs().preview.worktree().isEmpty())labels.add(new Label(y++,"Worktree: "+GitPath.display(s.refs().preview.worktree())));
                    if(s.refs().preview.target().local())labels.add(new Label(y++,"Upstream: "+(s.refs().preview.upstream().isEmpty()?"none":s.refs().preview.upstream())));
                    var a=s.refs().action;
                    if(a==RepositoryRefs.Action.NEW_BRANCH||a==RepositoryRefs.Action.TRACK||a==RepositoryRefs.Action.RENAME||a==RepositoryRefs.Action.CREATE_TAG)
                        field(s,targets,labels,Target.NAME,"Name: ",x,y++,w,space,editable);
                    if(s.refPicker!=null) {
                        labels.add(new Label(y,a==RepositoryRefs.Action.UPSTREAM?"Upstream:":"Type:"));
                        int indent=a==RepositoryRefs.Action.UPSTREAM?10:6;
                        refPicker=s.refPicker.layout(new Rect(x+indent,y++,Math.max(1,Math.min(w-indent,s.refPicker.width())),1),bounds);
                        targets.add(new RoutedTarget<>(a==RepositoryRefs.Action.UPSTREAM?Target.UPSTREAM:Target.KIND,refPicker.mapOutput(v->(Runnable)()->{}),space,true,editable));
                    }
                    if(a==RepositoryRefs.Action.CREATE_TAG) {
                        labels.add(new Label(y,"Signing:"));sourcePicker=s.sourcePicker.layout(new Rect(x+10,y++,Math.min(w-10,22),1),bounds);targets.add(new RoutedTarget<>(Target.SOURCE_PICKER,sourcePicker.mapOutput(v->(Runnable)()->{}),space,true,editable));
                        if(s.sourcePicker.value().equals("SIGN"))field(s,targets,labels,Target.EMAIL,"Key (blank = default): ",x,y++,w,space,editable);
                        labels.add(new Label(y++,"Annotation message:"));
                        targets.add(new RoutedTarget<>(Target.DESCRIPTION,s.description().layout(new Rect(x,y,w,Math.max(1,bounds.bottomExclusive()-5-y))).mapOutput(edit -> (Runnable) () -> s.fieldAction(Target.DESCRIPTION, edit)),space,true,editable&&s.refPicker.value().equals("Annotated")));
                    }else if(a==RepositoryRefs.Action.DELETE_BRANCH) {
                        labels.add(new Label(y++,s.refs().preview.merged()?"Merged into current HEAD":"Not merged into current HEAD"));
                        check(targets,Target.FORCE,"Force delete local branch",s.refs().force,value->s.refs().force=value,x,y++,w,space,editable);
                    }else if(a==RepositoryRefs.Action.NEW_BRANCH||a==RepositoryRefs.Action.TRACK) {
                        check(targets,Target.SWITCH,"Switch after creation",s.refs().switchAfter,value->s.refs().switchAfter=value,x,y++,w,space,editable);
                    }else if(a==RepositoryRefs.Action.DELETE_TAG)labels.add(new Label(y++,UiSymbols.label("Delete LOCAL tag only · server tag stays unchanged")));
                    else if(a==RepositoryRefs.Action.SWITCH)labels.add(new Label(y++,"Saved local changes are preserved; Git may refuse."));
                }
            }else if(s.mode==Mode.WRITE || s.mode==Mode.WRITE_DIRTY) {
                int bottom=bounds.bottomExclusive();
                int listBottom=bottom-(s.mode==Mode.WRITE_DIRTY?5:4);
                var list=ListView.text(s.write().confirmation.size(),s.write().confirmation::get,s.files)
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
                labels.add(new Label(++y,s.batch().request.files().size()+UiSymbols.label(" saved file(s) · ")+s.dirtyCount+" unsaved document(s)"));
                labels.add(new Label(++y,s.batch().request.action()==RepositoryStage.Action.STAGE?"Only saved bytes will be staged.":"Files and editor text stay unchanged."));
            }
            footer(targets, bounds, space, s, footerActions(s, editable));
        }
        var ids=targets.stream().map(RoutedTarget::id).toList();var scope=new FocusScope<>(s,FocusResetPolicy.FIRST_FOCUSABLE,targets,ids,ids);
        var preferred=compact?Target.CANCEL:s.mode==Mode.STASH?s.stash().plan!=null?Target.APPLY:s.stash().action==RepositoryStash.Action.CREATE?Target.SUMMARY:s.stash().action==RepositoryStash.Action.BRANCH?Target.NAME:s.stash().action==RepositoryStash.Action.DROP?Target.APPLY:Target.STASH_RESTORE_INDEX:s.mode==Mode.MERGE?s.merge().plan==null?Target.NAME:Target.APPLY:s.mode==Mode.AUTH?Target.SECRET:s.mode==Mode.CREATE?s.creation().kind==dev.tuink.project.git.RepositoryNetwork.CreationKind.CLONE?Target.SUMMARY:Target.PATH:s.mode==Mode.REMOTE?s.remote().action==dev.tuink.project.git.RepositoryNetwork.ConfigAction.ADD?Target.NAME:s.remote().action==dev.tuink.project.git.RepositoryNetwork.ConfigAction.EDIT?Target.SUMMARY:Target.APPLY:s.mode==Mode.NETWORK?s.network().plan!=null||s.network().action==dev.tuink.project.git.RepositoryNetwork.Action.FETCH_ALL?Target.APPLY:Target.KIND:s.mode==Mode.COMMIT?s.commit().mode==RepositoryCommit.Mode.FIXUP?Target.APPLY:Target.SUMMARY:s.mode==Mode.FILTERS?Target.SUMMARY:s.mode==Mode.COMPARE?Target.NAME:s.mode==Mode.IDENTITY?Target.SCOPE:s.mode==Mode.DIRTY||s.mode==Mode.REF_DIRTY||s.mode==Mode.WRITE_DIRTY?Target.SAVE:s.mode==Mode.REFS&&targets.stream().anyMatch(t->t.id()==Target.NAME)?Target.NAME:Target.APPLY;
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

    static void field(State state, List<RoutedTarget<Target,Runnable>> targets,List<Label> labels,Target id,String label,int x,int y,int width,FocusSpace space,boolean enabled){
        labels.add(new Label(y,label));int indent=CellText.width(label);
        var field = state.field(id).layout(new Rect(x + indent, y, Math.max(0, width - indent), 1));
        targets.add(new RoutedTarget<>(id, field.mapOutput(a -> (Runnable) () -> state.fieldAction(id, a)), space, true, enabled));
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
        Action command(TuinkCommand command, EditorClipboard clipboard, WindowPointerCapture capture, Object surface) {
            var field = state.focusedField();
            if (command == TuinkCommand.EDIT_PASTE && field != null)
                return handle(new PasteEvent(clipboard.text(), false), capture, surface);
            var editing = FieldInputDispatcher.command(command, field, clipboard, MAX_FIELD_UNITS);
            if (editing instanceof FieldInputDispatcher.Applied applied)
                state.focus.focused().ifPresent(id -> applied.reportTo(action -> state.fieldAction(id, action)));
            else if (editing instanceof FieldInputDispatcher.Forward forward)
                return handle(forward.event(), capture, surface);
            return Action.NONE;
        }
        Action handle(TuiInputEvent event,WindowPointerCapture capture,Object surface){
            if(popupOpen()){
                if(state.mode==Mode.ADVANCED)return GitAdvancedDialog.popup(this,event);
                if(state.mode==Mode.LOCAL_TOOLS)return GitLocalToolsDialog.popup(this,event);
                if(state.mode==Mode.RECOVERY)return GitRecoveryDialog.popup(this,event);
                if(state.mode==Mode.REWRITE)return GitRewriteDialog.popup(this,event);
                if(sourcePicker!=null&&sourcePicker.popupOpen()){sourcePicker.handle(event,new FocusContext(true,true,FocusSpace.root(bounds())));if(state.mode==Mode.COMMIT||state.mode==Mode.REFS)return Action.NONE;state.network().plan=null;if((state.network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH||state.network().action==dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE))state.field(GitDialogs.Target.NAME).set(state.sourcePicker.value());else state.field(GitDialogs.Target.PATH).set(state.sourcePicker.value());return Action.NONE;}
                if(refPicker!=null&&refPicker.popupOpen()){refPicker.handle(event,new FocusContext(true,true,FocusSpace.root(bounds())));if(state.mode==Mode.NETWORK)state.network().plan=null;if(state.mode==Mode.STASH)state.discardStashPlan();return Action.NONE;}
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
            var target = route.target().orElseThrow();
            var field = state.field(target.id());
            var result = field == null ? target.placement().handle(event, route.context().orElseThrow())
                : FieldInputDispatcher.event(field, event, MAX_FIELD_UNITS,
                input -> target.placement().handle(input, route.context().orElseThrow()),
                (Runnable) () -> state.reject(target.id(), "Text input exceeds 64 KiB"));
            state.focus.apply(scope,target.id(),result.focusRequest());result.output().ifPresent(Runnable::run);
            if(capture!=null)capture.observe(surface,scope,target.id(),result);
            if (!state.rejectedFields.isEmpty() && (target.id() == Target.APPLY || field != null)) return Action.NONE;
            if(result.output().isPresent())return switch(target.id()){
                case APPLY->Action.APPLY;case EXTERNAL->Action.EXTERNAL;case SECRET->event instanceof KeyStroke key&&key.key()==KeyStroke.Key.ENTER?Action.APPLY:Action.NONE;case CANCEL->Action.CANCEL;case REFRESH->Action.REFRESH;case DETAILS->Action.DETAILS;case STOP->Action.STOP;
                case SAVE->state.mode==Mode.REF_DIRTY||state.mode==Mode.WRITE_DIRTY?Action.SAVE_REF:Action.SAVE_AND_STAGE;case SAVED->Action.STAGE_SAVED;case SAVE_COPY->Action.COPY_REF;
                case SCOPE->state.identity().snapshot!=null&&state.identity().snapshot.scope()!=state.scopes.value()?Action.SCOPE:Action.NONE;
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
