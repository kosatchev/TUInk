package dev.tuink.tui;

import dev.tuink.project.git.jvm.GitPaths;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.editor.diff.TextComparison;
import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryBranches;
import dev.tuink.project.git.RepositoryComparison;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositoryRefs;
import dev.tuink.project.git.RepositoryInspect;
import dev.tuink.project.git.RepositoryCommit;
import dev.tuink.project.git.RepositoryLocal;
import dev.tuink.project.git.RepositorySubmodules;
import dev.tuink.project.git.RepositoryLfs;
import dev.tuink.project.git.RepositoryBisectRun;
import dev.tuink.project.git.RepositoryWorktrees;
import dev.tuink.project.git.RepositoryPatchTransfer;
import dev.tuink.project.git.RepositoryIgnore;
import dev.tuink.project.git.RepositoryBisect;

import dev.tuink.workbench.history.FileVersion;
import dev.tuink.workbench.history.CheckpointHistorySource;
import dev.tuink.workbench.history.GitFileHistorySource;
import dev.tuink.workbench.history.HistoryComparisonCoordinator;

import dev.tuiframe.explorer.Explorer;

import dev.tuink.editor.language.LanguageId;
import dev.tuink.editor.clipboard.ClipboardPort;
import dev.tuink.editor.language.LanguageRegistry;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.core.EditorEngine;
import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.storage.FrozenDocumentSource;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.core.DocumentEditLimitException;
import dev.tuink.core.EditorState;
import dev.tuink.language.LanguageProfiles;
import dev.tuink.core.Position;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.session.application.ApplicationCloseWorkflow;
import dev.tuink.editor.session.document.DocumentIoCoordinator;
import dev.tuink.core.TabSession;
import dev.tuink.core.TextModel;
import dev.tuink.tui.flow.ConfirmChoice;
import dev.tuink.tui.flow.AppSettings;
import dev.tuink.tui.flow.ConfirmationAction;
import dev.tuink.tui.flow.ConfirmationShortcuts;
import dev.tuink.tui.flow.RecoveryStore;
import dev.tuink.tui.flow.SaveAsSuggestionStore;
import dev.tuink.tui.flow.SaveContinuation;
import dev.tuink.tui.flow.SearchFocus;
import dev.tuink.tui.flow.UiModalState;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PasteEvent;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.ResizeEvent;
import dev.tuiframe.input.TextInput;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.jline.presentation.ScreenPresenter;
import dev.tuiframe.cell.Canvas;
import dev.tuink.render.EditorLayout;
import dev.tuink.render.EditorViewNavigation;
import dev.tuink.render.EditorViewCoordinates;
import dev.tuink.render.RenderPlan;
import dev.tuink.render.RenderPlanBuilder;
import dev.tuink.tui.render.RenderRasterizer;
import dev.tuiframe.runtime.TuiApplicationRunner;
import dev.tuiframe.runtime.TuiEventLoop;
import dev.tuiframe.screen.Frame;
import dev.tuiframe.widget.Button;
import dev.tuiframe.widget.ToolPalette;
import java.util.Set;
import dev.tuiframe.widget.InteractionResult;
import dev.tuiframe.widget.PlacedPointerCapture;
import dev.tuiframe.widget.PointerCaptureRequest;
import dev.tuiframe.widget.PointerCaptureCancellation;
import dev.tuiframe.widget.WidgetState;
import dev.tuiframe.widget.MenuBar;
import dev.tuiframe.widget.DialogFocusTraversal;
import dev.tuiframe.widget.DialogInputPolicy;
import dev.tuiframe.widget.DialogMode;
import dev.tuiframe.widget.FocusContext;
import dev.tuiframe.widget.FocusManager;
import dev.tuiframe.widget.ListView;
import dev.tuiframe.widget.FocusResetPolicy;
import dev.tuiframe.widget.FocusScope;
import dev.tuiframe.widget.FocusSpace;
import dev.tuiframe.widget.RoutedTarget;
import dev.tuiframe.widget.TextField;
import dev.tuiframe.widget.Theme;
import dev.tuink.tui.ui.ConfirmBarView;
import dev.tuink.tui.ui.EditorView;
import dev.tuink.tui.ui.HelpPage;
import dev.tuink.tui.ui.NotificationPresentation;
import dev.tuiframe.explorer.file.FileTreeModel;
import dev.tuink.tui.ui.SaveAsBarView;
import dev.tuink.tui.ui.SearchBarView;
import dev.tuink.tui.ui.TabBarView;
import dev.tuiframe.explorer.ui.FileTreeView;
import dev.tuink.tui.ui.ViewportController;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.Optional;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/** Owns frame preparation and event handling for one terminal editor window. */
final class EditorWindowController implements TuiApplicationRunner.Frontend<TuiInputEvent> {

    private static final long SYNTAX_RETRY_DELAY_NANOS = 16_000_000L;
    private static final Object DOCUMENT_POINTER_SCOPE = new Object();
    private static final Object PREVIEW_POINTER_SCOPE = new Object();
    private static final Object HELP_CONTENT_POINTER_SCOPE = new Object();
    private final WindowPointerCapture pointerCapture = new WindowPointerCapture();
    private final TerminalEditorApp host;
    private final CommandRouter commandRouter;
    private final EditorView editorView;
    private final TuiEventLoop<TuiInputEvent> eventLoop;
    private final TerminalEditorApp.RecoveryAutosaveManager recoveryAutosave;
    private final TerminalEditorApp.RenderFrameController renderFrameController;
    private final RenderRasterizer renderer;
    private final SaveAsSuggestionStore saveAsSuggestions;
    private final ScreenPresenter screenPresenter;
    private final TerminalEditorApp.SessionContext sessionContext;
    private final List<RecoveryStore.PendingSnapshot> startupRecoveryEntries;
    private final List<TerminalEditorApp.EditorTab> tabs;
    private final TerminalAccess terminal;
    private final TopMenuController topMenu;
    private final UiSessionState uiSessionState;
    private final AppSettingsSession settingsSession;
    private final DocumentIoController documentIo;
    private final PagedTextController pagedText;
    private final DetachedSearchNavigation searchNavigation;
    private final DocumentIoController partialClipboard = new DocumentIoController();
    private final DocumentIoController gitWrites = new DocumentIoController();
    private final dev.tuink.workbench.git.RepositoryOperationSession gitOperation;
    private final GitWorkflowController gitWorkflow;
    private final GitNetworkWorkflow gitNetwork;
    private final GitMergeWorkflow gitMerge;
    private final GitRecoveryWorkflow gitRecovery;
    private final GitLocalToolsWorkflow gitLocalTools;
    private final GitAdvancedWorkflow gitAdvanced;
    private RepositoryIgnore.Rule pendingIgnoreRule;
    private ViewId pendingIgnoreView;
    private final GitStashWorkflow gitStash;
    private final GitRewriteWorkflow gitRewrite;
    private dev.tuink.project.git.RepositoryMerge.Conflict pendingMergeOpen;
    private ViewId pendingMergeView;
    private String observedMergeVersion="";
    private final DocumentIoController gitSavePreparation = new DocumentIoController();
    private final DocumentIoController gitBlameReads = new DocumentIoController();
    private volatile long gitBlameNonce;
    private GitBlameState blameOwner;
    private RepositoryRefs.Target gitCompareA, gitCompareB;
    private record PendingGitSave(dev.tuink.project.git.RepositoryStage.Request request, DocumentId document, long project) {}
    private PendingGitSave pendingGitSave;
    private record PendingRefSave(dev.tuink.project.git.RepositoryWrite.Request request,DocumentId document,long project) {}
    private PendingRefSave pendingRefSave;
    private dev.tuink.project.git.RepositoryWrite.Request pendingRefContinuation;
    private boolean gitChangingFiles;
    private final java.util.ArrayDeque<ExplorerFileController.Binding> gitReloads=new java.util.ArrayDeque<>();
    private TerminalEditorApp.NotificationState gitProgress;
    private long gitOperationProject;
    private WindowTab gitOperationPresentation;
    private boolean gitOperationFolderOwned;
    private UiRecipient pendingGitQuit;
    private StorageOperation partialClipboardOperation;
    private final dev.tuink.core.TabSearch.Navigator searchNavigator = new dev.tuink.core.TabSearch.Navigator();
    private final SystemClipboardController systemClipboard;
    private final DocumentFormatWorkflow formatWorkflow;
    private final MarkdownPreviewService markdownPreview;
    private final SnapshotSaveController snapshotSaves;
    private final ExplorerFileController explorerFiles;
    private final SearchWorker searchWorker = new SearchWorker();
    private final ProjectSearchController projectSearch;
    private final dev.tuink.workbench.git.RepositoryCoordinator repository;
    private Path directoryContext, notesDirectoryContext;
    private long folderPaletteIntent = -1, folderPaletteGeneration;
    private SidebarState.Content folderPickerPalette;
    private TabUiState folderPickerPaletteOwner;
    private TuinkCommand pendingGitPalette;
    private long pendingGitPaletteIntent;
    private Path pendingGitDirectory;
    private final dev.tuink.workbench.git.RepositoryCoordinator fileHistoryRepository;
    private final GitGutterController gitGutter;
    private final GitSelectionActions gitSelection;
    private dev.tuink.tui.flow.GitPreferences appliedGitPreferences;
    private final dev.tuink.project.git.jvm.GitCliRepositoryService repositoryService = new dev.tuink.project.git.jvm.GitCliRepositoryService();
    private record PendingGitQuery(long id, java.util.function.BooleanSupplier current,
        java.util.function.Consumer<dev.tuink.workbench.git.RepositoryCoordinator.Reply> accept, Runnable cancelled) {}
    private PendingGitQuery pendingGitQuery;
    private PendingGitQuery pendingFileHistoryQuery;
    private final HistoryComparisonCoordinator historyComparisons;
    private final GitFileHistorySource gitHistoryVersions;
    private long historyCurrentSequence;
    private record PendingHistoryComparison(long id, java.util.function.BooleanSupplier current,
        java.util.function.Consumer<TextComparison> accept, java.util.function.Consumer<String> failed, Runnable cancelled) {}
    private PendingHistoryComparison pendingHistoryComparison;
    private final NotesWorkbench notes;
    private final NotesSavePolicy notesSave;
    private final ResourcePresenceObserver resourcePresence;
    private final ExternalFileObserver externalFiles;
    private final ExternalChangeController externalChanges;
    private String pagedTextCaption = "";
    private boolean preparationReady;
    private final DerivedTextController gutterPreparation;
    private record SnapshotClose(PresentationId presentation, dev.tuink.editor.session.document.FrozenDocumentSession subject,
        boolean quit) {}
    private final java.util.Map<PresentationId, SnapshotClose> snapshotCloses = new java.util.HashMap<>();
    private final java.util.Map<ViewId, PresentationId> savePresentationOwners = new java.util.HashMap<>();
    private Frame lastPreviewFrame;
    private String lastPreviewPrompt;
    private ApplicationCloseWorkflow.State<UiRecipient, DocumentIoController.Operation> closeState = ApplicationCloseWorkflow.State.open();
    private SaveWorkflow.SaveRequest pendingSave;
    private FilePickerOpenWorkflow.OpenRequest pendingOpen;
    private FilePickerOpenWorkflow.OpenRequest initialOpenRequest;
    private ViewId initialOpenView;
    private dev.tuink.editor.storage.StorageOperation.Progress initialOpenProgress;
    private OpeningUi openingUi;
    private final class OpeningUi {
        final FilePickerOpenWorkflow.OpenRequest request;
        UiRecipient recipient;
        ViewId createdView;
        final PartialViewState partial = new PartialViewState(eventLoop::invalidate);
        final OpeningPreviewView view = partial.view;
        final PartialSearchController search = partial.search;
        final TextField query = partial.query;
        final TerminalEditorApp.NotificationState progress = host.new NotificationState();
        final long intent = inputIntentRevision;
        long nextProgress;
        int progressWidth = -1;
        Runnable deferred;
        OpeningUi(FilePickerOpenWorkflow.OpenRequest request, UiRecipient recipient, ViewId createdView) {
            this.request = request; this.recipient = recipient; this.createdView = createdView;
            view.wakeup(eventLoop::invalidate); search.wakeup(eventLoop::invalidate);
        }
    }
    private boolean disposed;
    private boolean localHistoryWasEnabled;
    private boolean closingFileOperations;
    private long fileOperationIntent;
    private FolderInspection pendingFolderInspection;
    private static final class FolderInspection {
        final UiRecipient recipient;
        DocumentIoController.Operation operation;
        FolderInspection(UiRecipient recipient) { this.recipient = recipient; }
    }
    private long inputIntentRevision;
    private long executingInputIntent = -1;
    private TabUiState notesFolderPickerOwner;
    private boolean notesFolderSetupPending;
    private Object pendingRecoveryDiscovery;
    private RecoveryRestoreRequest pendingRecoveryRestore;
    private dev.tuink.editor.storage.StorageOperation.Progress recoveryRestoreProgress;
    private record RecoveryRestoreRequest(List<RecoveryStore.PendingSnapshot> entries, UiRecipient recipient,
        dev.tuink.editor.storage.StorageOperation operation, long intent) {}

    EditorWindowController(TerminalEditorApp host, Resources resources) {
        this(host, resources, null);
    }

    EditorWindowController(TerminalEditorApp host, Resources resources,
        ClipboardPort clipboardPort) {
        this(host, resources, clipboardPort, null);
    }

    EditorWindowController(TerminalEditorApp host, Resources resources,
        ClipboardPort clipboardPort, Supplier<DocumentIoController> navigationWorker) {
        this.host = Objects.requireNonNull(host, "host");
        this.commandRouter = resources.commandRouter();
        this.editorView = resources.editorView();
        this.eventLoop = resources.eventLoop();
        this.systemClipboard = new SystemClipboardController(host.clipboard, clipboardPort,
            eventLoop::invalidate, message -> {
                if (!notice().isError()) notice().warning(message);
            });
        this.markdownPreview = new MarkdownPreviewService(eventLoop::invalidate);
        this.recoveryAutosave = resources.recoveryAutosave();
        this.renderFrameController = resources.renderFrameController();
        this.renderer = resources.renderer();
        this.saveAsSuggestions = resources.saveAsSuggestions();
        this.screenPresenter = resources.screenPresenter();
        this.sessionContext = resources.sessionContext();
        this.startupRecoveryEntries = resources.startupRecoveryEntries();
        this.tabs = sessionContext.tabs();
        this.editorView.bindCommands(command -> activeDocument().execute(command));
        this.terminal = resources.terminal();
        this.topMenu = resources.topMenu();
        this.uiSessionState = resources.uiSessionState();
        this.settingsSession = resources.settingsSession();
        this.documentIo = Objects.requireNonNull(resources.documentIo(), "documentIo");
        this.pagedText = new PagedTextController(this::pagedTextFence, this::pagedPreparationFence,
            failure -> notice().error("Cannot prepare document text: " + failure.getMessage()), eventLoop::invalidate);
        this.searchNavigation = navigationWorker == null ? new DetachedSearchNavigation(eventLoop::invalidate)
            : new DetachedSearchNavigation(eventLoop::invalidate, navigationWorker);
        this.gutterPreparation = new DerivedTextController(failure -> notice().warning(failure.getMessage()), eventLoop::invalidate);
        this.resourcePresence = new ResourcePresenceObserver(documentIo::busy);
        this.externalFiles = new ExternalFileObserver(documentIo::busy);
        this.externalChanges = new ExternalChangeController(documentIo, host.externalNotices,
            this::acceptExternalChange, eventLoop::invalidate);
        this.explorerFiles = new ExplorerFileController(documentIo,
            () -> uiSessionState.sidebar.tree == null ? null : uiSessionState.sidebar.tree.operations(), this::fileOperationBindings,
            this::acceptFileOperation, eventLoop::invalidate);
        this.projectSearch = new ProjectSearchController(uiSessionState.project,
            new ProjectSearchStateAdapter(uiSessionState.sidebar.search), eventLoop::invalidate, searchWorker);
        this.repository = new dev.tuink.workbench.git.RepositoryCoordinator(
            repositoryService, eventLoop::invalidate);
        this.fileHistoryRepository = new dev.tuink.workbench.git.RepositoryCoordinator(repositoryService, eventLoop::invalidate);
        this.gitGutter = new GitGutterController(repositoryService, eventLoop::invalidate);
        this.gitOperation = new dev.tuink.workbench.git.RepositoryOperationSession(eventLoop::invalidate);
        this.gitProgress = host.new NotificationState();
        this.gitWorkflow = new GitWorkflowController(repositoryService, uiSessionState, new GitWorkflowController.Host() {
            public dev.tuink.project.git.RepositorySnapshot repository() { return gitWorkflowSnapshot(); }
            public boolean current(dev.tuink.project.git.RepositorySnapshot.Location location) { return gitWorkflowCurrent(location); }
            public boolean dirty(dev.tuink.project.git.RepositoryStage.Request request) { return gitDirtyPaths(request.location()).contains(gitStagePath(request).toUri().toString()); }
            public boolean dirty(dev.tuink.project.git.RepositoryWrite.Request request){return !gitWriteDirtyPaths(request).isEmpty();}
            public int dirtyCount(dev.tuink.project.git.RepositorySnapshot.Location location) { return gitDirtyPaths(location).size(); }
            public boolean writeAvailable() { return gitWriteAvailable(); }
            public void write(dev.tuink.project.git.RepositoryWrite.Request request) { startGitWrite(request); }
            public void saveAndStage(dev.tuink.project.git.RepositoryStage.Request request) { saveGitSelection(request); }
            public void diff(dev.tuink.project.git.RepositoryComparison.Request request) {
                openGitDiff(new GitPanel.Selection(request, repository.observation().generation()), Path.of(java.net.URI.create(request.location().workTree())));
            }
            public void modal(boolean open) { topMenu.close(); setModal(open ? UiModalState.gitDialog() : UiModalState.none()); }
            public void details(String id) {
                setModal(UiModalState.none()); uiSessionState.gitDialog = null;
                gitOperationCommand(TuinkCommand.GIT_OPERATION_DETAILS, new CommandInvocation(TuinkCommand.GIT_OPERATION_DETAILS.id(), java.util.Map.of("operation", id)));
            }
            public void stop(String id) { gitOperationCommand(TuinkCommand.GIT_OPERATION_STOP, new CommandInvocation(TuinkCommand.GIT_OPERATION_STOP.id(), java.util.Map.of("operation", id))); }
            public void warning(String message) { notice().warning(message); }
            public void error(String message) { notice().error(message); }
            public boolean dialogVisible(GitDialogs.State owner) {
                return modalState().isGitDialog() && uiSessionState.gitDialog == owner;
            }
            public void invalidate() { eventLoop.invalidate(); }
            public List<String> dirtyPaths(RepositorySnapshot.Location location) {
                return gitDirtyPaths(location).stream().sorted().map(uri->GitPath.display(Path.of(java.net.URI.create(uri)).toString())).toList();
            }
            public void saveForSwitch(RepositoryRefs.Change request,boolean copy) { saveBeforeGitSwitch(request,copy); }
            public void saveForWrite(dev.tuink.project.git.RepositoryWrite.Request request,boolean copy) { saveBeforeGitSwitch(request,copy); }
            public void refDetails(RepositoryRefs.Preview preview) { openGitTagDetails(preview); }
            public void commitDetails(RepositoryInspect.Details details,List<String> prefix){showGitInspection(GitDetailsTab.commit(details,prefix,EditorWindowController.this::copyGitText));}
            public void trees(RepositoryInspect.Trees trees){showGitInspection(new GitTreesTab(trees,EditorWindowController.this::copyGitText));}
            public void revision(RepositoryInspect.Version version){showGitInspection(new GitInspectedVersionTab(version,EditorWindowController.this::copyGitText));}
            public java.util.function.BooleanSupplier inspectionContext(){return gitHistoryIntent(null);}
        });
        this.gitNetwork=new GitNetworkWorkflow(repositoryService,uiSessionState,new GitNetworkWorkflow.Host(){
            public RepositorySnapshot repository(){return gitWorkflowSnapshot();}
            public boolean current(RepositorySnapshot.Location location){return gitWorkflowCurrent(location);}
            public boolean writeAvailable(){return gitWriteAvailable();}
            public void write(dev.tuink.project.git.RepositoryWrite.Request request){startGitWrite(request);}
            public void modal(boolean open){cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);topMenu.close();setModal(open?UiModalState.gitDialog():UiModalState.none());}
            public void invalidate(){eventLoop.invalidate();}
            public void warning(String message){notice().warning(message);}
            public void error(String message) { notice().error(message); }
            public boolean dialogVisible(GitDialogs.State owner) {
                return modalState().isGitDialog() && uiSessionState.gitDialog == owner;
            }
            public void remotes(dev.tuink.project.git.RepositoryNetwork.Catalog catalog){var tab=new GitRemotesTab(catalog,EditorWindowController.this::copyGitText);tab.onRemote(remote->gitNetwork.remote(dev.tuink.project.git.RepositoryNetwork.ConfigAction.EDIT));showGitInspection(tab);}
            public boolean dirty(dev.tuink.project.git.RepositoryNetwork.Plan plan){return !gitWriteDirtyPaths(plan).isEmpty();}
            public void resolveDirty(dev.tuink.project.git.RepositoryNetwork.Plan plan){gitWorkflow.confirm(plan);}
            public void openFolder(Path folder){EditorWindowController.this.openFolder(folder);focusDocument();}
            public String directory(){Path directory=directoryContext();return directory==null?null:directory.toUri().toString();}
            public String selectedRemote(){return sessionContext.activePresentation() instanceof GitRemotesTab tab&&tab.selectedRemote()!=null?tab.selectedRemote().name():null;}
        });
        gitNetwork.onStop(id->gitOperationCommand(TuinkCommand.GIT_OPERATION_STOP,new CommandInvocation(TuinkCommand.GIT_OPERATION_STOP.id(),java.util.Map.of("operation",id))));
        this.gitMerge=new GitMergeWorkflow(repositoryService,uiSessionState,new GitMergeWorkflow.Host(){
            public RepositorySnapshot repository(){return gitWorkflowSnapshot();}
            public boolean current(RepositorySnapshot.Location location){return gitWorkflowCurrent(location);}
            public boolean writeAvailable(){return gitWriteAvailable();}
            public Object intent(){return List.of(sessionContext.activePresentation().presentationId(),inputIntentRevision);}
            public boolean sameIntent(Object value){return value.equals(intent());}
            public dev.tuink.project.git.RepositoryMerge.Conflict selected(){return selectedMergeConflict();}
            public String savedFingerprint(dev.tuink.project.git.RepositoryMerge.Conflict conflict){return mergeSavedFingerprint(conflict);}
            public boolean dirty(dev.tuink.project.git.RepositoryMerge.Plan plan){return !gitWriteDirtyPaths(plan).isEmpty();}
            public void confirm(dev.tuink.project.git.RepositoryMerge.Plan plan){gitWorkflow.confirm(plan);}
            public void write(dev.tuink.project.git.RepositoryMerge.Plan plan){startGitWrite(plan);}
            public void commit(){gitWorkflow.commit();}
            public void show(GitTextTab tab){showMergeTab(tab);}
            public void open(dev.tuink.project.git.RepositoryMerge.Conflict conflict){openMergeResult(conflict);}
            public void observed(dev.tuink.project.git.RepositoryMerge.State state){observeMergeState(state);}
            public void stop(String id){gitOperationCommand(TuinkCommand.GIT_OPERATION_STOP,new CommandInvocation(TuinkCommand.GIT_OPERATION_STOP.id(),java.util.Map.of("operation",id)));}
            public void details(String id){setModal(UiModalState.none());uiSessionState.gitDialog=null;gitOperationCommand(TuinkCommand.GIT_OPERATION_DETAILS,new CommandInvocation(TuinkCommand.GIT_OPERATION_DETAILS.id(),java.util.Map.of("operation",id)));}
            public void modal(boolean open){cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);topMenu.close();setModal(open?UiModalState.gitDialog():UiModalState.none());}
            public void warning(String text){notice().warning(text==null?"Git operation is unavailable":text);}
            public void error(String message) { notice().error(message); }
            public boolean dialogVisible(GitDialogs.State owner) {
                return modalState().isGitDialog() && uiSessionState.gitDialog == owner;
            }
            public void invalidate(){eventLoop.invalidate();}
            public java.util.function.Consumer<String> copy(){return EditorWindowController.this::copyGitText;}
        });
        this.gitRewrite=new GitRewriteWorkflow(repositoryService,uiSessionState,new GitRewriteWorkflow.Host(){
            public RepositorySnapshot repository(){return gitWorkflowSnapshot();}
            public boolean current(RepositorySnapshot.Location location){return stashContextCurrent(location);}
            public boolean writeAvailable(){return gitWriteAvailable();}
            public Object intent(){return List.of(sessionContext.activePresentation().presentationId(),inputIntentRevision);}
            public boolean sameIntent(Object value){return value.equals(intent());}
            public boolean dirty(dev.tuink.project.git.RepositoryRewrite.Plan plan){return !gitWriteDirtyPaths(plan).isEmpty();}
            public void confirm(dev.tuink.project.git.RepositoryRewrite.Plan plan){gitWorkflow.confirm(plan);}
            public void write(dev.tuink.project.git.RepositoryRewrite.Plan plan){startGitWrite(plan);}
            public void observed(dev.tuink.project.git.RepositoryMerge.State state){observeMergeState(state);}
            public void modal(boolean open){cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);topMenu.close();setModal(open?UiModalState.gitDialog():UiModalState.none());}
            public void stop(String id){gitOperationCommand(TuinkCommand.GIT_OPERATION_STOP,new CommandInvocation(TuinkCommand.GIT_OPERATION_STOP.id(),java.util.Map.of("operation",id)));}
            public void details(String id){setModal(UiModalState.none());uiSessionState.gitDialog=null;gitOperationCommand(TuinkCommand.GIT_OPERATION_DETAILS,new CommandInvocation(TuinkCommand.GIT_OPERATION_DETAILS.id(),java.util.Map.of("operation",id)));}
            public void warning(String text){notice().warning(text==null?"History replay is unavailable":text);}
            public void error(String message) { notice().error(message); }
            public boolean dialogVisible(GitDialogs.State owner) {
                return modalState().isGitDialog() && uiSessionState.gitDialog == owner;
            }
            public void invalidate(){eventLoop.invalidate();}
        });
        var localGitHost=new GitLocalToolsWorkflow.Host(){
            public RepositorySnapshot repository(){return gitWorkflowSnapshot();}
            public boolean current(RepositorySnapshot.Location location){return stashContextCurrent(location);}
            public boolean writeAvailable(){return gitWriteAvailable();}
            public Object intent(){return List.of(sessionContext.activePresentation().presentationId(),inputIntentRevision);}
            public boolean sameIntent(Object value){return value.equals(intent());}
            public void modal(boolean open){cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);topMenu.close();setModal(open?UiModalState.gitDialog():UiModalState.none());}
            public void show(GitTextTab tab){showGitInspection(tab);}
            public void confirm(dev.tuink.project.git.RepositoryWrite.Request plan){gitWorkflow.confirm(plan);}
            public void write(dev.tuink.project.git.RepositoryWrite.Request plan){startGitWrite(plan);}
            public boolean dirty(RepositoryLocal.Request plan){return plan.changesFiles()&&!gitWriteDirtyPaths(plan).isEmpty();}
            public String guard(RepositoryLocal.Request plan){return localGitGuard(plan);}
            public void openFolder(Path path){EditorWindowController.this.openFolder(path);}
            public void editIgnore(RepositoryIgnore.Rule rule){openIgnoreRule(rule);}
            public void conflicts(){gitMerge.details(true);}
            public void stop(String id){gitOperationCommand(TuinkCommand.GIT_OPERATION_STOP,new CommandInvocation(TuinkCommand.GIT_OPERATION_STOP.id(),java.util.Map.of("operation",id)));}
            public void details(String id){setModal(UiModalState.none());uiSessionState.gitDialog=null;gitOperationCommand(TuinkCommand.GIT_OPERATION_DETAILS,new CommandInvocation(TuinkCommand.GIT_OPERATION_DETAILS.id(),java.util.Map.of("operation",id)));}
            public void warning(String text){notice().warning(text==null?"Local Git tool is unavailable":text);}
            public void error(String message) { notice().error(message); }
            public boolean dialogVisible(GitDialogs.State owner) {
                return modalState().isGitDialog() && uiSessionState.gitDialog == owner;
            }
            public void invalidate(){eventLoop.invalidate();}
            public java.util.function.Consumer<String> copy(){return EditorWindowController.this::copyGitText;}
        };
        this.gitLocalTools=new GitLocalToolsWorkflow(repositoryService,uiSessionState,localGitHost);
        this.gitAdvanced=new GitAdvancedWorkflow(repositoryService,uiSessionState,localGitHost);
        this.gitRecovery=new GitRecoveryWorkflow(repositoryService,uiSessionState,new GitRecoveryWorkflow.Host(){
            public RepositorySnapshot repository(){return gitWorkflowSnapshot();}
            public boolean current(RepositorySnapshot.Location location){return stashContextCurrent(location);}
            public boolean writeAvailable(){return gitWriteAvailable();}
            public Object intent(){return List.of(sessionContext.activePresentation().presentationId(),inputIntentRevision);}
            public boolean sameIntent(Object value){return value.equals(intent());}
            public boolean dirty(dev.tuink.project.git.RepositoryRecovery.Plan plan){return plan.changesFiles()&&!gitWriteDirtyPaths(plan).isEmpty();}
            public void confirm(dev.tuink.project.git.RepositoryRecovery.Plan plan){gitWorkflow.confirm(plan);}
            public void write(dev.tuink.project.git.RepositoryRecovery.Plan plan){startGitWrite(plan);}
            public void show(GitTextTab tab){showGitInspection(tab);}
            public void updated(GitReflogTab tab,dev.tuink.project.git.RepositoryRecovery.Catalog catalog){cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);tab.adopt(catalog);repository.refresh();fileHistoryRepository.refresh();eventLoop.invalidate();}
            public void view(RepositoryRefs.Target target){gitWorkflow.details(target);}
            public void modal(boolean open){cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);topMenu.close();setModal(open?UiModalState.gitDialog():UiModalState.none());}
            public void stop(String id){gitOperationCommand(TuinkCommand.GIT_OPERATION_STOP,new CommandInvocation(TuinkCommand.GIT_OPERATION_STOP.id(),java.util.Map.of("operation",id)));}
            public void details(String id){setModal(UiModalState.none());uiSessionState.gitDialog=null;gitOperationCommand(TuinkCommand.GIT_OPERATION_DETAILS,new CommandInvocation(TuinkCommand.GIT_OPERATION_DETAILS.id(),java.util.Map.of("operation",id)));}
            public void warning(String text){notice().warning(text==null?"History recovery is unavailable":text);}
            public void error(String message) { notice().error(message); }
            public boolean dialogVisible(GitDialogs.State owner) {
                return modalState().isGitDialog() && uiSessionState.gitDialog == owner;
            }
            public void invalidate(){eventLoop.invalidate();}
            public java.util.function.Consumer<String> copy(){return EditorWindowController.this::copyGitText;}
        });
        this.gitStash=new GitStashWorkflow(repositoryService,uiSessionState,new GitStashWorkflow.Host(){
            public RepositorySnapshot repository(){return gitWorkflowSnapshot();}
            public RepositorySnapshot paletteRepository(){return repository.observation().result() instanceof RepositoryService.Ready ready?ready.snapshot():null;}
            public boolean current(RepositorySnapshot.Location location){return stashContextCurrent(location);}
            public boolean writeAvailable(){return gitWriteAvailable();}
            public Object intent(){return List.of(sessionContext.activePresentation().presentationId(),inputIntentRevision);}
            public boolean sameIntent(Object value){return value.equals(intent());}
            public GitStashWorkflow.Selected selected(){return selectedStash();}
            public GitPath selectedFile(){return selectedStashFile();}
            public List<GitPath> dirtyPaths(RepositorySnapshot.Location location){
                var root=Path.of(java.net.URI.create(location.workTree()));
                return gitDirtyPaths(location).stream().map(java.net.URI::create).map(Path::of)
                    .map(p->GitPaths.relative(root,p)).toList();
            }
            public boolean dirty(dev.tuink.project.git.RepositoryStash.Plan plan){return !gitWriteDirtyPaths(plan).isEmpty();}
            public void confirm(dev.tuink.project.git.RepositoryStash.Plan plan){gitWorkflow.confirm(plan);}
            public void write(dev.tuink.project.git.RepositoryStash.Plan plan){startGitWrite(plan);}
            public void observed(dev.tuink.project.git.RepositoryStash.Catalog catalog){
                if(catalog==null)uiSessionState.sidebar.git.adoptStashes(null);
                else if(repository.observation().result() instanceof RepositoryService.Ready ready&&ready.snapshot().location().equals(catalog.snapshot().location()))
                    uiSessionState.sidebar.git.adoptStashes(catalog);
            }
            public void show(GitTextTab tab){showGitInspection(tab);}
            public void modal(boolean open){cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);topMenu.close();setModal(open?UiModalState.gitDialog():UiModalState.none());}
            public void stop(String id){gitOperationCommand(TuinkCommand.GIT_OPERATION_STOP,new CommandInvocation(TuinkCommand.GIT_OPERATION_STOP.id(),java.util.Map.of("operation",id)));}
            public void details(String id){setModal(UiModalState.none());uiSessionState.gitDialog=null;gitOperationCommand(TuinkCommand.GIT_OPERATION_DETAILS,new CommandInvocation(TuinkCommand.GIT_OPERATION_DETAILS.id(),java.util.Map.of("operation",id)));}
            public void warning(String text){notice().warning(text==null?"Stash is unavailable":text);}
            public void error(String message) { notice().error(message); }
            public boolean dialogVisible(GitDialogs.State owner) {
                return modalState().isGitDialog() && uiSessionState.gitDialog == owner;
            }
            public void invalidate(){eventLoop.invalidate();}
            public java.util.function.Consumer<String> copy(){return EditorWindowController.this::copyGitText;}
        });
        this.gitSelection = new GitSelectionActions(repositoryService, eventLoop::invalidate, message -> {
            notice().warning(message);
            repository.refresh();
            fileHistoryRepository.refresh();
            eventLoop.invalidate();
        });
        this.historyComparisons = new HistoryComparisonCoordinator(eventLoop::invalidate);
        this.gitHistoryVersions = new GitFileHistorySource(repositoryService);
        uiSessionState.sidebar.history.gitVersions(entry -> gitHistoryVersions.version(entry,
            fileHistorySubject() == null ? dev.tuink.editor.storage.DocumentOpenMode.DETECT : fileHistorySubject().reopenMode()));
        uiSessionState.sidebar.history.onOpen(this::openHistoryVersion);
        uiSessionState.sidebar.history.onCompare(this::compareFileHistoryVersions);
        uiSessionState.sidebar.git.onOpen(this::openGitDiff);
        uiSessionState.sidebar.git.onStash(gitStash::open);
        uiSessionState.sidebar.git.onIndex(selected -> {
            var request = selected.request();
            gitWorkflow.prepareFile(request, () -> sameGitContext(repository.observation(), request, selected.generation())
                && modalState().isNone() && uiSessionState.sidebar.git.selection() != null
                && request.equals(uiSessionState.sidebar.git.selection().request()));
        });
        uiSessionState.sidebar.git.onUnsaved(this::activateGitUnsaved);
        uiSessionState.sidebar.branches.onCompare(this::compareGitBranches);
        uiSessionState.sidebar.branches.onOpen(this::openGitBranchFile);
        uiSessionState.sidebar.branches.onCommit(this::openGitTreeCommit);
        this.notes = new NotesWorkbench(uiSessionState, documentIo, pagedText, new NotesWorkbench.Host() {
            public List<TuiDocumentSession> sources() { return tabs.stream().filter(tab -> tab.uiState().log == null
                && tab.uiState().partialView == null).map(TerminalEditorApp.EditorTab::documentSession).toList(); }
            public TuiDocumentSession activeSource() {
                int index = activeEditingIndex(); var source = index < 0 ? null : tabs.get(index).documentSession();
                return source != null && owns(source) ? source : null;
            }
            public Path activePath() {
                var subject = currentDocumentSubject();
                return subject == null ? currentPresentationPath() : JvmDocumentStorage.boundPhysicalPath(subject.binding());
            }
            public boolean owns(TuiDocumentSession source) {
                var tab = disposed ? null : sessionContext.source(source.viewId());
                return tab != null && tab.documentSession() == source && tab.uiState().log == null && tab.uiState().partialView == null
                    && (openingUi == null || !source.viewId().equals(openingUi.createdView));
            }
            public void open(NotesWorkbench.OpenRequest request) { openNotesSource(request); }
            public void openSearch(SearchResultOpenRequest request, NotesWorkbench.OpenRequest sourceFallback) { openSearchResult(request); }
            public void revokeSearchNavigation() { clearSearchResultIntents(); }
            public void modal(boolean visible) {
                if (visible) { topMenu.close(); setModal(UiModalState.notesDialog()); }
                else if (modalState().isNotesDialog()) setModal(UiModalState.none());
            }
            public void focus(TuiDocumentSession source) {
                if (owns(source)) {
                    var tab = sessionContext.source(source.viewId());
                    tab.viewportController().onEditorTextInteraction();
                    activateTab(sessionContext.indexOf(source.viewId())); focusDocument();
                }
            }
            public void notice(String text, boolean error) { if (!disposed) { if (error) EditorWindowController.this.notice().error(text); else EditorWindowController.this.notice().info(text); } }
            public List<ExplorerFileController.Binding> bindings() { return fileOperationBindings(); }
            public void fileReceipt(ExplorerFileController.Outcome outcome) { acceptFileOperation(outcome, false); }
            public void invalidate() { eventLoop.invalidate(); }
        }, new NotesCatalogController(eventLoop::invalidate),
            new NotesSearchController(uiSessionState.searchPreferences.maximumMatches(), eventLoop::invalidate, searchWorker));
        this.notesSave = new NotesSavePolicy(source -> uiSessionState.sidebar.notesMode()
            && notes.catalog.contains(JvmDocumentStorage.boundPhysicalPath(source.document().binding())),
            source -> JvmDocumentStorage.boundPhysicalPath(source.document().binding()), message -> notice().warning(message));
        this.snapshotSaves = new SnapshotSaveController(host, sessionContext, documentIo,
            eventLoop::invalidate, this::snapshotSaveCompleted, this::gitAutoStage);
        this.formatWorkflow = new DocumentFormatWorkflow(documentIo);
        TabUiState initial = sessionContext.active().uiState();
        initial.searchQueryInput = resources.searchQueryInput();
        initial.searchReplaceInput = resources.searchReplaceInput();
        initial.saveAsInput = resources.saveAsInput();
        initial.searchUi = resources.initialSearchUi();
        initial.notification = resources.notification();
        initial.openFileTree = resources.openFileTree();
        UiModalState initialModal = settingsSession.hasUnsupportedSettings()
            ? UiModalState.settingsConfirm() : resources.initialModalState();
        if (globalModal(initialModal)) globalUi.notification = resources.notification();
        setModal(initialModal);
        if (uiSessionState.project.root() != null) notes.openProject(uiSessionState.project.root());
        host.bindTabUi(this::focusUi);
        refreshMarkdownHighlighters();
        checkCurrentResourcePresence();
        applyMarkdownOpenPolicy(sessionContext.active(), true);
        if (!settingsSession.canSavePreferences() && notice().message == null
                && !resources.notification().isError()) {
            notice().persistentWarning(settingsSession.saveUnavailableWarning());
        }
    }

    record Resources(
        CommandRouter commandRouter,
        EditorView editorView,
        TuiEventLoop<TuiInputEvent> eventLoop,
        UiModalState initialModalState,
        SearchController.SearchUiOptions initialSearchUi,
        TerminalEditorApp.NotificationState notification,
        Explorer openFileTree,
        TerminalEditorApp.RecoveryAutosaveManager recoveryAutosave,
        TerminalEditorApp.RenderFrameController renderFrameController,
        RenderRasterizer renderer,
        TextField saveAsInput,
        SaveAsSuggestionStore saveAsSuggestions,
        ScreenPresenter screenPresenter,
        TextField searchQueryInput,
        TextField searchReplaceInput,
        TerminalEditorApp.SessionContext sessionContext,
        List<RecoveryStore.PendingSnapshot> startupRecoveryEntries,
        TerminalAccess terminal,
        TopMenuController topMenu,
        UiSessionState uiSessionState,
        AppSettingsSession settingsSession,
        DocumentIoController documentIo
    ) {}

    record TerminalAccess(IntSupplier widthSource, IntSupplier heightSource,
                          Consumer<Boolean> mouseTracking, java.util.function.BooleanSupplier mouseAvailableSource) {
        int width() { return widthSource.getAsInt(); }
        int height() { return heightSource.getAsInt(); }
        void setMouseTracking(boolean enabled) { mouseTracking.accept(enabled); }
        boolean mouseAvailable() { return mouseAvailableSource.getAsBoolean(); }
    }

    private int activeTabIndex;
    private TextModel model;
    private EditorState state;
    private EditorEngine engine;
    private RenderPlanBuilder renderPlanBuilder;
    private ViewportController viewportController;
    private EditorViewNavigation navigation;

    private RenderPlan plan;
    private SearchBarView.Placement searchBarPlacement;
    private ConfirmBarView.Placement confirmBarPlacement;
    private SaveAsBarView.Placement saveAsBarPlacement;
    private FrameComposition.Layers windowLayers;
    private static final Rect NO_BLOCKING_BOUNDS = new Rect(0, 0, 0, 0);
    private int contentTopRow = 1;
    private int contentRows;
    private int contentCols;
    private int contentLeft;
    private int editorPointerRows;
    private final WindowChrome.TabStrip tabStrip = new WindowChrome.TabStrip();
    private TabBarView.Placement tabBarPlacement;
    private TopMenuView.Placement topMenuPlacement;
    private FileTreeView.Placement openFileTreePlacement;
    private OpenFileDialogView.Placement openFileDialogPlacement;
    private TerminalEditorApp.HelpOverlayPlacement helpOverlayPlacement;
    private DocumentFormatDialogView.Placement formatPlacement;
    private dev.tuiframe.widget.NoticeBanner.Placement deletedNoticePlacement;
    private dev.tuiframe.widget.NoticeBanner.Placement externalNoticePlacement;
    private DocumentStatusBarView.Placement statusBarPlacement;

    private int rows;
    private int cols;
    private boolean saveAsMode;
    private boolean saveOverwriteConfirmMode;
    private boolean recoveryConfirmMode;
    private boolean quitConfirmMode;
    private boolean closeTabConfirmMode;
    private boolean helpHintsMode;
    private boolean helpLicensesMode;
    private boolean helpAuthorMode;
    private Path pendingOverwritePath;
    private int pendingCloseTabIndex;
    private boolean confirmMode;
    private long syntaxRetryAtNanos = Long.MIN_VALUE;

    private final TabUiState globalUi = new TabUiState();
    private UiModalState windowModal = UiModalState.none();
    private record SaveUiAttempt(SaveWorkflow.SaveRequest request, UiRecipient recipient, long noticeRevision,
                                 GitAutoStage autoStage) {}
    private SaveUiAttempt pendingSaveUi;
    private final java.util.Set<TabUiState> knownUiStates = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    private TabUiState ui() { return sessionContext.activePresentation().uiState(); }

    private TabUiState focusUi() {
        return !windowModal.isNone() ? globalUi : ui();
    }

    private UiModalState modalState() {
        return !windowModal.isNone() ? windowModal : ui().modalState;
    }

    private static boolean globalModal(UiModalState modal) {
        return modal.isQuitConfirm() || modal.isRecoveryConfirm() || modal.isSettingsConfirm() || modal.isExplorerFiles()
            || modal.isProjectSearchSettings() || modal.isNotesDialog() || modal.isGitDialog();
    }

    private void setModal(UiModalState modal) {
        Objects.requireNonNull(modal, "modal");
        if (!modal.isNone()) ui().searchModes.dismissPopup();
        if (!modalState().equals(modal) && pointerCapture.active())
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        if (modal.isNone() && !windowModal.isNone()) {
            var message = globalUi.notification;
            if (message != null && message.message != null) {
                var replacement = host.new NotificationState();
                sessionContext.activePresentation().uiState().notification = message;
                globalUi.notification = replacement;
            }
            clearWindowModal();
            return;
        }
        if (globalModal(modal)) {
            windowModal = modal;
        } else {
            clearWindowModal();
            ui().modalState = modal;
        }
    }

    private void clearWindowModal() {
        if (windowModal.isNone()) return;
        globalUi.confirmFocusManager.activeScopeId().ifPresent(globalUi.confirmFocusManager::deactivate);
        globalUi.confirmPromptState = null;
        globalUi.confirmScopeId = null;
        globalUi.blockingFocusOwner = null;
        globalUi.blockingContentFocused = false;
        windowModal = UiModalState.none();
    }

    private TerminalEditorApp.NotificationState notice() {
        TabUiState owner = focusUi();
        if (owner.notification == null) owner.notification = host.new NotificationState();
        return owner.notification;
    }

    TerminalEditorApp.NotificationState notificationState() { return notice(); }

    private Explorer openFileTree() {
        if (ui().openFileTree == null) {
            Path file = currentPresentationPath();
            ui().openFileTree = new Explorer(FilePickerOpenWorkflow.initialRoot(file), true, true);
        }
        return ui().openFileTree;
    }

    private UiRecipient currentRecipient() {
        return windowModal.isNone() ? UiRecipient.presentation(sessionContext.activePresentation(),
            ui().modalState.saveContinuation() == SaveContinuation.QUIT ? UiRecipient.Flow.WINDOW : UiRecipient.Flow.LOCAL)
            : UiRecipient.window(globalUi, windowModal.targetViewId() == null ? activeEditingView() : windowModal.targetViewId());
    }

    private UiRecipient saveRecipient(ViewId view, UiRecipient.Flow flow) {
        if (view == null) return null;
        if (flow == UiRecipient.Flow.LOCAL) {
            PresentationId id = savePresentationOwners.get(view);
            if (id != null && sessionContext.presentation(id) instanceof PreviewTab preview
                && preview.source() instanceof PreviewTab.LiveSource live && live.viewId().equals(view))
                return UiRecipient.presentation(preview, flow);
        }
        var source = sessionContext.source(view);
        return source == null ? null : UiRecipient.presentation(source, flow);
    }

    private boolean current(UiRecipient recipient) {
        return recipient != null && recipient.current(sessionContext, globalUi);
    }

    private boolean background(UiRecipient recipient) {
        return recipient.flow() == UiRecipient.Flow.LOCAL && recipient.scope() == UiRecipient.Scope.PRESENTATION
            && !recipient.presentationId().equals(sessionContext.activePresentation().presentationId());
    }

    private UiModalState modalState(UiRecipient recipient) {
        return recipient.scope() == UiRecipient.Scope.WINDOW ? windowModal : recipient.state().modalState;
    }

    private TerminalEditorApp.NotificationState notice(UiRecipient recipient) {
        if (recipient.state().notification == null) recipient.state().notification = host.new NotificationState();
        return recipient.state().notification;
    }

    private void setModal(UiRecipient recipient, UiModalState modal) {
        if (!current(recipient)) return;
        if ((recipient.flow() == UiRecipient.Flow.WINDOW || !background(recipient))
            && !modalState().equals(modal) && pointerCapture.active())
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        if (globalModal(modal)) {
            if (recipient.flow() == UiRecipient.Flow.WINDOW || !background(recipient)) windowModal = modal;
        } else {
            if (recipient.flow() == UiRecipient.Flow.WINDOW) {
                if (modal.isNone() && !windowModal.isNone()) handOffWindowNotice(recipient);
                clearWindowModal();
            }
            recipient.state().modalState = modal;
        }
    }

    /** Dismissing a global question may reveal its subject's retained notice. */
    private void handOffWindowNotice(UiRecipient recipient) {
        UiRecipient destination = recipient.scope() == UiRecipient.Scope.PRESENTATION ? recipient
            : saveRecipient(recipient.viewId(), UiRecipient.Flow.WINDOW);
        if (!current(destination) || globalUi.notification == null || globalUi.notification.message == null) return;
        destination.state().notification = globalUi.notification;
        globalUi.notification = host.new NotificationState();
    }

    private int viewIndex(UiRecipient recipient) {
        return recipient.viewId() == null ? -1 : sessionContext.indexOf(recipient.viewId());
    }

    private Explorer openFileTree(UiRecipient recipient) {
        TabUiState owner = recipient.state();
        if (owner.openFileTree == null) {
            WindowTab tab = sessionContext.presentation(recipient.presentationId());
            var subject = documentSubject(tab);
            Path path = tab instanceof TerminalEditorApp.EditorTab source ? JvmDocumentStorage.pathOf(source.state().getCurrentResource())
                : subject == null ? null : JvmDocumentStorage.pathOf(subject.binding().resource());
            owner.openFileTree = new Explorer(FilePickerOpenWorkflow.initialRoot(path), true, true);
        }
        return owner.openFileTree;
    }

    private void synchronizeUiLifetime() {
        var live = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<TabUiState, Boolean>());
        for (var tab : sessionContext.presentations()) live.add(tab.uiState());
        var removed = knownUiStates.iterator();
        boolean retired = false;
        while (removed.hasNext()) {
            TabUiState previous = removed.next();
            if (!live.contains(previous)) { previous.close(); removed.remove(); retired = true; }
        }
        if (retired && !disposed) { searchNavigation.cancel(); searchNavigation.dispose(searchNavigator::clear); }
        knownUiStates.addAll(live);
        savePresentationOwners.entrySet().removeIf(entry -> !(sessionContext.presentation(entry.getValue()) instanceof PreviewTab preview)
            || !(preview.source() instanceof PreviewTab.LiveSource source) || !source.viewId().equals(entry.getKey()));
    }

    private void activateTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        ViewId view = tabs.get(index).documentSession().viewId();
        boolean restored = sessionContext.showSource(view);
        int presentation = sessionContext.presentationIndex(view);
        if (restored && presentation == sessionContext.activePresentationIndex()) {
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            cancelDocumentPointerInteraction(); invalidatePresentationUi();
        } else activatePresentation(presentation);
    }

    private void activatePresentation(int index) {
        if (index < 0 || index >= sessionContext.presentations().size()
            || index == sessionContext.activePresentationIndex()) return;
        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        cancelDocumentPointerInteraction();
        WindowTab previous = sessionContext.activePresentation();
        if (previous instanceof PreviewTab) previous.uiState().preview.suspend();
        sessionContext.activatePresentation(index);
        invalidatePresentationUi();
    }

    private void invalidatePresentationUi() {
        checkCurrentResourcePresence();
        searchBarPlacement = null;
        saveAsBarPlacement = null;
        confirmBarPlacement = null;
        openFileDialogPlacement = null;
        openFileTreePlacement = null;
        helpOverlayPlacement = null;
        formatPlacement = null;
        statusBarPlacement = null;
        topMenu.close();
        eventLoop.invalidate();
    }

    private Path currentPresentationPath() {
        WindowTab current = sessionContext.activePresentation();
        if (current instanceof TerminalEditorApp.EditorTab editor)
            return JvmDocumentStorage.pathOf(editor.uiState().log != null ? editor.uiState().log.resource : editor.state().getCurrentResource());
        var subject = documentSubject(current);
        return subject == null ? current.captionPath() : JvmDocumentStorage.pathOf(subject.binding().resource());
    }

    private void checkCurrentResourcePresence() {
        if (logActive()) return;
        var subject = currentDocumentSubject();
        if (subject == null || logSubject(subject)) return;
        resourcePresence.schedule(subject);
        externalFiles.schedule(subject);
    }

    private dev.tuink.editor.session.document.DocumentSaveSubject currentDocumentSubject() {
        return documentSubject(sessionContext.activePresentation());
    }

    private dev.tuink.editor.session.document.DocumentSaveSubject documentSubject(WindowTab presentation) {
        if (presentation instanceof FileHistoryDiffTab diff) for (var candidate : sessionContext.presentations()) {
            if (candidate instanceof DocumentPresentation document) {
                var subject = document.documentSubject(sessionContext);
                if (subject != null && subject.documentId().equals(diff.historyDocument)) {
                    Path bound = JvmDocumentStorage.boundPhysicalPath(subject.binding());
                    if (diff.captionPath() == null || bound == null || diff.captionPath().equals(bound)) return subject;
                }
            }
        }
        return presentation instanceof DocumentPresentation document ? document.documentSubject(sessionContext) : null;
    }

    private void collectResourcePresence() {
        for (var observed : resourcePresence.poll()) {
            if (logSubject(observed.subject())) continue;
            if (observed.presence() != ResourcePresenceObserver.Presence.MISSING) continue;
            var live = fileOperationBindings().stream().filter(binding -> binding.subject() == observed.subject()
                && binding.expected().equals(observed.expected())).findFirst();
            if (live.isEmpty() || !observed.subject().relocateResource(observed.expected(),
                dev.tuink.editor.storage.ResourceBinding.unbound())) continue;
            host.deletedNotices.show(observed.subject().documentId(), observed.path(), "File deleted or moved");
            host.externalNotices.clear(observed.subject().documentId());
            refreshRelocatedPresentations(List.of(live.get()));
            eventLoop.invalidate();
        }
    }

    private boolean liveSubject(dev.tuink.editor.session.document.DocumentSaveSubject subject) {
        return fileOperationBindings().stream().anyMatch(binding -> binding.subject() == subject);
    }

    private void collectExternalFiles() {
        for (var observation : externalFiles.poll()) {
            if (logSubject(observation.subject())) continue;
            if (!liveSubject(observation.subject()) || !observation.expected().equals(observation.subject().binding())) continue;
            switch (observation.kind()) {
                case CHANGED -> {
                    if (host.externalNotices.show(observation)) eventLoop.invalidate();
                    if (!gitChangingFiles && observation.loaded() != null && observation.generation() == ExternalChangeController.generation(observation.subject())
                        && autoReloadAllowed(observation.subject())) {
                        externalChanges.start(observation.subject(), host.externalNotices.notice(observation.subject().documentId()), true);
                    }
                }
                case UNCHANGED -> { /* A warning is resolved only by a successful reload or explicit save. */ }
                case MISSING -> detachMissingExternal(observation.subject(), observation.expected(), observation.path());
                case DENIED, UNKNOWN -> { }
            }
        }
    }

    private void synchronizeExternalNotice() {
        var subject = currentDocumentSubject();
        if (subject == null) return;
        var notice = host.externalNotices.notice(subject.documentId());
        if (notice == null) return;
        if (notice.subject() != subject) {
            host.externalNotices.show(new ExternalFileObserver.Observation(subject, subject.binding(),
                ExternalChangeController.generation(subject), notice.path(), subject.reopenMode(),
                ExternalFileObserver.Kind.CHANGED, notice.loaded(), notice.observation().version(), notice.observation().failure()));
        }
    }

    private void detachMissingExternal(dev.tuink.editor.session.document.DocumentSaveSubject subject,
        dev.tuink.editor.storage.ResourceBinding expected, Path path) {
        if (!liveSubject(subject) || subject.io().busy()
            || !subject.relocateResource(expected, dev.tuink.editor.storage.ResourceBinding.unbound())) return;
        host.externalNotices.clear(subject.documentId());
        host.deletedNotices.show(subject.documentId(), path, "File deleted or moved");
        refreshRelocatedPresentations(List.of(new ExplorerFileController.Binding(subject, expected)));
        eventLoop.invalidate();
    }

    private void externalStatus(dev.tuink.editor.session.document.DocumentSaveSubject subject, String message, boolean error) {
        WindowTab selected = sessionContext.activePresentation();
        WindowTab owner = subject.documentId().equals(TerminalEditorApp.documentId(selected)) ? selected
            : sessionContext.presentations().stream()
                .filter(tab -> subject.documentId().equals(TerminalEditorApp.documentId(tab))).findFirst().orElse(null);
        if (owner == null) return;
        var recipient = UiRecipient.presentation(owner, UiRecipient.Flow.LOCAL);
        if (error) notice(recipient).error(message);
        else notice(recipient).info(message);
        eventLoop.invalidate();
    }

    private boolean autoReloadAllowed(dev.tuink.editor.session.document.DocumentSaveSubject subject) {
        return uiSessionState.autoReloadUnmodifiedFilesSetting && !subject.unsavedExternalChanges()
            && (!(subject instanceof dev.tuink.editor.session.document.FrozenDocumentSession frozen) || !frozen.hasLocalEdits());
    }

    private void requestExternalReload() {
        var subject = currentDocumentSubject();
        if (subject == null) return;
        var notice = host.externalNotices.notice(subject.documentId());
        if (notice != null && !notice.expected().equals(subject.binding())) notice = null;
        topMenu.close();
        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        if (!externalChanges.start(subject, notice, false))
            externalStatus(subject, "Wait for file operations to finish before updating from disk", false);
    }

    private void acceptExternalChange(ExternalChangeController.Outcome outcome) {
        var attempt = outcome.attempt();
        var subject = attempt.subject();
        if (disposed || !liveSubject(subject) || !subject.binding().equals(attempt.expected())) return;
        if (attempt.automatic() && !autoReloadAllowed(subject)) return;
        if (ExternalChangeController.generation(subject) != attempt.generation()) {
            if (!attempt.automatic()) externalStatus(subject, "The document changed while checking the file; choose Update from disk again", false);
            return;
        }
        var shown = attempt.notice();
        if (shown != null && host.externalNotices.scopeId(subject.documentId()) != shown.scopeId()) return;
        var result = outcome.result();
        if (outcome.failure() != null || result == null) {
            externalStatus(subject, "Cannot read the external file; current text was kept", true);
            return;
        }
        if (result.kind() == ExternalFileObserver.Kind.MISSING) {
            detachMissingExternal(subject, attempt.expected(), attempt.path());
            return;
        }
        if (result.loaded() == null) {
            externalStatus(subject, "Cannot read the external version; current text and history were kept"
                + (result.failure() == null ? "" : ": " + result.failure()), true);
            return;
        }
        if(result.kind()==ExternalFileObserver.Kind.UNCHANGED&&!subject.unsavedExternalChanges()
                &&(!(subject instanceof dev.tuink.editor.session.document.FrozenDocumentSession frozen)||!frozen.hasLocalEdits())) {
            host.externalNotices.clear(subject.documentId());return;
        }
        if (!attempt.automatic() && shown != null && !Objects.equals(shown.observation().version(), result.version())) {
            host.externalNotices.show(new ExternalFileObserver.Observation(subject, subject.binding(),
                ExternalChangeController.generation(subject), attempt.path(), subject.reopenMode(),
                ExternalFileObserver.Kind.CHANGED, result.loaded(), result.version(), result.failure()));
            externalStatus(subject, "The file changed again; choose Update from disk for the new version", false);
            return;
        }
        try {
            boolean accepted = subject instanceof dev.tuink.editor.session.document.FrozenDocumentSession frozen
                ? outcome.frozenComparison() != null && frozen.acceptExternal(attempt.frozen(), outcome.frozenComparison(), true)
                : subject instanceof dev.tuink.editor.session.document.EditorDocumentSession live
                    && outcome.liveComparison() != null && live.acceptExternal(attempt.live(), outcome.liveComparison(), true);
            if (!accepted) {
                externalStatus(subject, "The document is no longer available for this external update", false);
                return;
            }
        } catch (dev.tuink.core.DocumentEditLimitException exhausted) {
            externalStatus(subject, "Not enough memory to accept the external version; current text and history were kept", true);
            return;
        }
        host.externalNotices.clear(subject.documentId());
        refreshExternalPresentations(subject);
        if (!attempt.automatic()) for (var tab : tabs)
            if (tab.documentSession().document() == subject) tab.viewportController().onEditorTextInteraction();
        externalStatus(subject, attempt.automatic() ? "Automatically updated from disk"
            : "Updated from disk; Undo restores the previous text", false);
        eventLoop.invalidate();
    }

    private void refreshExternalPresentations(dev.tuink.editor.session.document.DocumentSaveSubject subject) {
        refreshRelocatedPresentations(List.of(new ExplorerFileController.Binding(subject, subject.binding())));
        for (WindowTab tab : sessionContext.presentations()) {
            if (tab instanceof PreviewTab preview && TerminalEditorApp.documentId(tab).equals(subject.documentId()))
                preview.uiState().preview.adoptExternalSource(previewSource(preview), preview.generation());
        }
    }

    private FrozenDocumentSource previewSource(PreviewTab preview) {
        if (preview.source() instanceof PreviewTab.ClosedSnapshot frozen) return frozen.source();
        PreviewTab.LiveSource live = (PreviewTab.LiveSource) preview.source();
        var source = sessionContext.source(live.viewId());
        if (source == null) throw new IllegalStateException("Live preview has no registered source");
        return source.documentSession().document().freezeSource();
    }

    private void switchMarkdownPresentation() {
        WindowTab current = sessionContext.activePresentation();
        var reveal = presentationCommands(current).revealSource();
        if (reveal != null) {
            presentationCommandTarget().revealSource(sessionContext, globalUi);
            return;
        }
        if (!(current instanceof TerminalEditorApp.EditorTab editor)) return;
        var resultTarget = sourceResultTarget(editor);
        PreviewTab preview = replaceMarkdownTab(editor) ? ensureReplacingPreview(editor) : ensureMarkdownPreview(editor);
        if (preview != null) {
            var input = editor.documentSession().document().snapshot();
            var cursor = editor.state().getCursor();
            if (resultTarget != null) preview.uiState().preview.revealResult(resultTarget);
            else preview.uiState().preview.sourceCaret(input.documentId(), input.revision(), new TextPosition(cursor.line(), cursor.col()));
        }
        if (preview != null) activatePresentation(sessionContext.presentations().indexOf(preview));
        eventLoop.invalidate();
    }

    private void revealPreviewSource(PreviewTab preview) {
        var state = preview.uiState().preview;
        var resultTarget = state.resultTarget();
        var source = state.ready()
            ? MarkdownPreviewActions.sourcePosition(state.result.document(), state.cursorOffset()) : null;
        if (preview.source() instanceof PreviewTab.LiveSource live) {
            var editor = sessionContext.source(live.viewId());
            if ((preview.replacesSource() || replaceMarkdownTab(editor)) && replacingViewBusy(editor)) {
                notice().info("Finish the document operation before switching Markdown views"); return;
            }
            if (!preview.replacesSource() && replaceMarkdownTab(editor)) {
                if (editor.uiState().awaitingAnswer()) { notice().info("Finish the Source dialog before replacing its tab"); return; }
                editor.uiState().adoptPreviewState(preview.uiState());
                editor.uiState().preview.suspend();
                editor.uiState().presentationGeneration = Math.incrementExact(Math.max(editor.uiState().presentationGeneration, preview.generation()));
                sessionContext.removePresentation(preview.presentationId()); preview.close();
                activateTab(sessionContext.indexOf(live.viewId())); revealSource(editor, source, resultTarget);
                cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                cancelDocumentPointerInteraction(); invalidatePresentationUi(); return;
            }
        }
        openPreviewSource(preview, source, resultTarget);
    }

    private boolean replaceMarkdownTab(TerminalEditorApp.EditorTab editor) {
        boolean note = uiSessionState.sidebar.notesMode()
            && notes.catalog.contains(JvmDocumentStorage.boundPhysicalPath(editor.documentSession().document().binding()));
        return note ? uiSessionState.notesMarkdownReplaceTabOnToggleSetting : uiSessionState.markdownReplaceTabOnToggleSetting;
    }

    private boolean replacingViewBusy(TerminalEditorApp.EditorTab editor) {
        return editor.documentSession().document().io().busy()
            || editor.documentSession().viewId().equals(activeEditingView()) && (pagedText.busy() || pagedText.preparationBlocked());
    }

    private PreviewTab ensureReplacingPreview(TerminalEditorApp.EditorTab editor) {
        if (presentationLanguage(editor) != LanguageId.MARKDOWN) return null;
        if (replacingViewBusy(editor)) {
            notice().info("Finish the document operation before switching Markdown views"); return null;
        }
        PreviewTab paired = sessionContext.previewFor(editor.documentSession().viewId());
        if (paired != null && (!(paired.source() instanceof PreviewTab.LiveSource live)
            || !live.viewId().equals(editor.documentSession().viewId()))) paired = null;
        if (paired != null && paired.uiState().awaitingAnswer()) {
            notice().info("Finish the Preview dialog before replacing its tab"); return null;
        }
        long generation = Math.incrementExact(Math.max(editor.uiState().presentationGeneration, paired == null ? 0 : paired.generation()));
        var input = editor.documentSession().document().freezeSource();
        var state = paired == null ? editor.uiState().preview : paired.uiState().preview;
        if (!state.initialize(input, generation, markdownPreview)) {
            notice().warning("Not enough memory to open Markdown preview"); return null;
        }
        if (paired != null) {
            editor.uiState().adoptPreviewState(paired.uiState());
            sessionContext.removePresentation(paired.presentationId()); paired.close();
        }
        var preview = PreviewTab.replacing(editor, generation);
        sessionContext.showPreview(preview, editor.documentSession().viewId());
        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        cancelDocumentPointerInteraction(); invalidatePresentationUi();
        return preview;
    }

    private PreviewTab ensureMarkdownPreview(TerminalEditorApp.EditorTab editor) {
        // Revalidate the committed binding before either reactivating an old
        // pair or capturing text and allocating a new preview presentation.
        if (presentationLanguage(editor) != LanguageId.MARKDOWN) return null;
        PreviewTab preview = sessionContext.previewFor(editor.documentSession().viewId());
        if (preview != null) return preview;
        var initial = editor.documentSession().document().freezeSource();
        preview = new PreviewTab(editor);
        if (!preview.uiState().preview.initialize(initial, preview.generation(), markdownPreview)) {
            notice(UiRecipient.presentation(editor, UiRecipient.Flow.LOCAL))
                .warning("Not enough memory to open Markdown preview");
            preview.close();
            return null;
        }
        sessionContext.addPreview(preview, editor.documentSession().viewId());
        return preview;
    }

    /** Called only for new filesystem admissions; recovery and existing views keep their editing state. */
    private void applyMarkdownOpenPolicy(TerminalEditorApp.EditorTab editor, boolean mayActivate) {
        if (editor == null || editor.uiState().log != null) return;
        boolean note = uiSessionState.sidebar.notesMode()
            && notes.catalog.contains(JvmDocumentStorage.boundPhysicalPath(editor.documentSession().document().binding()));
        var policy = MarkdownOpenPolicy.forNewFile(JvmDocumentStorage.pathOf(editor.state().getCurrentResource()),
            editor.state().isDirty(), note ? uiSessionState.notesMarkdownOpenBothTabsSetting : uiSessionState.markdownOpenBothTabsSetting,
            note ? uiSessionState.notesMarkdownOpenInPreviewSetting : uiSessionState.markdownOpenInPreviewSetting);
        if (!policy.createPreview()) return;
        PreviewTab preview = ensureMarkdownPreview(editor);
        if (preview == null) return;
        var previewId = preview.presentationId();
        // Admission precedes retirement, so refusal preserves the newly opened editing view.
        if (!policy.keepSource()) host.closeTab(sessionContext, editor.documentSession().viewId(), saveAsSuggestions, false);
        if (mayActivate && policy.focusPreview()) {
            var selected = sessionContext.presentation(previewId);
            activatePresentation(sessionContext.presentations().indexOf(selected));
        }
        eventLoop.invalidate();
    }

    private record PreviewReopen(UiRecipient recipient, FilePickerOpenWorkflow.OpenRequest request, TextPosition reveal,
                                 SearchResultTarget resultTarget) {
        PresentationId owner() { return recipient.presentationId(); }
    }
    private PreviewReopen pendingPreviewReopen;

    private void openPreviewSource(PreviewTab preview, TextPosition reveal) {
        openPreviewSource(preview, reveal, null);
    }

    private void openPreviewSource(PreviewTab preview, TextPosition reveal, SearchResultTarget resultTarget) {
        if (preview.source() instanceof PreviewTab.LiveSource live) {
            var editor = sessionContext.source(live.viewId());
            if (editor == null) throw new IllegalStateException("Preview source was retired without a snapshot");
            activateTab(sessionContext.indexOf(editor.documentSession().viewId()));
            revealSource(editor, reveal, resultTarget);
            return;
        }
        if (documentIo.busy()) { notice().info("A file operation is already in progress"); return; }
        FrozenDocumentSource captured = previewSource(preview);
        var resource = captured.binding().resource();
        Path path = JvmDocumentStorage.pathOf(resource);
        if (resource == null || path == null) { notice().error("This snapshot has no file. Use Save As first."); return; }
        int existing = WorkspaceDocuments.findOpenFile(host.toTabSessions(tabs), -1, path);
        if (existing >= 0) {
            var editor = tabs.get(existing);
            var transfer = rebasePreviewResult(preview, editor, resultTarget);
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            if (retainFrozenSource(preview)) {
                activateTab(sessionContext.indexOf(editor.documentSession().viewId()));
                revealSource(editor, reveal, transfer);
                notice().info("Source opened; the retained preview and its Undo history remain in their own tab");
                return;
            }
            var linkedEditor = linkPreviewSource(preview, editor, true);
            revealSource(linkedEditor, reveal, transfer);
            eventLoop.invalidate(); return;
        }
        var request = new FilePickerOpenWorkflow.OpenRequest(path, captured.reopenMode(),
            new dev.tuink.editor.session.document.PreparedDocumentOpen(resource,
                captured.reopenMode(), false));
        var token = new PreviewReopen(UiRecipient.presentation(preview, UiRecipient.Flow.LOCAL), request, reveal, resultTarget);
        pendingPreviewReopen = token;
        notice().info(UiSymbols.label("Reading source from disk…"));
        documentIo.submit(request::read, completion -> {
            boolean currentAttempt = pendingPreviewReopen == token;
            if (currentAttempt) pendingPreviewReopen = null;
            if (!currentAttempt || !current(token.recipient()) || disposed || request.operation().cancelled()) {
                request.cancel(); afterDocumentIo(); return;
            }
            PreviewTab owner = (PreviewTab) sessionContext.presentation(token.owner());
            var result = FilePickerOpenWorkflow.complete(request, completion.value(), completion.failure(),
                host.toTabSessions(tabs), -1, () -> TuiDocumentSession.create(host.clipboard));
            TerminalEditorApp.EditorTab editor = result.openedDocument() == null ? null
                : new TerminalEditorApp.EditorTab(result.openedDocument(), result.openedDocument().newRenderPlanBuilder(
                    host.resolveHighlighter(JvmDocumentStorage.pathOf(result.openedDocument().view().state().getCurrentResource()),
                        sourceSyntax())));
            if (result.activateViewId() != null) editor = sessionContext.source(result.activateViewId());
            if (editor != null) {
                var transfer = rebasePreviewResult(owner, editor, token.resultTarget());
                if (result.openedDocument() != null) host.documentPaths.inherit(TerminalEditorApp.documentId(owner),
                    editor.documentSession().document().documentId());
                boolean activate = sessionContext.activePresentation().presentationId().equals(owner.presentationId());
                if (activate) cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                if (retainFrozenSource(owner)) {
                    if (sessionContext.source(editor.documentSession().viewId()) == null) sessionContext.addAll(List.of(editor));
                    if (activate) activateTab(sessionContext.indexOf(editor.documentSession().viewId()));
                    revealSource(editor, token.reveal(), transfer);
                    notice(UiRecipient.presentation(editor, UiRecipient.Flow.LOCAL))
                        .info("Source opened from disk; the retained preview and its Undo history remain in their own tab");
                } else {
                    var linkedEditor = linkPreviewSource(owner, editor, activate);
                    revealSource(linkedEditor, token.reveal(), transfer);
                }
            } else {
                String message = result.message() == null ? "Cannot read this source automatically; use Open with encoding or Save As."
                    : result.message();
                notice(token.recipient()).error(message);
            }
            afterDocumentIo();
        });
        eventLoop.invalidate();
    }

    private TerminalEditorApp.EditorTab linkPreviewSource(PreviewTab preview, TerminalEditorApp.EditorTab editor, boolean activate) {
        if (replaceMarkdownTab(editor)) {
            var owner = sessionContext.replacePreviewWithSource(preview, editor, activate);
            preview.close(); invalidatePresentationUi(); return owner;
        }
        var owner = sessionContext.linkPreview(preview, editor, activate);
        ((PreviewTab.ClosedSnapshot) preview.source()).subject().close();
        return owner;
    }

    /** CLI admission starts only after the terminal/event loop exists; decoding belongs to its worker. */
    void openInitialPath(Path path, dev.tuink.editor.storage.DocumentOpenMode mode) {
        openInitialPath(path, new dev.tuink.editor.session.document.PreparedDocumentOpen(
            JvmDocumentStorage.resource(path), mode, mode == dev.tuink.editor.storage.DocumentOpenMode.DETECT,
            uiSessionState.resourceModeSetting, (long) uiSessionState.logAutoThresholdMiBSetting * 1024 * 1024));
    }

    /** The host supplies a detached read; the window still owns admission, cancellation and preview input. */
    void openInitialPath(Path path, dev.tuink.editor.session.document.PreparedDocumentOpen prepared) {
        if (disposed || documentIo.busy()) throw new IllegalStateException("Initial open is unavailable");
        var mode = prepared.mode();
        UiRecipient recipient = currentRecipient();
        TerminalEditorApp.EditorTab target = sessionContext.active();
        ViewId view = target.documentSession().viewId();
        long revision = target.tabSession().model().revision();
        long intent = inputIntentRevision;
        var request = new FilePickerOpenWorkflow.OpenRequest(path, mode, prepared);
        initialOpenRequest = pendingOpen = request;
        initialOpenView = view;
        recipient.state().pendingOpen = request;
        openingUi = new OpeningUi(request, recipient, null);
        notice(recipient).info(UiSymbols.label("Opening document…"));
        long noticeRevision = notice(recipient).revision();
        documentIo.submit(() -> java.nio.file.Files.isDirectory(path)
            ? new FilePickerOpenWorkflow.OpenTarget(null, path.toAbsolutePath().normalize())
            : new FilePickerOpenWorkflow.OpenTarget(request.read(), null), completion -> finishOpeningWhenSafe(request, () -> {
            adoptOpeningLog(request);
            OpeningPreviewView.Anchor openingAnchor = openingAnchor(request);
            UiRecipient receiver = openingUi != null && openingUi.request == request ? openingUi.recipient : recipient;
            ViewId destinationView = receiver.viewId();
            boolean createdPreview = openingUi != null && openingUi.request == request && openingUi.createdView != null;
            PartialViewState preparedPartial = openingUi != null && openingUi.request == request ? openingUi.partial : null;
            boolean accepted = pendingOpen == request && initialOpenRequest == request;
            if (accepted) {
                pendingOpen = initialOpenRequest = null; initialOpenView = null; initialOpenProgress = null;
                openingUi = null;
                recipient.state().pendingOpen = null;
                receiver.state().pendingOpen = null;
            }
            if (!accepted || disposed || !current(receiver) || request.operation().cancelled()) {
                request.cancel();
                disposeAbandonedLog(request.operation());
                if (preparedPartial != null && !preparedPartial.admitted()) preparedPartial.close();
                afterDocumentIo(); return;
            }
            if (!completion.succeeded()) {
                request.cancel();
                String reason = completion.failure().getMessage();
                if (completion.failure() instanceof dev.tuink.editor.storage.AmbiguousDocumentEncodingException)
                    reason += " Use --open-as-utf16le to select UTF-16LE.";
                if (receiver.state().log != null) {
                    receiver.state().log.preparationFailed(reason);
                } else if (createdPreview && current(recipient) && sessionContext.source(destinationView) != null) {
                    host.closeTab(sessionContext, destinationView, saveAsSuggestions);
                    notice(recipient).error("Open failed: " + reason);
                } else notice(receiver).error("Open failed: " + reason);
            } else if (completion.value().directory() != null) {
                if (notice(recipient).revision() == noticeRevision) notice(recipient).clear();
                request.cancel();
                openFolder(completion.value().directory());
            } else {
                if (notice(recipient).revision() == noticeRevision) notice(recipient).clear();
                var loaded = request.operation().accept(completion.value().document());
                if (loaded != null) {
                    var destination = sessionContext.source(destinationView);
                    boolean pristine = destination != null && (createdPreview || destination.tabSession().model().revision() == revision)
                        && destination.state().getCurrentResource() == null && !destination.state().isDirty();
                    if (pristine) {
                        destination.documentSession().openPrepared(loaded);
                        sessionContext.replaceRenderPlanBuilder(destinationView, destination.documentSession().newRenderPlanBuilder(
                            host.resolveHighlighter(path, sourceSyntax())));
                        destination = sessionContext.source(destinationView);
                    } else {
                        TuiDocumentSession document = TuiDocumentSession.create(host.clipboard).openPrepared(loaded);
                        destination = new TerminalEditorApp.EditorTab(document,
                            document.newRenderPlanBuilder(host.resolveHighlighter(path, sourceSyntax())));
                        sessionContext.addAll(List.of(destination));
                    }
                    boolean activate = inputIntentRevision == intent && !background(receiver) && windowModal.isNone();
                    if (activate) activateTab(sessionContext.indexOf(destination.documentSession().viewId()));
                    applyMarkdownOpenPolicy(destination, activate);
                    if (destination.uiState().log != null)
                        destination.uiState().log.preparedBase(loaded, request.operation().logBaseGeneration(),
                            request.operation().logBaseBytes(), request.operation().readyRange());
                    else {
                        restoreOpeningAnchor(destination, openingAnchor);
                        admitPartialSearch(destination, preparedPartial, request.operation().readyRange());
                    }
                }
            }
            if (preparedPartial != null && !preparedPartial.admitted()) preparedPartial.close();
            afterDocumentIo();
        }));
        eventLoop.invalidate();
    }

    private void admitPartialSearch(TerminalEditorApp.EditorTab destination, PartialViewState partial,
            dev.tuink.editor.storage.DocumentReadyRange ready) {
        if (destination == null || partial == null || partial.query.text().isEmpty() || ready == null) return;
        partial.view.adoptReady(ready);
        partial.admit(destination.documentSession().viewId(), destination.tabSession().model().revision(),
            destination.state().getCurrentResource());
        if (destination.uiState().partialView != null) destination.uiState().partialView.close();
        destination.uiState().partialView = partial;
    }

    private String initialOpenCaption() {
        var progress = initialOpenRequest.operation().progress();
        long completed = progress.completedBytes() / (1024 * 1024);
        String total = progress.totalBytes() < 0 ? "" : " / " + progress.totalBytes() / (1024 * 1024);
        return "Opening document: " + completed + total + UiSymbols.label(" MiB — Esc cancels");
    }

    private boolean openingActive() {
        return !logActive() && openingOwnerActive() && openingUi.view.preview() != null;
    }

    private PartialViewState activePartial() {
        if (logActive()) return null;
        return openingActive() ? openingUi.partial : ui().partialView;
    }

    private ReadOnlyView readOnlyView() {
        if (logActive()) return new ReadOnlyView(ui().log);
        var partial = activePartial();
        return partial == null ? null : new ReadOnlyView(partial);
    }

    /** A command target over existing owners; it does not extend an opening operation's lifetime. */
    private static final class ReadOnlyView {
        final PartialViewState partial;
        final LogModeController log;
        ReadOnlyView(PartialViewState partial) { this.partial = Objects.requireNonNull(partial); log = null; }
        ReadOnlyView(LogModeController log) { this.log = Objects.requireNonNull(log); partial = null; }
        OpeningPreviewView view() { return log == null ? partial.view : log.ranges; }
        PartialSearchController search() { return log == null ? partial.search : log.search; }
        TextField query() { return log == null ? partial.query : log.query; }
        SearchHitProjection projection() { return log == null ? partial.projection : log.projection; }
        boolean searchOpen() { return log == null ? partial.searchOpen : log.searchOpen; }
        void searchOpen(boolean value) { if (log == null) partial.searchOpen = value; else log.searchOpen = value; }
        void pause() { view().pause(); if (log != null) log.view.pause(); }
        void navigated(TuinkCommand command) {
            if (log != null) {
                log.view.navigate(command);
                log.history = !log.ranges.available().isTail(log.ranges.first());
            }
        }
    }

    private void closeOpeningUi() {
        if (openingUi != null) { openingUi.partial.close(); openingUi = null; }
    }

    private boolean openingOwnerActive() {
        return openingUi != null && pendingOpen == openingUi.request
            && Objects.equals(openingUi.recipient.presentationId(), sessionContext.activePresentation().presentationId())
            && current(openingUi.recipient);
    }

    private static boolean openingChromeCommand(TuinkCommand command) {
        return command != null && (command.name().startsWith("MENU_") || command.name().startsWith("SETTINGS_")
            || command.name().startsWith("TAB_") || command == TuinkCommand.APP_QUIT
            || command == TuinkCommand.VIEW_CYCLE_THEME || command == TuinkCommand.VIEW_TOGGLE_TAB_BAR
            || command == TuinkCommand.VIEW_TOGGLE_LOG
            || command == TuinkCommand.VIEW_TOGGLE_DOCUMENT_PATH || command == TuinkCommand.EXPLORER_FOCUS
            || command == TuinkCommand.EXPLORER_TOGGLE || command == TuinkCommand.PROJECT_SEARCH_OPEN
            || command == TuinkCommand.GIT_OPEN || command == TuinkCommand.GIT_OPEN_ROOT || command == TuinkCommand.GIT_REFRESH || command == TuinkCommand.GIT_BRANCHES || command == TuinkCommand.GIT_HISTORY || command == TuinkCommand.FILE_HISTORY);
    }

    private OpeningPreviewView.Anchor openingAnchor(FilePickerOpenWorkflow.OpenRequest request) {
        if (openingUi == null || openingUi.request != request || openingUi.view.preview() == null) return null;
        openingUi.view.adopt(request.operation().preview());
        return openingUi.view.preview() == null ? null : openingUi.view.anchor();
    }

    private void finishOpeningWhenSafe(FilePickerOpenWorkflow.OpenRequest request, Runnable completion) {
        if (openingUi != null && openingUi.request == request && openingUi.view.dragging()
            && request.operation().preview() != null) {
            openingUi.deferred = completion;
            return;
        }
        completion.run();
    }

    private void collectDeferredOpening() {
        if (openingUi == null || openingUi.view.dragging() || openingUi.deferred == null) return;
        Runnable completion = openingUi.deferred;
        openingUi.deferred = null;
        completion.run();
    }

    private void restoreOpeningAnchor(TerminalEditorApp.EditorTab destination, OpeningPreviewView.Anchor anchor) {
        if (destination == null || anchor == null) return;
        int line = anchor.line(destination.tabSession().model().lineCount());
        pagedText.executeInput(() -> {
            var current = sessionContext.source(destination.documentSession().viewId());
            if (disposed || current == null || current.documentSession() != destination.documentSession()) return;
            // Navigation crosses the normal engine boundary; cold pages stay on its detached worker.
            destination.documentSession().navigate(new Position(line, 0), false);
            destination.state().setTopLine(line);
            destination.state().setTopWrapSegment(0);
            eventLoop.invalidate();
        }, 128);
    }

    private void updateOpeningUi() {
        if (openingUi == null) return;
        if (!current(openingUi.recipient)) {
            if (openingUi.view.preview() != null) cancelPendingOpen();
            else {
                openingUi.request.cancel();
                disposeAbandonedLog(openingUi.request.operation());
                closeOpeningUi();
            }
            return;
        }
        OpeningUi before = openingUi;
        adoptOpeningLog(openingUi.request);
        if (openingUi.view.dragging() && (!openingOwnerActive() || !uiSessionState.mouseModeSetting
            || !terminal.mouseAvailable() || topMenu.isOpen() || !modalState().isNone())) {
            openingUi.view.cancelDrag();
            collectDeferredOpening();
            if (openingUi != before) return;
        }
        var preview = openingUi.request.operation().preview();
        if (preview != null && openingUi.view.preview() == null)
            materializeOpeningView();
        boolean changed = openingUi.view.adopt(preview) | openingUi.view.adoptReady(openingUi.request.operation().readyRange())
            | openingUi.view.collect() | openingUi.search.collect();
        if (openingUi.recipient.state().log != null) {
            var log = openingUi.recipient.state().log;
            changed |= log.ranges.adopt(preview) | log.ranges.adoptReady(openingUi.request.operation().readyRange());
        }
        if (openingUi.partial.searchOpen || !openingUi.query.text().isEmpty())
            openingUi.search.update(openingUi.view.searchAvailable(), openingUi.query.text(), SearchController.toSearchOptions(ui().searchUi));
        long now = System.nanoTime();
        int notificationWidth = Math.max(1, rows >= 2 && cols >= 1
            ? WindowChrome.documentPane(chromeInput()).width() : terminal.width());
        if (now >= openingUi.nextProgress || changed || notificationWidth != openingUi.progressWidth) {
            openingUi.nextProgress = now + 200_000_000L;
            openingUi.progressWidth = notificationWidth;
            String text = OpeningPreviewView.progress(openingUi.request.operation().progress(),
                openingUi.view.preview() != null, notificationWidth);
            if (!text.equals(openingUi.progress.message)) {
                openingUi.progress.persistentWarning(text);
                changed = true;
            }
        }
        if (changed) eventLoop.invalidate();
    }

    private void adoptOpeningLog(FilePickerOpenWorkflow.OpenRequest request) {
        if (disposed || openingUi == null || openingUi.request != request || pendingOpen != request
            || !current(openingUi.recipient)) return;
        var opening = request.operation().claimLogOpening();
        if (opening == null) return;
        materializeOpeningView(inputIntentRevision == openingUi.intent);
        var recipient = openingUi.recipient;
        var log = new LogModeController(opening.reader().resource(), request.mode(),
            request.operation().resourceMode(), eventLoop::invalidate);
        log.adoptOpening(opening);
        if (recipient.state().log != null) recipient.state().log.close();
        recipient.state().log = log;
        recipient.state().logNotification = host.new NotificationState();
        externalFiles.suspend();
        eventLoop.invalidate();
    }

    private boolean logActive() {
        return sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab && ui().log != null;
    }

    private boolean logSubject(dev.tuink.editor.session.document.DocumentSaveSubject subject) {
        return tabs.stream().anyMatch(tab -> tab.uiState().log != null && tab.documentSession().document() == subject);
    }

    private void updateLogs() {
        long now = System.nanoTime();
        for (var tab : List.copyOf(tabs)) {
            var log = tab.uiState().log;
            if (log != null) log.tick(now, uiSessionState.logRefreshIntervalMsSetting);
        }
    }

    private void disableLogMode() {
        if (!logActive()) return;
        var source = sessionContext.active();
        var log = source.uiState().log;
        if (log.view.snapshot() == null && source.state().getCurrentResource() != null) {
            source.uiState().log = null; log.close(); eventLoop.invalidate(); return;
        }
        log.disable(loaded -> admitLogDocument(source, log, loaded, true));
    }

    private void admitLogDocument(TerminalEditorApp.EditorTab source, LogModeController log,
                                  dev.tuink.editor.storage.DocumentLoad loaded, boolean finish) {
            var target = sessionContext.source(source.documentSession().viewId());
            if (disposed || target == null || target.uiState().log != log) return;
            var document = target.documentSession().document();
            if (document.binding().resource() != null && !Objects.equals(document.binding().version(), loaded.baseline())) {
                var prepared = document.prepareExternal(document.binding());
                log.compareForAdmission(prepared, loaded, finish, comparison -> pagedText.executeInput(() -> {
                    var current = sessionContext.source(source.documentSession().viewId());
                    if (disposed || current == null || current.uiState().log != log) return;
                    try {
                        if (!document.acceptExternal(prepared, comparison, true)) {
                            log.preparationFailed("Document changed; retry disabling Log mode"); return;
                        }
                    } catch (DocumentEditLimitException exhausted) {
                        log.preparationFailed(exhausted.getMessage()); return;
                    }
                    finishLogAdmission(current, log, loaded, finish);
                }, 128));
                return;
            }
            if (document.binding().resource() == null) target.documentSession().openPrepared(loaded);
            finishLogAdmission(target, log, loaded, finish);
    }

    private void finishLogAdmission(TerminalEditorApp.EditorTab target, LogModeController log,
                                    dev.tuink.editor.storage.DocumentLoad loaded, boolean finish) {
            sessionContext.replaceRenderPlanBuilder(target.documentSession().viewId(),
                target.documentSession().newRenderPlanBuilder(host.resolveHighlighter(
                    JvmDocumentStorage.pathOf(loaded.resource()), sourceSyntax())));
            if (!finish) { eventLoop.invalidate(); return; }
            target.uiState().log = null;
            target.uiState().logNotification = null;
            log.close();
            restoreOpeningAnchor(sessionContext.source(target.documentSession().viewId()),
                new OpeningPreviewView.Anchor(true, -Math.max(1, contentRows)));
            eventLoop.invalidate();
    }

    private void toggleLogMode() {
        if (!(sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab source)) return;
        if (logActive()) { disableLogMode(); return; }
        if (openingOwnerActive()) {
            var request = openingUi.request;
            openingUi.createdView = null;
            cancelPendingOpen();
            openInitialPath(request.path(), new dev.tuink.editor.session.document.PreparedDocumentOpen(
                request.operation().resource(), request.mode(), request.operation().allowMissing(),
                uiSessionState.resourceModeSetting, 0, true));
            return;
        }
        if (source.state().isDirty()) {
            notice().warning("Save or undo your edits before enabling Log mode"); return;
        }
        if (source.documentSession().document().io().busy() || formatWorkflow.affects(source.documentSession())) {
            notice().info("Finish the file operation before enabling Log mode"); return;
        }
        var resource = source.state().getCurrentResource();
        if (resource == null || !(resource.storage() instanceof dev.tuink.editor.storage.log.LogDocumentStorage)) {
            notice().warning("Log mode requires a saved local file"); return;
        }
        source.uiState().log = new LogModeController(resource, source.documentSession().document().reopenMode(),
            uiSessionState.resourceModeSetting, eventLoop::invalidate);
        var log = source.uiState().log;
        log.onPreparedBase(loaded -> admitLogDocument(source, log, loaded, false));
        source.uiState().logNotification = host.new NotificationState();
        source.uiState().searchMode = false;
        externalFiles.suspend();
        topMenu.close();
        eventLoop.invalidate();
    }

    /** Create a separate temporary view only when a real partial preview is available. */
    private void materializeOpeningView() {
        materializeOpeningView(true);
    }

    private void materializeOpeningView(boolean allowActivation) {
        var old = openingUi.recipient;
        var source = old.viewId() == null ? null : sessionContext.source(old.viewId());
        boolean pristine = source != null && source.state().getCurrentResource() == null && !source.state().isDirty()
            && source.tabSession().model().lineCount() == 1 && source.tabSession().model().getLine(0).isEmpty();
        if (pristine) return;
        boolean activate = allowActivation && !background(old) && windowModal.isNone() && modalState(old).isNone()
            && !topMenu.isOpen() && !old.state().searchMode;
        var view = host.newEditorTab();
        sessionContext.addAll(List.of(view));
        old.state().pendingOpen = null;
        if (UiSymbols.label("Opening document…").equals(notice(old).message)) notice(old).clear();
        openingUi.createdView = view.documentSession().viewId();
        openingUi.recipient = UiRecipient.presentation(view, UiRecipient.Flow.LOCAL);
        openingUi.recipient.state().pendingOpen = openingUi.request;
        if (initialOpenRequest == openingUi.request) initialOpenView = view.documentSession().viewId();
        if (activate) activateTab(sessionContext.indexOf(view.documentSession().viewId()));
    }

    private static boolean retainFrozenSource(PreviewTab preview) {
        if (!(preview.source() instanceof PreviewTab.ClosedSnapshot frozen)) return false;
        var subject = frozen.subject();
        return subject.unsavedExternalChanges() || subject.canUndoExternal() || subject.canRedoExternal();
    }

    private void revealSource(TerminalEditorApp.EditorTab editor, TextPosition position) {
        if (position == null) return;
        var snapshot = editor.documentSession().document().snapshot();
        int line = Math.min(position.line(), snapshot.lineCount() - 1);
        int column = Math.min(position.utf16Offset(), snapshot.lineText(line).length());
        editor.documentSession().navigate(new Position(line, column), false);
        editor.viewportController().onEditorTextInteraction();
    }

    private SearchResultTarget sourceResultTarget(TerminalEditorApp.EditorTab editor) {
        var target = editor.uiState().searchResultTarget;
        if (target == null) return null;
        Position cursor = editor.state().getCursor(), anchor = editor.state().getSelectionAnchor();
        boolean valid = target.matches(editor.documentSession().document().documentId(), editor.documentSession().view().model().revision())
            && editor.uiState().searchResultNavigationRevision == editor.tabSession().engine().navigationRevision()
            && target.range().end().equals(new TextPosition(cursor.line(), cursor.col()))
            && (target.range().isEmpty() && anchor == null || anchor != null
                && target.range().start().equals(new TextPosition(anchor.line(), anchor.col())));
        if (!valid) editor.uiState().searchResultTarget = null;
        return valid ? target : null;
    }

    private void revealSource(TerminalEditorApp.EditorTab editor, TextPosition position, SearchResultTarget target) {
        if (target == null || !target.matches(editor.documentSession().document().documentId(), editor.documentSession().view().model().revision())) {
            editor.uiState().searchResultTarget = null; revealSource(editor, position); return;
        }
        editor.documentSession().execute(new DocumentCommand.Select(DocumentCommand.SelectionAction.RESTORE, target.range().end(), target.range().start()));
        editor.uiState().searchResultTarget = target;
        editor.uiState().searchResultNavigationRevision = editor.tabSession().engine().navigationRevision();
        editor.viewportController().onEditorTextInteraction();
    }

    private SearchResultTarget rebasePreviewResult(PreviewTab preview, TerminalEditorApp.EditorTab editor, SearchResultTarget target) {
        if (target == null) return null;
        var document = editor.documentSession().document();
        if (target.matches(document.documentId(), editor.documentSession().view().model().revision())) return target;
        if (!(preview.source() instanceof PreviewTab.ClosedSnapshot frozen) || frozen.subject().hasLocalEdits()
            || editor.state().isDirty() || !target.matches(frozen.source().text().documentId(), frozen.source().text().revision())
            || !ResourceRangeOpenRequest.Version.disk(frozen.source().binding().version()).diskMatches(document.binding().version())
            || frozen.source().reopenMode() != document.reopenMode()) return null;
        return new SearchResultTarget(document.documentId(), editor.documentSession().view().model().revision(),
            target.range(), target.query(), target.options());
    }

    private void cancelPreviewReopen() {
        if (pendingPreviewReopen == null) return;
        var request = pendingPreviewReopen;
        request.request().cancel(); pendingPreviewReopen = null;
        documentIo.cancelRead();
        if (current(request.recipient())) notice(request.recipient()).info("Source opening cancelled; snapshot kept");
    }

    private void closeView(int index) { closeView(index, false); }

    private void closeView(int index, boolean discardConfirmed) {
        WindowTab selected = sessionContext.presentations().get(index);
        if (selected instanceof PreviewTab preview && preview.replacesSource())
            selected = sessionContext.source(((PreviewTab.LiveSource) preview.source()).viewId());
        if (selected instanceof PreviewTab preview) {
            if (!discardConfirmed && uiSessionState.confirmOnCloseSetting && unsavedSnapshot(preview)
                && sessionContext.presentations().stream().noneMatch(other -> other != preview
                    && Objects.equals(TerminalEditorApp.documentId(other), TerminalEditorApp.documentId(preview)))) {
                activatePresentation(index);
                snapshotCloses.put(preview.presentationId(), new SnapshotClose(preview.presentationId(), ((PreviewTab.ClosedSnapshot) preview.source()).subject(), false));
                setModal(UiModalState.closeTabConfirm(0));
                eventLoop.invalidate();
                return;
            }
            if (preview.source() instanceof PreviewTab.ClosedSnapshot
                && snapshotSaves.cancel(preview) == DocumentIoCoordinator.CancelResult.DRAINING_WRITE) {
                notice().info("Finishing snapshot save; wait before closing"); return;
            }
            if (pendingPreviewReopen != null && pendingPreviewReopen.owner().equals(preview.presentationId())) cancelPreviewReopen();
            if (preview.uiState().pendingOpen != null && preview.uiState().pendingOpen == pendingOpen) cancelPendingOpen();
            if (preview.source() instanceof PreviewTab.ClosedSnapshot frozen && frozen.subject().io().busy()) {
                notice().info("A snapshot operation is still in progress; wait before closing"); return;
            }
            cancelFolderInspection(UiRecipient.presentation(preview, UiRecipient.Flow.LOCAL));
            if (sessionContext.presentations().size() == 1) sessionContext.addAll(List.of(host.newEditorTab()));
            if (sessionContext.activePresentation() == preview)
                cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            snapshotCloses.remove(preview.presentationId());
            sessionContext.removePresentation(preview.presentationId());
            preview.close();
            eventLoop.invalidate();
            return;
        }
        if (!(selected instanceof TerminalEditorApp.EditorTab tab)) {
            if (sessionContext.presentations().size() == 1) sessionContext.addAll(List.of(host.newEditorTab()));
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            sessionContext.removePresentation(selected.presentationId());
            if (selected instanceof GitTextTab git) git.close(); else selected.uiState().close();
            eventLoop.invalidate();
            return;
        }
        int sourceIndex = sessionContext.indexOf(tab.documentSession().viewId());
        ViewId viewId = tab.documentSession().viewId();
        if (openingUi != null && (openingUi.view.preview() != null || openingUi.recipient.state().log != null)
            && Objects.equals(openingUi.recipient.viewId(), viewId)) {
            boolean removedByCancellation = openingUi.createdView != null;
            cancelPendingOpen();
            if (removedByCancellation) { eventLoop.invalidate(); return; }
        }
        if (formatWorkflow.affects(tab.documentSession())) {
            notice(UiRecipient.presentation(tab, UiRecipient.Flow.LOCAL)).info("A format operation is in progress; cancel it before closing");
            return;
        }
        PreviewTab retained = sessionContext.previewFor(viewId);
        if (replacingViewBusy(tab) && retained != null
            && retained.source() instanceof PreviewTab.LiveSource live && live.viewId().equals(viewId)) {
            notice(UiRecipient.presentation(tab, UiRecipient.Flow.LOCAL)).info("Finish the document operation before closing its view"); return;
        }
        if (!tab.uiState().awaitingAnswer() && sessionContext.retainSourceInPreview(viewId)) {
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            cancelDocumentPointerInteraction(); invalidatePresentationUi(); return;
        }
        cancelPendingSave(viewId);
        if (!sessionContext.canClose(viewId)) {
            notice(UiRecipient.presentation(tab, UiRecipient.Flow.LOCAL)).info("Saving this document; wait before closing its tab");
        } else if (tab.uiState().awaitingAnswer()) {
            activateTab(sourceIndex);
            tab.uiState().modalAttention.request(TerminalEditorApp.modalInputOwner(tab.uiState().modalState,
                tab.uiState().openFileMode), System.nanoTime());
        } else if (tab.state().isDirty() && uiSessionState.confirmOnCloseSetting && !sessionContext.hasOtherViews(viewId)) {
            tab.uiState().modalState = UiModalState.closeTabConfirm(sourceIndex).bindTo(viewId);
        } else {
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            cancelDocumentPointerInteraction();
            host.closeTab(sessionContext, viewId, saveAsSuggestions);
            searchBarPlacement = null;
            saveAsBarPlacement = null;
            confirmBarPlacement = null;
        }
        eventLoop.invalidate();
    }

    /** Window navigation remains reachable while a view owns an input dialog. */
    private boolean executeTabCommand(TuinkCommand command, CommandInvocation invocation) {
        if (!windowModal.isNone()) return false;
        if (command == TuinkCommand.TAB_NEXT || command == TuinkCommand.TAB_PREVIOUS) {
            activatePresentation(Math.floorMod(sessionContext.activePresentationIndex()
                + (command == TuinkCommand.TAB_NEXT ? 1 : -1), sessionContext.presentations().size()));
            return true;
        }
        if (command == TuinkCommand.TAB_NEW) {
            sessionContext.addAll(List.of(host.newEditorTab()));
            activatePresentation(sessionContext.presentations().size() - 1);
            return true;
        }
        if (command == TuinkCommand.TAB_CLOSE) {
            int index = invocation.argument("index").map(Integer::parseInt).orElse(sessionContext.activePresentationIndex());
            if (index < sessionContext.presentations().size()) closeView(index);
            return true;
        }
        return false;
    }

    private boolean windowTabCommand(TuinkCommand command) {
        return command == TuinkCommand.TAB_NEXT || command == TuinkCommand.TAB_PREVIOUS
            || command == TuinkCommand.TAB_NEW || command == TuinkCommand.TAB_CLOSE
            || command == TuinkCommand.TAB_ACTIVATE;
    }

    /** Local dialogs keep their presentation while window-scoped dialogs own all chrome. */
    private boolean routeTabChrome(TuiInputEvent event) {
        if (!(event instanceof PointerEvent pointer) || tabBarPlacement == null
            || !uiSessionState.mouseModeSetting || !terminal.mouseAvailable() || topMenu.isOpen()
            || !modalState().isNone() && blockingBounds().contains(pointer.column(), pointer.row())) return false;
        var policy = TerminalEditorApp.tabBarInputPolicy(true, true, !windowModal.isNone(), false);
        boolean canDrag = modalState().isNone() && !ui().openFileMode && windowModal.isNone();
        var result = TabBarInputRouter.route(tabBarPlacement, policy, pointer);
        tabStrip.adopt(result.state());
        if (result.blocked()) rejectDialogInput();
        if (result.activateIndex() != null && result.activateIndex() < sessionContext.presentations().size()) {
            invokeCommand(commandRouter.tabActivationInvocation(result.activateIndex()), currentRecipient());
            if (canDrag && modalState().isNone() && !ui().openFileMode) {
                tabStrip.drag.begin(sessionContext.activePresentation().presentationId(),
                    sessionContext.presentations().stream().map(WindowTab::presentationId).toList(),
                    tabBarPlacement.widgetPlacement(), pointer, System.nanoTime());
                if (tabStrip.drag.active())
                    pointerCapture.observe(this, tabPointerScope(), "tabs", InteractionResult.<Void>handled()
                        .withPointerCapture(PointerCaptureRequest.ACQUIRE));
            }
        }
        if (result.closeIndex() != null && result.closeIndex() < sessionContext.presentations().size())
            invokeCommand(new CommandInvocation(TuinkCommand.TAB_CLOSE.id(),
                java.util.Map.of("index", Integer.toString(result.closeIndex()))), currentRecipient());
        if (result.consumed()) eventLoop.invalidate();
        return result.consumed();
    }

    private boolean finishPendingDialogsBeforeQuit() {
        for (int index = 0; index < tabs.size(); index++) {
            if (!tabs.get(index).uiState().awaitingAnswer()) continue;
            closeState = ApplicationCloseWorkflow.cancel(closeState);
            setModal(UiModalState.none());
            activateTab(index);
            notice().info("Finish this document dialog before saving all documents and quitting");
            return true;
        }
        return false;
    }

    @Override
    public boolean running() {
        return closeState.running();
    }

    @Override public boolean acceptsInput() { return pagedText.acceptsInput(); }

    @Override public boolean hasImmediateWork() { return pagedText.hasImmediateWork() || documentIo.ready() || notes.ready() || repository.ready() || fileHistoryRepository.ready() || historyComparisons.ready() || gitSelection.ready() || gitWrites.ready() || gitWorkflow.ready() || gitNetwork.ready() || gitMerge.ready() || gitStash.ready() || gitRewrite.ready() || gitRecovery.ready() || gitLocalTools.ready() || gitAdvanced.ready() || gitGutter.ready() || gitBlameReads.ready() || gitSavePreparation.ready(); }

    @Override
    public void prepareTurn() {
        preparationReady = false;
        pagedText.collect();
        if (gutterPreparation.collect()) eventLoop.invalidate();
        String caption = pagedText.caption(System.nanoTime());
        if (!pagedTextCaption.equals(caption)) { pagedTextCaption = caption; eventLoop.invalidate(); }
        try {
            prepareResidentTurn();
            preparationReady = true;
        } catch (dev.tuink.editor.document.TextReadPendingException missing) {
            pagedText.prepare(missing);
        }
    }

    private void prepareResidentTurn() {
        gitWrites.collect();
        gitSavePreparation.collect();
        if (pendingGitQuit != null && !gitWrites.busy()) {
            var recipient = pendingGitQuit; pendingGitQuit = null; requestWindowClose(recipient);
        }
        systemClipboard.collect();
        synchronizeUiLifetime();
        for (TabUiState owner : knownUiStates) {
            if (owner.searchPresentation.collect()) eventLoop.invalidate();
            if (owner.partialView != null) {
                var partial = owner.partialView;
                var ready = partial.readyDocument();
                var source = ready == null ? null : sessionContext.source(ready.owner());
                if (source == null || source.uiState() != owner || source.tabSession().model().revision() != ready.revision()
                    || source.state().getCurrentResource() != ready.resource()) {
                    owner.partialView = null; partial.close(); eventLoop.invalidate(); continue;
                }
                if (partial.view.collect() | partial.search.collect() | partial.projection.collect()) eventLoop.invalidate();
                partial.search.update(partial.view.searchAvailable(), partial.query.text(), SearchController.toSearchOptions(owner.searchUi));
            }
        }
        synchronizeModalTarget();
        while (documentIo.collect()) {
            eventLoop.invalidate();
        }
        settleGitSaveContinuation();
        settleRefSave();
        reconcileGitDocuments();
        collectDeferredOpening();
        updateOpeningUi();
        synchronizeActiveLanguage();
        settleLanguageAnchor();
        if (searchNavigation.collect() | partialClipboard.collect()) eventLoop.invalidate();
        updateLogs();
        var searchRevisions = new java.util.HashMap<dev.tuink.editor.document.DocumentId, Long>();
        var searchNames = new java.util.HashMap<dev.tuink.editor.document.DocumentId, dev.tuink.editor.storage.ResourceId>();
        for (var tab : tabs) {
            var document = tab.documentSession().document();
            searchRevisions.put(document.documentId(), tab.tabSession().model().revision());
            if (document.binding().resource() != null) searchNames.put(document.documentId(), document.binding().resource().id());
        }
        notesSave.retainDocuments(searchRevisions.keySet());
        projectSearch.active(true, System.nanoTime());
        if (projectSearch.tick(this::projectSearchBuffers, searchRevisions, searchNames, System.nanoTime()))
            eventLoop.invalidate();
        Path notesContext = directoryContext();
        if (!Objects.equals(notesContext, notesDirectoryContext)) {
            notesDirectoryContext = notesContext; notes.openProject(notesContext);
        }
        if (notes.tick(System.nanoTime())) eventLoop.invalidate();
        if (folderPaletteIntent >= 0 && !notes.catalog.busy()) {
            if (folderPaletteGeneration == uiSessionState.project.generation() && folderPaletteIntent == inputIntentRevision
                && uiSessionState.project.root() != null && uiSessionState.notesAvailable && uiSessionState.notesAutomatic
                && uiSessionState.sidebar.visible && uiSessionState.sidebar.content == SidebarState.Content.FOLDERS)
                uiSessionState.sidebar.suggestNotesOverview();
            folderPaletteIntent = -1;
        }
        synchronizeLocalHistory();
        updateRepository();
        synchronizeGitOperation();
        gitWorkflow.tick();
        gitNetwork.tick();
        gitAdvanced.tick();uiSessionState.gitSubmoduleSelected=!uiSessionState.sidebar.focused&&sessionContext.activePresentation() instanceof GitSubmodulesTab moduleTab&&moduleTab.canActivate();gitLocalTools.tick();settleIgnoreRule();gitRecovery.tick();gitRewrite.tick();gitMerge.tick();settleMergeOpen();updateMergeMenu();gitStash.tick();updateStashMenu();
        uiSessionState.gitRemoteEditable=sessionContext.activePresentation() instanceof GitRemotesTab remotes&&remotes.selectedRemote()!=null&&remotes.selectedRemote().local();
        tickGitBlame();
        tickGitGutter();
        gitSelection.tick(topMenu.isOpen(), topMenu.isOpen() && topMenu.state().openMenuIndex() == TopMenuController.GIT_INDEX,
            this::captureGitSelection);
        uiSessionState.gitSelection = gitSelection.menu();
        if (notesFolderSetupPending && !notes.catalog.busy() && modalState().isNone()) {
            notesFolderSetupPending = false;
            if (notes.catalog.configuration() != null) {
                notes.mode(true); selectSidebarPanel(SidebarState.Content.NOTES);
            } else notes.settings(true);
        }
        for (WindowTab presentation : sessionContext.presentations()) {
            if (!(presentation instanceof DocumentPresentation)) continue;
            var subject = documentSubject(presentation);
            Path path = subject == null ? null : JvmDocumentStorage.boundPhysicalPath(subject.binding());
            presentation.uiState().preview.notesBodyOnly(uiSessionState.sidebar.notesMode() && notes.catalog.contains(path));
        }
        collectResourcePresence();
        collectExternalFiles();
        synchronizeExternalNotice();
        var observedSubject = currentDocumentSubject();
        externalFiles.observe(logSubject(observedSubject) ? null : observedSubject, System.nanoTime());
        String discoveryCleanupWarning = recoveryAutosave.takeDiscoveryCleanupWarning();
        if (discoveryCleanupWarning != null) notice().warning(discoveryCleanupWarning);
        snapshotSaves.updateProgress();
        checkWindowCloseDeadline(System.nanoTime());
        updateSaveProgress();
        if (initialOpenRequest != null) {
            var progress = initialOpenRequest.operation().progress();
            if (!Objects.equals(initialOpenProgress, progress)) {
                initialOpenProgress = progress; eventLoop.invalidate();
            }
        }
        if (pendingRecoveryRestore != null) {
            var progress = pendingRecoveryRestore.operation().snapshot();
            if (!Objects.equals(recoveryRestoreProgress, progress)) {
                recoveryRestoreProgress = progress; eventLoop.invalidate();
            }
        }
        var explorer = uiSessionState.sidebar;
        if (explorer.visible && explorer.placement != null && modalState().isNone()
            && !ui().openFileMode && !topMenu.isOpen() && explorer.tick(System.nanoTime())) eventLoop.invalidate();
        if (explorer.tree != null && explorer.visible && explorer.placement != null && explorer.placement.tree() != null
            && modalState().isNone() && !ui().openFileMode && !topMenu.isOpen()
            && explorer.tree.tick(System.nanoTime())) eventLoop.invalidate();
        host.deletedNotices.retain(sessionContext.presentations().stream().map(TerminalEditorApp::documentId)
            .collect(java.util.stream.Collectors.toSet()));
        host.externalNotices.retain(sessionContext.presentations().stream().map(TerminalEditorApp::documentId)
            .collect(java.util.stream.Collectors.toSet()));
        host.documentPaths.retain(sessionContext.presentations().stream().map(TerminalEditorApp::documentId)
            .collect(java.util.stream.Collectors.toSet()));
        if (ui().deferredOpenResult != null && modalState().isNone() && !ui().openFileMode
            && !topMenu.isOpen() && activeSurface().focus() == ActiveSurface.Focus.CONTENT
            && !documentIo.busy() && !disposed) {
            FilePickerOpenWorkflow.Result ready = ui().deferredOpenResult;
            FileOpenContext context = ui().deferredOpenContext;
            ui().deferredOpenResult = null;
            ui().deferredOpenContext = null;
            applyOpenFileResult(currentRecipient(), ready, -1, context);
            eventLoop.invalidate();
        }
        if (!(sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab)) {
            gutterPreparation.cancel();
            model = null; state = null; engine = null; renderPlanBuilder = null;
            viewportController = null; navigation = null; plan = null;
            syntaxRetryAtNanos = Long.MIN_VALUE;
            prepareWindowChrome();
            if (sessionContext.activePresentation() instanceof GitTextTab git && modalState().isNone()
                && !ui().openFileMode && !topMenu.isOpen() && !uiSessionState.sidebar.focused
                && git.repeatIfDue(System.nanoTime())) eventLoop.invalidate();
            return;
        }
        if (state != sessionContext.state()) {
            // A tab-body press activates its source before acquiring the window-owned drag.
            if (!Objects.equals(tabStrip.drag.source(), sessionContext.activePresentation().presentationId()))
                cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            cancelDocumentPointerInteraction();
        }
        activeTabIndex = sessionContext.activeTabIndex();
        model = sessionContext.model();
        state = sessionContext.state();
        if (host.refreshFileAccess(state)) eventLoop.invalidate();
        engine = sessionContext.engine();
        renderPlanBuilder = sessionContext.renderPlanBuilder();
        viewportController = tabs.get(activeTabIndex).viewportController();
        navigation = tabs.get(activeTabIndex).navigation();
        if (readOnlyView() != null) {
            gutterPreparation.cancel();
            plan = null;
            syntaxRetryAtNanos = Long.MIN_VALUE;
            prepareWindowChrome();
            return;
        }
        if (syntaxRetryAtNanos != Long.MIN_VALUE) {
            if (!renderPlanBuilder.hasPendingSyntaxWork() && !renderPlanBuilder.hasPendingSearchWork()) {
                syntaxRetryAtNanos = Long.MIN_VALUE;
            } else if (System.nanoTime() - syntaxRetryAtNanos >= 0L) {
                syntaxRetryAtNanos = Long.MIN_VALUE;
                eventLoop.invalidate();
            }
        }
        engine.setGutterDiffMode(uiSessionState.gutterDiffModeSetting);
        if (pagedText.preparationBlocked()) gutterPreparation.cancel();
        else {
            if (engine.refreshGutterDiffIfDue()) eventLoop.invalidate();
            EditorEngine gutterOwner = engine;
            TextModel gutterModel = model;
            WindowTab gutterView = sessionContext.activePresentation();
            long gutterRevision = model.revision();
            gutterPreparation.update(engine.pendingGutterDiffWork(), () -> !disposed
                && sessionContext.activePresentation() == gutterView && sessionContext.engine() == gutterOwner
                && gutterModel.revision() == gutterRevision);
        }
        prepareWindowChrome();
        if (plan != null && !pagedText.busy()) runDocumentPointerAction(() -> {
            if (editorView.scrollSelectionIfDue(
                model, state, plan, contentRows, engine, contentTopRow, System.nanoTime()
            )) {
                if (editorView.movingSelectedText()) viewportController.onManualVerticalPan();
                else viewportController.onEditorTextInteraction();
                eventLoop.invalidate();
            }
        });
    }

    /** Shared dialog/recovery/chrome preparation does not require an editing session. */
    private void prepareWindowChrome() {
        if (tabStrip.tick(tabBarPlacement, System.nanoTime())) eventLoop.invalidate();
        uiSessionState.sidebar.mutating = explorerFiles.mutating();
        Object nextBlockingOwner = TerminalEditorApp.modalInputOwner(modalState(), ui().openFileMode);
        if (!Objects.equals(focusUi().blockingFocusOwner, nextBlockingOwner)) {
            focusUi().blockingFocusOwner = nextBlockingOwner;
            focusUi().blockingContentFocused = false;
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            cancelDocumentPointerInteraction();
        }
        if (host.modalAttention().synchronize(TerminalEditorApp.modalInputOwner(modalState(), ui().openFileMode), System.nanoTime())) {
            eventLoop.invalidate();
        }
        List<TuiDocumentSession> recoveryTabSessions = host.toDocumentSessions(tabs);
        syncFrozenRecovery();
        recoveryAutosave.syncTabs(recoveryTabSessions);
        String recoveryWarning = modalState().isRecoveryConfirm() || modalState().isSettingsConfirm() ? null
            : recoveryAutosave.autosaveDirtyTabs(recoveryTabSessions, System.nanoTime());
        if (recoveryWarning != null) {
            notice().warning(recoveryWarning);
            eventLoop.invalidate();
        }
        if (notice().expireIfNeeded()) {
            eventLoop.invalidate();
        }
        for (WindowTab tab : sessionContext.presentations()) {
            if (tab.uiState().openFileTree != null)
                tab.uiState().openFileTree.setAutoRefresh(uiSessionState.autoRefreshExplorerSetting);
        }
        if (uiSessionState.sidebar.tree != null)
            uiSessionState.sidebar.tree.setAutoRefresh(uiSessionState.autoRefreshExplorerSetting);
        if (explorerFiles.dialog() != null && explorerFiles.dialog().tree != null)
            explorerFiles.dialog().tree.setAutoRefresh(uiSessionState.autoRefreshExplorerSetting);
        if (ui().openFileMode && openFileTree().consumeMetadataChanged()) {
            var failure = openFileTree().directoryFailure();
            if (failure != null && !failure.equals(ui().lastPickerDirectoryFailure)) {
                ui().pickerNotice = new FilePickerOpenWorkflow.Notice(failure.reason(), failure.directory());
            }
            ui().lastPickerDirectoryFailure = failure;
            eventLoop.invalidate();
        }
        if (uiSessionState.sidebar.tree != null && uiSessionState.sidebar.tree.consumeMetadataChanged())
            eventLoop.invalidate();
        if (explorerFiles.dialog() != null && explorerFiles.dialog().tree != null
            && explorerFiles.dialog().tree.consumeMetadataChanged()) eventLoop.invalidate();
        int nextRows = Math.max(2, terminal.height());
        int nextCols = Math.max(1, terminal.width());
        if (rows != nextRows || cols != nextCols || !uiSessionState.mouseModeSetting || !terminal.mouseAvailable()) {
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            cancelDocumentPointerInteraction();
        }
        if (rows != nextRows || cols != nextCols) ui().searchModes.dismissPopup();
        if (!modalState().isNone() || ui().openFileMode || topMenu.isOpen() || uiSessionState.sidebar.focused || ui().searchEditorFocused)
            ui().searchModes.dismissPopup();
        rows = nextRows;
        cols = nextCols;
        saveAsMode = modalState().isSaveAs();
        saveOverwriteConfirmMode = modalState().isSaveOverwriteConfirm();
        recoveryConfirmMode = modalState().isRecoveryConfirm();
        quitConfirmMode = modalState().isQuitConfirm();
        closeTabConfirmMode = modalState().isCloseTabConfirm();
        helpHintsMode = modalState().isHelpHints();
        helpLicensesMode = modalState().isHelpLicenses();
        helpAuthorMode = modalState().isHelpAuthor();
        if (!helpHintsMode && !helpLicensesMode && !helpAuthorMode) {
            host.resetHelpScroll();
        }
        pendingOverwritePath = modalState().pendingOverwritePath();
        pendingCloseTabIndex = modalState().pendingCloseTabIndex();
        confirmMode = recoveryConfirmMode || modalState().isSettingsConfirm()
            || modalState().isSaveUtf8Confirm()
            || modalState().isOpenUtf16Confirm()
            || saveOverwriteConfirmMode
            || quitConfirmMode
            || closeTabConfirmMode;
        if (!ui().searchMode && (!ui().preview.active || !ui().preview.searchVisible)) {
            ui().searchModes.dismissPopup();
            ui().searchEditorFocused = false;
            host.searchFocusManager().deactivate(TerminalEditorApp.SEARCH_SCOPE_ID);
            searchBarPlacement = null;
        }
    }

    @Override
    public boolean renderFrame(TuiEventLoop.FrameTicket frameTicket) {
        if (pagedText.preparationBlocked()) return renderUnavailableFrame();
        if (!preparationReady) return false;
        unavailableFrame = null;
        try {
            boolean rendered = renderResidentFrame(frameTicket);
            if (rendered) { pagedText.preparationSucceeded(); unavailableFrame = null; }
            return rendered;
        } catch (dev.tuink.editor.document.TextReadPendingException missing) {
            if (!pagedText.prepare(missing) && pagedText.preparationBlocked()) return renderUnavailableFrame();
            return false;
        }
    }

    private Frame unavailableFrame;

    private boolean renderUnavailableFrame() {
        if (host.profileEnabled) {
            host.frameProfiler.beginFrame("source");
            host.frameProfiler.compositionFinished(false);
        }
        if (unavailableFrame == null) {
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            cancelDocumentPointerInteraction();
            ui().searchPresentation.cancel();
            gutterPreparation.cancel();
        }
        syntaxRetryAtNanos = Long.MIN_VALUE;
        String prompt = modalState().isQuitConfirm() || modalState().isCloseTabConfirm()
            ? "Unsaved changes: Y=Save, N=Discard, Esc=Cancel"
            : modalState().isSaveAs() ? "Save As: " + ui().saveAsInput.text() + "  Enter=Save, Esc=Cancel"
            : "Esc=Retry  Ctrl+Home/End=Navigate  Ctrl+Q=Quit";
        unavailableFrame = renderFrameController.renderUnavailableFrame(terminal.height(), terminal.width(), prompt);
        lastPreviewPrompt = prompt;
        return true;
    }

    private boolean renderResidentFrame(TuiEventLoop.FrameTicket frameTicket) {
        if (host.profileEnabled) {
            host.frameProfiler.beginFrame(sessionContext.activePresentation() instanceof PreviewTab ? "preview" : "source");
        }
        if (sessionContext.activePresentation() instanceof GitTextTab diff) {
            diff.configure(uiSessionState.tabWidthSetting, SearchController.toSearchOptions(ui().searchUi),
                markdownPreview.renderMemoryBudget(), options -> ui().searchUi = new SearchController.SearchUiOptions(
                    !options.caseInsensitive(), options.matchMode(), ui().searchUi.allTabs(), options.wholeWord()));
            diff.diffLayout(uiSessionState.diffLayoutSetting);
            diff.textOptions(uiSessionState.textOptions(dev.tuink.tui.flow.TextViewPreferences.View.DIFF));
            var prepared = WindowChrome.prepare(chromeInput(), null);
            Rect bounds = prepared.contentBounds(true);
            var content = diff.prepare(bounds, modalState().isNone() && !ui().openFileMode && !topMenu.isOpen() && !uiSessionState.sidebar.focused);
            var chrome = prepared.finish(new WindowChrome.Content(activeSurface(), bounds, diff.status(), new boolean[sessionContext.presentations().size()]));
            adoptChrome(chrome.layers()); searchBarPlacement = null; statusBarPlacement = null;
            deletedNoticePlacement = chrome.surface().deletedNotice(); externalNoticePlacement = chrome.surface().externalNotice();
            contentTopRow = bounds.y(); contentLeft = bounds.x(); contentRows = bounds.height(); contentCols = bounds.width();
            plan = null; lastPreviewPrompt = null;
            if (host.profileEnabled) host.frameProfiler.compositionFinished(true);
            lastPreviewFrame = renderFrameController.renderGitFrameIfNeeded(new GitFrameComposition(chrome.surface(), chrome.layers(), content, rows, cols, frameTicket.fullRedraw()));
            return true;
        }
        var readOnly = readOnlyView();
        if (readOnly != null) {
            var composition = prepareReadOnlyComposition(readOnly, frameTicket.fullRedraw());
            if (host.profileEnabled) host.frameProfiler.compositionFinished(false);
            lastPreviewFrame = renderFrameController.renderOpeningFrameIfNeeded(composition);
            lastPreviewPrompt = null;
            plan = null;
            return true;
        }
        if (sessionContext.activePresentation() instanceof PreviewTab preview) {
            var composition = preparePreviewComposition(preview, frameTicket.fullRedraw());
            if (host.profileEnabled) host.frameProfiler.compositionFinished(preview.uiState().preview.ready());
            lastPreviewFrame = renderFrameController.renderPreviewFrameIfNeeded(composition);
            lastPreviewPrompt = composition.surface().inlinePrompt().text();
            plan = null;
            return true;
        }
        lastPreviewFrame = null; lastPreviewPrompt = null;
        FrameComposition composition = prepareComposition(frameTicket.fullRedraw());
        if (host.profileEnabled) host.frameProfiler.compositionFinished(true);
        TerminalEditorApp.RenderFrameResult frameResult = renderFrameController.renderFrameIfNeeded(composition);
        plan = frameResult.plan();
        syntaxRetryAtNanos = renderPlanBuilder.hasPendingSyntaxWork() || renderPlanBuilder.hasPendingSearchWork()
            ? System.nanoTime() + SYNTAX_RETRY_DELAY_NANOS : Long.MIN_VALUE;
        return frameResult.rendered();
    }

    Frame previewFrame() { return unavailableFrame != null ? unavailableFrame : lastPreviewFrame; }
    String previewPromptText() { return lastPreviewPrompt; }

    private PreviewFrameComposition preparePreviewComposition(PreviewTab preview, boolean fullRedraw) {
        var frame = PreviewPresentationView.prepare(new PreviewPresentationView.Input(chromeInput(), preview,
            previewSource(preview), markdownPreview, fullRedraw));
        String resultNotice = preview.uiState().preview.takeResultNotice();
        if (!resultNotice.isEmpty()) notice().info(resultNotice);
        if (reportSearchError(preview.uiState().preview.searchFailure.message()) || !resultNotice.isEmpty()) {
            // A newly published persistent notice changes the reserved chrome
            // rows. Prepare the final placement with those same rows this turn.
            frame = PreviewPresentationView.prepare(new PreviewPresentationView.Input(chromeInput(), preview,
                previewSource(preview), markdownPreview, fullRedraw));
        }
        adoptChrome(frame.layers());
        searchBarPlacement = frame.search(); statusBarPlacement = null;
        deletedNoticePlacement = frame.surface().deletedNotice();
        externalNoticePlacement = frame.surface().externalNotice();
        contentTopRow = frame.contentTopRow();
        contentRows = frame.preview().bounds().height();
        contentCols = frame.preview().bounds().width();
        contentLeft = frame.preview().bounds().x();
        editorPointerRows = contentRows;
        return frame;
    }

    private OpeningFrameComposition prepareReadOnlyComposition(ReadOnlyView target, boolean fullRedraw) {
        if (target.searchOpen()) target.search().update(target.view().searchAvailable(), target.query().text(),
            SearchController.toSearchOptions(ui().searchUi));
        return prepareRangeComposition(target.view(), target.search(), target.query(), target.searchOpen(),
            target.partial != null && openingActive(), fullRedraw, target.projection());
    }

    private OpeningFrameComposition prepareRangeComposition(OpeningPreviewView view, PartialSearchController search,
            TextField query, boolean searchOpen, boolean cancel, boolean fullRedraw, SearchHitProjection projection) {
        var prepared = WindowChrome.prepare(chromeInput(), null);
        Rect bounds = prepared.contentBounds(true);
        Rect searchBounds = searchOpen && bounds.height() > 1 ? new Rect(bounds.x(), bounds.y(), bounds.width(), 1)
            : new Rect(0, 0, 0, 0);
        Rect body = new Rect(bounds.x(), bounds.y() + searchBounds.height(), bounds.width(),
            Math.max(0, bounds.height() - searchBounds.height()));
        search.tick();
        projection.collect();
        var hit = searchOpen && view.searchRevealAllowed() ? projection.resolve(view.searchAvailable(),
            search.selectedScope(), search.selected(), query.text(), SearchController.toSearchOptions(ui().searchUi)) : null;
        if (view.searchRevealAllowed()) view.displaySearchProjection(hit == null ? null : hit.text());
        else projection.cancel();
        if (hit != null)
            view.searchHighlight(query.text(), SearchController.toSearchOptions(ui().searchUi), hit.row(), hit.start(), hit.end());
        else view.searchHighlight(searchOpen ? query.text() : "", SearchController.toSearchOptions(ui().searchUi), -1, 0, 0);
        var content = view.prepare(body, prepared.textLayout().notification().bounds(), cancel && !notice().requiresAttention());
        String status = !searchOpen || query.text().isEmpty() ? view.status() : search.status();
        if (ui().partialView != null && ui().partialView.admitted() && view == ui().partialView.view)
            status = UiSymbols.label("Файл готов · только чтение · ") + status;
        if (searchOpen && view.highlightLimited()) status += UiSymbols.label(" · подсветка ограничена");
        if (logActive() && ui().log.failure() != null) status = UiSymbols.label("F5 — повтор подготовки · ") + ui().log.failure();
        var chrome = prepared.finish(new WindowChrome.Content(activeSurface(), content.body(), status,
            new boolean[sessionContext.presentations().size()]));
        adoptChrome(chrome.layers());
        searchBarPlacement = null; statusBarPlacement = null;
        contentTopRow = body.y(); contentRows = body.height(); contentCols = body.width(); contentLeft = body.x();
        var searchLine = OpeningFrameComposition.prepareSearch(searchBounds, query,
            UiSymbols.label("Enter — дальше · F5 обновить · F6 область · F7 Aa · F8 ") + ui().searchUi.matchMode() + UiSymbols.label(" · F9 слово"),
            searchOpen && modalState().isNone() && !ui().openFileMode && !topMenu.isOpen()
                && !uiSessionState.sidebar.focused);
        return new OpeningFrameComposition(chrome.surface(), chrome.layers(), content, searchBounds,
            query.text(), rows, cols, fullRedraw, searchLine);
    }

    private LogFrameComposition prepareLogComposition(boolean fullRedraw) {
        var prepared = WindowChrome.prepare(chromeInput(), null);
        Rect bounds = prepared.contentBounds(true);
        var log = ui().log;
        Rect search = log.searchOpen && bounds.height() > 1
            ? new Rect(bounds.x(), bounds.y(), bounds.width(), 1) : new Rect(0, 0, 0, 0);
        Rect contentBounds = new Rect(bounds.x(), bounds.y() + search.height(), bounds.width(),
            Math.max(0, bounds.height() - search.height()));
        var content = log.view.prepare(contentBounds, prepared.textLayout().notification().bounds(),
            !notice().requiresAttention());
        String status = log.exiting() ? UiSymbols.label("Подготовка редактора · только чтение") : log.view.status();
        if (log.failure() != null) status += UiSymbols.label(" · ") + log.failure();
        var chrome = prepared.finish(new WindowChrome.Content(activeSurface(), content.body(), status,
            new boolean[sessionContext.presentations().size()]));
        adoptChrome(chrome.layers());
        searchBarPlacement = null; statusBarPlacement = null;
        contentTopRow = contentBounds.y(); contentRows = contentBounds.height();
        contentCols = contentBounds.width(); contentLeft = contentBounds.x();
        return new LogFrameComposition(chrome.surface(), chrome.layers(), content, search,
            log.query.text(), rows, cols, fullRedraw);
    }

    /** Filename metadata is sufficient: capabilities never capture text or access storage. */
    private LanguageId presentationLanguage(WindowTab presentation) {
        DocumentResource resource = null;
        if (presentation instanceof TerminalEditorApp.EditorTab editor) resource = editor.uiState().log != null
            ? editor.uiState().log.resource : editor.state().getCurrentResource();
        else {
            var subject = documentSubject(presentation);
            if (subject != null) resource = subject.binding().resource();
        }
        return LanguageRegistry.forFileName(resource == null ? null : resource.nameHint());
    }

    ActiveSurface activeSurface() {
        WindowTab presentation = sessionContext.activePresentation();
        ActiveSurface.Kind kind = presentation.kind();
        UiModalState modal = modalState();
        ActiveSurface.ModalScope scope = globalModal(modal) ? ActiveSurface.ModalScope.WINDOW
            : modal.isNone() && !ui().openFileMode ? ActiveSurface.ModalScope.NONE : ActiveSurface.ModalScope.PRESENTATION;
        ActiveSurface.Focus focus = ActiveSurface.Focus.CONTENT;
        if (!modal.isNone() && !focusUi().blockingContentFocused)
            focus = (modal.isSaveAs() && host.saveAsFocusManager().focused().orElse(null) == SaveAsBarView.Target.FIELD
                || modal.isProjectSearchSettings() && uiSessionState.searchSettingsDialog != null
                    && uiSessionState.searchSettingsDialog.focusedField() != null
                || modal.isDocumentFormat() && ui().formatDialog != null && ui().formatDialog.focusedField() != null
                || modal.isGitDialog() && uiSessionState.gitDialog != null && !uiSessionState.gitDialog.busy
                    && uiSessionState.gitDialog.focusedField() != null
                || modal.isNotesDialog() && uiSessionState.notesDialog != null && !uiSessionState.notesDialog.busy
                    && uiSessionState.notesDialog.focusedField() != null
                || modal.isExplorerFiles() && explorerFiles.dialog() != null && !explorerFiles.mutating()
                    && explorerFiles.dialog().focus.focused().orElse(null) == ExplorerFileDialogView.Target.FIELD)
                ? ActiveSurface.Focus.EDITABLE_TEXT : ActiveSurface.Focus.CONTROL;
        else if (ui().openFileMode && !focusUi().blockingContentFocused)
            focus = ui().openFileFocusState.focus() == OpenFileInputRouter.Focus.LOCATION
                ? ActiveSurface.Focus.EDITABLE_TEXT : ActiveSurface.Focus.CONTROL;
        else if (modal.isNone() && uiSessionState.sidebar.focused)
            focus = !uiSessionState.sidebar.headerFocused && (uiSessionState.sidebar.content == SidebarState.Content.GIT_BRANCHES
                ? uiSessionState.sidebar.branches.focusedField() != null : (uiSessionState.sidebar.content == SidebarState.Content.NOTE_SEARCH && uiSessionState.sidebar.notesSearch.focusedField() != null
                        || uiSessionState.sidebar.content == SidebarState.Content.SEARCH && uiSessionState.sidebar.search.focusedField() != null))
                ? ActiveSurface.Focus.EDITABLE_TEXT : ActiveSurface.Focus.CONTROL;
        else if (modal.isNone() && presentation instanceof PreviewTab && ui().preview.searchVisible && !ui().searchEditorFocused)
            focus = previewQueryFocused() ? ActiveSurface.Focus.EDITABLE_TEXT : ActiveSurface.Focus.CONTROL;
        else if (modal.isNone() && presentation instanceof GitTextTab diff && diff.searchOpen() && diff.queryFocused)
            focus = diff.queryFieldFocused() ? ActiveSurface.Focus.EDITABLE_TEXT : ActiveSurface.Focus.CONTROL;
        else if (modal.isNone() && kind == ActiveSurface.Kind.SOURCE && ui().searchMode && !ui().searchEditorFocused)
            focus = SearchController.isSearchFieldFocus(host.currentSearchFocus())
                ? ActiveSurface.Focus.EDITABLE_TEXT : ActiveSurface.Focus.CONTROL;
        var readOnly = readOnlyView();
        if (modal.isNone() && !ui().openFileMode && !uiSessionState.sidebar.focused
            && readOnly != null && readOnly.searchOpen()) focus = ActiveSurface.Focus.EDITABLE_TEXT;
        boolean locked = readOnly != null || presentation instanceof TerminalEditorApp.EditorTab source
            && (source.documentSession().document().io().busy() || formatWorkflow.affects(source.documentSession()));
        return new ActiveSurface(presentation.presentationId(), kind, focus, scope,
            uiSessionState.readingModeSetting || kind != ActiveSurface.Kind.SOURCE, locked, documentIo.busy(),
            terminal.mouseAvailable(), sourceSyntax().available(), uiSessionState.wrapLinesSetting, presentationLanguage(presentation))
            .withExternal(currentDocumentSubject() != null && currentDocumentSubject().binding().version() != null
                    && !host.externalNotices.busy(TerminalEditorApp.documentId(presentation)),
                host.externalNotices.visible(TerminalEditorApp.documentId(presentation))
                    && !host.externalNotices.busy(TerminalEditorApp.documentId(presentation)),
                currentDocumentSubject() != null && currentDocumentSubject().canUndoExternal(),
                currentDocumentSubject() != null && currentDocumentSubject().canRedoExternal())
            .withLogMode(logActive())
            .withCapabilities(presentationCommands(presentation).capabilities());
    }

    private void applyUiIntent(InputActionDispatcher.Intent intent) {
        switch (intent) {
            case HELP_HINTS -> setModal(UiModalState.helpHints());
            case HELP_LICENSES -> setModal(UiModalState.helpLicenses());
            case HELP_AUTHOR -> setModal(UiModalState.helpAuthor());
            default -> { }
        }
    }

    private PresentationSyntaxPolicy.Source sourceSyntax() {
        return PresentationSyntaxPolicy.source(uiSessionState, host.theme);
    }

    private WindowChrome.Input chromeInput() {
        var notification = openingOwnerActive() && !notice().requiresAttention() ? openingUi.progress : notice();
        if (gitWrites.busy() && gitOperationContext() && !notice().requiresAttention()) {
            String message = gitOperation.view().message() + UiSymbols.label(" · F8: Current operation");
            if (!message.equals(gitProgress.message)) gitProgress.persistentInfo(message);
            notification = gitProgress;
        }
        if (logActive() && !notice().requiresAttention()) {
            if (ui().logNotification == null) ui().logNotification = host.new NotificationState();
            var log = ui().log;
            var progress = log.progress();
            if (progress == null && ui().pendingOpen != null) progress = ui().pendingOpen.operation().progress();
            String suffix = progress == null ? "" : logProgress(progress);
            String message = LogTailView.warning(suffix, Math.max(1, cols == 0 ? terminal.width() : cols));
            if (!message.equals(ui().logNotification.message)) ui().logNotification.persistentWarning(message);
            notification = ui().logNotification;
        }
        return new WindowChrome.Input(host, sessionContext, uiSessionState, this::activeSurface, ui(), focusUi(), modalState(), notification,
            startupRecoveryEntries.size(), rows, cols, topMenu, commandRouter, tabStrip);
    }

    private static String logProgress(dev.tuink.editor.storage.StorageOperation.Progress progress) {
        long unit = progress.totalBytes() >= 1024L * 1024 * 1024 ? 1024L * 1024 * 1024 : 1024L * 1024;
        String amount = String.format(java.util.Locale.ROOT, "%.1f", progress.completedBytes() / (double) unit);
        if (progress.totalBytes() >= 0) amount += String.format(java.util.Locale.ROOT, "/%.1f", progress.totalBytes() / (double) unit);
        return "Подготовка: " + amount.replace('.', ',') + (unit > 1024L * 1024 ? " ГиБ" : " МиБ");
    }

    private Rect blockingBounds() {
        // Bootstrap has no prepared owner yet; all subsequent input uses the published layers.
        return windowLayers == null ? NO_BLOCKING_BOUNDS : windowLayers.blockingBounds();
    }

    private void adoptChrome(FrameComposition.Layers layers) {
        windowLayers = Objects.requireNonNull(layers, "layers");
        tabBarPlacement = layers.tabBar();
        topMenuPlacement = layers.topMenu();
        saveAsBarPlacement = layers.saveAs();
        confirmBarPlacement = layers.confirm();
        openFileDialogPlacement = layers.openFile().dialog();
        openFileTreePlacement = layers.openFile().placement();
        helpOverlayPlacement = layers.help();
        formatPlacement = layers.format();
    }

    private boolean reportSearchError(String error) {
        if (error.equals(ui().reportedSearchError)) return false;
        ui().reportedSearchError = error;
        if (error.isEmpty()) return false;
        notice().error(error);
        return true;
    }

    private FrameComposition prepareComposition(boolean fullRedraw) {
        ui().searchPresentation.wakeup(eventLoop::invalidate);
        SearchPresentation.Snapshot searchSnapshot = ui().searchPresentation.resolve(
            ui().searchMode, ui().searchQueryInput.text(), ui().searchUi, host.toTabSessions(tabs), activeTabIndex);
        reportSearchError(searchSnapshot.error());
        if (host.profileEnabled) host.frameProfiler.searchNanos = host.frameProfiler.stopwatchNanos();
        var windowInput = chromeInput();
        SearchBarView searchBar = ui().searchMode ? SearchBarView.build(ui().searchQueryInput,
            ui().searchReplaceInput, WindowChrome.documentPane(windowInput).width(), ui().searchUi.caseSensitive(), ui().searchUi.matchMode(), ui().searchUi.allTabs(), ui().searchUi.wholeWord(), ui().searchModes) : null;
        var chromePreparation = WindowChrome.prepare(windowInput, searchBar);
        contentTopRow = chromePreparation.contentTopRow();
        searchBarPlacement = chromePreparation.search();
        deletedNoticePlacement = chromePreparation.deletedNotice();
        externalNoticePlacement = chromePreparation.externalNotice();
        int overlayRows = chromePreparation.prompt().height();
        engine.setTabWidth(uiSessionState.tabWidthSetting);
        EditorLayout editorLayout = null;
        for (int i = 0; i < 3; i++) {
            editorLayout = EditorLayout.resolve(
                model,
                engine.textLayout(),
                state,
                rows,
                cols,
                contentTopRow,
                overlayRows,
                uiSessionState.wrapLinesSetting,
                uiSessionState.wrapWordsSetting,
                uiSessionState.tabWidthSetting,
                blameEditorBounds(chromePreparation.contentBounds(true)), uiSessionState.textOptions(dev.tuink.tui.flow.TextViewPreferences.View.EDITOR).lineNumbers()
            );
            int topBefore = state.getTopLine();
            int segmentBefore = state.getTopWrapSegment();
            int leftBefore = state.getLeftVisualColumn();
            viewportController.ensureCursorVisible(
                engine,
                editorLayout.contentRows(),
                editorLayout.contentColumns(),
                uiSessionState.wrapLinesSetting,
                uiSessionState.wrapWordsSetting,
                uiSessionState.tabWidthSetting
            );
            if (topBefore == state.getTopLine()
                && segmentBefore == state.getTopWrapSegment()
                && leftBefore == state.getLeftVisualColumn()) {
                break;
            }
        }
        editorLayout = EditorLayout.resolve(
            model,
            engine.textLayout(),
            state,
            rows,
            cols,
            contentTopRow,
            overlayRows,
            uiSessionState.wrapLinesSetting,
            uiSessionState.wrapWordsSetting,
            uiSessionState.tabWidthSetting,
            blameEditorBounds(chromePreparation.contentBounds(true)), uiSessionState.textOptions(dev.tuink.tui.flow.TextViewPreferences.View.EDITOR).lineNumbers()
        );
        contentRows = editorLayout.contentRows();
        contentCols = editorLayout.contentColumns();
        contentLeft = editorLayout.scrollLayout().contentBounds().x();
        editorPointerRows = contentRows + editorLayout.horizontalScrollbarHeight();
        if (ui().searchEditorFocused && searchBarPlacement != null
            && (contentRows == 0 || contentCols == 0)) {
            ui().searchEditorFocused = false;
            host.searchFocusManager().next(searchBarPlacement.focusScope());
        }
        renderer.setPalette(host.styles);
        renderer.setHighlightActiveGutter(uiSessionState.highlightActiveGutterSetting);
        renderer.setHighlightCursorColumn(uiSessionState.textOptions(dev.tuink.tui.flow.TextViewPreferences.View.EDITOR).cursorColumn());
        renderer.setWhitespaceMode(uiSessionState.whitespaceModeSetting);
        renderer.setTabWidth(uiSessionState.tabWidthSetting);
        renderer.setIndentationStep(uiSessionState.whitespaceModeSetting == dev.tuink.tui.flow.WhitespaceMode.SIMPLIFIED
            ? model.spaceIndentStep() : 0);
        renderPlanBuilder.setIndentationGuidesEnabled(uiSessionState.whitespaceModeSetting == dev.tuink.tui.flow.WhitespaceMode.SIMPLIFIED);
        var decorations = sourceSyntax();
        renderPlanBuilder.setSyntaxStyleResolver(host.styles.syntax());
        renderPlanBuilder.setSyntaxHighlightingEnabled(decorations.enabled());
        renderPlanBuilder.setCommentSyntaxProfile(
            LanguageProfiles.resolveCommentSyntax(state.getCurrentResource() == null ? null : state.getCurrentResource().nameHint())
        );
        renderPlanBuilder.setBracketMatchingEnabled(decorations.bracketMatching());
        renderPlanBuilder.setRainbowBracketsEnabled(decorations.rainbowBrackets());
        renderPlanBuilder.setTabWidth(uiSessionState.tabWidthSetting);
        renderPlanBuilder.setDecorationStyles(
            host.styles.windows().renderSelection(),
            host.styles.windows().renderSearchMatch(),
            host.styles.windows().renderCurrentSearchMatch(),
            host.styles.syntax().bracketMatch(),
            host.styles.syntax().quoteMatch(),
            host.styles.syntax().unmatchedBracket(),
            host.styles.syntax().bracketDepths()
        );
        renderPlanBuilder.setGutterDiffResolver(engine.gutterDiffMarkers());
        configureBlameAnnotations();
        editorView.setTabWidth(uiSessionState.tabWidthSetting);
        editorView.setDragSelectedTextEnabled(uiSessionState.dragSelectedTextSetting && activeSurface().documentEditable());
        engine.setTabInsertMode(uiSessionState.tabInsertModeSetting);
        engine.setAutoIndentEnabled(uiSessionState.autoIndentSetting);
        engine.setAutoPairsEnabled(uiSessionState.autoPairsSetting);
        engine.setAutoListEnabled(uiSessionState.autoListSetting);
        String preparation = initialOpenRequest != null && Objects.equals(initialOpenView, sessionContext.activeViewId())
            ? initialOpenCaption() : pendingRecoveryRestore != null ? recoveryRestoreCaption() : pagedTextCaption;
        var status = !preparation.isEmpty()
            ? new DocumentStatusBarView.Placement(preparation, new Rect(0, rows - 1, 0, 1),
                new Rect(0, rows - 1, 0, 1), new Rect(0, rows - 1, 0, 1))
            : host.buildStatusBar(state, model, chromePreparation.documentPane().width(), uiSessionState.readingModeSetting,
                sessionContext.activePresentationIndex(), sessionContext.presentations().size(), searchSnapshot.summary()
                    + (ui().searchMode && renderPlanBuilder.searchHighlightLimited() ? UiSymbols.label(" · подсветка ограничена") : ""),
                activeDocument().document().formatSummary(), rows - 1);
        statusBarPlacement = new DocumentStatusBarView.Placement(status.text(),
            status.indentation().translate(chromePreparation.documentPane().x(), 0),
            status.encoding().translate(chromePreparation.documentPane().x(), 0),
            status.endings().translate(chromePreparation.documentPane().x(), 0));
        var chrome = chromePreparation.finish(new WindowChrome.Content(activeSurface(),
            new Rect(contentLeft, contentTopRow, contentCols, contentRows), statusBarPlacement.text(),
            searchSnapshot.tabMatchFlags()));
        adoptChrome(chrome.layers());
        FrameComposition composition = new FrameComposition(
            new FrameComposition.Document(renderPlanBuilder, model, state, editorLayout),
            chrome.surface(),
            new FrameComposition.Search(ui().searchMode, searchSnapshot.query(), searchSnapshot.options(),
                uiSessionState.autoSelectionHighlightSetting, searchBarPlacement, ui().searchEditorFocused),
            chrome.layers(), uiSessionState.wrapLinesSetting, uiSessionState.wrapWordsSetting, fullRedraw);
        return composition;
    }

    @Override
    public void frameEnded(boolean rendered) {
        systemClipboard.frameEnded();
        if (host.profileEnabled) {
            host.frameProfiler.endFrame(rendered);
        }
    }

    @Override
    public long nanosUntilWakeup(long nowNanos) {
        if (pagedText.readyToReplay()) return 0L;
        long explorerDeadline = TerminalEditorApp.earlierDeadline(uiSessionState.sidebar.nanosUntilWakeup(nowNanos),
            uiSessionState.sidebar.tree == null ? -1L : uiSessionState.sidebar.tree.nanosUntilWakeup(nowNanos));
        long deadline = TerminalEditorApp.earlierDeadline(projectSearch.nanosUntilWakeup(nowNanos), TerminalEditorApp.earlierDeadline(externalFiles.nanosUntilWakeup(nowNanos), TerminalEditorApp.earlierDeadline(explorerDeadline,
            TerminalEditorApp.earlierDeadline(contentWakeup(nowNanos),
                systemClipboard.busy() || resourcePresence.busy() || pagedText.busy() || ui().searchPresentation.busy()
                    ? SYNTAX_RETRY_DELAY_NANOS : -1L))));
        for (var tab : tabs) if (tab.uiState().log != null)
            deadline = TerminalEditorApp.earlierDeadline(deadline, tab.uiState().log.nanosUntilWakeup(nowNanos));
        for (var tab : tabs) deadline = TerminalEditorApp.earlierDeadline(deadline,
            tab.uiState().searchPresentation.nanosUntilWakeup(nowNanos));
        if (openingUi != null) deadline = TerminalEditorApp.earlierDeadline(deadline,
            openingUi.view.busy() || openingUi.view.pendingSearchWork() ? 20_000_000L : openingUi.search.nanosUntilWakeup(nowNanos));
        for (var tab : tabs) if (tab.uiState().partialView != null) {
            var partial = tab.uiState().partialView;
            deadline = TerminalEditorApp.earlierDeadline(deadline,
                partial.view.busy() || partial.projection.busy() || partial.view.pendingSearchWork() ? 20_000_000L : partial.search.nanosUntilWakeup(nowNanos));
        }
        deadline = TerminalEditorApp.earlierDeadline(deadline, searchNavigation.nanosUntilWakeup(nowNanos));
        deadline = TerminalEditorApp.earlierDeadline(deadline, notes.nanosUntilWakeup(nowNanos));
        deadline = TerminalEditorApp.earlierDeadline(deadline, repository.nanosUntilWakeup(nowNanos));
        deadline = TerminalEditorApp.earlierDeadline(deadline, fileHistoryRepository.nanosUntilWakeup(nowNanos));
        return TerminalEditorApp.earlierDeadline(deadline, tabStrip.drag.nanosUntilWakeup(nowNanos));
    }

    private long contentWakeup(long nowNanos) {
        if (logActive()) return TerminalEditorApp.earlierDeadline(notice().nanosUntilExpire(nowNanos),
            host.modalAttention().nanosUntilChange(nowNanos));
        if (!(sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab)) {
            long next = TerminalEditorApp.earlierDeadline(notice().nanosUntilExpire(nowNanos),
                host.modalAttention().nanosUntilChange(nowNanos));
            if (sessionContext.activePresentation() instanceof GitTextTab git)
                next = TerminalEditorApp.earlierDeadline(next, git.nanosUntilRepeat(nowNanos));
            boolean pending = ui().preview.pending != null || documentIo.busy()
                || ui().openFileTree != null && ui().openFileTree.loading();
            return TerminalEditorApp.earlierDeadline(next, pending ? SYNTAX_RETRY_DELAY_NANOS : -1L);
        }
        long presentationDeadline = TerminalEditorApp.earlierDeadline(
            TerminalEditorApp.earlierDeadline(notice().nanosUntilExpire(nowNanos),
                host.modalAttention().nanosUntilChange(nowNanos)),
            TerminalEditorApp.earlierDeadline(editorView.nanosUntilSelectionScroll(nowNanos),
                TerminalEditorApp.earlierDeadline(pagedText.preparationBlocked() ? -1L : engine.pendingGutterDiffWork() == null
                    ? engine.nanosUntilGutterDiffRefresh(nowNanos) : SYNTAX_RETRY_DELAY_NANOS,
                    syntaxRetryAtNanos == Long.MIN_VALUE ? -1L : Math.max(0L, syntaxRetryAtNanos - nowNanos)))
        );
        return TerminalEditorApp.earlierDeadline(
            TerminalEditorApp.earlierDeadline(presentationDeadline, host.nanosUntilFileAccessRefresh(nowNanos)),
            documentIo.busy() ? SYNTAX_RETRY_DELAY_NANOS : -1L);
    }

    private TerminalEditorApp.HelpOverlayPlacement currentHelpOverlay() {
        return helpHintsMode || helpLicensesMode || helpAuthorMode ? helpOverlayPlacement : null;
    }

    private void cancelDocumentPointerInteraction() {
        editorView.cancelMouseSelection();

    }

    private void cancelPointerCapture(PointerCaptureCancellation reason) {
        pointerCapture.cancel(pointerFrame(), reason);
    }

    static FocusScope<String, ListView.Action> helpContentScope(TerminalEditorApp.HelpOverlayPlacement help) {
        return FocusScope.single(HELP_CONTENT_POINTER_SCOPE, FocusResetPolicy.CLEARED,
            new RoutedTarget<>("content", help.content(), FocusSpace.root(help.viewport()), false,
                true));
    }

    private FocusScope<String, Void> documentPointerScope() {
        Rect bounds = plan == null ? new Rect(0, contentTopRow, cols, Math.max(0, editorPointerRows)) : plan.editorBounds();
        return FocusScope.single(DOCUMENT_POINTER_SCOPE, FocusResetPolicy.CLEARED,
            new RoutedTarget<>("document", new DocumentPointerTarget(bounds),
                FocusSpace.root(new Rect(0, 0, cols, rows)), false, plan != null));
    }

    private FocusScope<String, Void> previewPointerScope() {
        var preview = ui().preview;
        return FocusScope.single(PREVIEW_POINTER_SCOPE, FocusResetPolicy.CLEARED,
            new RoutedTarget<>("preview", new PreviewPointerTarget(preview),
                FocusSpace.root(new Rect(0, 0, cols, rows)), false, preview.ready()));
    }

    private final class PreviewPointerTarget implements PlacedPointerCapture<Void> {
        private final MarkdownPreviewState preview;
        PreviewPointerTarget(MarkdownPreviewState preview) { this.preview = preview; }
        @Override public Rect bounds() { return preview.bounds; }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState state) {}
        @Override public boolean pointerCaptureActive() { return preview.pointerCaptureActive(); }
        @Override public InteractionResult<Void> cancelPointerCapture(PointerCaptureCancellation reason) {
            preview.cancelPointerInteraction();
            return InteractionResult.<Void>handled().withPointerCapture(PointerCaptureRequest.RELEASE);
        }
        @Override public InteractionResult<Void> handle(TuiInputEvent event, FocusContext context) {
            if (!(event instanceof PointerEvent pointer) || !context.enabled()
                || !preview.bounds.contains(pointer.column(), pointer.row()) && !preview.pointerCaptureActive())
                return InteractionResult.ignored();
            dispatchContentInput(WindowInput.physical(pointer, currentRecipient()));
            return InteractionResult.<Void>handled().withPointerCapture(preview.pointerCaptureActive()
                ? PointerCaptureRequest.ACQUIRE : PointerCaptureRequest.RELEASE);
        }
    }

    private boolean previewQueryFocused() {
        return !ui().searchEditorFocused
            && ui().searchFocusManager.activeScopeId().filter(TerminalEditorApp.SEARCH_SCOPE_ID::equals).isPresent()
            && ui().searchFocusManager.focused().orElse(null) == SearchFocus.FIND;
    }

    private FocusScope<SearchFocus, SearchBarView.Action> previewSearchScope() {
        return ui().preview.searchBar() == null ? null : ui().preview.searchBar().focusScope();
    }

    private WindowPointerCapture.Frame pointerFrame() {
        WindowPointerCapture.Frame frame = WindowPointerCapture.frame(this);
        frame.addScope(tabPointerScope(), ignored -> {});
        var merge=mergePlacement();if(merge!=null)frame.addScope(merge.scope(),Runnable::run,modalState().isNone()&&!topMenu.isOpen()&&!ui().openFileMode);
        var explorer = uiSessionState.sidebar;
        var explorerCapture = explorer.placement != null ? explorer.placement : explorer.capturePlacement;
        if (explorerCapture != null) {
            boolean enabled = explorer.placement != null && modalState().isNone() && !ui().openFileMode && !topMenu.isOpen()
                && uiSessionState.mouseModeSetting && terminal.mouseAvailable();
            if (explorerCapture.tree() != null)
                frame.addScope(explorerCapture.treeScope(), this::applyExplorerAction, enabled);
            for (var header : explorerCapture.headers())
                frame.addScope(header.scope(), change -> applyPaletteAction(header.id(), change), enabled);
            for (var height : explorerCapture.heights())
                frame.addScope(height.scope(), change -> explorer.resizeHeight(height, change), enabled);
            if (explorerCapture.search() != null) frame.addScope(explorerCapture.search().scope(), explorer.search.focus,
                action -> applyProjectSearchAction(action, explorerCapture.search()), enabled);
            if (explorerCapture.notes() != null) frame.addScope(explorerCapture.notesScope(), notes::action, enabled);
            if (explorerCapture.git() != null) frame.addScope(explorerCapture.gitScope(), ignored -> eventLoop.invalidate(), enabled);
            if (explorerCapture.branches() != null) frame.addScope(explorerCapture.branchesScope(), ignored -> eventLoop.invalidate(), enabled);
            if (explorerCapture.history() != null) frame.addScope(explorerCapture.historyScope(), ignored -> eventLoop.invalidate(), enabled);
            if (explorerCapture.notesSearch() != null) frame.addScope(explorerCapture.notesSearch().scope(), explorer.notesSearch.focus,
                kind -> notes.searchAction(explorerCapture.notesSearch().action(kind)), enabled);
            frame.addScope(explorerCapture.dividerScope(), explorer::resize, enabled);
        }
        if (formatPlacement != null) {
            frame.addScope(formatPlacement.scope(), formatPlacement.state().focus, Runnable::run);
        }
        if (windowLayers != null && windowLayers.searchSettings() != null) {
            var dialog = windowLayers.searchSettings();
            frame.addScope(dialog.scope(), dialog.state().focus, Runnable::run);
        }
        if (windowLayers != null && windowLayers.gitDialog() != null) {
            var dialog = windowLayers.gitDialog();
            frame.addScope(dialog.scope(), dialog.state().focus, Runnable::run);
        }
        if (windowLayers != null && windowLayers.notesDialog() != null) {
            var dialog = windowLayers.notesDialog();
            frame.addScope(dialog.scope(), dialog.state().focus, Runnable::run);
        }
        if (windowLayers != null && windowLayers.explorerDialog() != null) {
            var dialog = windowLayers.explorerDialog();
            frame.addScope(dialog.scope(), dialog.state().focus, Runnable::run);
        }
        if (searchBarPlacement != null) {
            frame.addScope(searchBarPlacement.focusScope(), host.searchFocusManager(), action -> {
                if (ui().preview.active) applyPreviewSearchAction(action);
            }, (ui().searchMode || ui().preview.searchVisible) && modalState().isNone() && !ui().openFileMode && !topMenu.isOpen()
                    && uiSessionState.mouseModeSetting && terminal.mouseAvailable());
        }
        if (saveAsBarPlacement != null) {
            frame.addScope(saveAsBarPlacement.focusScope(), host.saveAsFocusManager(), ignored -> {},
                modalState().isSaveAs() && uiSessionState.mouseModeSetting && terminal.mouseAvailable());
        }
        if (topMenuPlacement != null) {
            frame.addScope(topMenuPlacement.captureScope(), action -> {
                if (action instanceof MenuBar.StateChanged<CommandInvocation> changed) {
                    topMenu.adopt(changed.state());
                }
            });
        }
        if (openFileDialogPlacement != null) {
            frame.addScope(openFileDialogPlacement.focusScope(), ui().openFileFocusState.manager(), ignored -> {});
            frame.addScope(openFileDialogPlacement.captureScope(), action -> {
                if (action instanceof FileTreeView.StateChanged changed) {
                    openFileTree().adopt(changed.state());
                    if (ui().choosingFolder) ui().openFileFocusState.selectDirectory(changed.state().selectedId());
                }
            });
        }
        TerminalEditorApp.HelpOverlayPlacement help = currentHelpOverlay();
        if (help != null) {
            frame.addScope(helpContentScope(help), action -> {
                if (action instanceof ListView.StateChanged changed) {
                    host.setHelpScrollState(changed.state());
                }
            });
        }
        if (sessionContext.activePresentation() instanceof PreviewTab) {
            frame.addScope(previewPointerScope(), ignored -> {});
        } else if (sessionContext.activePresentation() instanceof GitTextTab diff && diff.placement != null) {
            frame.addScope(gitTextPointerScope(diff), ignored -> eventLoop.invalidate(), modalState().isNone() && !topMenu.isOpen() && !ui().openFileMode);
        } else if (plan != null) {
            frame.addScope(documentPointerScope(), ignored -> {});
        }
        return frame;
    }

    private FocusScope<String, Void> tabPointerScope() {
        Rect bounds = tabBarPlacement == null ? new Rect(0, 1, 0, 0) : tabBarPlacement.bounds();
        boolean enabled = tabBarPlacement != null && tabBarPlacement.enabled() && uiSessionState.mouseModeSetting
            && terminal.mouseAvailable() && !topMenu.isOpen() && windowModal.isNone()
            && modalState().isNone() && !ui().openFileMode;
        return FocusScope.single("tab-drag", FocusResetPolicy.CLEARED,
            new RoutedTarget<>("tabs", new TabPointerTarget(bounds),
                FocusSpace.root(new Rect(0, 0, cols, rows)), false, enabled));
    }

    private final class TabPointerTarget implements PlacedPointerCapture<Void> {
        private final Rect bounds;
        TabPointerTarget(Rect bounds) { this.bounds = bounds; }
        @Override public Rect bounds() { return bounds; }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState state) {}
        @Override public boolean pointerCaptureActive() { return tabStrip.drag.active(); }
        @Override public InteractionResult<Void> cancelPointerCapture(PointerCaptureCancellation reason) {
            tabStrip.drag.cancel();
            return InteractionResult.<Void>handled().withPointerCapture(PointerCaptureRequest.RELEASE);
        }
        @Override public InteractionResult<Void> handle(TuiInputEvent event, FocusContext context) {
            if (!(event instanceof PointerEvent pointer) || !context.enabled()) return InteractionResult.ignored();
            tabStrip.drag.synchronize(tabBarPlacement.widgetPlacement(),
                sessionContext.presentations().stream().map(WindowTab::presentationId).toList());
            var drop = tabStrip.drag.handle(tabBarPlacement.widgetPlacement(), pointer, System.nanoTime());
            if (drop != null) sessionContext.movePresentation(drop.source(), drop.insertionIndex());
            return InteractionResult.<Void>handled().withPointerCapture(tabStrip.drag.active()
                ? PointerCaptureRequest.ACQUIRE : PointerCaptureRequest.RELEASE);
        }
    }

    /** A refused pointer command ends its gesture without terminating the editor loop. */
    private void runDocumentPointerAction(Runnable action) {
        try {
            if (engine == null) action.run();
            else engine.runViewAction(() -> { action.run(); return null; });
        } catch (DocumentEditLimitException refused) {
            cancelPointerCapture(PointerCaptureCancellation.RELEASE);
            cancelDocumentPointerInteraction();
            notice().error(refused.getMessage());
            eventLoop.invalidate();
        }
    }

    private void routeDocumentPointer(PointerEvent event) {
        var scope = ui().preview.active ? previewPointerScope() : documentPointerScope();
        var target = scope.target(ui().preview.active ? "preview" : "document").orElseThrow();
        InteractionResult<Void> result = target.placement().handle(event,
            new FocusContext(false, target.interactive(), target.space()));
        pointerCapture.observe(this, scope, target.id(), result);
    }

    private final class DocumentPointerTarget implements PlacedPointerCapture<Void> {
        private final Rect bounds;

        private DocumentPointerTarget(Rect bounds) { this.bounds = bounds; }
        @Override public Rect bounds() { return bounds; }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState state) {}
        @Override public boolean pointerCaptureActive() {
            return editorView.pointerCaptureActive();
        }
        @Override public InteractionResult<Void> cancelPointerCapture(PointerCaptureCancellation reason) {
            cancelDocumentPointerInteraction();
            return InteractionResult.<Void>handled().withPointerCapture(PointerCaptureRequest.RELEASE);
        }
        @Override public InteractionResult<Void> handle(TuiInputEvent event, FocusContext context) {
            if (!(event instanceof PointerEvent pointer) || !context.enabled()
                || !bounds.contains(pointer.column(), pointer.row()) && !editorView.pointerCaptureActive()) {
                return InteractionResult.ignored();
            }
            dispatchContentInput(WindowInput.physical(pointer, currentRecipient()));
            return InteractionResult.<Void>handled().withPointerCapture(pointerCaptureActive()
                ? PointerCaptureRequest.ACQUIRE : PointerCaptureRequest.RELEASE);
        }
    }

    private boolean documentPointerHit(PointerEvent mouse) {
        Rect bounds = ui().preview.active ? ui().preview.bounds
            : plan == null ? new Rect(contentLeft, contentTopRow, 0, 0) : plan.editorBounds();
        return bounds.contains(mouse.column(), mouse.row())
            && (TerminalEditorApp.modalInputKind(modalState(), ui().openFileMode) == ModalInputPolicy.Kind.NONE
                || blockingContentAvailable() && !blockingBounds().contains(mouse.column(), mouse.row()));
    }

    private boolean blockingContentAvailable() {
        return DialogCommandPolicy.mode(TerminalEditorApp.modalInputKind(modalState(), ui().openFileMode)).permitsContentFocus()
            && contentRows > 0 && contentCols > 0
            && !blockingBounds().contains(new Rect(contentLeft, contentTopRow, contentCols, contentRows));
    }

    private void clearBlockingControlFocus() {
        if (saveAsBarPlacement != null) {
            host.saveAsFocusManager().clear(saveAsBarPlacement.focusScope());
        }
        if (confirmBarPlacement != null) {
            host.confirmFocusManager().clear(confirmBarPlacement.focusScope());
        }
        TerminalEditorApp.HelpOverlayPlacement help = currentHelpOverlay();
        if (help != null) {
            host.helpFocusManager().clear(help.focusScope());
        }
    }

    private void focusDocument() {
        uiSessionState.sidebar.focused = false;
        if (TerminalEditorApp.modalInputKind(modalState(), ui().openFileMode) != ModalInputPolicy.Kind.NONE) {
            focusUi().blockingContentFocused = true;
            clearBlockingControlFocus();
        } else if (ui().searchMode || ui().preview.active && ui().preview.searchVisible) {
            ui().searchEditorFocused = true;
            if (ui().preview.active && previewSearchScope() != null) ui().searchFocusManager.clear(previewSearchScope());
            else if (searchBarPlacement != null) host.searchFocusManager().clear(searchBarPlacement.focusScope());
        }
    }

    private void focusFirstBlockingControl() {
        focusUi().blockingContentFocused = false;
        if (saveAsMode && saveAsBarPlacement != null) {
            DialogFocusTraversal.focusFirst(host.saveAsFocusManager(), saveAsBarPlacement.focusScope());
        } else if (confirmMode && confirmBarPlacement != null) {
            DialogFocusTraversal.focusFirst(host.confirmFocusManager(), confirmBarPlacement.focusScope());
        } else if (ui().openFileMode) {
            if (openFileDialogPlacement != null) {
                openFileTree().adopt(openFileTree().state().cancelPointerInteraction());
                openFileDialogPlacement.focusFirst(ui().openFileFocusState);
            }
        } else {
            TerminalEditorApp.HelpOverlayPlacement help = currentHelpOverlay();
            if (help != null) {
                DialogFocusTraversal.focusFirst(host.helpFocusManager(), help.focusScope());
            }
        }
    }

    private void advanceBlockingFocus(KeyStroke stroke) {
        boolean available = blockingContentAvailable();
        if (saveAsMode && saveAsBarPlacement != null) {
            focusUi().blockingContentFocused = DialogFocusTraversal.advance(host.saveAsFocusManager(),
                saveAsBarPlacement.focusScope(), focusUi().blockingContentFocused, available, stroke);
        } else if (confirmMode && confirmBarPlacement != null) {
            focusUi().blockingContentFocused = DialogFocusTraversal.advance(host.confirmFocusManager(),
                confirmBarPlacement.focusScope(), focusUi().blockingContentFocused, false, stroke);
        } else if (ui().openFileMode) {
            if (openFileDialogPlacement != null) {
                OpenFileInputRouter.Result result = OpenFileInputRouter.route(
                    openFileDialogPlacement, ui().openFileFocusState, stroke, System.nanoTime(),
                    TerminalEditorApp.OPEN_DIALOG_DOUBLE_CLICK_NANOS);
                openFileTree().adopt(result.state());
            }
            focusUi().blockingContentFocused = false;
        } else {
            TerminalEditorApp.HelpOverlayPlacement help = currentHelpOverlay();
            if (help != null) {
                focusUi().blockingContentFocused = DialogFocusTraversal.advance(host.helpFocusManager(),
                    help.focusScope(), focusUi().blockingContentFocused, available, stroke);
            }
        }
    }

    private void rejectDialogInput() {
        DialogInputPolicy.apply(DialogInputPolicy.Decision.BLOCK, this::focusFirstBlockingControl,
            () -> host.modalAttention().request(TerminalEditorApp.modalInputOwner(modalState(), ui().openFileMode), System.nanoTime()));
        editorView.cancelMouseSelection();

        eventLoop.invalidate();
    }

    private java.util.Optional<WindowInput> routeBlockingInput(TuiInputEvent event, CommandInvocation binding,
        TuinkCommand command, ModalInputPolicy.Kind kind) {
        if (kind == ModalInputPolicy.Kind.NONE) {
            return java.util.Optional.empty();
        }
        DialogMode mode = DialogCommandPolicy.mode(kind);
        if (event instanceof PointerEvent mouse) {
            if (!uiSessionState.mouseModeSetting || !terminal.mouseAvailable()) {
                return java.util.Optional.of(WindowInput.Consumed.INSTANCE);
            }
            boolean drag = mouse.kind() == PointerEvent.Kind.DRAG
                || mouse.kind() == PointerEvent.Kind.MOVE && mouse.button() == PointerEvent.Button.LEFT;
            if (mode.permitsContentFocus()
                && (documentPointerHit(mouse)
                    || (drag || mouse.kind() == PointerEvent.Kind.RELEASE)
                        && (focusUi().blockingContentFocused || editorView.pointerCaptureActive()))) {
                if (mouse.kind() == PointerEvent.Kind.PRESS && mouse.button() == PointerEvent.Button.LEFT)
                    focusDocument();
                return java.util.Optional.of(WindowInput.physical(mouse, currentRecipient()));
            }
            if (blockingBounds().contains(mouse.column(), mouse.row())) {
                if (mouse.kind() == PointerEvent.Kind.PRESS && mouse.button() == PointerEvent.Button.LEFT
                    && focusUi().blockingContentFocused) {
                    focusFirstBlockingControl();
                }
                return java.util.Optional.empty();
            }
            if (!mode.permitsContentFocus()) {
                if (mouse.kind() == PointerEvent.Kind.PRESS && mouse.button() != PointerEvent.Button.NONE
                    || mouse.kind() == PointerEvent.Kind.SCROLL_UP
                    || mouse.kind() == PointerEvent.Kind.SCROLL_DOWN
                    || mouse.kind() == PointerEvent.Kind.SCROLL_LEFT
                    || mouse.kind() == PointerEvent.Kind.SCROLL_RIGHT) {
                    rejectDialogInput();
                }
                return java.util.Optional.of(WindowInput.Consumed.INSTANCE);
            }
            return java.util.Optional.of(WindowInput.Consumed.INSTANCE);
        }
        TuiInputEvent focusEvent = isFocusTraversalCommand(command) ? KeyStroke.of(KeyStroke.Key.TAB) : event;
        if (DialogFocusTraversal.isTraversal(focusEvent)) {
            if (binding != null && isFocusTraversalCommand(command))
                return java.util.Optional.of(TerminalEditorApp.resolveEditorInput(commandRouter, event,
                    binding, null, currentRecipient()));
            advanceBlockingFocus((KeyStroke) focusEvent);
            editorView.cancelMouseSelection();
            eventLoop.invalidate();
            return java.util.Optional.of(WindowInput.Consumed.INSTANCE);
        }
        if (focusUi().blockingContentFocused && DialogCommandPolicy.cancels(kind, command)) {
            focusFirstBlockingControl();
            return java.util.Optional.empty();
        }
        if (confirmMode && command == TuinkCommand.DOCUMENT_SAVE
            && host.confirmPolicy(modalState()).shortcuts().decision(ConfirmationShortcuts.Key.SAVE) == ConfirmChoice.SAVE) {
            // The explicit save accelerator belongs to the confirmation even after source browsing.
            focusFirstBlockingControl();
            return java.util.Optional.empty();
        }
        DialogInputPolicy.Action action = DialogCommandPolicy.action(event, command);
        DialogInputPolicy.Target target = DialogCommandPolicy.target(kind, ui().openFileFocusState.focus(),
            host.saveAsFocusManager().focused().orElse(null), focusUi().blockingContentFocused);
        DialogInputPolicy.Decision decision = DialogCommandPolicy.decide(mode, target, action);
        if (decision == DialogInputPolicy.Decision.BLOCK) {
            rejectDialogInput();
            return java.util.Optional.of(WindowInput.Consumed.INSTANCE);
        }
        if (decision.consumed()) {
            return java.util.Optional.of(WindowInput.Consumed.INSTANCE);
        }
        if (focusUi().blockingContentFocused) {
            return java.util.Optional.of(TerminalEditorApp.resolveEditorInput(commandRouter, event,
                binding, null, currentRecipient()));
        }
        if (saveAsMode && ControlCommandRouter.owns(command)) {
            return java.util.Optional.empty();
        }
        if (ModalInputPolicy.blocked(kind, event, command, target,
            kind == ModalInputPolicy.Kind.CONFIRM ? host.confirmPolicy(modalState()).shortcuts()
                : ConfirmationShortcuts.STANDARD)) {
            rejectDialogInput();
            return java.util.Optional.of(WindowInput.Consumed.INSTANCE);
        }
        return java.util.Optional.empty();
    }

    private static boolean isFocusTraversalCommand(TuinkCommand command) {
        return command == TuinkCommand.EDIT_INSERT_TAB || command == TuinkCommand.SEARCH_FOCUS_NEXT;
    }

    private boolean searchVisible() {
        return modalState().isNone() && !ui().openFileMode
            && (ui().preview.active ? ui().preview.searchVisible : ui().searchMode);
    }

    private void advanceSearchFocus(KeyStroke event) {
        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        var scope = ui().preview.active ? previewSearchScope() : searchBarPlacement == null ? null : searchBarPlacement.focusScope();
        if (scope == null) return;
        ui().searchEditorFocused = DialogFocusTraversal.advance(ui().searchFocusManager,
            scope, ui().searchEditorFocused, contentRows > 0 && contentCols > 0, event);
        eventLoop.invalidate();
    }

    private boolean consumeSearchControlAction(SearchBarView.Action action) {
        if (action == SearchBarView.Action.MODE_MENU_CHANGED) return true;
        if (action == SearchBarView.Action.MODE_CHANGED) {
            ui().searchUi = SearchController.withMode(ui().searchUi, searchBarPlacement.modeValue()); return true;
        }
        if (action == SearchBarView.Action.CLOSE_REQUESTED) {
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            ui().searchMode = false;
            host.searchFocusManager().deactivate(TerminalEditorApp.SEARCH_SCOPE_ID);
            return true;
        }
        if (action == SearchBarView.Action.INPUT_REJECTED) {
            notice().error("Text is too large; nothing changed");
            return true;
        }
        SearchFocus toggle = TerminalEditorApp.toggleTarget(action);
        if (toggle != null) {
            ui().searchUi = SearchController.toggleFocusedSearchOption(ui().searchUi, toggle);
            return true;
        }
        return action == SearchBarView.Action.QUERY_CHANGED || action == SearchBarView.Action.REPLACEMENT_CHANGED;
    }

    private void executeSearchDocumentCommand(TuinkCommand command) {
        ActiveSurface surface = activeSurface();
        if (!surface.allows(command)) { notice().warning(surface.refusal(command)); return; }
        TabUiState source = ui();
        if (command.editsDocumentText() && rejectSavingDocumentEdit()) {
            return;
        }
        if ((command == TuinkCommand.SEARCH_REPLACE || command == TuinkCommand.SEARCH_REPLACE_ALL)
            && (searchBarPlacement == null || !searchBarPlacement.replacementContextVisible())) {
            notice().warning("Enlarge terminal to show Find and Replace fields before replacing");
            return;
        }
        if (command == TuinkCommand.CURSOR_PAGE_UP || command == TuinkCommand.CURSOR_PAGE_DOWN) {
            TerminalEditorApp.scrollDocumentViewport(model, engine.textLayout(), state, contentRows, contentCols,
                uiSessionState.wrapLinesSetting, uiSessionState.wrapWordsSetting,
                (command == TuinkCommand.CURSOR_PAGE_UP ? -1 : 1) * Math.max(1, contentRows),
                uiSessionState.tabWidthSetting);
            viewportController.onCommandResult(ViewportController.CursorPolicy.PAGE_SCROLL);
            return;
        }
        if (SearchController.isSearchActionFocus(host.searchFocusManager().focused().orElse(null))) {
            host.focusSearch(searchBarPlacement, SearchController.focusForAction(command));
        }
        var context = new SearchCommandHandler.Context(tabs.stream().map(TerminalEditorApp.EditorTab::documentSession).toList(), activeTabIndex,
            uiSessionState.readingModeSetting, ui().searchUi, ui().searchQueryInput.text(), ui().searchReplaceInput.text());
        boolean navigates = command == TuinkCommand.SEARCH_NEXT || command == TuinkCommand.SEARCH_PREVIOUS;
        if ((!context.readingMode() || navigates) && SearchCommandHandler.requiresDetached(context)) {
            executeDetachedSearch(command, context, source);
            return;
        }
        SearchCommandHandler.Result result;
        try {
            result = engine.runViewAction(() -> SearchCommandHandler.execute(command, context, this::revealCurrentSelection));
        } catch (dev.tuink.editor.document.TextReadPendingException missing) {
            executeDetachedSearch(command, context, source);
            return;
        }
        acceptSearchResult(result, source);
    }

    private void acceptSearchResult(SearchCommandHandler.Result result, TabUiState source) {
        if (result.activeTabIndex() != activeTabIndex
                && !prepareSearchNavigation(source, tabs.get(result.activeTabIndex()).uiState())) {
            return;
        }
        tabs.get(result.activeTabIndex()).viewportController().onCommandResult(result.cursorPolicy());
        if (result.activeTabIndex() != activeTabIndex) activateTab(result.activeTabIndex());
        if (result.status() != null && !result.status().isBlank()) {
            switch (result.statusLevel()) {
                case ERROR -> notice().error(result.status());
                case WARNING -> notice().warning(result.status());
                case INFO -> notice().info(result.status());
            }
        }
    }

    private <T> void performDetachedFind(TuinkCommand command, DetachedSearchNavigation.Work<T> work,
            Consumer<T> accept) {
        if (command != TuinkCommand.SEARCH_NEXT && command != TuinkCommand.SEARCH_PREVIOUS) {
            pagedText.perform(work::perform, accept); return;
        }
        long intent = inputIntentRevision;
        var fence = pagedTextFence();
        searchNavigation.perform(work, () -> !disposed && inputIntentRevision == intent && fence.getAsBoolean(),
            result -> pagedText.executeInput(() -> accept.accept(result), 128),
            failure -> notice().error("Search failed: " + failure.getMessage()));
    }

    private void executeDetachedSearch(TuinkCommand command, SearchCommandHandler.Context context, TabUiState source) {
        if (command == TuinkCommand.SEARCH_NEXT) {
            try {
                if (engine.runViewAction(() -> SearchCommandHandler.revealSelectedMatch(context, this::revealCurrentSelection))) {
                    acceptSearchResult(new SearchCommandHandler.Result(context.activeTabIndex(), 1, false,
                        ViewportController.CursorPolicy.FOLLOW_CURSOR, "Found next match", InputActionDispatcher.StatusLevel.INFO), source);
                    return;
                }
            } catch (dev.tuink.core.SearchException refused) {
                notice().error(refused.getMessage());
                return;
            }
        }
        if (command == TuinkCommand.SEARCH_NEXT || command == TuinkCommand.SEARCH_PREVIOUS) {
            executeDetachedTabSearch(command, context, source);
            return;
        }
        TuiDocumentSession target = context.documents().get(context.activeTabIndex());
        var document = target.document();
        var prepared = document.prepareDocumentEdit(document.commandTarget(target.viewId()),
            SearchCommandHandler.preparedCommand(command, context));
        notice().info(UiSymbols.label("Searching… Esc cancels"));
        performDetachedFind(command, operation -> SearchCommandHandler.performPrepared(prepared, operation), outcome -> {
            if (outcome.refusal() != null) { notice().error(outcome.refusal()); return; }
            var result = document.acceptDocumentEdit(prepared, outcome.completion());
            if (result instanceof dev.tuink.editor.command.DocumentCommandResult.Applied applied) {
                acceptSearchResult(SearchCommandHandler.preparedResult(command, context, applied), source);
            } else notice().info("Search cancelled because its document or view changed");
        });
    }

    private void executeDetachedTabSearch(TuinkCommand command, SearchCommandHandler.Context context, TabUiState source) {
        var targets = context.documents().stream().map(tab -> tab.document().commandTarget(tab.viewId())).toList();
        var snapshots = context.documents().stream().map(tab -> tab.document().snapshot()).toList();
        TuiDocumentSession active = context.documents().get(context.activeTabIndex());
        var activeView = active.document().view(active.viewId());
        boolean next = command == TuinkCommand.SEARCH_NEXT;
        int originatingIndex = context.activeTabIndex();
        String query = context.query();
        SearchOptions options = SearchController.toSearchOptions(context.options());
        var countedLines = source.searchPresentation.navigationIndex(query, options, context.options().allTabs(),
            host.toTabSessions(tabs), originatingIndex);
        notice().info(UiSymbols.label("Searching tabs… Esc cancels"));
        performDetachedFind(command, operation -> {
            var work = dev.tuink.core.SearchOperationContext.cancellable(Long.MAX_VALUE, operation::cancelled);
            if (context.options().allTabs())
                return searchNavigator.findAcrossSnapshots(snapshots, originatingIndex, activeView,
                    query, options, next, countedLines, operation, work);
            var found = searchNavigator.findAcrossSnapshots(List.of(snapshots.get(originatingIndex)), 0,
                activeView, query, options, next, countedLines, operation, work);
            return found == null ? null : new dev.tuink.core.TabSearch.ViewMatch(originatingIndex, found.cursor(), found.anchor());
        }, match -> {
            for (int index = 0; index < targets.size(); index++) {
                TuiDocumentSession tab = context.documents().get(index);
                if (!tab.document().ownsView(tab.viewId())
                        || !targets.get(index).equals(tab.document().commandTarget(tab.viewId()))) {
                    notice().info("Search cancelled because a document or view changed");
                    return;
                }
            }
            if (match == null) { notice().info("Not found"); return; }
            int index = match.tabIndex();
            if (index != activeTabIndex && !prepareSearchNavigation(source, tabs.get(index).uiState())) return;
            TuiDocumentSession tab = context.documents().get(index);
            var applied = tab.document().execute(targets.get(index), new DocumentCommand.Select(
                DocumentCommand.SelectionAction.RESTORE, match.cursor(), match.anchor()));
            if (applied instanceof dev.tuink.editor.command.DocumentCommandResult.Rejected) return;
            // Search controls were prepared above; publication below only changes owner identities.
            tabs.get(index).viewportController().onCommandResult(ViewportController.CursorPolicy.FOLLOW_CURSOR);
            if (index != activeTabIndex) activateTab(index);
            notice().info(next ? "Found next match" : "Found previous match");
        });
    }

    /** Explicit cross-tab search carries values into independent destination controls. */
    private boolean prepareSearchNavigation(TabUiState source, TabUiState destination) {
        try {
            TextField query = new TextField(TextField.PastePolicy.PRESERVE_TABS);
            TextField replacement = new TextField(TextField.PastePolicy.PRESERVE_TABS);
            if (!query.set(source.searchQueryInput.text()) || !replacement.set(source.searchReplaceInput.text())) {
                notice().error("Not enough memory to continue this search in another tab");
                return false;
            }
            SearchFocus focus = source.searchFocusManager.focused().orElse(SearchFocus.FIND);
            // The destination keeps its dialog and filename state. Only this
            // explicit search result replaces its search session; tab navigation does not.
            destination.searchQueryInput = query;
            destination.searchReplaceInput = replacement;
            destination.searchUi = source.searchUi;
            destination.searchMode = source.searchMode;
            destination.searchEditorFocused = source.searchEditorFocused;
            destination.pendingSearchFocus = focus;
            return true;
        } catch (OutOfMemoryError memory) {
            notice().error("Not enough memory to continue this search in another tab");
            return false;
        }
    }

    private boolean revealCurrentSelection() {
        int topBefore = state.getTopLine();
        int wrapBefore = state.getTopWrapSegment();
        int leftBefore = state.getLeftVisualColumn();
        EditorViewNavigation.ensureCursorVisible(engine, contentRows, contentCols,
            uiSessionState.wrapLinesSetting, uiSessionState.wrapWordsSetting);
        return topBefore != state.getTopLine() || wrapBefore != state.getTopWrapSegment()
            || leftBefore != state.getLeftVisualColumn();
    }

    private void handleDocumentPointer(PointerEvent mouse) {
        if (mouse.kind() != PointerEvent.Kind.RELEASE && (mouse.button() == PointerEvent.Button.OTHER
            || !uiSessionState.mouseModeSetting || !terminal.mouseAvailable())) return;
        if (documentPointerHit(mouse) && switch (mouse.kind()) {
            case PRESS, SCROLL_UP, SCROLL_DOWN, SCROLL_LEFT, SCROLL_RIGHT -> true;
            default -> false;
        }) ui().searchResultTarget = null;
        if (mouse.kind() == PointerEvent.Kind.PRESS && mouse.button() == PointerEvent.Button.LEFT
            && !documentPointerHit(mouse)) {
            editorView.cancelMouseSelection();
            return;
        }
        int leftBefore = state.getLeftVisualColumn();
        int topBefore = state.getTopLine();
        int wrapBefore = state.getTopWrapSegment();
        var result = editorView.handlePointer(mouse, engine, plan, rows, cols, contentRows, contentTopRow,
            TerminalEditorApp.shouldExtendEditorSelection(mouse));
        if (result.focusDocument()) focusDocument();
        if (result.textInteraction()) viewportController.onEditorTextInteraction();
        if (result.scroll().consumed()) {
            viewportController.onScrollbarInteraction(result.scroll(), leftBefore, state.getLeftVisualColumn(),
                topBefore, state.getTopLine());
            if (wrapBefore != state.getTopWrapSegment()) viewportController.onManualVerticalPan();
        }
    }

    @Override
    public void handlePoll(TuiEventLoop.Poll<TuiInputEvent> pollResult) {
        if (!host.profileEnabled || pollResult.event() == null) {
            handleInputPoll(pollResult);
            return;
        }
        long started = host.frameProfiler.inputStarted();
        try {
            handleInputPoll(pollResult);
        } finally {
            host.frameProfiler.inputHandled(started);
        }
    }

    private void handleInputPoll(TuiEventLoop.Poll<TuiInputEvent> pollResult) {
        TuiInputEvent inputEvent = pollResult.event();
        if (inputEvent == null) {
            return;
        }
        acceptWindowEvent(inputEvent);
    }

    /** Captures only owner identities and positions; it never reads document text. */
    private BooleanSupplier pagedPreparationFence() {
        WindowTab presentation = sessionContext.activePresentation();
        var source = presentation instanceof TerminalEditorApp.EditorTab editor ? editor.tabSession() : null;
        long revision = source == null ? 0 : source.model().revision();
        long generation = source == null ? 0 : source.engine().recoveryRevision();
        long navigation = source == null ? 0 : source.engine().navigationRevision();
        var viewport = source == null ? null : source.state().viewport();
        int rows = terminal.height(), cols = terminal.width(), tabWidth = uiSessionState.tabWidthSetting;
        boolean wrap = uiSessionState.wrapLinesSetting, words = uiSessionState.wrapWordsSetting;
        return () -> !disposed && sessionContext.activePresentation() == presentation
            && terminal.height() == rows && terminal.width() == cols && uiSessionState.tabWidthSetting == tabWidth
            && uiSessionState.wrapLinesSetting == wrap && uiSessionState.wrapWordsSetting == words
            && (source == null || source.model().revision() == revision && source.engine().recoveryRevision() == generation
                && source.engine().navigationRevision() == navigation && source.state().viewport().equals(viewport));
    }

    private BooleanSupplier pagedTextFence() {
        WindowTab presentation = sessionContext.activePresentation();
        UiRecipient recipient = currentRecipient();
        UiModalState modal = modalState();
        ActiveSurface surface = activeSurface();
        TextField field = clipboardField(surface);
        String value = field == null ? null : field.text();
        int cursor = field == null ? 0 : field.cursor();
        int start = field == null ? 0 : field.selectionStart();
        int end = field == null ? 0 : field.selectionEnd();
        TerminalEditorApp.EditorTab source = presentation instanceof TerminalEditorApp.EditorTab editor ? editor : null;
        TextModel document = source == null ? null : source.tabSession().model();
        EditorEngine editor = source == null ? null : source.tabSession().engine();
        long revision = document == null ? 0 : document.revision();
        long generation = editor == null ? 0 : editor.recoveryRevision();
        long view = editor == null ? 0 : editor.navigationRevision();
        return () -> !disposed && current(recipient) && sessionContext.activePresentation() == presentation
            && modal.equals(modalState()) && surface.focus() == activeSurface().focus()
            && (field == null || field.text().equals(value) && field.cursor() == cursor
                && field.selectionStart() == start && field.selectionEnd() == end)
            && (document == null || document.revision() == revision && editor.recoveryRevision() == generation
                && editor.navigationRevision() == view);
    }

    private static long retainedInputBytes(TuiInputEvent event) {
        if (event instanceof TextInput text) return 128L + 2L * text.text().length();
        if (event instanceof PasteEvent paste) return 128L + 2L * paste.text().length();
        return 128L;
    }

    private void acceptWindowEvent(TuiInputEvent inputEvent) {
        if (!(inputEvent instanceof ResizeEvent) && (!(inputEvent instanceof PointerEvent pointer)
            || switch (pointer.kind()) {
                case PRESS, SCROLL_UP, SCROLL_DOWN, SCROLL_LEFT, SCROLL_RIGHT -> true;
                default -> false;
            })) inputIntentRevision++;
        if (systemClipboard.deferInput(() -> {
            prepareTurn();
            acceptWindowEvent(inputEvent);
        })) return;
        if (searchNavigation.busy() && inputEvent instanceof KeyStroke key) {
            var intent = commandRouter.invocationFor(key).flatMap(binding -> TuinkCommand.fromId(binding.id())).orElse(null);
            if (intent == TuinkCommand.UI_ESCAPE || intent == TuinkCommand.APP_QUIT) searchNavigation.cancel();
        }
        if (pagedText.busy() && inputEvent instanceof KeyStroke stroke) {
            var intent = commandRouter.invocationFor(stroke).flatMap(binding -> TuinkCommand.fromId(binding.id())).orElse(null);
            if (intent == TuinkCommand.UI_ESCAPE || intent == TuinkCommand.APP_QUIT) {
                pagedText.cancel();
                if (pendingSave == null && closeState.phase() == ApplicationCloseWorkflow.Phase.SAVING)
                    closeState = ApplicationCloseWorkflow.cancel(closeState);
            }
        }
        if (pagedText.preparationBlocked() && inputEvent instanceof KeyStroke stroke
                && commandRouter.invocationFor(stroke).flatMap(binding -> TuinkCommand.fromId(binding.id()))
                    .filter(intent -> intent == TuinkCommand.UI_ESCAPE).isPresent()) {
            pagedText.resetPreparation(); unavailableFrame = null;
        }
        if (!logActive() && openingOwnerActive() && !openingUi.partial.searchOpen && modalState().isNone() && !topMenu.isOpen() && !ui().openFileMode
            && inputEvent instanceof KeyStroke stroke
            && commandRouter.invocationFor(stroke).flatMap(binding -> TuinkCommand.fromId(binding.id()))
                .filter(intent -> intent == TuinkCommand.UI_ESCAPE).isPresent()) {
            cancelPendingOpen();
            notice().info("Opening cancelled");
            eventLoop.invalidate();
            return;
        }
        long capturedIntent = inputIntentRevision;
        pagedText.executeInput(() -> {
            long previousIntent = executingInputIntent;
            executingInputIntent = capturedIntent;
            try {
                if (sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab editor) {
                    editor.tabSession().engine().runViewAction(() -> {
                        dispatchWindowInput(routeWindowInput(inputEvent)); return null;
                    });
                } else dispatchWindowInput(routeWindowInput(inputEvent));
            } finally {
                executingInputIntent = previousIntent;
                systemClipboard.synchronize();
            }
        }, retainedInputBytes(inputEvent));
    }

    private WindowInput routeReadOnlyInput(ReadOnlyView target, TuiInputEvent inputEvent) {
        if (inputEvent instanceof ResizeEvent) {
            target.view().cancelDrag();
            if (target.log != null) target.log.view.cancelDrag();
            collectDeferredOpening();
            return null;
        }
        if (!modalState().isNone() || topMenu.isOpen() || ui().openFileMode)
            return null;
        if (inputEvent instanceof PointerEvent pointer && uiSessionState.mouseModeSetting && terminal.mouseAvailable()) {
            if (target.log != null && pointer.kind() == PointerEvent.Kind.PRESS
                && pointer.button() == PointerEvent.Button.LEFT
                && target.log.disableBounds.contains(pointer.column(), pointer.row())) {
                disableLogMode(); return WindowInput.Consumed.INSTANCE;
            }
            if (target.partial != null && openingActive() && target.view().cancelPressed(pointer)) {
                cancelPendingOpen(); notice().info("Opening cancelled"); eventLoop.invalidate();
                return WindowInput.Consumed.INSTANCE;
            }
            if (target.view().pointer(pointer)) {
                focusDocument();
                if (target.log != null) {
                    target.log.view.pause();
                    target.log.history = !target.view().available().isTail(target.view().first());
                }
                collectDeferredOpening(); eventLoop.invalidate();
                return WindowInput.Consumed.INSTANCE;
            }
        }
        if (uiSessionState.sidebar.focused) return null;
        if (inputEvent instanceof KeyStroke key) {
            if (target.log != null && !target.searchOpen() && key.key() == KeyStroke.Key.F5) {
                target.log.retryHistory(); eventLoop.invalidate(); return WindowInput.Consumed.INSTANCE;
            }
            if (target.searchOpen() && (key.key() == KeyStroke.Key.F5 || key.key() == KeyStroke.Key.F6
                || key.key() == KeyStroke.Key.F7 || key.key() == KeyStroke.Key.F8 || key.key() == KeyStroke.Key.F9)) {
                rangeSearchShortcut(key, target.view(), target.search(), target.query());
                eventLoop.invalidate(); return WindowInput.Consumed.INSTANCE;
            }
        }
        if (inputEvent instanceof TextInput || inputEvent instanceof PasteEvent) {
            if (target.searchOpen()) {
                String value = inputEvent instanceof TextInput text ? text.text() : ((PasteEvent) inputEvent).text();
                if (value.length() + target.query().length() <= 4096
                    && (!(inputEvent instanceof PasteEvent paste) || !paste.truncated())) {
                    if (inputEvent instanceof PasteEvent) target.query().paste(value); else target.query().insert(value);
                    target.pause(); target.view().enableSearchReveal();
                    target.search().update(target.view().searchAvailable(), target.query().text(),
                        SearchController.toSearchOptions(ui().searchUi));
                }
                eventLoop.invalidate();
            }
            return WindowInput.Consumed.INSTANCE;
        }
        return null;
    }

    private WindowInput routeWindowInput(TuiInputEvent inputEvent) {
        if(gitChangingFiles&&modalState().isNone()&&!topMenu.isOpen()&&!(inputEvent instanceof ResizeEvent)
                &&!(sessionContext.activePresentation() instanceof GitTextTab)
                &&!(inputEvent instanceof KeyStroke key&&commandRouter.invocationFor(key).map(inv->inv.id().equals(TuinkCommand.MENU_GIT.id())).orElse(false)))
            return WindowInput.Consumed.INSTANCE;
        var readOnly = readOnlyView();
        if (readOnly != null) {
            var routed = routeReadOnlyInput(readOnly, inputEvent);
            if (routed != null) return routed;
        }
        if (unavailableFrame != null && pagedText.preparationBlocked() && inputEvent instanceof PointerEvent)
            return WindowInput.Consumed.INSTANCE;
        CommandInvocation binding = inputEvent instanceof KeyStroke stroke
            ? commandRouter.invocationFor(stroke).orElse(null) : null;
        if (binding != null && !commandRouter.accepts(binding)) return WindowInput.Consumed.INSTANCE;
        TuinkCommand navigationCommand = binding == null ? null : TuinkCommand.fromId(binding.id()).orElse(null);
        boolean cancelledCapture = pointerCapture.beforeInput(pointerFrame(), inputEvent);
        if (cancelledCapture && plan != null) {
            prepareComposition(false);
            eventLoop.invalidate();
        }
        if (navigationCommand == TuinkCommand.UI_ESCAPE && modalState().isNone() && !ui().openFileMode && !topMenu.isOpen() && gitSavePreparation.busy()) {
            gitSavePreparation.cancelRead(); notice().info("Save completed; Stage cancelled");
            synchronizeGitOperation(); eventLoop.invalidate(); return WindowInput.Consumed.INSTANCE;
        }
        if (inputEvent instanceof ResizeEvent) {
            ui().searchModes.dismissPopup(); uiSessionState.sidebar.search.dismissPopups();
            if (uiSessionState.searchSettingsDialog != null) uiSessionState.searchSettingsDialog.encodings.dismissPopup();
            tabStrip.invalidateLayout();
            host.setHelpScrollState(new ListView.State(-1, host.helpScrollState().firstVisibleIndex()));
            if (ui().openFileTree != null) ui().openFileTree.adopt(ui().openFileTree.state().cancelPointerInteraction());
            topMenu.adopt(topMenu.state().cancelPointerInteraction());
            return WindowInput.Consumed.INSTANCE;
        }
        if (inputEvent instanceof PointerEvent pointer && pointerCapture.active()) {
            if (!uiSessionState.mouseModeSetting || !terminal.mouseAvailable()) {
                cancelPointerCapture(PointerCaptureCancellation.DISABLED);
                return WindowInput.Consumed.INSTANCE;
            }
            if (pointerCapture.dispatch(pointerFrame(), pointer)) {
                eventLoop.invalidate();
                return WindowInput.Consumed.INSTANCE;
            }
        }
        if (inputEvent instanceof PointerEvent && (!uiSessionState.mouseModeSetting || !terminal.mouseAvailable()))
            return WindowInput.Consumed.INSTANCE;
        var localSearch = ui().preview.active ? ui().preview.searchBar() : searchBarPlacement;
        if (localSearch != null && localSearch.popupOpen() && searchVisible() && !topMenu.isOpen()) {
            if (navigationCommand == TuinkCommand.APP_QUIT || navigationCommand == TuinkCommand.PROJECT_SEARCH_OPEN
                || navigationCommand == TuinkCommand.EXPLORER_FOCUS || navigationCommand == TuinkCommand.EXPLORER_TOGGLE
                || windowTabCommand(navigationCommand) || navigationCommand == TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW) {
                localSearch.dismissPopup();
            } else {
                var result = localSearch.handlePopup(inputEvent);
                result.output().ifPresent(action -> {
                    if (ui().preview.active) applyPreviewSearchAction(action); else consumeSearchControlAction(action);
                });
                eventLoop.invalidate(); return WindowInput.Consumed.INSTANCE;
            }
        }
        if (uiSessionState.sidebar.placement != null && uiSessionState.sidebar.placement.menu() != null
            && routePaletteInput(inputEvent, navigationCommand)) return WindowInput.Consumed.INSTANCE;
        if(inputEvent instanceof PointerEvent pointer&&modalState().isNone()&&!topMenu.isOpen()&&!ui().openFileMode&&mergePlacement()!=null&&mergePlacement().input(pointer,pointerCapture,this)){eventLoop.invalidate();return WindowInput.Consumed.INSTANCE;}
        if (inputEvent instanceof PointerEvent pointer && deletedNoticePlacement != null && modalState().isNone()
            && !ui().openFileMode && !topMenu.isOpen()) {
            var dismissal = deletedNoticePlacement.handle(pointer, new FocusContext(false, true,
                FocusSpace.root(new Rect(0, 0, cols, rows))));
            if (dismissal.output().isPresent()) {
                if (dismissal.output().orElseThrow().equals(DeletedGitFileTab.RESTORE)
                    && sessionContext.activePresentation() instanceof DeletedGitFileTab deleted) restoreDeletedFile(deleted);
                else host.deletedNotices.dismiss(TerminalEditorApp.documentId(sessionContext.activePresentation()));
                eventLoop.invalidate();
                return WindowInput.Consumed.INSTANCE;
            }
        }
        if (modalState().isGitDialog()) {
            var dialog = windowLayers == null ? null : windowLayers.gitDialog();
            if (navigationCommand == TuinkCommand.APP_QUIT || navigationCommand == TuinkCommand.UI_ESCAPE && (dialog == null || !dialog.popupOpen())) {
                cancelGitDialog(); return WindowInput.Consumed.INSTANCE;
            }
            if (activeSurface().editableField() && (navigationCommand == TuinkCommand.EDIT_COPY
                || navigationCommand == TuinkCommand.EDIT_CUT || navigationCommand == TuinkCommand.EDIT_PASTE))
                return TerminalEditorApp.resolveEditorInput(commandRouter, inputEvent, binding, null, currentRecipient());
            if (dialog != null) {
                TuiInputEvent event = binding == null ? inputEvent : ControlCommandRouter.eventFor(navigationCommand).<TuiInputEvent>map(key -> key).orElse(inputEvent);
                handleGitDialog(dialog.handle(event, pointerCapture, this));
            }
            eventLoop.invalidate(); return WindowInput.Consumed.INSTANCE;
        }
        if (modalState().isNotesDialog()) {
            var dialog = windowLayers == null ? null : windowLayers.notesDialog();
            if (navigationCommand == TuinkCommand.APP_QUIT || navigationCommand == TuinkCommand.UI_ESCAPE && (dialog == null || !dialog.popupOpen())) {
                notes.cancel(); return WindowInput.Consumed.INSTANCE;
            }
            if (activeSurface().editableField() && (navigationCommand == TuinkCommand.EDIT_COPY
                || navigationCommand == TuinkCommand.EDIT_CUT || navigationCommand == TuinkCommand.EDIT_PASTE))
                return TerminalEditorApp.resolveEditorInput(commandRouter, inputEvent, binding, null, currentRecipient());
            if (dialog != null) {
                if (inputEvent instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS
                    && pointer.button() == PointerEvent.Button.RIGHT && uiSessionState.rightClickClipboardSetting
                    && clipboardFieldPointer(pointer, dialog.scope(), dialog.state().focus,
                        id -> Optional.ofNullable(dialog.state().field(id)), () -> {})) return WindowInput.Consumed.INSTANCE;
                TuiInputEvent event = binding == null ? inputEvent
                    : ControlCommandRouter.eventFor(navigationCommand).<TuiInputEvent>map(key -> key).orElse(inputEvent);
                notes.dialog(dialog.handle(event, pointerCapture, this));
            }
            eventLoop.invalidate(); return WindowInput.Consumed.INSTANCE;
        }
        if (modalState().isExplorerFiles()) {
            if (navigationCommand == TuinkCommand.APP_QUIT || navigationCommand == TuinkCommand.UI_ESCAPE) {
                closeExplorerFileDialog();
                return WindowInput.Consumed.INSTANCE;
            }
            if (activeSurface().editableField() && (navigationCommand == TuinkCommand.EDIT_COPY
                || navigationCommand == TuinkCommand.EDIT_CUT || navigationCommand == TuinkCommand.EDIT_PASTE))
                return TerminalEditorApp.resolveEditorInput(commandRouter, inputEvent, binding, null, currentRecipient());
            if (inputEvent instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS
                && pointer.button() == PointerEvent.Button.RIGHT && uiSessionState.rightClickClipboardSetting
                && windowLayers != null && windowLayers.explorerDialog() != null) {
                var dialog = windowLayers.explorerDialog();
                if (clipboardFieldPointer(pointer, dialog.scope(), dialog.state().focus,
                    id -> id == ExplorerFileDialogView.Target.FIELD ? Optional.of(dialog.state().field) : Optional.empty(), () -> {}))
                    return WindowInput.Consumed.INSTANCE;
            }
            if (windowLayers != null && windowLayers.explorerDialog() != null) {
                TuiInputEvent event = binding == null ? inputEvent
                    : DialogCommandPolicy.eventFor(navigationCommand).<TuiInputEvent>map(key -> key).orElse(inputEvent);
                var action = windowLayers.explorerDialog().handle(event, pointerCapture, this);
                if (action == ExplorerFileDialogView.Action.CANCEL) closeExplorerFileDialog();
                else if (action == ExplorerFileDialogView.Action.APPLY) {
                    confirmExplorerOperation();
                    uiSessionState.sidebar.mutating = explorerFiles.mutating();
                }
            }
            eventLoop.invalidate();
            return WindowInput.Consumed.INSTANCE;
        }
        if (modalState().isProjectSearchSettings()) {
            var openPicker = windowLayers == null ? null : windowLayers.searchSettings();
            if (openPicker != null && openPicker.popupOpen() && navigationCommand != TuinkCommand.APP_QUIT) {
                openPicker.handle(inputEvent, pointerCapture, this); eventLoop.invalidate(); return WindowInput.Consumed.INSTANCE;
            }
            if (navigationCommand == TuinkCommand.APP_QUIT || navigationCommand == TuinkCommand.UI_ESCAPE) {
                finishProjectSearchSettings(ProjectSearchSettingsDialog.Action.CANCEL); return WindowInput.Consumed.INSTANCE;
            }
            if (activeSurface().editableField() && (navigationCommand == TuinkCommand.EDIT_COPY
                || navigationCommand == TuinkCommand.EDIT_CUT || navigationCommand == TuinkCommand.EDIT_PASTE))
                return TerminalEditorApp.resolveEditorInput(commandRouter, inputEvent, binding, null, currentRecipient());
            var dialog = windowLayers == null ? null : windowLayers.searchSettings();
            if (dialog != null) {
                if (inputEvent instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS
                    && pointer.button() == PointerEvent.Button.RIGHT && uiSessionState.rightClickClipboardSetting
                    && clipboardFieldPointer(pointer, dialog.scope(), dialog.state().focus,
                        id -> Optional.ofNullable(dialog.state().field(id)), () -> {})) return WindowInput.Consumed.INSTANCE;
                TuiInputEvent event = binding == null ? inputEvent
                    : ControlCommandRouter.eventFor(navigationCommand).<TuiInputEvent>map(key -> key).orElse(inputEvent);
                finishProjectSearchSettings(dialog.handle(event, pointerCapture, this));
            }
            eventLoop.invalidate(); return WindowInput.Consumed.INSTANCE;
        }
        if (routePaletteInput(inputEvent, navigationCommand)) return WindowInput.Consumed.INSTANCE;
        if (routeGitInput(inputEvent, navigationCommand)) return WindowInput.Consumed.INSTANCE;
        if (routeNotesInput(inputEvent, navigationCommand)) return WindowInput.Consumed.INSTANCE;
        if (routeProjectSearchInput(inputEvent, navigationCommand)) return WindowInput.Consumed.INSTANCE;
        if (routeExplorerInput(inputEvent, navigationCommand)) return WindowInput.Consumed.INSTANCE;
        if (routeClipboardPointer(inputEvent)) return WindowInput.Consumed.INSTANCE;
        if (windowModal.isNone() && windowTabCommand(navigationCommand))
            return TerminalEditorApp.resolveEditorInput(commandRouter, inputEvent, binding, null, currentRecipient());
        if (routeTabChrome(inputEvent)) return WindowInput.Consumed.INSTANCE;
        if (navigationCommand == TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW
            && modalState().isNone() && !ui().openFileMode)
            return TerminalEditorApp.resolveEditorInput(commandRouter, inputEvent, binding, null, currentRecipient());
        if (modalState().isDocumentFormat()) {
            if (binding != null) return TerminalEditorApp.resolveEditorInput(commandRouter, inputEvent,
                binding, null, currentRecipient());
            if (!(inputEvent instanceof PointerEvent)
                || uiSessionState.mouseModeSetting && terminal.mouseAvailable()) {
                if (formatPlacement != null) {
                    DocumentFormatDialogView.Action action = formatPlacement.handle(inputEvent, pointerCapture, this);
                    if (action != DocumentFormatDialogView.Action.NONE)
                        return WindowInput.command(commandRouter, action == DocumentFormatDialogView.Action.APPLY
                            ? TuinkCommand.DOCUMENT_FORMAT_APPLY : TuinkCommand.DOCUMENT_FORMAT_CANCEL, currentRecipient());
                }
            }
            eventLoop.invalidate();
            return WindowInput.Consumed.INSTANCE;
        }
        if (inputEvent instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS
            && pointer.button() == PointerEvent.Button.LEFT && statusBarPlacement != null
            && modalState().isNone() && !ui().openFileMode && !topMenu.isOpen() && !ui().preview.active
            && uiSessionState.mouseModeSetting && terminal.mouseAvailable()) {
            boolean encoding = statusBarPlacement.encoding().contains(pointer.column(), pointer.row());
            boolean endings = statusBarPlacement.endings().contains(pointer.column(), pointer.row());
            boolean indentation = statusBarPlacement.indentation().contains(pointer.column(), pointer.row());
            if (encoding || endings || indentation) {
                invokeCommand(CommandInvocation.of(TuinkCommand.DOCUMENT_FORMAT.id()), currentRecipient());
                if (ui().formatDialog != null) ui().formatDialog.requestedFocus = encoding
                    ? DocumentFormatDialogView.Target.ENCODING
                    : endings ? DocumentFormatDialogView.Target.EOL : DocumentFormatDialogView.Target.INDENTATION;
                eventLoop.invalidate();
                return WindowInput.Consumed.INSTANCE;
            }
        }
        ModalInputPolicy.Kind blocker = TerminalEditorApp.modalInputKind(modalState(), ui().openFileMode);
        TuinkCommand physicalCommand = navigationCommand;
        var blocked = routeBlockingInput(inputEvent, binding, physicalCommand, blocker);
        if (blocked.isPresent()) return blocked.orElseThrow();
        if (TerminalEditorApp.searchOwnsRawInput(ui().searchMode, modalState(), ui().openFileMode, topMenu.isOpen())
            && !ui().searchEditorFocused
            && DialogCommandPolicy.decide(DialogMode.NON_BLOCKING,
                SearchController.isSearchFieldFocus(host.searchFocusManager().focused().orElse(null))
                    ? DialogInputPolicy.Target.TEXT_INPUT : DialogInputPolicy.Target.BUTTON,
                DialogCommandPolicy.action(inputEvent, physicalCommand)).consumed()) {
            return WindowInput.Consumed.INSTANCE;
        }
        boolean startsAction = !(inputEvent instanceof PointerEvent pointer) || switch (pointer.kind()) {
            case PRESS, SCROLL_UP, SCROLL_DOWN, SCROLL_LEFT, SCROLL_RIGHT -> true;
            default -> false;
        };
        if (!saveAsMode && !confirmMode && startsAction) {
            notice().clearErrorOnUserAction();
        }
        if (binding == null && searchVisible() && !topMenu.isOpen() && DialogFocusTraversal.isTraversal(inputEvent)) {
            advanceSearchFocus((KeyStroke) inputEvent); return WindowInput.Consumed.INSTANCE;
        }
        if (binding != null && !confirmMode && !topMenu.isOpen())
            return TerminalEditorApp.resolveEditorInput(commandRouter, inputEvent, binding, null, currentRecipient());
        eventLoop.invalidate();
        if (modalState().isHelpHints() || modalState().isHelpLicenses() || modalState().isHelpAuthor()) {
            boolean pointerAllowed = !(inputEvent instanceof PointerEvent)
                || uiSessionState.mouseModeSetting && terminal.mouseAvailable();
            if (pointerAllowed) {
                HelpOverlayInputRouter.Result helpInput = host.routeHelpOverlayInput(
                    currentHelpOverlay(), inputEvent, pointerCapture, this
                );
                if (helpInput.closeRequested()) {
                    host.helpFocusManager().deactivate(HelpOverlayInputRouter.Scope.HELP);
                    setModal(UiModalState.none());
                    return WindowInput.Consumed.INSTANCE;
                }
                if (helpInput.consumed()) {
                    return WindowInput.Consumed.INSTANCE;
                }
            }
        }
        TuinkCommand routedSaveAsCommand = null;
        if (saveAsMode) {
            if (inputEvent instanceof PointerEvent
                && (!uiSessionState.mouseModeSetting || !terminal.mouseAvailable())) {
                return WindowInput.Consumed.INSTANCE;
            }
            if (saveAsBarPlacement == null) {
                // Entering the modal always schedules a frame; keep
                // a malformed/custom runtime from leaking input.
                eventLoop.invalidate();
                return WindowInput.Consumed.INSTANCE;
            }
            String filenameBefore = ui().saveAsInput.text();
            SaveAsInputRouter.Result saveAsInputResult = SaveAsInputRouter.route(
                host.saveAsFocusManager(),
                saveAsBarPlacement,
                inputEvent, pointerCapture, this
            );
            routedSaveAsCommand = applySaveAsFieldAction(saveAsInputResult.action(), filenameBefore);
            if (inputEvent instanceof PointerEvent && saveAsInputResult.consumed()) {
                editorView.cancelMouseSelection();
            }
            if (routedSaveAsCommand == null && saveAsInputResult.consumed()) {
                return WindowInput.Consumed.INSTANCE;
            }
        }
        if (confirmMode) {
            if (inputEvent instanceof PointerEvent
                && (!uiSessionState.mouseModeSetting || !terminal.mouseAvailable())) {
                return WindowInput.Consumed.INSTANCE;
            }
            if (confirmBarPlacement == null) {
                // A modal transition always schedules a frame before
                // input. Capture defensively if a custom runtime
                // violates that ordering.
                eventLoop.invalidate();
                return WindowInput.Consumed.INSTANCE;
            }
            ConfirmBarInputRouter.Result confirmInput = ConfirmBarInputRouter.route(
                host.confirmFocusManager(),
                confirmBarPlacement,
                host.confirmPolicy(modalState()),
                binding == null ? inputEvent : DialogCommandPolicy.eventFor(physicalCommand)
                    .<TuiInputEvent>map(event -> event).orElse(inputEvent)
            );
            ConfirmationAction decision = confirmInput.decision();
            if (decision != null) {
                notice().clearErrorOnUserAction();
            }
            if (decision != null && inputEvent instanceof PointerEvent) {
                editorView.cancelMouseSelection();
            }
            if (decision != null) return WindowInput.command(commandRouter, confirmationCommand(decision), currentRecipient());
            if (confirmInput.consumed()) return WindowInput.Consumed.INSTANCE;
        }
        if (ui().openFileMode) {
            if (inputEvent instanceof PointerEvent
                && (!uiSessionState.mouseModeSetting || !terminal.mouseAvailable())) {
                return WindowInput.Consumed.INSTANCE;
            }
            if (openFileDialogPlacement == null) {
                eventLoop.invalidate();
                return WindowInput.Consumed.INSTANCE;
            }
            String locationBefore = ui().openFileFocusState.location().text();
            OpenFileInputRouter.Result openInput = OpenFileInputRouter.route(
                openFileDialogPlacement,
                ui().openFileFocusState,
                inputEvent,
                System.nanoTime(),
                TerminalEditorApp.OPEN_DIALOG_DOUBLE_CLICK_NANOS, pointerCapture, this
            );
            if (!locationBefore.equals(ui().openFileFocusState.location().text())) ui().pickerNotice = null;
            openFileTree().adopt(openInput.state());
            if (inputEvent instanceof PointerEvent && openInput.consumed()) {
                editorView.cancelMouseSelection();
            }
            if (openInput.intent() != null) {
                applyPickerIntent(openInput.intent());
                return WindowInput.Consumed.INSTANCE;
            }
            if (openInput.consumed()) {
                return WindowInput.Consumed.INSTANCE;
            }
            // The open-file dialog is modal even when a pointer
            // misses every current-frame control.
            editorView.cancelMouseSelection();
            return WindowInput.Consumed.INSTANCE;
        }
        CommandInvocation routedMenuCommand = null;
        CommandRouter.RoutedCommand routedMenuResult = null;
        if (modalState().isNone() && !ui().openFileMode) {
            boolean pointerAllowed = !(inputEvent instanceof PointerEvent)
                || uiSessionState.mouseModeSetting && terminal.mouseAvailable();
            if (!pointerAllowed && topMenu.isOpen()) {
                return WindowInput.Consumed.INSTANCE;
            }
            if (pointerAllowed) {
                if (topMenuPlacement == null) {
                    if (topMenu.isOpen()) {
                        eventLoop.invalidate();
                        return WindowInput.Consumed.INSTANCE;
                    }
                } else {
                    boolean menuWasOpen = topMenu.isOpen();
                    TopMenuInputRouter.Result menuInput = TopMenuInputRouter.route(
                        topMenu,
                        topMenuPlacement,
                        commandRouter,
                        inputEvent, pointerCapture, this
                    );
                    if (!menuWasOpen && topMenu.isOpen()) gitSelection.opened(captureGitSelection());
                    if (inputEvent instanceof PointerEvent && menuInput.consumed()) {
                        editorView.cancelMouseSelection();
                    }
                    if (menuInput.unavailable() != null) {
                        var command = TuinkCommand.fromId(menuInput.unavailable().id()).orElse(null);
                        var availability = activeSurface().availability(command);
                        notice().warning(availability.enabled() ? "Command is not available here" : availability.reason());
                        eventLoop.invalidate();
                        return WindowInput.Consumed.INSTANCE;
                    }
                    routedMenuCommand = menuInput.command();
                    if (routedMenuCommand != null) {
                        routedMenuResult = commandRouter.dispatch(routedMenuCommand)
                            .orElse(null);
                    } else if (menuInput.consumed()) {
                        return WindowInput.Consumed.INSTANCE;
                    }
                }
            }
        }
        SearchBarView.Action routedSearchAction = null;
        if (TerminalEditorApp.searchOwnsRawInput(
            ui().searchMode,
            modalState(),
            ui().openFileMode,
            topMenu.isOpen(),
            routedMenuCommand != null
        )) {
            if (inputEvent instanceof PointerEvent
                && (!uiSessionState.mouseModeSetting || !terminal.mouseAvailable())) {
                return WindowInput.Consumed.INSTANCE;
            }
            if (searchBarPlacement == null) {
                // Search activation schedules a frame before input;
                // capture defensively if a custom runtime violates it.
                eventLoop.invalidate();
                return WindowInput.Consumed.INSTANCE;
            }
            SearchInputRouter.Result searchInput = !ui().searchEditorFocused
                || inputEvent instanceof PointerEvent
                ? SearchInputRouter.route(host.searchFocusManager(), searchBarPlacement, inputEvent, pointerCapture, this)
                : new SearchInputRouter.Result(false, null);
            if (inputEvent instanceof PointerEvent pointer
                && pointer.kind() == PointerEvent.Kind.PRESS
                && pointer.button() == PointerEvent.Button.LEFT
                && searchInput.consumed()
                && host.searchFocusManager().focused().isPresent()) {
                ui().searchEditorFocused = false;
                uiSessionState.sidebar.focused = false;
            }
            if (inputEvent instanceof PointerEvent && searchInput.consumed()) {
                editorView.cancelMouseSelection();
            }
            SearchBarView.Action searchAction = searchInput.action();
            if (consumeSearchControlAction(searchAction)) {
                return WindowInput.Consumed.INSTANCE;
            }
            routedSearchAction = searchAction;
            if (routedSearchAction == null && searchInput.consumed()) {
                return WindowInput.Consumed.INSTANCE;
            }
        }
        TuinkCommand routedSearchCommand = TerminalEditorApp.searchCommand(routedSearchAction);
        CommandInvocation pendingCommand = routedMenuCommand != null
            ? routedMenuCommand
            : routedSearchCommand != null
            ? CommandInvocation.of(routedSearchCommand.id())
            : routedSaveAsCommand == null ? binding : null;

        if (routedMenuCommand != null && routedMenuResult == null) return WindowInput.Consumed.INSTANCE;
        if (pendingCommand == null && routeGitTextInput(inputEvent)) return WindowInput.Consumed.INSTANCE;
        return routedSaveAsCommand != null
            ? WindowInput.command(commandRouter, routedSaveAsCommand, currentRecipient())
            : TerminalEditorApp.resolveEditorInput(commandRouter, inputEvent, pendingCommand, routedMenuResult, currentRecipient());
    }

    private static TuinkCommand confirmationCommand(ConfirmationAction action) {
        return switch (action) {
            case ConfirmChoice choice -> switch (choice) {
                case SAVE -> TuinkCommand.DIALOG_CONFIRM_SAVE;
                case DISCARD -> TuinkCommand.DIALOG_CONFIRM_DISCARD;
                case CANCEL -> TuinkCommand.DIALOG_CONFIRM_CANCEL;
            };
            case ConfirmationAction.Command command -> switch (command) {
                case QUIT -> TuinkCommand.APP_QUIT;
            };
        };
    }

    private static ConfirmChoice confirmationChoice(TuinkCommand command) {
        return switch (command) {
            case DIALOG_CONFIRM_SAVE -> ConfirmChoice.SAVE;
            case DIALOG_CONFIRM_DISCARD -> ConfirmChoice.DISCARD;
            case DIALOG_CONFIRM_CANCEL -> ConfirmChoice.CANCEL;
            default -> null;
        };
    }

    private boolean currentInput(WindowInput input) {
        UiRecipient recipient = switch (input) {
            case WindowInput.Command command -> command.recipient();
            case WindowInput.Text text -> text.recipient();
            case WindowInput.Gesture gesture -> gesture.recipient();
            case WindowInput.Consumed ignored -> null;
        };
        return recipient != null && current(recipient) && (recipient.scope() == UiRecipient.Scope.WINDOW
            || recipient.presentationId().equals(sessionContext.activePresentation().presentationId()));
    }

    private void dispatchWindowInput(WindowInput key) {
        if (!currentInput(key)) return;
        if (key instanceof WindowInput.Command command) { executeResolvedCommand(command); return; }
        if (key instanceof WindowInput.Gesture gesture && gesture.motion() instanceof WindowInput.Pointer pointer) {
            if (modalState().isNone() && ui().preview.active && ui().preview.searchVisible
                && (ui().preview.searchField.captures(pointer.event())
                    || ui().preview.searchBar() != null && ui().preview.searchBar().focusScope().targets().stream().anyMatch(
                        target -> target.placement().bounds().contains(pointer.event().column(), pointer.event().row())))
                && routePreviewSearchOwner(key)) return;
            routeDocumentPointer(pointer.event()); return;
        }
        if (ui().preview.active && ui().preview.searchVisible && routePreviewSearchOwner(key)) return;
        dispatchContentInput(key);
    }

    /** Semantic entry shared by chrome controls and programmatic application invocations. */
    void invokeCommand(CommandInvocation invocation, UiRecipient recipient) {
        inputIntentRevision++;
        if (systemClipboard.deferInput(() -> {
            prepareTurn();
            invokeCommand(invocation, recipient);
        })) return;
        try {
            commandRouter.dispatch(invocation).ifPresent(route ->
                executeResolvedCommand(new WindowInput.Command(invocation, route, recipient)));
        } finally {
            systemClipboard.synchronize();
        }
    }

    private void executeResolvedCommand(WindowInput.Command key) {
        executeResolvedCommand(key, true);
    }

    /** Mouse clipboard gestures resolve a real text owner before entering the common command path. */
    private boolean routeClipboardPointer(TuiInputEvent event) {
        if (!uiSessionState.rightClickClipboardSetting || !(event instanceof PointerEvent pointer)
            || pointer.kind() != PointerEvent.Kind.PRESS || pointer.button() != PointerEvent.Button.RIGHT
            || !pointer.modifiers().isEmpty() || topMenu.isOpen()) return false;

        if (modalState().isSaveAs() && saveAsBarPlacement != null
            && clipboardFieldPointer(pointer, saveAsBarPlacement.focusScope(), host.saveAsFocusManager(),
                saveAsBarPlacement::field, () -> focusUi().blockingContentFocused = false)) return true;
        if (modalState().isNone() && ui().openFileMode && openFileDialogPlacement != null
            && clipboardFieldPointer(pointer, openFileDialogPlacement.focusScope(), ui().openFileFocusState.manager(),
                id -> id == OpenFileDialogView.Control.LOCATION
                    ? java.util.Optional.of(openFileDialogPlacement.location()) : java.util.Optional.empty(),
                () -> { focusUi().blockingContentFocused = false;
                    ui().openFileFocusState.focus(OpenFileInputRouter.Focus.LOCATION); })) return true;
        if (modalState().isNone() && !ui().openFileMode) {
            if (ui().preview.active && ui().preview.searchVisible
                && previewSearchScope() != null && clipboardFieldPointer(pointer, previewSearchScope(), ui().searchFocusManager,
                    id -> id == SearchFocus.FIND ? java.util.Optional.of(ui().preview.searchField) : Optional.empty(),
                    () -> ui().searchEditorFocused = false)) return true;
            if (!ui().preview.active && ui().searchMode && searchBarPlacement != null
                && clipboardFieldPointer(pointer, searchBarPlacement.focusScope(), host.searchFocusManager(),
                    searchBarPlacement::field, () -> ui().searchEditorFocused = false)) return true;
        }

        if (!documentPointerHit(pointer)) return false;
        if (ui().preview.active) {
            var preview = ui().preview;
            if (!preview.ready() || !preview.scrollbars().layout().contentBounds().contains(pointer.column(), pointer.row())) return false;
            focusDocument();
            return pointerClipboardAction(preview.selection.snapshot().selected(), preview.selection::collapseSelection);
        }
        if (plan == null || !dev.tuink.tui.ui.EditorScrollbars.from(plan, rows, cols, contentTopRow).layout().contentBounds()
            .contains(pointer.column(), pointer.row())) return false;
        focusDocument();
        return pointerClipboardAction(state.hasSelection(), () -> {
            Position caret = state.getCursor();
            activeDocument().execute(new DocumentCommand.Select(DocumentCommand.SelectionAction.RESTORE,
                new TextPosition(caret.line(), caret.col()), null));
        });
    }

    private <K, A> boolean clipboardFieldPointer(PointerEvent pointer, FocusScope<K, A> scope,
        FocusManager<K> focus,
        Function<K, Optional<TextField>> fields, Runnable focusOwner) {
        var target = ClipboardPointerRouter.fieldAt(scope, pointer, fields).orElse(null);
        if (target == null) return false;
        focus.focus(scope, target.id());
        focusOwner.run();
        return pointerClipboardAction(target.field().hasSelection(), target.field()::collapseSelection);
    }

    private boolean pointerClipboardAction(boolean selected, Runnable collapseSelection) {
        if (selected) {
            long before = host.clipboard.revision();
            invokeCommand(CommandInvocation.of(TuinkCommand.EDIT_COPY.id()), currentRecipient());
            if (host.clipboard.revision() != before) runDocumentPointerAction(collapseSelection);
        } else if (activeSurface().allows(TuinkCommand.EDIT_PASTE)) {
            invokeCommand(CommandInvocation.of(TuinkCommand.EDIT_PASTE.id()), currentRecipient());
        }
        eventLoop.invalidate();
        return true;
    }

    /** A late clipboard receipt may never paste into a replacement document or field. */
    private BooleanSupplier clipboardTarget(WindowInput.Command key, ActiveSurface surface) {
        WindowTab presentation = sessionContext.activePresentation();
        UiModalState modal = modalState();
        TextField field = clipboardField(surface);
        String text = field == null ? null : field.text();
        int cursor = field == null ? 0 : field.cursor();
        int start = field == null ? 0 : field.selectionStart();
        int end = field == null ? 0 : field.selectionEnd();
        TextModel document = field == null && presentation instanceof TerminalEditorApp.EditorTab source
            ? source.tabSession().model() : null;
        long revision = document == null ? 0 : document.revision();
        EditorState view = document == null ? null : ((TerminalEditorApp.EditorTab) presentation).tabSession().state();
        Position caret = view == null ? null : view.getCursor();
        Position anchor = view == null ? null : view.getSelectionAnchor();
        return () -> {
            if (disposed || !currentInput(key) || sessionContext.activePresentation() != presentation) return false;
            ActiveSurface current = activeSurface();
            // Other tabs may finish I/O while this read waits. Only the target and its
            // current editing permission can revoke the paste, not window-wide runtime state.
            return surface.kind() == current.kind() && surface.focus() == current.focus()
                && surface.modalScope() == current.modalScope() && current.allows(TuinkCommand.EDIT_PASTE)
                && modal.equals(modalState()) && clipboardField(current) == field
                && (field == null || text.equals(field.text()) && cursor == field.cursor()
                    && start == field.selectionStart() && end == field.selectionEnd())
                && (document == null || revision == document.revision() && caret.equals(view.getCursor())
                    && Objects.equals(anchor, view.getSelectionAnchor()));
        };
    }

    private TextField clipboardField(ActiveSurface surface) {
        if (!surface.editableField()) return null;
        if (modalState().isDocumentFormat()) return ui().formatDialog == null ? null : ui().formatDialog.focusedField();
        if (modalState().isGitDialog()) return uiSessionState.gitDialog == null ? null : uiSessionState.gitDialog.focusedField();
        if (modalState().isNotesDialog()) return uiSessionState.notesDialog == null ? null : uiSessionState.notesDialog.focusedField();
        if (modalState().isProjectSearchSettings()) return uiSessionState.searchSettingsDialog.focusedField();
        if (modalState().isNone() && !ui().openFileMode && uiSessionState.sidebar.focused
            && (uiSessionState.sidebar.content == SidebarState.Content.SEARCH || uiSessionState.sidebar.content == SidebarState.Content.NOTE_SEARCH))
            return uiSessionState.sidebar.content == SidebarState.Content.NOTE_SEARCH ? uiSessionState.sidebar.notesSearch.focusedField() : uiSessionState.sidebar.search.focusedField();
        if (modalState().isExplorerFiles()) return explorerFiles.dialog().field;
        if (modalState().isSaveAs()) return ui().saveAsInput;
        if (ui().openFileMode) return ui().openFileFocusState.location();
        var readOnly = readOnlyView();
        if (readOnly != null && readOnly.searchOpen()) return readOnly.query();
        if (surface.preview()) return ui().preview.searchField;
        return host.currentSearchFocus() == SearchFocus.REPLACE ? ui().searchReplaceInput : ui().searchQueryInput;
    }

    void openFolder(Path folder) {
        notesFolderSetupPending = false;
        notesFolderPickerOwner = null;
        cancelFolderInspection(null);
        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        cancelDocumentPointerInteraction();
        uiSessionState.openProject(folder);
        folderPaletteIntent = inputIntentRevision; folderPaletteGeneration = uiSessionState.project.generation();
        notesDirectoryContext = uiSessionState.project.root();
        notes.openProject(notesDirectoryContext);
        projectSearch.reset();
        uiSessionState.sidebar.search.scope = null;
        tabStrip.invalidateLayout();
        eventLoop.invalidate();
    }

    private List<dev.tuink.project.search.jvm.JvmSearchSources.Buffer> projectSearchBuffers() {
        var result = new java.util.ArrayList<dev.tuink.project.search.jvm.JvmSearchSources.Buffer>();
        Path root = uiSessionState.project.root();
        if (root == null) return result;
        var captured = new java.util.HashSet<dev.tuink.editor.document.DocumentId>();
        for (var tab : tabs) {
            var document = tab.documentSession().document();
            if (!captured.add(document.documentId())) continue;
            if (document.binding().resource() != null && !(document.binding().resource().storage() instanceof JvmDocumentStorage)) continue;
            Path named = JvmDocumentStorage.pathOf(document.binding().resource());
            if (named == null) continue;
            // Physical root/alias membership belongs to the worker's filesystem inventory.
            result.add(new dev.tuink.project.search.jvm.JvmSearchSources.Buffer(document.binding(), document.snapshot(), document.reopenMode()));
        }
        return result;
    }

    private boolean projectSearchFocused() {
        var sidebar = uiSessionState.sidebar;
        return sidebar.visible && sidebar.focused && sidebar.content == SidebarState.Content.SEARCH;
    }

    /** UI context only: repository and vault discovery remain on their workers. */
    private Path directoryContext() {
        var project = uiSessionState.project;
        if (project.root() != null) return directoryContext = project.root();
        if (sessionContext.activePresentation() instanceof GitTextTab tab) {
            if (tab.repositoryDirectory != null) directoryContext = tab.repositoryDirectory;
        } else {
            Path file = currentPresentationPath(); directoryContext = file == null ? null : file.getParent();
        }
        return directoryContext;
    }

    private static Path repositoryDirectory(dev.tuink.workbench.git.RepositoryCoordinator coordinator) {
        String folder = coordinator.observation().workingFolder();
        return folder == null ? null : Path.of(java.net.URI.create(folder));
    }

    private Path fileHistoryPath() {
        if (sessionContext.activePresentation() instanceof GitOperationTab || sessionContext.activePresentation() instanceof GitCapabilitiesTab) return null;
        var subject = currentDocumentSubject();
        return subject == null ? currentPresentationPath() : JvmDocumentStorage.boundPhysicalPath(subject.binding());
    }
    private Path gitPaletteDirectory(TuinkCommand command) {
        Path file = command == TuinkCommand.FILE_HISTORY ? fileHistoryPath() : null;
        return command == TuinkCommand.FILE_HISTORY ? file == null ? null : file.getParent() : directoryContext();
    }

    private record LanguageAnchor(Path path, String anchor, long intent) {}
    private record NavigationRead(dev.tuink.editor.language.LanguageNavigation navigation,
                                  dev.tuink.editor.language.LanguageId language, String name) {}
    private LanguageAnchor pendingLanguageAnchor;

    private void synchronizeActiveLanguage() {
        if (!(sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab source) || source.uiState().log != null) return;
        var resource = source.state().getCurrentResource();
        String name = resource == null ? null : resource.nameHint();
        if (dev.tuink.editor.language.LanguageRegistry.forFileName(name) != dev.tuink.editor.language.LanguageId.UNKNOWN) {
            source.uiState().contentLanguage = dev.tuink.editor.language.LanguageId.UNKNOWN;
            return;
        }
        var module = dev.tuink.language.LanguageModules.detect(name, source.tabSession().model().lineText(0));
        if (source.uiState().contentLanguage == module.language()) return;
        var builder = source.documentSession().newRenderPlanBuilder(new dev.tuink.render.SemanticHighlighterAdapter(module.highlighter(sourceSyntax().codeLanguages())));
        source.uiState().contentLanguage = module.language();
        sessionContext.update(source.withRenderPlanBuilder(builder));
        renderPlanBuilder = builder;
    }

    private boolean handleAutoformat(TuinkCommand command) {
        if (command != TuinkCommand.EDIT_AUTOFORMAT) return false;
        topMenu.close();
        var source = gitSource();
        if (source == null || !activeSurface().documentWritable()) {
            notice().warning("Use a writable source tab to format indentation"); return true;
        }
        if (documentIo.busy() || source.documentSession().document().io().busy()) {
            notice().info("A file operation is already in progress"); return true;
        }
        var recipient = currentRecipient();
        notice(recipient).info(UiSymbols.label("Formatting indentation… Esc cancels"));
        long revision = notice(recipient).revision();
        formatWorkflow.autoformat(source.documentSession(), () -> !disposed && current(recipient), outcome -> {
            if (!current(recipient)) return;
            if (outcome.succeeded()) UiEffects.notice(notice(recipient), SaveWorkflow.Notice.success(outcome.message()), revision);
            else notice(recipient).error(outcome.message());
            eventLoop.invalidate();
        });
        eventLoop.invalidate();
        return true;
    }

    private boolean handleLanguageNavigation(TuinkCommand command) {
        if (command != TuinkCommand.LANGUAGE_SYMBOLS && command != TuinkCommand.LANGUAGE_DEFINITION
            && command != TuinkCommand.LANGUAGE_REFERENCE && command != TuinkCommand.LANGUAGE_NEXT_SYMBOL
            && command != TuinkCommand.LANGUAGE_PREVIOUS_SYMBOL) return false;
        var source = gitSource();
        if (source == null || !activeSurface().allows(command) || documentIo.busy()) return true;
        readLanguageNavigation(source, command, null);
        return true;
    }

    private void readLanguageNavigation(TerminalEditorApp.EditorTab source, TuinkCommand command, String anchor) {
        topMenu.close();
        var snapshot = source.documentSession().document().snapshot();
        var path = JvmDocumentStorage.pathOf(source.state().getCurrentResource());
        var position = source.state().getCursor();
        long intent = inputIntentRevision;
        var operation = dev.tuink.editor.storage.StorageOperation.untracked();
        documentIo.submit(() -> {
            var view = snapshot.forRead(operation);
            var module = dev.tuink.language.LanguageModules.detect(path == null ? null : path.getFileName().toString(), view.lineText(0));
            var navigation = module.navigation(view, operation);
            String name = "";
            if (command == TuinkCommand.LANGUAGE_DEFINITION) {
                CharSequence line = view.lineText(position.line());
                name = dev.tuink.language.LanguageNames.at(module.language(), line, position.col());
            }
            return new NavigationRead(navigation, module.language(), name);
        }, result -> {
            if (disposed || inputIntentRevision != intent || !(sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab active)
                || !active.documentSession().viewId().equals(source.documentSession().viewId())
                || source.tabSession().model().revision() != snapshot.revision()
                || !Objects.equals(path, JvmDocumentStorage.pathOf(source.state().getCurrentResource()))) return;
            if (result.failure() != null) { notice().warning("Cannot analyze document navigation: " + result.failure().getMessage()); return; }
            var navigation = result.value().navigation();
            if (command == TuinkCommand.LANGUAGE_REFERENCE) {
                var caret = new dev.tuink.editor.document.TextPosition(position.line(), position.col());
                var references = navigation.references().stream().filter(reference -> reference.range().start().compareTo(caret) <= 0
                    && reference.range().end().compareTo(caret) > 0).toList();
                if (references.isEmpty()) { notice().info("No literal file reference at the cursor"); return; }
                var reference = references.getFirst();
                Path base = reference.documentRelative() ? path == null ? null : path.getParent() : uiSessionState.project.root();
                if (reference.path().isEmpty()) { selectLanguageSymbol(source, navigation, navigation.symbols().stream()
                    .filter(symbol -> symbol.anchor().equals(decodeReference(reference.anchor()))).toList()); return; }
                try {
                    String decoded = reference.documentRelative() ? decodeReference(reference.path()) : reference.path();
                    Path target = Path.of(decoded);
                    if (base == null && !target.isAbsolute()) { notice().info("Open a folder to resolve this working-directory path"); return; }
                    if (!target.isAbsolute()) target = base.resolve(target);
                    target = target.toAbsolutePath().normalize();
                    if (!reference.anchor().isEmpty()) pendingLanguageAnchor = new LanguageAnchor(target, reference.anchor(), inputIntentRevision);
                    var resultOpen = FilePickerOpenWorkflow.apply(new OpenFileInputRouter.OpenFile(target),
                        uiSessionState.sidebar.tree, host.toTabSessions(tabs), sessionContext.activeTabIndex(),
                        () -> TuiDocumentSession.create(host.clipboard), dev.tuink.editor.storage.DocumentOpenMode.DETECT);
                    applyOpenFileResult(currentRecipient(), resultOpen, -1,
                        new FileOpenContext(FileOpenContext.Origin.REFERENCE, inputIntentRevision));
                } catch (IllegalArgumentException invalid) { notice().warning("Invalid file reference"); }
                return;
            }
            var symbols = navigation.symbols();
            if (anchor != null) symbols = symbols.stream().filter(symbol -> symbol.anchor().equals(decodeReference(anchor))).toList();
            else if (command == TuinkCommand.LANGUAGE_DEFINITION) {
                String name = result.value().name();
                symbols = symbols.stream().filter(symbol -> dev.tuink.language.LanguageNames.matches(
                    result.value().language(), symbol.name(), name)).toList();
            } else if (command == TuinkCommand.LANGUAGE_NEXT_SYMBOL) {
                symbols = symbols.stream().filter(symbol -> symbol.position().line() > position.line()).limit(1).toList();
            } else if (command == TuinkCommand.LANGUAGE_PREVIOUS_SYMBOL) {
                symbols = symbols.stream().filter(symbol -> symbol.position().line() < position.line())
                    .sorted(java.util.Comparator.comparingInt((dev.tuink.editor.language.LanguageNavigation.Symbol symbol) -> symbol.position().line()).reversed())
                    .limit(1).toList();
            }
            if (anchor == null && command == TuinkCommand.LANGUAGE_SYMBOLS && !symbols.isEmpty()) showLanguageSymbols(source, navigation, symbols);
            else selectLanguageSymbol(source, navigation, symbols);
            eventLoop.invalidate();
        });
        notice().info(dev.tuiframe.text.UiSymbols.label("Reading document symbols…"));
        eventLoop.invalidate();
    }

    private static String decodeReference(String value) {
        try { return java.net.URLDecoder.decode(value.replace("+", "%2B"), java.nio.charset.StandardCharsets.UTF_8); }
        catch (IllegalArgumentException invalid) { return value; }
    }

    private void selectLanguageSymbol(TerminalEditorApp.EditorTab source, dev.tuink.editor.language.LanguageNavigation navigation,
                                     List<dev.tuink.editor.language.LanguageNavigation.Symbol> symbols) {
        if (symbols.isEmpty()) { notice().info(navigation.limited() ? "No target in the analyzed document prefix" : "No document-local target found"); return; }
        if (symbols.size() > 1) { showLanguageSymbols(source, navigation, symbols); return; }
        revealSource(source, symbols.getFirst().position()); focusDocument(); eventLoop.invalidate();
    }

    private void showLanguageSymbols(TerminalEditorApp.EditorTab source, dev.tuink.editor.language.LanguageNavigation navigation,
                                    List<dev.tuink.editor.language.LanguageNavigation.Symbol> symbols) {
        var path = JvmDocumentStorage.pathOf(source.state().getCurrentResource());
        showGitInspection(new LanguageSymbolsTab(path, symbols, navigation.limited(), this::copyGitText, symbol -> {
            var currentSource = sessionContext.source(source.documentSession().viewId());
            if (currentSource == null || currentSource.tabSession().model().revision() != navigation.revision()) {
                notice().info("Document changed. Open its symbols again"); return;
            }
            activateTab(tabs.indexOf(currentSource)); revealSource(currentSource, symbol.position()); focusDocument(); eventLoop.invalidate();
        }));
    }

    private void settleLanguageAnchor() {
        var pending = pendingLanguageAnchor;
        if (pending == null || documentIo.busy()) return;
        if (pending.intent() != inputIntentRevision) { pendingLanguageAnchor = null; return; }
        if (sessionContext.activePresentation() instanceof PreviewTab preview && pending.path().equals(currentPresentationPath())) {
            pendingLanguageAnchor = null;
            readPreviewLanguageAnchor(preview, pending);
            return;
        }
        var source = gitSource();
        if (source == null || !pending.path().equals(JvmDocumentStorage.pathOf(source.state().getCurrentResource()))) return;
        pendingLanguageAnchor = null;
        readLanguageNavigation(source, TuinkCommand.LANGUAGE_SYMBOLS, pending.anchor());
    }

    private void readPreviewLanguageAnchor(PreviewTab preview, LanguageAnchor pending) {
        var snapshot = previewSource(preview).text();
        long generation = preview.generation();
        var operation = dev.tuink.editor.storage.StorageOperation.untracked();
        documentIo.submit(() -> {
            var view = snapshot.forRead(operation);
            return dev.tuink.language.LanguageModules.detect(pending.path().getFileName().toString(), view.lineText(0))
                .navigation(view, operation);
        }, result -> {
            if (disposed || sessionContext.activePresentation() != preview || preview.generation() != generation
                || pending.intent() != inputIntentRevision) return;
            if (result.failure() != null) { notice().warning("Cannot read document anchor: " + result.failure().getMessage()); return; }
            var navigation = result.value();
            var current = previewSource(preview).text();
            if (!current.documentId().equals(navigation.document()) || current.revision() != navigation.revision()) return;
            var target = navigation.symbols().stream().filter(symbol -> symbol.anchor().equals(decodeReference(pending.anchor()))).findFirst();
            if (target.isEmpty()) { notice().info("Document anchor not found"); return; }
            preview.uiState().preview.sourceCaret(navigation.document(), navigation.revision(), target.get().position());
            focusDocument(); eventLoop.invalidate();
        });
    }

    private void showGitInspection(GitTextTab tab) {
        sessionContext.addProjection(tab);
        activatePresentation(sessionContext.presentations().indexOf(tab));
        focusDocument(); eventLoop.invalidate();
    }

    private GitSelectionActions.Selection inspectGitSelection(GitSelectionActions.Selection selected) {
        var target=selected.refTarget();
        if(target==null)return selected;
        var actions=new java.util.ArrayList<>(selected.actions());
        actions.add(new GitSelectionActions.ContentAction("commit-details","Commit details",true,()->gitWorkflow.details(target)));
        actions.add(new GitSelectionActions.ContentAction("verify-signature","Verify signature...",!uiSessionState.gitWriteBusy,()->gitAdvanced.verify(target)));
        actions.add(new GitSelectionActions.ContentAction("compare-a","Use as comparison A",true,()->{
            gitCompareA=target;gitCompareB=null;notice().info("Comparison A: @"+target.commitId().substring(0,12));eventLoop.invalidate();
        }));
        boolean same=gitCompareA!=null&&gitCompareA.location().equals(target.location());
        actions.add(new GitSelectionActions.ContentAction("compare-b","Compare A to this commit...",same,()->{
            gitCompareB=target;gitWorkflow.compare(gitCompareA,target);
        }));
        actions.add(new GitSelectionActions.ContentAction("fixup","Create fixup commit...",true,()->gitWorkflow.commit(RepositoryCommit.Mode.FIXUP,target)));
        boolean replay=!uiSessionState.gitWriteBusy&&(uiSessionState.gitMergeState==null||!uiSessionState.gitMergeState.snapshot().location().equals(target.location())||!uiSessionState.gitMergeState.active());
        actions.add(new GitSelectionActions.ContentAction("cherry-pick","Cherry-pick this commit...",replay,()->gitRewrite.start(dev.tuink.project.git.RepositoryRewrite.Mode.CHERRY_PICK,target)));
        actions.add(new GitSelectionActions.ContentAction("revert","Revert this commit...",replay,()->gitRewrite.start(dev.tuink.project.git.RepositoryRewrite.Mode.REVERT,target)));
        actions.add(new GitSelectionActions.ContentAction("interactive-rebase","Rebase commits after this...",replay,()->gitRewrite.start(dev.tuink.project.git.RepositoryRewrite.Mode.INTERACTIVE,target)));
        actions.add(new GitSelectionActions.ContentAction("preserve-rebase","Rebase preserving merges...",replay,()->gitRewrite.start(dev.tuink.project.git.RepositoryRewrite.Mode.PRESERVE,target)));
        actions.add(new GitSelectionActions.ContentAction("recovery-reset","Reset to this commit...",replay,()->gitRecovery.reset(target)));
        if(sessionContext.activePresentation() instanceof GitReflogTab reflog) {
            actions.add(new GitSelectionActions.ContentAction("reflog-branch","Create branch here...",gitWriteAvailable(),()->gitWorkflow.refs(RepositoryRefs.Action.NEW_BRANCH,target)));
            actions.add(new GitSelectionActions.ContentAction("reflog-compare","Compare to HEAD...",true,()->{var snapshot=gitWorkflowSnapshot();if(snapshot!=null&&snapshot.location().equals(target.location())&&!snapshot.head().objectId().isEmpty())gitWorkflow.compare(target,new RepositoryRefs.Target(snapshot.location(),snapshot.head(),"",snapshot.head().objectId(),snapshot.head().objectId()));}));
            actions.add(new GitSelectionActions.ContentAction("reflog-older","Load older entries",reflog.catalog.truncated()&&reflog.catalog.limit()<5000,()->gitRecovery.more(reflog)));
        }
        return selected.withActions(actions);
    }

    private void addVersionDetails(java.util.List<GitSelectionActions.ContentAction> actions,FileVersion version,String side,java.util.function.BooleanSupplier current) {
        actions.add(new GitSelectionActions.ContentAction("version-details-"+side,"Version details ("+side+")",true,()->{
            var target=gitHistoryVersions.inspectTarget(version);
            if(target!=null){gitWorkflow.details(target,List.of("File version: "+version.label(),""));return;}
            gitWorkflow.version(version,current,content->{
                var lines=new java.util.ArrayList<String>();
                lines.add("Kind: "+version.key().origin());lines.add("Version: "+version.label());
                lines.add("Id: "+version.key().value());lines.add("Document: "+version.key().namespace());
                if(version.createdAt()!=null)lines.add("Created: "+version.createdAt());
                lines.add("Previous save: "+version.previousSave());lines.add("Derived from: "+version.derivedFrom());
                lines.add("Lines: "+content.text().lineCount());lines.add("File format: "+content.metadata());
                lines.add("Content fingerprint: "+content.fingerprint());
                showGitInspection(new GitDetailsTab(UiSymbols.label("Version · ")+version.label(),null,lines,directoryContext(),this::copyGitText));
            });
        }));
    }

    private dev.tuink.project.git.RepositoryHistory.Filters historyFilters() {
        var sidebar=uiSessionState.sidebar;
        if(sidebar.focused&&sidebar.content==SidebarState.Content.GIT_BRANCHES)return sidebar.branches.tree.historyFilters();
        if(!sidebar.focused&&sessionContext.activePresentation() instanceof GitHistoryTab tab)return tab.target().filters();
        return sidebar.history.filters();
    }
    private void openHistoryFilters(){gitWorkflow.filters(historyFilters(),this::applyHistoryFilters);}
    private void applyHistoryFilters(dev.tuink.project.git.RepositoryHistory.Filters filters) {
        var sidebar=uiSessionState.sidebar;
        if(sidebar.focused&&sidebar.content==SidebarState.Content.GIT_BRANCHES){cancelGitQuery();sidebar.branches.tree.historyFilters(filters);}
        else if(!sidebar.focused&&sessionContext.activePresentation() instanceof GitHistoryTab tab)openGitHistory(tab.target().withFilters(filters),tab);
        else {cancelFileHistoryQuery();sidebar.history.filters(filters);}
        uiSessionState.gitHistoryFiltersActive=filters.active();eventLoop.invalidate();
    }

    private RepositoryBranches.Request blameContext(TerminalEditorApp.EditorTab source) {
        Path file=JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding());
        if(file==null)return null;
        for(var coordinator:List.of(fileHistoryRepository,repository))
            if(coordinator.observation().result() instanceof RepositoryService.Ready ready) {
                var snapshot=ready.snapshot();Path root=Path.of(java.net.URI.create(snapshot.location().workTree()));
                if(file.startsWith(root))return new RepositoryBranches.Request(snapshot.location(),snapshot.head());
            }
        return null;
    }
    private TerminalEditorApp.EditorTab gitSource() {
        return sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab source&&source.uiState().log==null&&source.uiState().partialView==null?source:null;
    }
    private boolean gitGutterEnabled() {
        return uiSessionState.gutterDiffModeSetting != dev.tuink.core.GutterDiffMode.DISABLED && gitSource() != null;
    }
    private void tickGitGutter() {
        var source = gitGutterEnabled() ? gitSource() : null;
        var status = fileHistoryRepository.observation().result();
        gitGutter.update(source == null ? null : source.tabSession().engine(),
            source == null ? null : JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding()),
            status instanceof RepositoryService.Ready ready ? ready.snapshot() : null, uiSessionState.gitPreferences.diffKiB());
    }
    private void tickGitBlame() {
        while(gitBlameReads.collect())eventLoop.invalidate();
        var source=gitSource();var context=source==null?null:blameContext(source);
        var owner=source==null?null:source.uiState().blame;
        uiSessionState.gitBlameAvailable=context!=null;
        uiSessionState.gitBlameEnabled=owner!=null&&owner.enabled;
        uiSessionState.gitHistoryFiltersActive=historyFilters().active();
        if(blameOwner!=owner||owner==null||!owner.enabled||context==null) {
            ++gitBlameNonce;gitBlameReads.cancelRead();
            if(blameOwner!=null){if(blameOwner.loading)blameOwner.revision=-1;blameOwner.loading=false;}
            blameOwner=owner;
        }
        if(owner!=null&&owner.enabled&&context!=null) {
            long revision=source.tabSession().model().revision();
            if(owner.revision!=revision||!context.equals(owner.context)) {
                ++gitBlameNonce;gitBlameReads.cancelRead();
                owner.revision=revision;owner.context=context;owner.data=null;owner.problem="";owner.loading=true;
                var frozen=source.documentSession().document().freezeSource();
                var root=Path.of(java.net.URI.create(context.location().workTree()));
                var file=JvmDocumentStorage.boundPhysicalPath(frozen.binding());
                var path=GitPaths.relative(root,file);
                long token=gitBlameNonce;
                gitBlameReads.submit(()->{
                    try {
                        var text=frozen.text();
                        if(text.lineCount()>12000)throw new java.io.IOException("Blame limited to 12000 text lines");
                        var lines=new java.util.ArrayList<String>(text.lineCount());long size=0;
                        for(int i=0;i<text.lineCount();i++) {
                            if(token!=gitBlameNonce||Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Blame cancelled");
                            size+=text.lineText(i).length();
                            if(size>1048576)throw new java.io.IOException("Blame limited to 1 MiB characters");
                            lines.add(text.line(i));
                        }
                        return repositoryService.blame(new RepositoryInspect.BlameRequest(context,path,lines,revision),()->disposed||token!=gitBlameNonce);
                    }finally{eventLoop.invalidate();}
                },result->{
                    if(token!=gitBlameNonce||sessionContext.activePresentation()!=source||!owner.enabled||source.tabSession().model().revision()!=revision
                        ||!frozen.binding().equals(source.documentSession().document().binding())||!context.equals(blameContext(source)))return;
                    owner.loading=false;
                    if(result.succeeded()&&result.value() instanceof RepositoryInspect.BlameReady ready){owner.data=ready.blame();owner.problem=ready.blame().notice();}
                    else owner.problem=result.succeeded()&&result.value() instanceof RepositoryInspect.Failure failed?failed.message():result.failure()==null?"Blame unavailable":result.failure().getMessage();
                    eventLoop.invalidate();
                });
            } else if(owner.loading&&!gitBlameReads.busy()) {owner.revision=-1;}
        }
        var line=selectedBlameLine();
        uiSessionState.gitBlameLineAvailable=line!=null&&line.committed();
        uiSessionState.gitBlamePreviousAvailable=line!=null&&line.committed()&&!line.previousObject().isEmpty();
    }
    private void toggleBlame() {
        var source=gitSource();if(source==null||blameContext(source)==null){notice().warning("Blame needs a repository file in the editor");return;}
        var owner=source.uiState().blame;owner.enabled=!owner.enabled;owner.revision=-1;owner.data=null;
        tickGitBlame();eventLoop.invalidate();
    }
    private Rect blameEditorBounds(Rect bounds) {
        var source=gitSource();if(source==null)return bounds;
        var owner=source.uiState().blame;
        int width=owner.enabled&&blameContext(source)!=null?Math.min(24,Math.max(0,bounds.width()-16)):0;
        owner.bounds=new Rect(bounds.x(),bounds.y(),width,bounds.height());
        return new Rect(bounds.x()+width,bounds.y(),bounds.width()-width,bounds.height());
    }
    private void configureBlameAnnotations() {
        var source=gitSource();var owner=source==null?null:source.uiState().blame;
        if(owner==null||!owner.enabled||owner.bounds.width()==0){renderPlanBuilder.setLineAnnotations(0,line->"");return;}
        var data=owner.revision==source.tabSession().model().revision()?owner.data:null;
        String status=owner.loading?UiSymbols.label("Reading blame…"):owner.problem;
        int first=source.state().getTopLine();
        renderPlanBuilder.setLineAnnotations(owner.bounds.width(),line->{
            if(data==null||line>=data.lines().size())return line==first?status:"";
            var entry=data.lines().get(line);
            return entry.committed()?(entry.boundary()?UiSymbols.cell('◇'):"")+entry.objectId().substring(0,7)+" "+GitPath.display(entry.author()):UiSymbols.label("· Uncommitted");
        });
    }
    private RepositoryInspect.Line selectedBlameLine() {
        var source=gitSource();if(source==null)return null;var owner=source.uiState().blame;
        if(!owner.enabled||owner.data==null||owner.revision!=source.tabSession().model().revision()||!Objects.equals(owner.context,blameContext(source)))return null;
        int line=source.state().getCursor().line();return line<owner.data.lines().size()?owner.data.lines().get(line):null;
    }
    private void blameAction(TuinkCommand command) {
        var source=gitSource();var line=selectedBlameLine();
        if(line==null||!line.committed()){notice().warning(UiSymbols.label("No commit for this line · working or unsaved change"));return;}
        var context=source.uiState().blame.context;
        String object=command==TuinkCommand.GIT_BLAME_PREVIOUS?line.previousObject():line.objectId();
        if(object.isEmpty()){notice().warning(UiSymbols.label("No previous revision · root or shallow boundary"));return;}
        var target=new RepositoryRefs.Target(context.location(),context.head(),"",object,object);
        if(command==TuinkCommand.GIT_BLAME_PREVIOUS)gitWorkflow.revision(new RepositoryInspect.VersionRequest(target,line.previousPath()==null?line.path():line.previousPath()));
        else gitWorkflow.details(target,List.of("Line: "+(source.state().getCursor().line()+1),"Original: "+line.path().label()+":"+(line.originalLine()+1),""));
    }

    private GitSelectionActions.Selection captureGitSelection() {
        var advanced=advancedGitSelection();if(advanced!=null)return advanced.refTarget()==null?advanced:inspectGitSelection(advanced);
        if(!uiSessionState.sidebar.focused&&(sessionContext.activePresentation() instanceof GitWorktreesTab||sessionContext.activePresentation() instanceof GitPatchTransferTab||sessionContext.activePresentation() instanceof GitBisectTab))return localGitSelection();
        var stash=selectedStash();
        if(stash!=null)return stashGitSelection(stash);
        var selected=decorateGitContentSelection(captureGitSelectionBase());
        if(selected==null)return null;
        if(sessionContext.activePresentation() instanceof GitReflogTab&&selected.refTarget()==null)return selected;
        if(selected.refTarget()!=null)return inspectGitSelection(selected);
        var sidebar=uiSessionState.sidebar;
        if(sidebar.focused&&sidebar.content!=SidebarState.Content.FOLDERS&&sidebar.content!=SidebarState.Content.GIT)return inspectGitSelection(selected);
        for(var coordinator:List.of(repository,fileHistoryRepository))if(coordinator.observation().result() instanceof RepositoryService.Ready ready
                &&ready.snapshot().location().equals(selected.location())&&!ready.snapshot().head().objectId().isEmpty()) {
            var s=ready.snapshot();var head=s.head();
            return inspectGitSelection(selected.withRef(new RepositoryRefs.Target(s.location(),head,head.kind()==RepositorySnapshot.HeadKind.BRANCH?"refs/heads/"+head.name():"",head.objectId(),head.objectId())));
        }
        return inspectGitSelection(selected);
    }
    private GitSelectionActions.Selection decorateGitContentSelection(GitSelectionActions.Selection selected) {
        var presentation=sessionContext.activePresentation();
        var sidebar=uiSessionState.sidebar;
        var actions=new java.util.ArrayList<GitSelectionActions.ContentAction>();
        if(selected!=null)actions.addAll(selected.actions());
        if(sidebar.focused&&sidebar.historyVisible()&&sidebar.content==SidebarState.Content.HISTORY&&selected!=null) {
            var version=sidebar.history.selectedVersion();var subject=fileHistorySubject();var path=fileHistoryPath();
            if(version!=null) {
                actions.add(new GitSelectionActions.ContentAction("use-version","Use version in editor",true,()->useFileVersion(version,path,subject==null?null:subject.documentId())));
                addHistoryRestoreAction(actions,version,"version");
                addVersionDetails(actions,version,"version",()->uiSessionState.sidebar.history.selectedVersion()==version);
            }
        } else if(!sidebar.focused&&presentation instanceof FileHistoryDiffTab history) {
            if(selected==null)selected=GitSelectionActions.Selection.action("Captured file versions","Open Diff",null,
                ()->!disposed&&sessionContext.activePresentation()==history,null,null);
            if(history.beforeVersion!=null) {actions.add(new GitSelectionActions.ContentAction("use-before","Use before version in editor",true,
                ()->useFileVersion(history.beforeVersion,history.captionPath(),history.historyDocument)));addHistoryRestoreAction(actions,history.beforeVersion,"before");addVersionDetails(actions,history.beforeVersion,"before",()->sessionContext.activePresentation()==history);}
            if(history.afterVersion!=null) {actions.add(new GitSelectionActions.ContentAction("use-after","Use after version in editor",true,
                ()->useFileVersion(history.afterVersion,history.captionPath(),history.historyDocument)));addHistoryRestoreAction(actions,history.afterVersion,"after");addVersionDetails(actions,history.afterVersion,"after",()->sessionContext.activePresentation()==history);}
        } else if(!sidebar.focused&&presentation instanceof GitDetailsTab details&&details.target!=null) {
            selected=GitSelectionActions.Selection.action(details.qualifier(),"Open commit details",details.target.location(),()->!disposed&&sessionContext.activePresentation()==details&&details.contextCurrent,null,null).withRef(details.target);
        } else if(!sidebar.focused&&presentation instanceof GitInspectedVersionTab revision) {
            var v=revision.version;selected=GitSelectionActions.Selection.action(revision.qualifier(),"Open version details",v.request().target().location(),()->!disposed&&sessionContext.activePresentation()==revision&&revision.contextCurrent,null,null).withRef(v.request().target());
            addGitVersionActions(actions,gitContentRequest(v.request().target().location(),v.request().target().head(),v.request().path()),v.objectId(),v.mode(),"version");
            actions.add(new GitSelectionActions.ContentAction("compare-head","Compare version to HEAD...",true,()->{
                var t=v.request().target();var h=t.head();gitWorkflow.compare(t,new RepositoryRefs.Target(t.location(),h,"",h.objectId(),h.objectId()));
            }));
        } else if(!sidebar.focused&&presentation instanceof GitTreesTab trees) {
            var input=trees.diffFiles().input(trees.selectedIndex());
            if(input instanceof GitDiffFiles.Trees file){var context=file.request().trees().request().context();var change=file.request().change();
                selected=GitSelectionActions.Selection.action("File: "+change.path().label(),"Open Diff",context.location(),()->!disposed&&sessionContext.activePresentation()==trees&&trees.contextCurrent,null,null);
                var request=gitContentRequest(context.location(),context.head(),change.path());addGitVersionActions(actions,request,change.beforeObject(),change.beforeMode(),"before");addGitVersionActions(actions,request,change.afterObject(),change.afterMode(),"after");}
        } else if(!sidebar.focused&&presentation instanceof GitRevisionTab revision) {
            var version=revision.version;var context=version.request().file().files().request().target().context();
            selected=GitSelectionActions.Selection.action("Version @"+version.commitObject().substring(0,12),"Open Diff",context.location(),
                ()->!disposed&&sessionContext.activePresentation()==revision&&revision.contextCurrent,null,null);
            addGitVersionActions(actions,gitContentRequest(context.location(),context.head(),version.path()),version.blobObject(),version.mode(),"version");
        } else if(!sidebar.focused&&presentation instanceof DeletedGitFileTab deleted) {
            selected=GitSelectionActions.Selection.action("Deleted file: "+deleted.saved.request().entry().path().label(),"Open Diff",deleted.saved.request().location(),
                ()->!disposed&&sessionContext.activePresentation()==deleted&&!deleted.restored,null,null);
            addGitVersionActions(actions,deleted.saved.request(),deleted.saved.objectId(),deleted.saved.mode(),"version");
        } else if(!sidebar.focused&&presentation instanceof DiffTab diff) {
            var mark=diff.textMark();
            if(diff.snapshot!=null&&selected!=null) {
                var snapshot=diff.snapshot;
                var action=snapshot.request().kind()==RepositoryComparison.Kind.STAGED?dev.tuink.project.git.RepositoryPatch.Action.UNSTAGE:dev.tuink.project.git.RepositoryPatch.Action.STAGE;
                for(boolean range:List.of(false,true)) {
                    var rows=diff.patchRows(snapshot,range);String suffix=range?"selected lines":"current hunk";
                    actions.add(new GitSelectionActions.ContentAction((action==dev.tuink.project.git.RepositoryPatch.Action.STAGE?"stage-":"unstage-")+(range?"lines":"hunk"),
                        (action==dev.tuink.project.git.RepositoryPatch.Action.STAGE?"Stage ":"Unstage ")+suffix+"...",!rows.isEmpty(),
                        ()->confirmGitPatch(diff,mark,new dev.tuink.project.git.RepositoryPatch.Request(snapshot,rows,action,!range))));
                    if(snapshot.request().kind()==RepositoryComparison.Kind.UNSTAGED)actions.add(new GitSelectionActions.ContentAction("restore-"+(range?"lines":"hunk"),"Restore "+suffix+"...",!rows.isEmpty(),
                        ()->confirmGitPatch(diff,mark,new dev.tuink.project.git.RepositoryPatch.Request(snapshot,rows,dev.tuink.project.git.RepositoryPatch.Action.RESTORE,!range))));
                }
            } else {
                var input=diff.diffFiles().input(diff.selectedIndex());
                RepositoryBranches.Change change=null;RepositorySnapshot.Location location=null;RepositorySnapshot.Head head=null;
                if(input instanceof GitDiffFiles.Commit commit) {change=commit.request().change();var context=commit.request().files().request().target().context();location=context.location();head=context.head();}
                else if(input instanceof GitDiffFiles.Branch branch) {change=branch.request().change();var context=branch.request().comparison().request().context();location=context.location();head=context.head();}
                if(change!=null) {
                    selected=GitSelectionActions.Selection.action("File: "+change.path().label(),"Open Diff",location,
                        ()->!disposed&&sessionContext.activePresentation()==diff&&diff.contextCurrent&&mark.equals(diff.textMark()),null,null);
                    var request=gitContentRequest(location,head,change.path());
                    addGitVersionActions(actions,request,change.beforeObject(),change.beforeMode(),"before");
                    addGitVersionActions(actions,request,change.afterObject(),change.afterMode(),"after");
                }
            }
        }
        if(selected==null)return null;
        if(selected.file()!=null) {
            var file=selected.file();var current=selected.current();
            for(var source:List.of(dev.tuink.project.git.RepositoryRestore.Source.INDEX,dev.tuink.project.git.RepositoryRestore.Source.HEAD))
                actions.add(new GitSelectionActions.ContentAction("restore-"+source.name().toLowerCase(java.util.Locale.ROOT),"Restore working file from "+source+"...",true,
                    ()->gitWorkflow.restore(file,source,"","",current)));
        }
        return selected.withActions(actions);
    }
    private void addHistoryRestoreAction(java.util.List<GitSelectionActions.ContentAction> actions,FileVersion version,String side) {
        var target=gitHistoryVersions.restoreTarget(version);if(target==null)return;
        actions.add(new GitSelectionActions.ContentAction("restore-"+side,"Restore working file from "+side+" version...",true,
            ()->gitWorkflow.restore(target.file(),dev.tuink.project.git.RepositoryRestore.Source.COMMIT,target.objectId(),target.mode(),()->!disposed)));
    }
    private void confirmGitPatch(DiffTab diff,GitTextTab.TextMark mark,dev.tuink.project.git.RepositoryPatch.Request request) {
        if(sessionContext.activePresentation()!=diff||!diff.contextCurrent||!mark.equals(diff.textMark())) {notice().warning("Diff selection changed; reopen Actions");return;}
        gitWorkflow.confirm(request);
    }
    private static RepositoryComparison.Request gitContentRequest(RepositorySnapshot.Location location,RepositorySnapshot.Head head,GitPath path) {
        return new RepositoryComparison.Request(location,head,new RepositorySnapshot.Entry(path,null,RepositorySnapshot.Change.NONE,RepositorySnapshot.Change.NONE,false,RepositorySnapshot.Submodule.NONE),RepositoryComparison.Kind.UNSTAGED);
    }
    private void addGitVersionActions(java.util.List<GitSelectionActions.ContentAction> actions,RepositoryComparison.Request file,String oid,String mode,String side) {
        if(!mode.matches("100(?:644|755)")||!oid.matches("[0-9a-f]{40}|[0-9a-f]{64}"))return;
        if(file.entry().path().utf8().isEmpty())return;
        Path path=GitPaths.resolve(Path.of(java.net.URI.create(file.location().workTree())),file.entry().path());
        actions.add(new GitSelectionActions.ContentAction("use-"+side,"Use "+side+" version in editor",true,()->{
            var version=new FileVersion(new FileVersion.Key(FileVersion.Origin.GIT,file.location().gitDirectory(),oid),side+" @"+oid.substring(0,12),null,cancelled->{
                var prepared=repositoryService.prepareRestore(file,dev.tuink.project.git.RepositoryRestore.Source.COMMIT,oid,mode,cancelled);
                if(!(prepared instanceof dev.tuink.project.git.RepositoryRestore.Ready ready))throw new java.io.IOException(prepared instanceof dev.tuink.project.git.RepositoryRestore.Failure failure?failure.message():"Cannot prepare the version");
                var result=repositoryService.restoreContent(ready.request(),cancelled);
                if(!(result instanceof dev.tuink.project.git.RepositoryRestore.Content content))throw new java.io.IOException(result instanceof dev.tuink.project.git.RepositoryRestore.Failure failure?failure.message():"Cannot read the version");
                byte[] bytes=content.bytes();boolean utf16=bytes.length>=2&&(bytes[0]==(byte)0xff&&bytes[1]==(byte)0xfe||bytes[0]==(byte)0xfe&&bytes[1]==(byte)0xff);
                if(!utf16)for(byte value:bytes)if(value==0)throw new java.io.IOException("Binary content cannot be used as editor text");
                var decoded=dev.tuink.core.DocumentCodec.read(new java.io.ByteArrayInputStream(bytes),dev.tuink.editor.storage.DocumentOpenMode.DETECT,
                    new dev.tuink.core.DocumentCodec.LoadLimits(1024*1024,32L*1024*1024),file.entry().path().label());
                return new FileVersion.Content(dev.tuink.editor.document.ImmutableLineSources.fromStringBacked(decoded.lines()),decoded.metadata(),
                    new dev.tuink.editor.storage.ContentFingerprint(decoded.fingerprint().sha256(),decoded.fingerprint().byteSize()));
            },null,null);
            useFileVersion(version,path,null);
        }));
        actions.add(new GitSelectionActions.ContentAction("restore-"+side,"Restore working file from "+side+" version...",true,
            ()->gitWorkflow.restore(file,dev.tuink.project.git.RepositoryRestore.Source.COMMIT,oid,mode,()->!disposed)));
    }
    private record PendingVersionUse(Path path,FileVersion.Content content,long intent) {}
    private PendingVersionUse pendingVersionUse;
    private dev.tuink.editor.session.document.DocumentSaveSubject versionSubject(DocumentId id,Path path) {
        for(var view:sessionContext.presentations()) {
            var subject=documentSubject(view);if(subject!=null&&(id!=null&&id.equals(subject.documentId())||id==null&&path!=null&&path.equals(JvmDocumentStorage.boundPhysicalPath(subject.binding()))))return subject;
        }
        return null;
    }
    private void useFileVersion(FileVersion version,Path path,DocumentId id) {
        if(!gitWriteAvailable()||documentIo.busy()){notice().warning("Finish the current file operation first");return;}
        var subject=versionSubject(id,path);var captured=subject==null?null:historySource(subject);var owner=sessionContext.activePresentation();long project=uiSessionState.project.generation();long intent=inputIntentRevision;
        gitWorkflow.version(version,()->!disposed&&!gitWrites.busy()&&!gitChangingFiles&&inputIntentRevision==intent&&modalState().isNone()&&!ui().openFileMode&&sessionContext.activePresentation()==owner&&uiSessionState.project.generation()==project
            &&(subject==null?versionSubject(id,path)==null:liveSubject(subject)&&!subject.io().busy()&&subject.binding().equals(captured.binding())&&historySource(subject).text().revision()==captured.text().revision()),content->{
            if(subject!=null) {applyFileVersion(subject,content);return;}
            if(path!=null&&java.nio.file.Files.exists(path)) {
                if(documentIo.busy()){notice().warning("Finish the current file operation first");return;}
                pendingVersionUse=new PendingVersionUse(path,content,inputIntentRevision);
                var result=FilePickerOpenWorkflow.apply(new OpenFileInputRouter.OpenFile(path),uiSessionState.sidebar.tree,
                    host.toTabSessions(tabs),activeEditingIndex(),()->TuiDocumentSession.create(host.clipboard));
                applyOpenFileResult(currentRecipient(),result,notice().revision(),new FileOpenContext(FileOpenContext.Origin.EXPLORER,inputIntentRevision));
            } else {
                var document=TuiDocumentSession.create(host.clipboard);
                var editor=new TerminalEditorApp.EditorTab(document,document.newRenderPlanBuilder(host.resolveHighlighter(path,sourceSyntax())));
                sessionContext.addAll(List.of(editor));activateTab(sessionContext.indexOf(document.viewId()));
                applyFileVersion(document.document(),content);
                notice().info(UiSymbols.label("Version opened in an unsaved Source · Save As to restore a missing file"));
            }
        });
    }
    private void applyFileVersion(dev.tuink.editor.session.document.DocumentSaveSubject subject,FileVersion.Content content) {
        try {
            var source=historySource(subject);if(source==null||subject.io().busy()){notice().warning("Document is busy");return;}
            boolean accepted=subject instanceof dev.tuink.editor.session.document.EditorDocumentSession live
                ? live.replaceContent(source.text().revision(),content.text(),content.metadata())
                : subject instanceof dev.tuink.editor.session.document.FrozenDocumentSession frozen&&frozen.replaceContent(source.text().revision(),content.text(),content.metadata());
            if(!accepted){notice().warning("Document changed; choose the version again");return;}
            var editor=sourceView(subject.documentId());
            if(editor!=null&&editor.documentSession().document()==subject)activatePresentation(sessionContext.presentations().indexOf(editor));
            else for(var view:sessionContext.presentations())if(documentSubject(view)==subject){activatePresentation(sessionContext.presentations().indexOf(view));break;}
            focusDocument();notice().info(UiSymbols.label("Version applied to editor · Undo available · Save explicitly"));eventLoop.invalidate();
        } catch(dev.tuink.core.DocumentEditLimitException limited){notice().warning("Version exceeds the editor's edit limit; document kept");}
    }
    private GitStashWorkflow.Selected selectedStash() {
        var sidebar=uiSessionState.sidebar;
        if(sidebar.focused)return sidebar.content==SidebarState.Content.GIT?sidebar.git.stashSelection():null;
        if(sessionContext.activePresentation() instanceof GitStashTab tab)return new GitStashWorkflow.Selected(tab.view.catalog(),tab.view.entry());
        if(sessionContext.activePresentation() instanceof GitStashesTab tab&&tab.selectedEntry()!=null)return new GitStashWorkflow.Selected(tab.catalog,tab.selectedEntry());
        return null;
    }
    private GitPath selectedStashFile() {
        var snapshot=gitWorkflowSnapshot();if(snapshot==null)return null;
        var captured=captureGitSelectionBase();var file=captured==null?null:captured.file();if(file!=null&&file.location().equals(snapshot.location()))return file.entry().path();
        var presentation=sessionContext.activePresentation();var path=presentation instanceof TerminalEditorApp.EditorTab source?JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding()):presentation.captionPath();var root=Path.of(java.net.URI.create(snapshot.location().workTree()));
        return path!=null&&path.startsWith(root)&&!path.equals(root)?GitPaths.relative(root,path):null;
    }
    private boolean stashSelectionCurrent(GitStashWorkflow.Selected selection) {
        var catalog=selection==null?null:gitStash.catalogFor(selection.catalog().snapshot().location());
        return selection!=null&&catalog!=null&&selection.catalog().snapshot().location().equals(catalog.snapshot().location())
            &&selection.catalog().version().equals(catalog.version())&&selection.equals(selectedStash());
    }
    private boolean stashContextCurrent(RepositorySnapshot.Location location) {
        return !disposed&&!closingFileOperations&&(gitWorkflowCurrent(location)||List.of(repository,fileHistoryRepository).stream().anyMatch(c->
            c.observation().result() instanceof RepositoryService.Ready ready&&ready.snapshot().location().equals(location)));
    }
    private void updateStashMenu() {
        if(repository.observation().result() instanceof RepositoryService.Ready ready)
            uiSessionState.sidebar.git.adoptStashes(gitStash.catalogFor(ready.snapshot().location()));
        uiSessionState.gitStashSelected=stashSelectionCurrent(selectedStash());
    }
    private GitSelectionActions.Selection stashGitSelection(GitStashWorkflow.Selected stash) {
        boolean write=gitWriteAvailable();
        var actions=new java.util.ArrayList<GitSelectionActions.ContentAction>();
        for(var action:List.of(dev.tuink.project.git.RepositoryStash.Action.APPLY,dev.tuink.project.git.RepositoryStash.Action.APPLY_DROP,
                dev.tuink.project.git.RepositoryStash.Action.BRANCH,dev.tuink.project.git.RepositoryStash.Action.DROP)) {
            String label=switch(action){case APPLY->"Apply stash...";case APPLY_DROP->"Apply and drop stash...";case BRANCH->"Create branch from stash...";case DROP->"Drop stash...";default->throw new IllegalStateException();};
            actions.add(new GitSelectionActions.ContentAction("stash-"+action.name().toLowerCase(java.util.Locale.ROOT),label,write&&(action==dev.tuink.project.git.RepositoryStash.Action.DROP||uiSessionState.gitMergeState==null||!uiSessionState.gitMergeState.active()),()->gitStash.operation(action,stash)));
        }
        return GitSelectionActions.Selection.action("Stash: "+stash.entry().selector()+" @"+stash.entry().objectId().substring(0,12),"View stash",stash.catalog().snapshot().location(),
            ()->!disposed&&stashSelectionCurrent(stash),()->gitStash.open(stash),null).withActions(actions);
    }
    private boolean handleStashCommand(TuinkCommand command) {
        if(command==TuinkCommand.GIT_STASH_LIST){topMenu.close();gitStash.list();return true;}
        if(command==TuinkCommand.GIT_STASH_VIEW){topMenu.close();gitStash.open(selectedStash());return true;}
        var action=switch(command){case GIT_STASH_CREATE->dev.tuink.project.git.RepositoryStash.Action.CREATE;case GIT_STASH_APPLY->dev.tuink.project.git.RepositoryStash.Action.APPLY;
            case GIT_STASH_APPLY_DROP->dev.tuink.project.git.RepositoryStash.Action.APPLY_DROP;case GIT_STASH_DROP->dev.tuink.project.git.RepositoryStash.Action.DROP;
            case GIT_STASH_BRANCH->dev.tuink.project.git.RepositoryStash.Action.BRANCH;default->null;};
        if(action==null)return false;topMenu.close();gitStash.operation(action);return true;
    }
    private String localGitGuard(RepositoryLocal.Request plan) {
        if(!(plan instanceof RepositoryWorktrees.Plan worktree))return "";
        var spec=worktree.spec();var folders=new java.util.HashSet<Path>();
        if(java.util.Set.of(RepositoryWorktrees.Action.CREATE,RepositoryWorktrees.Action.MOVE,RepositoryWorktrees.Action.REPAIR).contains(spec.action())&&!spec.path().isBlank())folders.add(Path.of(java.net.URI.create(spec.path())).normalize());
        if(java.util.Set.of(RepositoryWorktrees.Action.MOVE,RepositoryWorktrees.Action.REMOVE).contains(spec.action())&&spec.entry()!=null)folders.add(Path.of(java.net.URI.create(spec.entry().directory())).normalize());
        if(spec.action()==RepositoryWorktrees.Action.PRUNE)for(var entry:spec.catalog().entries())if(entry.missing()&&!entry.locked())folders.add(Path.of(java.net.URI.create(entry.directory())).normalize());
        for(var folder:folders){
            if(uiSessionState.project.root()!=null&&uiSessionState.project.root().startsWith(folder))return "This worktree is open in Files; open another folder first";
            for(var binding:fileOperationBindings()){Path path=JvmDocumentStorage.boundPhysicalPath(binding.expected());if(path!=null&&path.startsWith(folder))return "Close documents and previews in this worktree before changing its folder";}
        }
        return "";
    }
    private GitSelectionActions.Selection localGitSelection() {
        var tab=sessionContext.activePresentation();boolean writable=gitWriteAvailable();
        if(tab instanceof GitWorktreesTab worktrees){
            var entry=worktrees.entry();var actions=new java.util.ArrayList<GitSelectionActions.ContentAction>();
            actions.add(new GitSelectionActions.ContentAction("worktree-create","Create worktree...",writable,()->gitLocalTools.worktree(RepositoryWorktrees.Action.CREATE,null)));
            if(entry!=null&&!entry.main()&&!entry.bare())for(var action:RepositoryWorktrees.Action.values())if(action!=RepositoryWorktrees.Action.CREATE&&action!=RepositoryWorktrees.Action.PRUNE){
                if(action==RepositoryWorktrees.Action.LOCK&&entry.locked()||action==RepositoryWorktrees.Action.UNLOCK&&!entry.locked())continue;
                boolean available=writable&&(!(action==RepositoryWorktrees.Action.MOVE||action==RepositoryWorktrees.Action.REMOVE)||!entry.locked()&&!entry.missing());
                actions.add(new GitSelectionActions.ContentAction("worktree-"+action.name().toLowerCase(java.util.Locale.ROOT),action+" worktree...",available,()->gitLocalTools.worktree(action,entry)));
            }
            actions.add(new GitSelectionActions.ContentAction("worktree-prune","Prune preview...",writable,()->gitLocalTools.worktree(RepositoryWorktrees.Action.PRUNE,null)));
            return GitSelectionActions.Selection.action("Worktree: "+(entry==null?"list":GitPath.display(Path.of(java.net.URI.create(entry.directory())).toString())),"Open folder",worktrees.catalog.snapshot().location(),()->!disposed&&sessionContext.activePresentation()==tab&&worktrees.contextCurrent,worktrees.canActivate()?()->worktrees.activate(worktrees.selectedIndex()):null,null).withActions(actions);
        }
        if(tab instanceof GitPatchTransferTab patch){var plan=patch.plan;var actions=new java.util.ArrayList<GitSelectionActions.ContentAction>();actions.add(new GitSelectionActions.ContentAction("patch-apply",plan.label()+"...",writable,()->gitLocalTools.apply(plan)));if(plan.commitCount()>0)actions.add(new GitSelectionActions.ContentAction("patch-messages","Commit messages",true,()->gitLocalTools.messages(plan)));return GitSelectionActions.Selection.action("Reviewed patch","Open Diff",plan.location(),()->!disposed&&sessionContext.activePresentation()==tab&&patch.contextCurrent,null,null).withActions(actions);}
        if(tab instanceof GitBisectTab bisect)return GitSelectionActions.Selection.action("Manual Bisect","Status",bisect.state.operation().snapshot().location(),()->!disposed&&sessionContext.activePresentation()==tab&&bisect.contextCurrent,gitLocalTools::bisectStatus,null);
        return null;
    }
    private GitSelectionActions.Selection advancedGitSelection() {
        if(uiSessionState.sidebar.focused)return null;var tab=sessionContext.activePresentation();boolean writable=gitWriteAvailable();
        if(tab instanceof GitSubmodulesTab modules){var entry=modules.entry();var actions=new java.util.ArrayList<GitSelectionActions.ContentAction>();if(entry!=null){actions.add(new GitSelectionActions.ContentAction("submodule-init","Initialize submodule...",writable&&!entry.conflicted(),()->gitAdvanced.start(GitAdvancedWorkflow.Tool.SUBMODULE,RepositorySubmodules.Action.INITIALIZE,entry,null)));actions.add(new GitSelectionActions.ContentAction("submodule-update","Update submodule...",writable&&!entry.dirty()&&!entry.conflicted(),()->gitAdvanced.start(GitAdvancedWorkflow.Tool.SUBMODULE,RepositorySubmodules.Action.UPDATE,entry,null)));}return GitSelectionActions.Selection.action("Submodule: "+(entry==null?"list":entry.path().label()),"Open folder",modules.catalog.context().location(),()->!disposed&&sessionContext.activePresentation()==tab&&modules.contextCurrent,modules.canActivate()?()->modules.activate(modules.selectedIndex()):null,null).withActions(actions);}
        if(tab instanceof GitSignatureTab signature){var target=signature.verification.target();return GitSelectionActions.Selection.action("Signature: @"+target.commitId().substring(0,12),"Verify signature",target.location(),()->!disposed&&sessionContext.activePresentation()==tab&&signature.contextCurrent,()->gitAdvanced.verify(target),null).withRef(target);}
        if(tab instanceof GitChangedTextTab search&&search.hit()!=null){var hit=search.hit();var context=search.page.request().context();return GitSelectionActions.Selection.action("Changed text: @"+hit.objectId().substring(0,12),"Open Diff",context.location(),()->!disposed&&sessionContext.activePresentation()==tab&&search.contextCurrent,()->search.activate(search.selectedIndex()),null).withRef(new RepositoryRefs.Target(context.location(),context.head(),"",hit.objectId(),hit.objectId()));}
        return null;
    }
    private boolean handleAdvancedGitCommand(TuinkCommand command) {
        switch(command){
            case GIT_SUBMODULES->{topMenu.close();gitAdvanced.submodules();}
            case GIT_SUBMODULE_INIT,GIT_SUBMODULE_UPDATE->{topMenu.close();gitAdvanced.start(GitAdvancedWorkflow.Tool.SUBMODULE,command==TuinkCommand.GIT_SUBMODULE_INIT?RepositorySubmodules.Action.INITIALIZE:RepositorySubmodules.Action.UPDATE,sessionContext.activePresentation() instanceof GitSubmodulesTab tab?tab.entry():null,null);}
            case GIT_SUBMODULE_OPEN->{topMenu.close();if(sessionContext.activePresentation() instanceof GitSubmodulesTab tab&&tab.entry()!=null)gitAdvanced.open(tab.catalog,tab.entry());else gitAdvanced.submodules();}
            case GIT_LFS_STATUS->{topMenu.close();gitAdvanced.lfs();}
            case GIT_LFS_TRACK,GIT_LFS_UNTRACK,GIT_LFS_FETCH,GIT_LFS_PULL->{topMenu.close();var action=switch(command){case GIT_LFS_TRACK->RepositoryLfs.Action.TRACK;case GIT_LFS_UNTRACK->RepositoryLfs.Action.UNTRACK;case GIT_LFS_FETCH->RepositoryLfs.Action.FETCH;default->RepositoryLfs.Action.PULL;};gitAdvanced.start(GitAdvancedWorkflow.Tool.LFS,action,null,selectedStashFile());}
            case SETTINGS_GIT_SIGNING->{topMenu.close();gitAdvanced.start(GitAdvancedWorkflow.Tool.SIGNING,null,null,null);}
            case GIT_VERIFY_SIGNATURE->{topMenu.close();gitAdvanced.verify(uiSessionState.gitSelection.refTarget());}
            case GIT_SEARCH_CHANGED_TEXT->{topMenu.close();gitAdvanced.start(GitAdvancedWorkflow.Tool.SEARCH,null,null,selectedStashFile());}
            case GIT_BISECT_RUN->{topMenu.close();gitAdvanced.start(GitAdvancedWorkflow.Tool.BISECT_RUN,null,null,null);}
            case GIT_REBASE_PRESERVE->{topMenu.close();gitRewrite.start(dev.tuink.project.git.RepositoryRewrite.Mode.PRESERVE,uiSessionState.gitSelection.refTarget());}
            case GIT_REFRESH->{if(sessionContext.activePresentation() instanceof GitSubmodulesTab){topMenu.close();gitAdvanced.submodules();}else if(sessionContext.activePresentation() instanceof GitLfsTab){topMenu.close();gitAdvanced.lfs();}else return false;}
            default->{return false;}
        }return true;
    }
    private boolean handleLocalGitCommand(TuinkCommand command) {
        if(handleAdvancedGitCommand(command))return true;
        switch(command){
            case GIT_REFRESH->{if(sessionContext.activePresentation() instanceof GitWorktreesTab){topMenu.close();gitLocalTools.worktrees();}else if(sessionContext.activePresentation() instanceof GitBisectTab){topMenu.close();gitLocalTools.bisectStatus();}else return false;}
            case GIT_WORKTREES->{topMenu.close();gitLocalTools.worktrees();}
            case GIT_WORKTREE_CREATE,GIT_WORKTREE_MOVE,GIT_WORKTREE_LOCK,GIT_WORKTREE_UNLOCK,GIT_WORKTREE_REMOVE,GIT_WORKTREE_REPAIR,GIT_WORKTREE_PRUNE->{topMenu.close();var action=switch(command){case GIT_WORKTREE_CREATE->RepositoryWorktrees.Action.CREATE;case GIT_WORKTREE_MOVE->RepositoryWorktrees.Action.MOVE;case GIT_WORKTREE_LOCK->RepositoryWorktrees.Action.LOCK;case GIT_WORKTREE_UNLOCK->RepositoryWorktrees.Action.UNLOCK;case GIT_WORKTREE_REMOVE->RepositoryWorktrees.Action.REMOVE;case GIT_WORKTREE_REPAIR->RepositoryWorktrees.Action.REPAIR;default->RepositoryWorktrees.Action.PRUNE;};gitLocalTools.worktree(action,sessionContext.activePresentation() instanceof GitWorktreesTab tab?tab.entry():null);}
            case GIT_EXPORT_PATCH,GIT_IMPORT_PATCH,GIT_EXPORT_COMMITS,GIT_APPLY_SERIES->{topMenu.close();var action=switch(command){case GIT_EXPORT_PATCH->RepositoryPatchTransfer.Action.EXPORT_DIFF;case GIT_IMPORT_PATCH->RepositoryPatchTransfer.Action.IMPORT_PATCH;case GIT_EXPORT_COMMITS->RepositoryPatchTransfer.Action.EXPORT_COMMITS;default->RepositoryPatchTransfer.Action.APPLY_SERIES;};gitLocalTools.patch(action,action==RepositoryPatchTransfer.Action.EXPORT_DIFF?selectedStashFile():null);}
            case GIT_IGNORE->{var snapshot=gitWorkflowSnapshot();var entry=uiSessionState.sidebar.focused&&uiSessionState.sidebar.content==SidebarState.Content.FOLDERS?uiSessionState.sidebar.selectedEntry():null;GitPath selected=selectedStashFile();if(snapshot!=null&&entry!=null){var root=Path.of(java.net.URI.create(snapshot.location().workTree()));if(entry.path().startsWith(root)&&!entry.path().equals(root))selected=GitPaths.relative(root,entry.path());}topMenu.close();gitLocalTools.ignore(selected);}
            case GIT_BISECT_STATUS->{topMenu.close();gitLocalTools.bisectStatus();}
            case GIT_BISECT_START,GIT_BISECT_GOOD,GIT_BISECT_BAD,GIT_BISECT_SKIP,GIT_BISECT_RESET->{topMenu.close();gitLocalTools.bisect(switch(command){case GIT_BISECT_START->RepositoryBisect.Action.START;case GIT_BISECT_GOOD->RepositoryBisect.Action.GOOD;case GIT_BISECT_BAD->RepositoryBisect.Action.BAD;case GIT_BISECT_SKIP->RepositoryBisect.Action.SKIP;default->RepositoryBisect.Action.RESET;});}
            default->{return false;}
        }return true;
    }
    private void openIgnoreRule(RepositoryIgnore.Rule rule) {
        Path path=Path.of(java.net.URI.create(rule.rulesFile()));
        for(var binding:fileOperationBindings())if(path.equals(JvmDocumentStorage.boundPhysicalPath(binding.expected()))){
            var source=sourceView(binding.subject().documentId());if(source==null||source.uiState().log!=null||source.documentSession().document().io().busy()){notice().warning("Open .gitignore as an editable document after the current file operation");return;}
            sessionContext.showSource(source.documentSession().viewId());activateTab(sessionContext.indexOf(source.documentSession().viewId()));appendIgnoreRule(source,rule);return;
        }
        if(documentIo.busy()){notice().warning("Finish opening the current document first");return;}
        var document=TuiDocumentSession.create(host.clipboard);var source=new TerminalEditorApp.EditorTab(document,document.newRenderPlanBuilder(host.resolveHighlighter(path,sourceSyntax())));sessionContext.addAll(List.of(source));activateTab(sessionContext.indexOf(document.viewId()));
        pendingIgnoreRule=rule;pendingIgnoreView=document.viewId();openInitialPath(path,dev.tuink.editor.storage.DocumentOpenMode.DETECT);
    }
    private void settleIgnoreRule() {
        if(pendingIgnoreRule==null)return;var source=sessionContext.source(pendingIgnoreView);var rule=pendingIgnoreRule;
        if(source==null){pendingIgnoreRule=null;return;}
        if(Path.of(java.net.URI.create(rule.rulesFile())).equals(JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding()))){pendingIgnoreRule=null;if(sessionContext.activePresentation()==source&&modalState().isNone())appendIgnoreRule(source,rule);else notice().warning("Ignore rule was not inserted: the active document changed");}
        else if(!documentIo.busy()&&!openingActive())pendingIgnoreRule=null;
    }
    private void appendIgnoreRule(TerminalEditorApp.EditorTab source,RepositoryIgnore.Rule rule) {
        var document=source.documentSession().document();var snapshot=document.snapshot();
        try {
            int line=snapshot.lineCount()-1;String last=snapshot.line(line);var end=new TextPosition(line,last.length());String text=(last.isEmpty()?"":"\n")+rule.pattern()+"\n";
            var edit=new dev.tuink.editor.document.WorkspaceEdit(snapshot.documentId(),snapshot.revision(),List.of(new dev.tuink.editor.document.TextEdit(new dev.tuink.editor.document.TextRange(end,end),text)));
            var result=document.applyWorkspaceEdit(edit);if(result instanceof dev.tuink.editor.session.document.WorkspaceEditResult.Rejected){notice().warning("Rules document changed; Review the rule again");return;}
            source.documentSession().execute(new DocumentCommand.MoveTo(new TextPosition(line+(last.isEmpty()?0:1),0),false));focusDocument();notice().warning(UiSymbols.label("Ignore rule inserted · Ctrl+Z Undo · Ctrl+S Save")+(rule.tracked()?UiSymbols.label(" · already tracked files stay tracked"):""));eventLoop.invalidate();
        }catch(RuntimeException unavailable){notice().warning("Rules document is not ready for editing; Review again");}
    }
    private static boolean gitChangesWorkingFiles(dev.tuink.project.git.RepositoryWrite.Request request) {
        return request instanceof RepositoryLocal.Request local&&local.changesFiles()||request instanceof dev.tuink.project.git.RepositoryRecovery.Plan recovery&&recovery.changesFiles()||request instanceof dev.tuink.project.git.RepositoryRewrite.Plan||request instanceof RepositoryRefs.Change refs&&refs.changesFiles()||request instanceof dev.tuink.project.git.RepositoryRestore.Request
            ||request instanceof dev.tuink.project.git.RepositoryPatch.Request patch&&patch.action()==dev.tuink.project.git.RepositoryPatch.Action.RESTORE
            ||request instanceof dev.tuink.project.git.RepositoryNetwork.Plan plan&&plan.changesFiles()
            ||request instanceof dev.tuink.project.git.RepositoryMerge.Plan merge&&merge.changesFiles()
            ||request instanceof dev.tuink.project.git.RepositoryStash.Plan stash&&stash.changesFiles();
    }
    private static Path gitWorkingPath(dev.tuink.project.git.RepositoryWrite.Request request) {
        var file=request instanceof dev.tuink.project.git.RepositoryRestore.Request restore?restore.comparison()
            :request instanceof dev.tuink.project.git.RepositoryPatch.Request patch?patch.snapshot().request():null;
        return file==null?null:GitPaths.resolveIfSupported(Path.of(java.net.URI.create(file.location().workTree())),file.entry().path()).orElse(null);
    }
    /** Null means the operation can affect every bound document in this repository. */
    private static java.util.Set<Path> gitWorkingPaths(dev.tuink.project.git.RepositoryWrite.Request request) {
        if(request instanceof RepositoryLfs.Plan plan)return gitPaths(plan.location(),plan.lease().paths());
        if(request instanceof RepositoryPatchTransfer.Plan plan)return gitPaths(plan.location(),plan.lease().paths());
        if(request instanceof dev.tuink.project.git.RepositoryStash.Plan plan){
            if(plan.action()==dev.tuink.project.git.RepositoryStash.Action.BRANCH)return null;
            return gitPaths(plan.location(),plan.paths());
        }
        if(request instanceof dev.tuink.project.git.RepositoryMerge.Plan plan){
            if(plan.action()!=dev.tuink.project.git.RepositoryMerge.Action.RESOLVE)return null;
            return gitPaths(plan.location(),plan.paths());
        }
        if(request instanceof dev.tuink.project.git.RepositoryNetwork.Plan plan){
            return gitPaths(plan.location(),plan.paths());
        }
        var target=gitWorkingPath(request);return target==null?null:java.util.Set.of(target);
    }
    private static java.util.Set<Path> gitPaths(RepositorySnapshot.Location location,List<GitPath> paths) {
        var root=Path.of(java.net.URI.create(location.workTree()));
        var result=new java.util.HashSet<Path>();
        for(var path:paths) {
            var nativePath=GitPaths.resolveIfSupported(root,path);
            if(nativePath.isEmpty())return null;
            result.add(nativePath.get());
        }
        return java.util.Set.copyOf(result);
    }
    private java.util.Set<String> gitWriteDirtyPaths(dev.tuink.project.git.RepositoryWrite.Request request) {
        return gitDirtyPaths(request.location()).stream().filter(p->gitWriteAffects(request,Path.of(java.net.URI.create(p)).normalize())).collect(java.util.stream.Collectors.toSet());
    }
    private static boolean gitWriteAffects(dev.tuink.project.git.RepositoryWrite.Request request,Path path){if(request instanceof RepositorySubmodules.Plan plan)return path.startsWith(GitPaths.resolve(Path.of(java.net.URI.create(plan.location().workTree())),plan.spec().entry().path()));var affected=gitWorkingPaths(request);return affected==null||affected.contains(path.normalize());}
    private GitSelectionActions.Selection captureGitSelectionBase() {
        var presentation = sessionContext.activePresentation();
        if (presentation == null || disposed || !modalState().isNone() || ui().openFileMode) return null;
        var sidebar = uiSessionState.sidebar;
        long project = uiSessionState.project.generation();
        boolean focused = sidebar.focused;
        var content = sidebar.content;
        BooleanSupplier owner = () -> !disposed && sessionContext.activePresentation() == presentation
            && uiSessionState.project.generation() == project
            && (!focused || sidebar.content == content) && modalState().isNone() && !ui().openFileMode;
        if(!focused&&presentation instanceof GitReflogTab reflog) {
            var target=reflog.target();boolean older=reflog.catalog.truncated()&&reflog.catalog.limit()<5000;
            if(target!=null)return GitSelectionActions.Selection.action("Reflog: @"+target.commitId().substring(0,12),"View commit",target.location(),()->owner.getAsBoolean()&&reflog.contextCurrent,()->gitWorkflow.details(target),null).withRef(target);
            if(older)return GitSelectionActions.Selection.action("Reflog: "+reflog.catalog.ref(),"Load older entries",reflog.catalog.snapshot().location(),owner,()->gitRecovery.more(reflog),null);
            return null;
        }
        if (focused && sidebar.visible) {
            if (content == SidebarState.Content.GIT) {
                var selected = sidebar.git.selection();
                if (selected == null) return null;
                return savedGitSelection(selected.request(), repositoryDirectory(repository),
                    () -> owner.getAsBoolean() && selected.equals(sidebar.git.selection())
                        && sameGitContext(repository.observation(), selected.request(), selected.generation()));
            }
            if (content == SidebarState.Content.GIT_BRANCHES) {
                var browser = sidebar.branches;
                if(browser.loading()||browser.catalogRequested())return null;
                BooleanSupplier current = owner;
                var file = browser.selectedFile();
                if (file != null) return GitSelectionActions.Selection.action("File: " + file.change().path().label(),
                    "Open Diff", file.comparison().request().context().location(),
                    () -> current.getAsBoolean() && file.equals(browser.selectedFile()), () -> openGitBranchFile(file), null);
                var row = browser.tree.selectedRow();
                if (row == null) return null;
                var selected = browser.tree.selectedTarget();
                BooleanSupplier selectedCurrent = () -> current.getAsBoolean() && row.equals(browser.tree.selectedRow())
                    && Objects.equals(selected, browser.tree.selectedTarget());
                if (row.commit() != null) {
                    var request = row.commit();
                    return GitSelectionActions.Selection.action("Commit: " + request.commit().objectId().substring(0, 7),
                        "Open commit changes", request.page().request().target().context().location(),
                        selectedCurrent, () -> openGitTreeCommit(request), null).withRef(new RepositoryRefs.Target(request.page().request().target().context().location(),request.page().request().target().context().head(),"",request.commit().objectId(),request.commit().objectId()));
                }
                var ref = browser.tree.selectedBranch();
                if (ref != null && browser.tree.catalog() != null) {
                    var context = browser.tree.catalog().request();
                    return GitSelectionActions.Selection.action("Branch: " + GitPath.display(ref.name()),
                        "Compare with current", context.location(), selectedCurrent,
                        () -> compareGitBranches(new RepositoryBranches.ComparisonRequest(context, ref, RepositoryBranches.Mode.TIPS)),
                        () -> compareGitBranches(new RepositoryBranches.ComparisonRequest(context, ref, RepositoryBranches.Mode.MERGE_BASE)))
                        .withRef(new RepositoryRefs.Target(context.location(),context.head(),ref.fullName(),ref.objectId(),ref.objectId()));
                }
                if(row.source()!=null&&browser.tree.catalog()!=null) {
                    var catalog=browser.tree.catalog();
                    for(var tag:catalog.tags())if(tag.fullName().equals(row.source().fullName())) {
                        var target=new RepositoryRefs.Target(catalog.request().location(),catalog.request().head(),tag.fullName(),tag.objectId(),tag.commitObjectId());
                        return GitSelectionActions.Selection.action("Tag: "+GitPath.display(tag.name()),"Tag details",target.location(),selectedCurrent,()->gitWorkflow.tagDetails(target),null).withRef(target);
                    }
                }
                return null;
            }
            if (content == SidebarState.Content.HISTORY) {
                var panel = sidebar.history;
                var version = panel.selectedVersion();
                if (version == null) return null;
                var mode = panel.mode();
                long epoch = panel.historyEpoch();
                var subject = fileHistorySubject();
                var source = subject == null ? null : historySource(subject);
                var location = panel.target() == null ? null : panel.target().context().location();
                BooleanSupplier current = () -> owner.getAsBoolean() && panel.historyEpoch() == epoch && panel.mode() == mode
                    && panel.selectedVersion() != null && version.key().equals(panel.selectedVersion().key())
                    && fileHistorySubject() == subject && (mode != FileVersion.CompareMode.CURRENT || source == null
                        || historySource(subject) != null && historySource(subject).text().revision() == source.text().revision()
                            && historySource(subject).metadata().equals(source.metadata()));
                String label = version.key().origin() == FileVersion.Origin.GIT
                    ? "Commit: " + version.key().value().substring(0, 7) : "Local version: " + version.key().value();
                return GitSelectionActions.Selection.action(label, "Open file Diff", location, current,
                    () -> openHistoryVersion(version), null);
            }
            if (content == SidebarState.Content.FOLDERS) {
                var entry = sidebar.selectedEntry();
                if (entry == null || entry.kind() != FileTreeModel.Kind.FILE) return null;
                return savedPathSelection(entry.path(), repository,
                    () -> owner.getAsBoolean() && entry.equals(sidebar.selectedEntry()), repositoryDirectory(repository));
            }
            return null;
        }
        if (presentation instanceof GitHistoryTab history) {
            var request = history.selectedCommit();
            if (request == null) return null;
            return GitSelectionActions.Selection.action("Commit: " + request.commit().objectId().substring(0, 7),
                "Open commit changes", request.page().request().target().context().location(),
                () -> owner.getAsBoolean() && history.contextCurrent
                    && request.equals(history.selectedCommit()), () -> openGitCommit(history, request), null)
                .withRef(new RepositoryRefs.Target(request.page().request().target().context().location(),request.page().request().target().context().head(),"",request.commit().objectId(),request.commit().objectId()));
        }
        if (presentation instanceof DiffTab diff && diff.subject instanceof RepositoryComparison.Snapshot saved) {
            long generation = repository.observation().generation();
            return GitSelectionActions.Selection.file(saved,
                () -> owner.getAsBoolean() && diff.contextCurrent && diff.subject == saved,
                snapshot -> addGitDiff(snapshot, generation, diff.repositoryDirectory));
        }
        if (presentation instanceof GitTextTab) return null;
        Path path = fileHistoryPath();
        if (path == null) return null;
        BooleanSupplier current = () -> owner.getAsBoolean() && path.equals(fileHistoryPath());
        var observation = fileHistoryRepository.observation();
        if (observation.result() instanceof RepositoryService.Ready ready
                && path.startsWith(Path.of(java.net.URI.create(ready.snapshot().location().workTree())))) {
            var projectObservation = repository.observation();
            if (projectObservation.result() instanceof RepositoryService.Ready projectReady
                    && projectReady.snapshot().location().equals(ready.snapshot().location())
                    && projectObservation.completedAtNanos() > observation.completedAtNanos())
                return savedPathSelection(path, repository, current, path.getParent());
            return savedPathSelection(path, fileHistoryRepository, current, path.getParent());
        }
        return savedPathSelection(path, repository, current, path.getParent());
    }

    private GitSelectionActions.Selection savedPathSelection(Path file,
            dev.tuink.workbench.git.RepositoryCoordinator coordinator, BooleanSupplier owner, Path directory) {
        var observation = coordinator.observation();
        if (!(observation.result() instanceof RepositoryService.Ready ready)) return null;
        var snapshot = ready.snapshot();
        Path root = Path.of(java.net.URI.create(snapshot.location().workTree()));
        if (!file.startsWith(root)) return null;
        var entry = snapshot.entries().stream().filter(value -> GitPaths.resolveIfSupported(root,value.path()).filter(file::equals).isPresent()).findFirst().orElse(null);
        BooleanSupplier current = () -> owner.getAsBoolean() && coordinator.observation().generation() == observation.generation()
            && coordinator.observation().result() instanceof RepositoryService.Ready actual
            && snapshot.location().equals(actual.snapshot().location()) && snapshot.head().equals(actual.snapshot().head());
        // A dirty document can offer Save and stage even when its saved working file matches Index/HEAD.
        if (entry == null && !snapshot.truncated() && gitDirtyPaths(snapshot.location()).contains(file.toUri().toString())) {
            var clean = new dev.tuink.project.git.RepositorySnapshot.Entry(GitPaths.relative(root,file),
                null, dev.tuink.project.git.RepositorySnapshot.Change.NONE, dev.tuink.project.git.RepositorySnapshot.Change.NONE,
                false, dev.tuink.project.git.RepositorySnapshot.Submodule.NONE);
            return savedGitSelection(new dev.tuink.project.git.RepositoryComparison.Request(snapshot.location(), snapshot.head(), clean,
                dev.tuink.project.git.RepositoryComparison.Kind.UNSTAGED), directory, current);
        }
        if (entry == null) return GitSelectionActions.Selection.action("File: " + GitPath.display(root.relativize(file).toString()),
            snapshot.truncated() ? "Status incomplete; refresh Git" : "No saved changes", snapshot.location(), current, null, null);
        var kind = entry.unstaged() || entry.untracked() ? RepositoryComparison.Kind.UNSTAGED : RepositoryComparison.Kind.STAGED;
        return savedGitSelection(new RepositoryComparison.Request(snapshot.location(), snapshot.head(), entry, kind), directory, current);
    }

    private GitSelectionActions.Selection savedGitSelection(RepositoryComparison.Request request, Path directory, BooleanSupplier current) {
        long generation = repository.observation().generation();
        return GitSelectionActions.Selection.file(request, current, snapshot -> addGitDiff(snapshot, generation, directory));
    }

    private static boolean sameGitContext(dev.tuink.workbench.git.RepositoryCoordinator.Observation observation,
                                          RepositoryComparison.Request request, long generation) {
        return observation.generation() == generation && observation.result() instanceof RepositoryService.Ready ready
            && request.location().equals(ready.snapshot().location()) && request.head().equals(ready.snapshot().head());
    }

    private dev.tuink.project.git.RepositorySnapshot gitWorkflowSnapshot() {
        if(!uiSessionState.sidebar.focused) {
            var presentation=sessionContext.activePresentation();
            if(presentation instanceof GitWorktreesTab worktrees&&worktrees.contextCurrent)return worktrees.catalog.snapshot();
            if(presentation instanceof GitBisectTab bisect&&bisect.contextCurrent)return bisect.state.operation().snapshot();
            if(presentation instanceof GitPatchTransferTab patch&&patch.contextCurrent)return patch.plan.lease().before().snapshot();
            if(presentation instanceof GitReflogTab reflog&&reflog.contextCurrent)return reflog.catalog.snapshot();
            var captured=presentation instanceof GitStashTab stash?stash.view.catalog():presentation instanceof GitStashesTab list?list.catalog:null;
            if(captured!=null){var current=gitStash.catalogFor(captured.snapshot().location());return current==null?captured.snapshot():current.snapshot();}
        }
        var first = uiSessionState.sidebar.focused ? repository : fileHistoryRepository;
        var second = first == repository ? fileHistoryRepository : repository;
        for (var coordinator : List.of(first, second)) if (coordinator.observation().result() instanceof RepositoryService.Ready ready)
            return ready.snapshot();
        return null;
    }
    private boolean gitWorkflowCurrent(dev.tuink.project.git.RepositorySnapshot.Location location) {
        if (disposed || closingFileOperations) return false;
        var snapshot = gitWorkflowSnapshot();
        return snapshot != null && snapshot.location().equals(location);
    }
    private java.util.Set<String> gitDirtyPaths(dev.tuink.project.git.RepositorySnapshot.Location location) {
        var paths = new java.util.HashSet<String>(); Path root = Path.of(java.net.URI.create(location.workTree()));
        for (var view : sessionContext.presentations()) {
            var subject = documentSubject(view); if (subject == null || logSubject(subject)) continue;
            boolean dirty = gitDocumentDirty(subject);
            Path path = JvmDocumentStorage.boundPhysicalPath(subject.binding());
            if (dirty && path != null && path.startsWith(root)) paths.add(path.toUri().toString());
        }
        return java.util.Set.copyOf(paths);
    }
    private boolean gitDocumentDirty(dev.tuink.editor.session.document.DocumentSaveSubject subject) {
        var source=sourceView(subject.documentId());
        return subject.unsavedExternalChanges()||subject instanceof dev.tuink.editor.session.document.FrozenDocumentSession frozen&&frozen.hasLocalEdits()
            ||source!=null&&source.documentSession().document()==subject&&source.state().isDirty();
    }
    private TerminalEditorApp.EditorTab sourceView(DocumentId id) {
        for (var source : tabs) if (source.documentSession().document().documentId().equals(id)) return source;
        return null;
    }
    private static Path gitStagePath(dev.tuink.project.git.RepositoryStage.Request request) {
        return GitPaths.resolve(Path.of(java.net.URI.create(request.location().workTree())),request.comparison().entry().path());
    }
    private void activateGitUnsaved(Path path) {
        for (var view : sessionContext.presentations()) {
            var subject = documentSubject(view);
            if (subject != null && path.equals(JvmDocumentStorage.boundPhysicalPath(subject.binding()))) {
                var source = sourceView(subject.documentId()); if (source != null) view = source;
                activatePresentation(sessionContext.presentations().indexOf(view)); focusDocument(); return;
            }
        }
    }
    private GitMergeView.Placement mergePlacement(){return sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab source&&source.uiState().merge!=null?source.uiState().merge.placement:null;}
    private dev.tuink.project.git.RepositoryMerge.Conflict selectedMergeConflict(){
        var active=sessionContext.activePresentation();if(active instanceof GitConflictTab file)return file.conflict;
        if(active instanceof TerminalEditorApp.EditorTab source&&source.uiState().merge!=null){var conflict=source.uiState().merge.conflict;Path path=JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding());if(path!=null&&path.equals(mergePath(conflict)))return conflict;}
        return null;
    }
    private Path mergePath(dev.tuink.project.git.RepositoryMerge.Conflict conflict){return GitPaths.resolveIfSupported(Path.of(java.net.URI.create(conflict.state().snapshot().location().workTree())),conflict.path()).orElse(null);}
    private String mergeSavedFingerprint(dev.tuink.project.git.RepositoryMerge.Conflict conflict){
        Path path=mergePath(conflict);for(var binding:fileOperationBindings())if(path!=null&&path.equals(JvmDocumentStorage.boundPhysicalPath(binding.expected()))){
            var source=sourceView(binding.subject().documentId());if(source!=null&&source.state().isDirty()||binding.subject().unsavedExternalChanges())return null;
            var version=binding.subject().binding().version();var fingerprint=version==null?null:version.contentFingerprint();return fingerprint==null?null:fingerprint.sha256();
        }
        return conflict.diskVersion();
    }
    private void showMergeTab(GitTextTab tab){cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);sessionContext.addProjection(tab);activatePresentation(sessionContext.presentations().indexOf(tab));focusDocument();eventLoop.invalidate();}
    private void openMergeResult(dev.tuink.project.git.RepositoryMerge.Conflict conflict){
        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        if(!conflict.editable()){showMergeTab(new GitConflictTab(conflict,this::copyGitText));return;}
        Path path=mergePath(conflict);if(path==null){showMergeTab(new GitConflictTab(conflict,this::copyGitText));return;}
        for(var source:tabs)if(path.equals(JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding()))){sessionContext.showSource(source.documentSession().viewId());activatePresentation(sessionContext.presentations().indexOf(sessionContext.source(source.documentSession().viewId())));installMergeView(sessionContext.source(source.documentSession().viewId()),conflict);return;}
        if(documentIo.busy()){notice().warning("Finish opening the current document first");return;}
        var document=TuiDocumentSession.create(host.clipboard);var source=new TerminalEditorApp.EditorTab(document,document.newRenderPlanBuilder(host.resolveHighlighter(path,sourceSyntax())));sessionContext.addAll(List.of(source));activateTab(sessionContext.indexOf(document.viewId()));
        pendingMergeOpen=conflict;pendingMergeView=document.viewId();openInitialPath(path,dev.tuink.editor.storage.DocumentOpenMode.DETECT);
    }
    private void settleMergeOpen(){
        if(pendingMergeOpen==null)return;var source=sessionContext.source(pendingMergeView);
        if(source==null){pendingMergeOpen=null;return;}
        if(mergePath(pendingMergeOpen).equals(JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding()))){var conflict=pendingMergeOpen;pendingMergeOpen=null;installMergeView(source,conflict);}
        else if(!documentIo.busy()&&!openingActive()){pendingMergeOpen=null;}
    }
    private void installMergeView(TerminalEditorApp.EditorTab source,dev.tuink.project.git.RepositoryMerge.Conflict conflict){
        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);source.uiState().merge=new GitMergeView(conflict);source.uiState().merge.layout=uiSessionState.gitMergeLayout;
        var subject=source.documentSession().document();var version=subject.binding().version();var fingerprint=version==null?null:version.contentFingerprint();
        if(!source.state().isDirty()&&(fingerprint==null||!fingerprint.sha256().equals(conflict.diskVersion())))externalChanges.start(subject,null,false);
        focusDocument();updateMergeMenu();eventLoop.invalidate();
    }
    private void observeMergeState(dev.tuink.project.git.RepositoryMerge.State operation){
        if(!observedMergeVersion.equals(operation.version())){observedMergeVersion=operation.version();repository.refresh();fileHistoryRepository.refresh();}
        for(var tab:sessionContext.presentations())if(tab.uiState().merge!=null){var view=tab.uiState().merge;if(view.conflict.state().snapshot().location().equals(operation.snapshot().location()))view.stale=!view.conflict.state().version().equals(operation.version());}
        updateMergeMenu();
    }
    private void updateMergeMenu(){
        if(sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab source&&source.uiState().merge!=null&&!java.util.Objects.equals(mergePath(source.uiState().merge.conflict),JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding()))){cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);source.uiState().merge=null;}
        var conflict=selectedMergeConflict();boolean fresh=conflict!=null&&uiSessionState.gitMergeState!=null&&conflict.state().version().equals(uiSessionState.gitMergeState.version());
        boolean file=fresh&&conflict.path().utf8().isPresent()&&conflict.sides().stream().noneMatch(side->side.mode().equals("160000"));uiSessionState.gitMergeConflict=conflict!=null;uiSessionState.gitMergeCanResolve=file;
        uiSessionState.gitMergeCurrent=file&&conflict.current().present();uiSessionState.gitMergeIncoming=file&&conflict.incoming().present();uiSessionState.gitMergeSaved=file&&mergeSavedFingerprint(conflict)!=null;
        uiSessionState.gitMergeView=conflict!=null&&sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab;
        uiSessionState.gitMergeBlocks=uiSessionState.gitMergeView?((TerminalEditorApp.EditorTab)sessionContext.activePresentation()).uiState().merge.blocks(((TerminalEditorApp.EditorTab)sessionContext.activePresentation()).tabSession().model()).size():0;
        if(uiSessionState.gitMergeView)((TerminalEditorApp.EditorTab)sessionContext.activePresentation()).uiState().merge.remaining=uiSessionState.gitMergeBlocks;
    }
    private boolean handleMergeCommand(TuinkCommand command){
        switch(command){
            case GIT_STATE_DETAILS -> {topMenu.close();gitMerge.details(false);}
            case GIT_CONFLICTS -> {topMenu.close();gitMerge.details(true);}
            case GIT_MERGE -> {topMenu.close();var ref=uiSessionState.gitSelection.refTarget();gitMerge.merge(ref==null?"":ref.ref().isEmpty()?ref.commitId():ref.ref());}
            case GIT_CHERRY_PICK,GIT_REVERT,GIT_REBASE,GIT_INTERACTIVE_REBASE -> {topMenu.close();var mode=command==TuinkCommand.GIT_CHERRY_PICK?dev.tuink.project.git.RepositoryRewrite.Mode.CHERRY_PICK:command==TuinkCommand.GIT_REVERT?dev.tuink.project.git.RepositoryRewrite.Mode.REVERT:command==TuinkCommand.GIT_REBASE?dev.tuink.project.git.RepositoryRewrite.Mode.REBASE:dev.tuink.project.git.RepositoryRewrite.Mode.INTERACTIVE;gitRewrite.start(mode,uiSessionState.gitSelection.refTarget());}
            case GIT_CONTINUE,GIT_SKIP,GIT_ABORT -> {topMenu.close();var action=command==TuinkCommand.GIT_CONTINUE?dev.tuink.project.git.RepositoryMerge.Action.CONTINUE:command==TuinkCommand.GIT_SKIP?dev.tuink.project.git.RepositoryMerge.Action.SKIP:dev.tuink.project.git.RepositoryMerge.Action.ABORT;var state=uiSessionState.gitMergeState;if(state!=null&&java.util.Set.of(dev.tuink.project.git.RepositoryMerge.Kind.REBASE,dev.tuink.project.git.RepositoryMerge.Kind.CHERRY_PICK,dev.tuink.project.git.RepositoryMerge.Kind.REVERT).contains(state.kind()))gitRewrite.control(action);else gitMerge.control(action);}
            case GIT_CONFLICT_REFRESH -> {topMenu.close();gitMerge.refreshConflict();}
            case GIT_RESOLVE_SAVED,GIT_RESOLVE_CURRENT,GIT_RESOLVE_INCOMING,GIT_RESOLVE_DELETE -> {topMenu.close();gitMerge.resolve(command==TuinkCommand.GIT_RESOLVE_SAVED?dev.tuink.project.git.RepositoryMerge.Choice.SAVED:command==TuinkCommand.GIT_RESOLVE_CURRENT?dev.tuink.project.git.RepositoryMerge.Choice.CURRENT:command==TuinkCommand.GIT_RESOLVE_INCOMING?dev.tuink.project.git.RepositoryMerge.Choice.INCOMING:dev.tuink.project.git.RepositoryMerge.Choice.DELETE);}
            case GIT_CONFLICT_BASE,GIT_CONFLICT_CURRENT,GIT_CONFLICT_INCOMING -> {topMenu.close();var conflict=selectedMergeConflict();if(conflict!=null){var side=command==TuinkCommand.GIT_CONFLICT_BASE?conflict.base():command==TuinkCommand.GIT_CONFLICT_CURRENT?conflict.current():conflict.incoming();var tab=new GitFileTab(List.of(side.role(),"Index path: "+side.path().label()+UiSymbols.label(" · mode ")+side.mode(),"Blob: "+side.objectId()),mergeRawLines(side.rawText()),side.problem(),-1,this::copyGitText){@Override public String qualifier(){return side.role();}@Override String status(){return UiSymbols.label("Immutable index side · Ctrl+F Find · Ctrl+C Copy");}@Override public Path captionPath(){return repositoryDirectory;}};tab.repositoryDirectory=Path.of(java.net.URI.create(conflict.state().snapshot().location().workTree()));showMergeTab(tab);}}
            case GIT_MERGE_AUTO,GIT_MERGE_PARALLEL,GIT_MERGE_STACKED -> {topMenu.close();cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);uiSessionState.gitMergeLayout=command==TuinkCommand.GIT_MERGE_AUTO?GitMergeView.Layout.AUTO:command==TuinkCommand.GIT_MERGE_PARALLEL?GitMergeView.Layout.SIDE_BY_SIDE:GitMergeView.Layout.STACKED;if(ui().merge!=null)ui().merge.layout=uiSessionState.gitMergeLayout;eventLoop.invalidate();}
            case GIT_MERGE_EXIT -> {topMenu.close();cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);ui().merge=null;updateMergeMenu();eventLoop.invalidate();}
            case GIT_MERGE_NEXT,GIT_MERGE_PREVIOUS,GIT_MERGE_USE_CURRENT,GIT_MERGE_USE_INCOMING,GIT_MERGE_USE_BOTH -> {topMenu.close();mergeBlock(command);}
            default -> {return false;}
        }
        return true;
    }
    private void mergeBlock(TuinkCommand command) {
        if (!uiSessionState.gitMergeView) return;
        var source = (TerminalEditorApp.EditorTab) sessionContext.activePresentation();
        var model = source.tabSession().model();
        boolean navigation = command == TuinkCommand.GIT_MERGE_NEXT || command == TuinkCommand.GIT_MERGE_PREVIOUS;
        if (!navigation && (activeSurface().documentLocked() || activeSurface().reading() || activeSurface().logMode())) {
            notice().warning("Result is read only");
            return;
        }
        var lines = model.snapshotLines();
        var blocks = source.uiState().merge.blocks(model);
        if (blocks.isEmpty()) return;
        int line = source.tabSession().state().getCursor().line();
        if (navigation) {
            var selected = command == TuinkCommand.GIT_MERGE_NEXT
                ? blocks.stream().filter(b -> b.start() > line).findFirst().orElse(blocks.getFirst())
                : blocks.stream().filter(b -> b.start() < line).reduce((a, b) -> b).orElse(blocks.getLast());
            source.documentSession().execute(new DocumentCommand.MoveTo(
                new dev.tuink.editor.document.TextPosition(selected.start(), 0), false));
        } else {
            var block = blocks.stream().filter(b -> line >= b.start() && line < b.end()).findFirst().orElse(blocks.getFirst());
            var edits = new java.util.ArrayList<dev.tuink.editor.document.TextEdit>();
            if (command != TuinkCommand.GIT_MERGE_USE_INCOMING) edits.add(mergeDelete(lines, block.start(), block.currentStart()));
            if (command == TuinkCommand.GIT_MERGE_USE_CURRENT) edits.add(mergeDelete(lines, block.currentEnd(), block.end()));
            else if (command == TuinkCommand.GIT_MERGE_USE_INCOMING) {
                edits.add(mergeDelete(lines, block.start(), block.incomingStart()));
                edits.add(mergeDelete(lines, block.incomingEnd(), block.end()));
            } else {
                edits.add(mergeDelete(lines, block.currentEnd(), block.incomingStart()));
                edits.add(mergeDelete(lines, block.incomingEnd(), block.end()));
            }
            var document = source.documentSession().document();
            var result = document.applyWorkspaceEdit(new dev.tuink.editor.document.WorkspaceEdit(
                document.documentId(), model.revision(), edits));
            if (result instanceof dev.tuink.editor.session.document.WorkspaceEditResult.Rejected)
                notice().warning("Result changed or is busy; choose the block again");
        }
        focusDocument();
        updateMergeMenu();
        eventLoop.invalidate();
    }
    private List<String> mergeRawLines(String text){var lines=new java.util.ArrayList<>(List.of(text.split("(?<=\\n)|(?<=\\r)(?!\\n)",-1)));if(!lines.isEmpty()&&lines.getLast().isEmpty())lines.removeLast();return lines;}
    private dev.tuink.editor.document.TextEdit mergeDelete(List<String> lines, int start, int end) {
        var finish = end < lines.size() ? new dev.tuink.editor.document.TextPosition(end, 0)
            : new dev.tuink.editor.document.TextPosition(lines.size() - 1, lines.getLast().length());
        return new dev.tuink.editor.document.TextEdit(new dev.tuink.editor.document.TextRange(
            new dev.tuink.editor.document.TextPosition(start, 0), finish), "");
    }
    private void handleGitDialog(GitDialogs.Action action){if(GitAdvancedWorkflow.form(uiSessionState.gitDialog))gitAdvanced.action(action);else if(GitLocalToolsWorkflow.form(uiSessionState.gitDialog))gitLocalTools.action(action);else if(GitRecoveryWorkflow.form(uiSessionState.gitDialog))gitRecovery.action(action);else if(GitRewriteWorkflow.form(uiSessionState.gitDialog))gitRewrite.action(action);else if(GitStashWorkflow.form(uiSessionState.gitDialog))gitStash.action(action);else if(GitMergeWorkflow.form(uiSessionState.gitDialog))gitMerge.action(action);else if(GitNetworkWorkflow.networkState(uiSessionState.gitDialog))gitNetwork.action(action);else gitWorkflow.action(action);}
    private void cancelGitDialog(){if(GitAdvancedWorkflow.form(uiSessionState.gitDialog))gitAdvanced.cancel();else if(GitLocalToolsWorkflow.form(uiSessionState.gitDialog))gitLocalTools.cancel();else if(GitRecoveryWorkflow.form(uiSessionState.gitDialog))gitRecovery.cancel();else if(GitRewriteWorkflow.form(uiSessionState.gitDialog))gitRewrite.cancel();else if(GitStashWorkflow.form(uiSessionState.gitDialog))gitStash.cancel();else if(GitMergeWorkflow.form(uiSessionState.gitDialog))gitMerge.cancel();else if(GitNetworkWorkflow.networkState(uiSessionState.gitDialog))gitNetwork.cancel();else gitWorkflow.cancel();}
    private boolean gitWriteAvailable() {
        if(pendingRefSave!=null||gitChangingFiles){notice().warning("Branch switch is preparing or updating documents");return false;}
        if (pendingGitSave != null || gitSavePreparation.busy()) { notice().warning("Save and stage is still preparing; wait or press Esc to cancel"); return false; }
        if (gitWrites.busy()) { notice().warning("A Git write is already in progress"); return false; }
        if (autoStageSaving()) { notice().warning("Save and auto-stage is still in progress"); return false; }
        if (gitOperationContext() && gitOperation.view().canCheck()) { notice().warning("Check the previous Git result before retrying"); return false; }
        return !disposed && !closingFileOperations;
    }

    private boolean autoStageSaving() {
        return pendingSaveUi != null && pendingSaveUi.autoStage() != null || snapshotSaves.autoStageSaving();
    }

    private void toggleGitAutoStage() {
        var snapshot = gitWorkflowSnapshot();
        if (snapshot == null) { notice().warning("Open a Git repository to configure auto-stage"); return; }
        String repositoryId = snapshot.location().commonDirectory();
        var preferences = uiSessionState.gitPreferences.toggleAutoStage(repositoryId);
        uiSessionState.gitPreferences = preferences;
        notice().info("Auto-stage on save " + (preferences.autoStage(repositoryId) ? "enabled" : "disabled") + " for this repository");
        reportTemporaryPreferencesChange();
        eventLoop.invalidate();
    }

    private GitAutoStage gitAutoStage(dev.tuink.editor.session.document.DocumentSaveSubject subject) {
        if (uiSessionState.gitPreferences.autoStageRepositories().isEmpty() || pendingGitSave != null
                || pendingRefSave != null || gitChangingFiles || gitWrites.busy() || gitOperation.view().canCheck()
                || snapshotCloses.values().stream().anyMatch(close -> close.subject() == subject)
                || !(subject.binding().version() instanceof dev.tuink.storage.jvm.FileBaseline previous)) return null;
        return new GitAutoStage(repositoryService, uiSessionState.gitPreferences.autoStageRepositories(), previous);
    }
    private void saveBeforeGitSwitch(dev.tuink.project.git.RepositoryWrite.Request request,boolean copy) {
        if(!gitWriteAvailable()||documentIo.busy())return;
        var dirty=gitWriteDirtyPaths(request);
        for(var view:sessionContext.presentations()) {
            var subject=documentSubject(view);if(subject==null)continue;
            Path path=JvmDocumentStorage.boundPhysicalPath(subject.binding());
            if(path==null||!dirty.contains(path.toUri().toString())||!gitDocumentDirty(subject))continue;
            var source=sourceView(subject.documentId());if(source!=null&&source.documentSession().document()==subject)view=source;
            activatePresentation(sessionContext.presentations().indexOf(view));focusDocument();
            pendingRefSave=new PendingRefSave(request,subject.documentId(),uiSessionState.project.generation());
            executeDocumentSaveCommand(copy?TuinkCommand.DOCUMENT_SAVE_AS:TuinkCommand.DOCUMENT_SAVE);eventLoop.invalidate();return;
        }
        resumeGitFileWrite(request);
    }
    private void resumeGitFileWrite(dev.tuink.project.git.RepositoryWrite.Request request) {
        if(GitAdvancedWorkflow.owns(request))gitAdvanced.resume((RepositoryLocal.Request)request);else if(request instanceof RepositoryLocal.Request local)gitLocalTools.resume(local);else if(request instanceof dev.tuink.project.git.RepositoryRecovery.Plan reset)gitRecovery.resume(reset);else if(request instanceof dev.tuink.project.git.RepositoryRewrite.Plan replay)gitRewrite.resume(replay);else if(request instanceof dev.tuink.project.git.RepositoryStash.Plan stash)gitStash.resume(stash);else if(request instanceof RepositoryRefs.Change refs)gitWorkflow.continueSwitch(refs);else if(request instanceof dev.tuink.project.git.RepositoryNetwork.Plan plan)gitNetwork.resume(plan);else if(request instanceof dev.tuink.project.git.RepositoryMerge.Plan plan)gitMerge.resume(plan);else gitWorkflow.resumeWrite(request);
    }
    private void settleRefSave() {
        if(pendingRefContinuation!=null&&modalState().isNone()&&!ui().openFileMode&&!documentIo.busy()) {
            var request=pendingRefContinuation;pendingRefContinuation=null;resumeGitFileWrite(request);
        }
        var pending=pendingRefSave;if(pending==null||documentIo.busy())return;
        for(var view:sessionContext.presentations()) {
            var subject=documentSubject(view);if(subject==null||!subject.documentId().equals(pending.document()))continue;
            if(subject.io().busy()||!modalState().isNone())return;
        }
        pendingRefSave=null;pending.request().close();notice().info("Git file operation cancelled; document text and Undo kept");
    }
    private void reconcileGitDocuments() {
        if(!gitChangingFiles||gitWrites.busy()||externalChanges.busy()||documentIo.busy())return;
        while(!gitReloads.isEmpty()) {
            var binding=gitReloads.removeFirst();var subject=binding.subject();
            if(!liveSubject(subject)||!subject.binding().equals(binding.expected()))continue;
            boolean dirty=subject.unsavedExternalChanges()||subject instanceof dev.tuink.editor.session.document.FrozenDocumentSession frozen&&frozen.hasLocalEdits();
            var source=sourceView(subject.documentId());dirty|=source!=null&&source.state().isDirty();
            if(dirty){externalStatus(subject,"Working file changed; unsaved text kept. Use Update from disk explicitly.",true);continue;}
            if(externalChanges.start(subject,null,false))return;
            externalStatus(subject,"Working file changed; document kept. Update from disk when file operations finish.",true);
        }
        gitChangingFiles=false;projectSearch.changed(System.nanoTime());eventLoop.invalidate();
    }
    private void openGitTagDetails(RepositoryRefs.Preview preview) {
        var target=preview.target();
        var text=new java.util.ArrayList<String>(List.of("Ref: "+target.ref(),"Object: "+target.objectId(),"Commit: "+target.commitId(),"Type: "+preview.tagType(),"Signature: not verified",""));
        text.addAll(preview.tagMessage().lines().toList());
        var tab=new GitFileTab(List.of(UiSymbols.label("Local tag · ")+GitPath.display(target.name()),""),text.stream().map(line->line+"\n").toList(),"",repository.observation().generation(),this::copyGitText) {
            @Override public String qualifier(){return "Tag: "+GitPath.display(target.name());}
            @Override public Path captionPath(){return Path.of(java.net.URI.create(target.location().workTree()));}
            @Override String status(){return UiSymbols.label("Local tag details · Ctrl+F Find · Ctrl+C Copy");}
        };
        tab.repositoryDirectory=Path.of(java.net.URI.create(target.location().workTree()));
        sessionContext.addProjection(tab);activatePresentation(sessionContext.presentations().indexOf(tab));focusDocument();eventLoop.invalidate();
    }
    private void startGitWrite(dev.tuink.project.git.RepositoryWrite.Request request) {
        if (!gitWriteAvailable()) return;
        if(request instanceof RepositoryLocal.Request local){String refusal=localGitGuard(local);if(!refusal.isEmpty()){notice().warning(refusal);return;}}
        if(gitChangesWorkingFiles(request)) {
            if(documentIo.busy()||fileOperationBindings().stream().anyMatch(b->b.subject().io().busy())||!gitWriteDirtyPaths(request).isEmpty()) {
                notice().warning("Documents changed; finish file operations and reopen the Git action");return;
            }
            externalChanges.close();externalFiles.suspend();cancelPreviewReopen();cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            gitChangingFiles=true;projectSearch.changed(System.nanoTime());
        }
        gitOperationPresentation = sessionContext.activePresentation(); gitOperationProject = uiSessionState.project.generation();
        gitOperationFolderOwned = uiSessionState.project.root() != null && repository.observation().result() instanceof RepositoryService.Ready ready
            && ready.snapshot().location().equals(request.location());
        var run = gitOperation.start(request, uiSessionState.gitPreferences.logKiB() * 1024); if(GitAdvancedWorkflow.form(uiSessionState.gitDialog))gitAdvanced.started(run.id());else if(GitLocalToolsWorkflow.form(uiSessionState.gitDialog))gitLocalTools.started(run.id());else if(GitRecoveryWorkflow.form(uiSessionState.gitDialog))gitRecovery.started(run.id());else if(GitRewriteWorkflow.form(uiSessionState.gitDialog))gitRewrite.started(run.id());else if(GitStashWorkflow.form(uiSessionState.gitDialog))gitStash.started(run.id());else if(GitMergeWorkflow.form(uiSessionState.gitDialog))gitMerge.started(run.id());else if(GitNetworkWorkflow.networkState(uiSessionState.gitDialog))gitNetwork.started(run.id());else gitWorkflow.started(run.id());
        notice().info(request.label() + UiSymbols.label(" · ") + request.target());
        gitWrites.submitMutation(() -> { try { return repositoryService.write(request, run, run::stopRequested); } finally { eventLoop.invalidate(); } },
            result -> finishGitWrite(run, result.succeeded() ? result.value() : null));
        synchronizeGitOperation(); eventLoop.invalidate();
    }
    private void saveGitSelection(dev.tuink.project.git.RepositoryStage.Request request) {
        if (!gitWriteAvailable() || documentIo.busy()) { notice().warning("Wait for the current file operation"); return; }
        Path path = gitStagePath(request); activateGitUnsaved(path); var subject = currentDocumentSubject();
        if (subject == null || !path.equals(JvmDocumentStorage.boundPhysicalPath(subject.binding()))) { notice().warning("The selected document is no longer open"); return; }
        pendingGitSave = new PendingGitSave(request, subject.documentId(), uiSessionState.project.generation());
        executeDocumentSaveCommand(TuinkCommand.DOCUMENT_SAVE);
        if (pendingGitSave != null && !subject.io().busy() && modalState().isNone()) pendingGitSave = null;
    }
    private void settleGitSaveContinuation() {
        var pending = pendingGitSave;
        if (pending == null) return;
        for (var view : sessionContext.presentations()) {
            var subject = documentSubject(view);
            if (subject == null || !subject.documentId().equals(pending.document())) continue;
            var modal = view.uiState().modalState;
            if (subject.io().busy() || modal.isSaveAs() || modal.isSaveOverwriteConfirm() || modal.isSaveUtf8Confirm()) return;
        }
        // A cancelled encoding/overwrite choice owns no later Save-and-stage continuation.
        pendingGitSave = null;
    }
    private void stageAfterGitSave(DocumentIoCoordinator.Saved saved) {
        var pending = pendingGitSave;
        if (pending == null || !pending.document().equals(saved.documentId())) return;
        pendingGitSave = null;
        if (sessionContext.presentations().stream().noneMatch(view -> documentSubject(view) != null && documentSubject(view).documentId().equals(saved.documentId()))
            || pending.project() != uiSessionState.project.generation() || !gitWorkflowCurrent(pending.request().location())
            || !(saved.receipt().baseline() instanceof dev.tuink.storage.jvm.FileBaseline baseline)
            || !baseline.target().equals(gitStagePath(pending.request()))) { notice().warning("Save completed; Git context changed, review before staging"); return; }
        long project = pending.project();
        gitSavePreparation.submit(() -> {
            try {
                var state = repositoryService.status(pending.request().location().workTree(), () -> disposed);
                if (!(state instanceof RepositoryService.Ready ready) || !ready.snapshot().head().equals(pending.request().head())
                    || !ready.snapshot().location().equals(pending.request().location())) return new dev.tuink.project.git.RepositoryStage.Failure(RepositoryService.Problem.CONTEXT_CHANGED, "Repository changed after Save");
                var entry = ready.snapshot().entries().stream().filter(e -> e.path().equals(pending.request().comparison().entry().path())).findFirst().orElse(null);
                if (entry == null) return new dev.tuink.project.git.RepositoryStage.Failure(RepositoryService.Problem.INVALID_RESPONSE, "Saved file has no changes to stage");
                return repositoryService.prepareStage(new dev.tuink.project.git.RepositoryComparison.Request(ready.snapshot().location(), ready.snapshot().head(), entry,
                    dev.tuink.project.git.RepositoryComparison.Kind.UNSTAGED), dev.tuink.project.git.RepositoryStage.Action.STAGE, () -> disposed);
            } finally { eventLoop.invalidate(); }
        }, result -> {
            if (project != uiSessionState.project.generation() || !gitWorkflowCurrent(pending.request().location())
                || sessionContext.presentations().stream().noneMatch(view -> {
                    var subject = documentSubject(view);
                    return subject != null && subject.documentId().equals(pending.document())
                        && baseline.target().equals(JvmDocumentStorage.boundPhysicalPath(subject.binding()));
                })) return;
            if (result.succeeded() && result.value() instanceof dev.tuink.project.git.RepositoryStage.Prepared prepared
                && prepared.request().version().diskDigest().equals(baseline.sha256()) && prepared.request().version().diskSize() == baseline.byteSize()) startGitWrite(prepared.request());
            else notice().warning(result.succeeded() && result.value() instanceof dev.tuink.project.git.RepositoryStage.Failure failure ? failure.message() : "Saved file changed after Save; review before staging");
        }); eventLoop.invalidate();
    }

    private void stageGitSelection(CommandInvocation invocation) {
        if (!gitWriteAvailable()) return;
        var request = gitSelection.stage(invocation);
        if (request == null) return;
        gitOperationPresentation = sessionContext.activePresentation();
        gitOperationProject = uiSessionState.project.generation();
        gitOperationFolderOwned = uiSessionState.project.root() != null
            && repository.observation().result() instanceof RepositoryService.Ready ready
            && ready.snapshot().location().equals(request.comparison().location());
        var run = gitOperation.start(request, uiSessionState.gitPreferences.logKiB() * 1024);
        notice().info(UiSymbols.label("Staging saved version · ") + request.comparison().entry().path().label());
        gitWrites.submitMutation(() -> {
            try { return repositoryService.stageOperation(request, run, run::stopRequested); }
            finally { eventLoop.invalidate(); }
        }, completion -> finishGitOperation(run, completion.succeeded() ? completion.value() : null));
        uiSessionState.gitWriteBusy = gitWrites.busy();
        eventLoop.invalidate();
    }

    private boolean gitOperationContext() {
        var creationRun=gitOperation.current();
        if(creationRun!=null&&creationRun.operation() instanceof dev.tuink.project.git.RepositoryNetwork.Creation creation)
            return gitOperationProject==uiSessionState.project.generation()||java.util.Objects.equals(uiSessionState.project.root(),Path.of(java.net.URI.create(creation.directory())));

        var run = gitOperation.current();
        if (run == null || disposed || closingFileOperations || uiSessionState.project.generation() != gitOperationProject) return false;
        if (sessionContext.activePresentation() == gitOperationPresentation) return true;
        if (sessionContext.activePresentation() instanceof GitOperationTab details && details.operationId.equals(run.id())) return true;
        if (gitOperationFolderOwned) return true;
        if (sessionContext.activePresentation() instanceof GitCapabilitiesTab report)
            return run.operation().location().equals(report.repositoryLocation);
        Path path = fileHistoryPath();
        return path != null && path.startsWith(Path.of(java.net.URI.create(run.operation().location().workTree())));
    }
    private void synchronizeGitOperation() {
        uiSessionState.gitOperation = gitOperationContext() ? gitOperation.view() : dev.tuink.workbench.git.RepositoryOperationSession.View.EMPTY;
        uiSessionState.gitWriteBusy = gitWrites.busy() || autoStageSaving() || pendingGitSave != null || gitSavePreparation.busy() || pendingRefSave!=null || pendingRefContinuation!=null || gitChangingFiles || uiSessionState.gitOperation.canCheck();
    }
    private void finishGitOperation(dev.tuink.workbench.git.RepositoryOperationSession.Run run, dev.tuink.project.git.RepositoryStage.Execution execution) {
        if (disposed || closingFileOperations) return;
        if (execution == null) execution = new dev.tuink.project.git.RepositoryStage.Execution(
            new dev.tuink.project.git.RepositoryStage.Failure(RepositoryService.Problem.COMMAND_FAILED, "Git operation failed"),
            dev.tuink.project.git.RepositoryStage.State.unknown("Check the operation result before retrying"), run.stopRequested(), run.desiredIndexEntry());
        if (!gitOperation.finish(run, execution)) return;
        afterGitWrite(run, run.receipt());
    }
    private void finishGitWrite(dev.tuink.workbench.git.RepositoryOperationSession.Run run, dev.tuink.project.git.RepositoryWrite.Result result) {
        if (disposed || closingFileOperations) return;
        if (result == null) result = dev.tuink.project.git.RepositoryWrite.Result.unknown("Git result unknown; check before retrying");
        if (!gitOperation.finish(run, result)) return;
        afterGitWrite(run, result);
    }
    private void afterGitWrite(dev.tuink.workbench.git.RepositoryOperationSession.Run run, dev.tuink.project.git.RepositoryWrite.Result result) {
        if (gitOperationContext()) {
            for (var coordinator : List.of(repository, fileHistoryRepository))
                if (coordinator == repository && gitOperationFolderOwned
                    || coordinator.observation().result() instanceof RepositoryService.Ready ready
                        && ready.snapshot().location().equals(run.operation().location())
                    || coordinator.observation().workingFolder() != null && Path.of(java.net.URI.create(coordinator.observation().workingFolder()))
                        .startsWith(Path.of(java.net.URI.create(run.operation().location().workTree())))) coordinator.refreshAfterWrite();
            invalidateGitSavedViews(run.operation().location());
        }
        if(GitAdvancedWorkflow.owns(run.operation())){if(!GitAdvancedWorkflow.form(uiSessionState.gitDialog))gitWorkflow.finished(run.operation(),result);gitAdvanced.finished(result);}else if(run.operation() instanceof RepositoryLocal.Request){if(!GitLocalToolsWorkflow.form(uiSessionState.gitDialog))gitWorkflow.finished(run.operation(),result);gitLocalTools.finished(result);}else if(run.operation() instanceof dev.tuink.project.git.RepositoryRecovery.Plan){if(!GitRecoveryWorkflow.form(uiSessionState.gitDialog))gitWorkflow.finished(run.operation(),result);gitRecovery.finished(result);}else if(run.operation() instanceof dev.tuink.project.git.RepositoryRewrite.Plan){if(!GitRewriteWorkflow.form(uiSessionState.gitDialog))gitWorkflow.finished(run.operation(),result);gitRewrite.finished(result);}else if(run.operation() instanceof dev.tuink.project.git.RepositoryStash.Plan stash){if(!GitStashWorkflow.form(uiSessionState.gitDialog))gitWorkflow.finished(run.operation(),result);gitStash.finished(stash,result);}else if(run.operation() instanceof dev.tuink.project.git.RepositoryMerge.Plan){if(!GitMergeWorkflow.form(uiSessionState.gitDialog))gitWorkflow.finished(run.operation(),result);gitMerge.finished(result);}else if(run.operation() instanceof dev.tuink.project.git.RepositoryNetwork.Plan||run.operation() instanceof dev.tuink.project.git.RepositoryNetwork.Change||run.operation() instanceof dev.tuink.project.git.RepositoryNetwork.Creation)gitNetwork.finished(run.operation(),result);else gitWorkflow.finished(run.operation(), result);
        if (run.operation() instanceof dev.tuink.project.git.RepositoryRecovery.Plan ||run.operation() instanceof dev.tuink.project.git.RepositoryRewrite.Plan ||run.operation() instanceof dev.tuink.project.git.RepositoryStash.Plan || run.operation() instanceof dev.tuink.project.git.RepositoryCommit.Request || run.operation() instanceof RepositoryRefs.Change || run.operation() instanceof dev.tuink.project.git.RepositoryNetwork.Plan ||run.operation() instanceof dev.tuink.project.git.RepositoryNetwork.Change) {
            uiSessionState.sidebar.branches.requestCatalog(); uiSessionState.sidebar.history.reload();
        }
        var active = sessionContext.activePresentation();
        boolean detailsOwnResult = active instanceof GitOperationTab details && details.operationId.equals(run.id());
        boolean formOwnsResult = modalState().isGitDialog() && uiSessionState.gitDialog != null
            && run.id().equals(uiSessionState.gitDialog.operationId) && !uiSessionState.gitDialog.error.isEmpty();
        if (result.succeeded() && !result.stopped()) {
            if (gitOperationContext() && (active == gitOperationPresentation || detailsOwnResult))
                notice().info(gitOperation.view().message());
        } else if (!formOwnsResult && !detailsOwnResult) {
            String repositoryPath = GitPath.display(Path.of(java.net.URI.create(run.operation().location().workTree())).toString());
            notice().error(run.operation().label() + ": " + gitOperation.view().message() + " (" + repositoryPath + ")");
        }
        if(run.operation() instanceof RepositoryRefs.Change||run.operation() instanceof dev.tuink.project.git.RepositoryRecovery.Plan)for(var view:sessionContext.presentations())
            if(view instanceof GitTextTab text&&!(text instanceof GitOperationTab)&&text.repositoryDirectory!=null
                    &&text.repositoryDirectory.startsWith(Path.of(java.net.URI.create(run.operation().location().workTree())))) {
                text.repositoryInvalidated=true;text.contextCurrent=false;
            }
        if(gitChangesWorkingFiles(run.operation())) {
            externalFiles.suspend();
            Path root=Path.of(java.net.URI.create(run.operation().location().workTree()));
            for(var binding:fileOperationBindings()) {
                Path path=JvmDocumentStorage.boundPhysicalPath(binding.expected());
                if(path!=null&&path.startsWith(root)&&gitWriteAffects(run.operation(),path))gitReloads.add(binding);
            }
            if(gitOperationContext()&&(gitOperationFolderOwned||uiSessionState.project.root()==null))notes.openProject(notesDirectoryContext);
            projectSearch.changed(System.nanoTime());reconcileGitDocuments();
        }
        gitMerge.refresh();gitStash.refresh();
        if((run.operation() instanceof RepositoryPatchTransfer.Plan patch&&patch.spec().action()==RepositoryPatchTransfer.Action.APPLY_SERIES||run.operation() instanceof dev.tuink.project.git.RepositoryMerge.Plan am&&am.before().kind()==dev.tuink.project.git.RepositoryMerge.Kind.AM&&(am.action()==dev.tuink.project.git.RepositoryMerge.Action.CONTINUE||am.action()==dev.tuink.project.git.RepositoryMerge.Action.SKIP))&&!result.succeeded()&&result.outcome()==dev.tuink.project.git.RepositoryStage.Outcome.CHANGED){
            if(uiSessionState.gitDialog!=null&&!uiSessionState.gitDialog.busy)cancelGitDialog();gitMerge.details(true);
        }
        synchronizeGitOperation(); eventLoop.invalidate();
    }
    private void invalidateGitSavedViews(dev.tuink.project.git.RepositorySnapshot.Location location) {
        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        cancelGitQuery();
        gitSelection.opened(null);
        for (var view : sessionContext.presentations()) if (view instanceof DiffTab diff && diff.snapshot != null
                && diff.snapshot.request().location().equals(location)) {
            diff.repositoryInvalidated = true; diff.contextCurrent = false;
        }
        var tree = uiSessionState.sidebar.tree;
        if (tree != null && tree.root().startsWith(Path.of(java.net.URI.create(location.workTree())))) tree.refresh();
        // Stage changes Index only. Saved/open document baselines and Undo must keep their identity.
    }
    private void gitOperationCommand(TuinkCommand command, CommandInvocation invocation) {
        var run = gitOperation.current();
        if (run == null || !gitOperationContext() || !run.id().equals(invocation.argument("operation").orElse(""))) {
            notice().warning("Git operation context changed; reopen Current operation"); return;
        }
        if (command == TuinkCommand.GIT_OPERATION_DETAILS) {
            var snapshot = gitOperation.capture(run.id());
            if (snapshot == null) return;
            for (var tab : List.copyOf(sessionContext.presentations())) if (tab instanceof GitOperationTab) closeView(sessionContext.presentations().indexOf(tab));
            var details = new GitOperationTab(snapshot, repository.observation().generation(), this::copyGitText);
            sessionContext.addProjection(details); activatePresentation(sessionContext.presentations().indexOf(details)); focusDocument();
        } else if (command == TuinkCommand.GIT_OPERATION_STOP) {
            if (!gitOperation.stop(run.id())) notice().info("Git is checking the result; Stop is unavailable");
        } else if (command == TuinkCommand.GIT_OPERATION_CHECK && !gitWrites.busy()) {
            var checking = gitOperation.recheck(run.id());
            if (checking == null) return;
            if (checking.execution() == null) {
                gitWrites.submitMutation(() -> repositoryService.checkWrite(checking.operation(), checking.token()),
                    result -> finishGitWrite(checking, result.succeeded() ? result.value() : null));
                synchronizeGitOperation(); eventLoop.invalidate(); return;
            }
            gitWrites.submitMutation(() -> {
                try {
                    var state = repositoryService.stageState(checking.request(), checking.desiredIndexEntry());
                    var previous = checking.execution();
                    return new dev.tuink.project.git.RepositoryStage.Execution(previous.result(), state, previous.stopRequested(), previous.desiredIndexEntry());
                } finally { eventLoop.invalidate(); }
            }, result -> finishGitOperation(checking, result.succeeded() ? result.value() : null));
        }
        synchronizeGitOperation(); eventLoop.invalidate();
    }

    private void updateRepository() {
        var sidebar = uiSessionState.sidebar;
        var preferences = uiSessionState.gitPreferences;
        if (!preferences.equals(appliedGitPreferences)) {
            repositoryService.limits(preferences.limits());
            repository.refreshSeconds(preferences.refreshSeconds());
            fileHistoryRepository.refreshSeconds(preferences.refreshSeconds());
            appliedGitPreferences = preferences;
        }
        sidebar.branches.historyLimit(preferences.historyCommits());
        sidebar.history.historyLimit(preferences.historyCommits());
        for (var presentation : sessionContext.presentations()) if (presentation instanceof GitHistoryTab history)
            history.historyLimit(preferences.historyCommits());
        Path folder = directoryContext();
        repository.context(folder == null ? null : folder.toUri().toString(), uiSessionState.project.generation());
        if (repository.tick(System.nanoTime(), sidebar.gitStatusVisible()
            || topMenu.isOpen() && topMenu.state().openMenuIndex() == TopMenuController.GIT_INDEX))
            eventLoop.invalidate();
        uiSessionState.gitAvailable = repository.observation().result() instanceof dev.tuink.project.git.RepositoryService.Ready;
        boolean hadGit = sidebar.gitEnabled();
        if (hadGit && !uiSessionState.gitAvailable) cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        sidebar.gitAvailable(uiSessionState.gitAvailable);
        if (uiSessionState.gitAvailable && !hadGit) {
            sidebar.branches.requestCatalog();
            fileHistoryRepository.refresh();
        }
        var dirty = repository.observation().result() instanceof RepositoryService.Ready ready ? gitDirtyPaths(ready.snapshot().location()) : java.util.Set.<String>of();
        sidebar.git.adopt(repository.observation(), dirty);
        sidebar.branches.context(repository.observation().generation());
        if (sidebar.gitEnabled()) sidebar.gitTree.adopt(repository.observation());
        else sidebar.gitTree.clear();
        if (sidebar.tree != null) {
            var files = sidebar.gitTree.virtualFiles();
            if (sidebar.virtualTree != sidebar.tree || sidebar.virtualFiles != files) {
                if (!sidebar.tree.virtualFiles().equals(files)) {
                    cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                    sidebar.tree.setVirtualFiles(files);
                }
                sidebar.virtualTree = sidebar.tree; sidebar.virtualFiles = files;
            }
            sidebar.tree.setDecorations(sidebar.gitTree.rows());
        }
        for (var presentation : sessionContext.presentations()) if (presentation instanceof GitTextTab diff) {
            diff.diffLayout(uiSessionState.diffLayoutSetting);
            diff.textOptions(uiSessionState.textOptions(dev.tuink.tui.flow.TextViewPreferences.View.DIFF));
            if (diff instanceof FileHistoryDiffTab) continue;
            if(diff instanceof GitStashTab stash) {
                var catalog=gitStash.catalogFor(stash.view.catalog().snapshot().location());
                diff.contextCurrent=!diff.repositoryInvalidated&&catalog!=null&&catalog.version().equals(stash.view.catalog().version())
                    &&catalog.snapshot().head().equals(stash.view.catalog().snapshot().head());
                continue;
            }
            RepositoryBranches.Request inspection=diff instanceof GitSubmodulesTab modules?modules.catalog.context()
                :diff instanceof GitLfsTab lfs?lfs.catalog.context()
                :diff instanceof GitChangedTextTab search?search.page.request().context()
                :diff instanceof GitSignatureTab signature?new RepositoryBranches.Request(signature.verification.target().location(),signature.verification.target().head())
                :diff instanceof GitWorktreesTab worktrees?new RepositoryBranches.Request(worktrees.catalog.snapshot().location(),worktrees.catalog.snapshot().head())
                :diff instanceof GitBisectTab bisect?new RepositoryBranches.Request(bisect.state.operation().snapshot().location(),bisect.state.operation().snapshot().head())
                :diff instanceof GitPatchTransferTab patch?new RepositoryBranches.Request(patch.plan.location(),patch.plan.head())
                :diff instanceof GitReflogTab reflog?new RepositoryBranches.Request(reflog.catalog.snapshot().location(),reflog.catalog.snapshot().head())
                :diff instanceof GitTreesTab trees?trees.comparison.request().context()
                :diff instanceof GitInspectedVersionTab revision?new RepositoryBranches.Request(revision.version.request().target().location(),revision.version.request().target().head())
                :diff instanceof GitDetailsTab details&&details.target!=null?new RepositoryBranches.Request(details.target.location(),details.target.head()):null;
            if(inspection!=null) {
                var captured=inspection;
                diff.contextCurrent=!diff.repositoryInvalidated&&List.of(repository,fileHistoryRepository).stream().anyMatch(coordinator->
                    coordinator.observation().result() instanceof RepositoryService.Ready ready&&ready.snapshot().location().equals(captured.location())&&ready.snapshot().head().equals(captured.head()));
                continue;
            }
            if(diff instanceof GitDetailsTab||diff instanceof GitRemotesTab||diff instanceof GitStashesTab)continue;
            diff.contextCurrent = !diff.repositoryInvalidated && diff.repositoryGeneration == (diff instanceof DiffTab fileDiff && fileDiff.subject instanceof dev.tuink.project.git.RepositoryFileHistory.Diff
                ? fileHistoryRepository.observation().generation() : repository.observation().generation());
        }
        uiSessionState.deletedFileAvailable = sessionContext.activePresentation() instanceof DeletedGitFileTab deleted && !deleted.restored;
        uiSessionState.deletedWarningAvailable = host.deletedNotices.visible(TerminalEditorApp.documentId(sessionContext.activePresentation()));
        uiSessionState.deletedFileRestoreEnabled = sessionContext.activePresentation() instanceof DeletedGitFileTab deleted
            && !deleted.restoring && !deleted.restored && deleted.contextCurrent;
        if (pendingGitQuery != null) {
            var pending = pendingGitQuery;
            if (!pending.current().getAsBoolean()) { cancelGitQuery(); }
            else {
                var query = repository.query();
                if (query.id() == pending.id() && !query.loading() && query.reply() != null) {
                    pendingGitQuery = null; pending.accept().accept(query.reply()); eventLoop.invalidate();
                }
            }
        }
        if (pendingGitQuery == null) readExpandedGitDiff();
        if (sidebar.gitEnabled() && sidebar.branches.catalogRequested() && pendingGitQuery == null) {
            var observation = repository.observation();
            if (folder == null) sidebar.branches.unavailable("Open a folder to view branches");
            else if (!observation.refreshing() && observation.result() instanceof dev.tuink.project.git.RepositoryService.Ready ready)
                readGitBranches(new dev.tuink.project.git.RepositoryBranches.Request(ready.snapshot().location(), ready.snapshot().head()));
            else if (observation.result() instanceof dev.tuink.project.git.RepositoryService.NotRepository)
                sidebar.branches.unavailable("No Git repository in this folder");
            else if (observation.result() instanceof dev.tuink.project.git.RepositoryService.Failure failed)
                sidebar.branches.failure(failed.message());
        }
        if (sidebar.gitEnabled() && !sidebar.branches.catalogRequested() && !sidebar.branches.loading()
            && sidebar.branches.historyRequested() && pendingGitQuery == null) readGitPaletteHistory();
        updateFileHistory();
        var settingsRepository = gitWorkflowSnapshot();
        uiSessionState.gitSettingsRepository = settingsRepository == null ? null : settingsRepository.location().commonDirectory();
        if (!uiSessionState.gitAvailable && !uiSessionState.gitFileHistoryAvailable && !gitOperationContext() && topMenu.isOpen()
            && topMenu.state().openMenuIndex() == TopMenuController.GIT_INDEX) {
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            topMenu.close();
            eventLoop.invalidate();
        }
        if (pendingGitPalette != null) {
            var command = pendingGitPalette;
            if (pendingGitPaletteIntent != inputIntentRevision || !Objects.equals(pendingGitDirectory, gitPaletteDirectory(command))) pendingGitPalette = null;
            else if (command == TuinkCommand.FILE_HISTORY ? uiSessionState.fileHistoryAvailable : uiSessionState.gitAvailable) {
                pendingGitPalette = null;
                if (command == TuinkCommand.GIT_REFRESH) notice().info("Git status refreshed");
                else handleGitCommand(command);
            } else {
                var observation = command == TuinkCommand.FILE_HISTORY ? fileHistoryRepository.observation() : repository.observation();
                if (observation.result() != null && !observation.refreshing()) {
                    pendingGitPalette = null;
                    if (command == TuinkCommand.GIT_REFRESH) notice().warning(observation.result() instanceof RepositoryService.Failure failure
                        ? failure.message() : "No Git repository in this directory");
                }
            }
        }
    }

    private void updateFileHistory() {
        var sidebar = uiSessionState.sidebar; var panel = sidebar.history;
        Path path = fileHistoryPath(); panel.context(path);
        Path parent = path == null ? null : path.getParent();
        fileHistoryRepository.context(parent == null ? null : parent.toUri().toString(), 0);
        if (panel.takeRefresh()) { cancelFileHistoryQuery(); panel.reload(); fileHistoryRepository.refresh(); }
        if (fileHistoryRepository.tick(System.nanoTime(), sidebar.historyVisible() || gitGutterEnabled())) eventLoop.invalidate();
        var observation = fileHistoryRepository.observation();
        uiSessionState.gitFileHistoryAvailable = path != null && observation.result() instanceof dev.tuink.project.git.RepositoryService.Ready;
        var subject = fileHistorySubject();
        var local = subject == null ? null : subject.localHistory();
        var entries = uiSessionState.localHistorySetting && local != null ? local.entries() : java.util.List.<dev.tuink.editor.storage.DocumentCheckpoints.Entry>of();
        panel.locals(subject == null ? null : subject.documentId(), entries, local != null && local.limited(), local == null ? "" : local.failure());
        uiSessionState.fileHistoryAvailable = uiSessionState.gitFileHistoryAvailable || !entries.isEmpty();
        if (sidebar.historyEnabled() && !uiSessionState.fileHistoryAvailable) cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        sidebar.historyAvailable(uiSessionState.fileHistoryAvailable);
        if (path == null) panel.unavailable("Open a saved file to view its history");
        else if (observation.result() instanceof dev.tuink.project.git.RepositoryService.Ready ready) {
            var snapshot = ready.snapshot(); Path root = Path.of(java.net.URI.create(snapshot.location().workTree()));
            if (!path.startsWith(root)) panel.unavailable("Active file is outside this repository");
            else {
                String relative = root.relativize(path).toString();
                if (!root.resolve(relative).equals(path)) panel.unavailable("This platform cannot read this file name");
                else panel.target(new dev.tuink.project.git.RepositoryFileHistory.Target(
                    new dev.tuink.project.git.RepositoryBranches.Request(snapshot.location(), snapshot.head()),
                    new dev.tuink.project.git.GitPath(relative.getBytes(java.nio.charset.StandardCharsets.UTF_8)), panel.view(),panel.filters()));
            }
        } else if (observation.result() instanceof dev.tuink.project.git.RepositoryService.NotRepository)
            panel.unavailable("No Git repository for this file");
        else if (observation.result() instanceof dev.tuink.project.git.RepositoryService.Failure failure) panel.unavailable(failure.message());
        if (pendingHistoryComparison != null) {
            var pending = pendingHistoryComparison;
            if (!pending.current().getAsBoolean()) cancelHistoryComparison();
            else {
                var result = historyComparisons.take();
                if (result != null && result.id() == pending.id()) {
                    pendingHistoryComparison = null;
                    if (result.text() != null) pending.accept().accept(result.text()); else pending.failed().accept(result.failure());
                    eventLoop.invalidate();
                }
            }
        }
        if (pendingFileHistoryQuery != null) {
            var pending = pendingFileHistoryQuery;
            if (!pending.current().getAsBoolean()) cancelFileHistoryQuery();
            else {
                var query = fileHistoryRepository.query();
                if (query.id() == pending.id() && !query.loading() && query.reply() != null) {
                    pendingFileHistoryQuery = null; pending.accept().accept(query.reply()); eventLoop.invalidate();
                }
            }
        }
        if (sidebar.historyVisible() && !observation.refreshing() && panel.requested() && pendingFileHistoryQuery == null && pendingHistoryComparison == null) {
            var request = panel.takeRequest(); if (request == null) return;
            long epoch = panel.historyEpoch(), generation = observation.generation();
            pendingFileHistoryQuery = new PendingGitQuery(fileHistoryRepository.fileHistory(request),
                () -> !disposed && panel.historyEpoch() == epoch && fileHistoryRepository.observation().generation() == generation,
                reply -> {
                    if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.FileHistoryReply history) {
                        if (history.result() instanceof dev.tuink.project.git.RepositoryFileHistory.PageReady ready) panel.accept(ready.page());
                        else if (history.result() instanceof dev.tuink.project.git.RepositoryFileHistory.Failure failed) panel.failure(failed.message());
                        else panel.cancelled();
                    }
                }, panel::cancelled);
        }
    }
    private void cancelHistoryComparison() {
        var previous = pendingHistoryComparison; pendingHistoryComparison = null; historyComparisons.cancel();
        if (previous != null) previous.cancelled().run();
    }
    private void cancelFileHistoryQuery() {
        cancelHistoryComparison();
        var previous = pendingFileHistoryQuery; pendingFileHistoryQuery = null; fileHistoryRepository.cancelQuery();
        if (previous != null) previous.cancelled().run();
    }
    private static dev.tuink.editor.storage.FrozenDocumentSource historySource(
        dev.tuink.editor.session.document.DocumentSaveSubject subject) {
        if (subject instanceof dev.tuink.editor.session.document.EditorDocumentSession live) return live.freezeSource();
        if (subject instanceof dev.tuink.editor.session.document.FrozenDocumentSession frozen) return frozen.source();
        return null;
    }
    private void synchronizeLocalHistory() {
        if (!uiSessionState.localHistorySetting && !localHistoryWasEnabled) return;
        localHistoryWasEnabled = uiSessionState.localHistorySetting;
        var seen = new java.util.HashSet<dev.tuink.editor.document.DocumentId>();
        for (var presentation : sessionContext.presentations()) {
            var subject = documentSubject(presentation);
            if (subject == null || !seen.add(subject.documentId()) || subject.localHistory() == null) continue;
            var history = subject.localHistory();
            boolean eligible = uiSessionState.localHistorySetting && !logSubject(subject)
                && !(presentation instanceof TerminalEditorApp.EditorTab source && source.uiState().partialView != null);
            if (!eligible) { history.enabled(false); continue; }
            if (history.enabled() || subject.io().busy()) continue;
            history.enabled(true);
            try {
                var frozen = historySource(subject); if (frozen == null) { history.enabled(false); continue; }
                history.capture(frozen.text().source(), frozen.metadata(), frozen.binding(),
                    dev.tuink.editor.storage.DocumentCheckpoints.Kind.OPENED);
            } catch (OutOfMemoryError unavailable) { history.allocationFailure(); }
        }
    }
    private dev.tuink.editor.session.document.DocumentSaveSubject fileHistorySubject() {
        var subject = currentDocumentSubject();
        if (subject != null) return subject;
        var source = fileHistorySource(); return source == null ? null : source.documentSession().document();
    }
    private void openHistoryVersion(FileVersion selected) {
        var panel = uiSessionState.sidebar.history;
        var subject = fileHistorySubject();
        if (subject != null && subject.io().busy()) return;
        if (panel.mode() == FileVersion.CompareMode.PREVIOUS) {
            FileVersion previous;
            if (selected.key().origin() == FileVersion.Origin.LOCAL) {
                var history = subject == null ? null : subject.localHistory();
                var entry = history == null ? null : history.entries().stream()
                    .filter(value -> value.label().equals(selected.key().value())).findFirst().orElse(null);
                var old = entry == null ? null : history.previous(entry);
                if (old == null) { panel.failure("Previous local version is unavailable: no retained predecessor"); eventLoop.invalidate(); return; }
                previous = CheckpointHistorySource.version(subject.documentId(), old);
            } else previous = gitHistoryVersions.previous(selected);
            compareHistoryVersions(subject, previous, selected, panel.mode().label());
        } else {
            var source = fileHistorySource();
            if (subject == null || logSubject(subject)
                || subject instanceof dev.tuink.editor.session.document.EditorDocumentSession
                    && (source == null || source.uiState().partialView != null)) {
                panel.failure("Open the complete Source tab to compare its current text"); eventLoop.invalidate(); return;
            }
            var frozen = historySource(subject); if (frozen == null) return;
            var current = FileVersion.captured(new FileVersion.Key(FileVersion.Origin.CURRENT, subject.documentId().value(),
                Long.toString(++historyCurrentSequence)), "Current buffer", null,
                new FileVersion.Content(frozen.text().source(), frozen.metadata(), null), null, null);
            compareHistoryVersions(subject, selected, current, panel.mode().label());
        }
    }
    private void compareFileHistoryVersions(FileVersion before, FileVersion after) {
        var subject = fileHistorySubject(); if (subject != null && subject.io().busy()) return;
        compareHistoryVersions(subject, before, after, "");
    }
    private void compareHistoryVersions(dev.tuink.editor.session.document.DocumentSaveSubject subject,
        FileVersion before, FileVersion after, String prefix) {
        var panel = uiSessionState.sidebar.history;
        if (disposed || !modalState().isNone() || ui().openFileMode) return;
        var current = subject == null ? null : historySource(subject);
        var decoder = subject == null ? dev.tuink.editor.storage.DocumentOpenMode.DETECT : subject.reopenMode();
        if (before.key().origin() == FileVersion.Origin.GIT) before = gitHistoryVersions.withDecoder(before, decoder);
        if (after.key().origin() == FileVersion.Origin.GIT) after = gitHistoryVersions.withDecoder(after, decoder);
        var origin = currentRecipient(); long intent = inputIntentRevision, epoch = panel.historyEpoch();
        var mode = panel.mode();
        String label = (prefix.isEmpty() ? "" : prefix + UiSymbols.label(" · ")) + before.label() + UiSymbols.label(" → ") + after.label();
        Path path = fileHistoryPath(); Path directory = path == null ? directoryContext() : path.getParent();
        var ownerId = subject == null ? null : subject.documentId();
        cancelFileHistoryQuery(); panel.busy();
        long generation = fileHistoryRepository.observation().generation();
        var capturedBefore=before;var capturedAfter=after;
        boolean repositoryComparison=before.key().origin()==FileVersion.Origin.GIT||after.key().origin()==FileVersion.Origin.GIT;
        long query = historyComparisons.compare(before, after);
        pendingHistoryComparison = new PendingHistoryComparison(query,
            () -> !disposed && current(origin) && sessionContext.activePresentation().presentationId().equals(origin.presentationId())
                && inputIntentRevision == intent && panel.historyEpoch() == epoch && panel.mode() == mode
                && (!repositoryComparison || fileHistoryRepository.observation().generation() == generation)
                && modalState().isNone() && !ui().openFileMode && subject == fileHistorySubject()
                && (subject == null || historySource(subject).text().revision() == current.text().revision()
                    && subject.binding().equals(current.binding())),
            text -> {
                panel.cancelled();
                var tab = new FileHistoryDiffTab(ownerId, path, DiffContent.of(label, text), this::copyGitText);
                tab.beforeVersion=capturedBefore;tab.afterVersion=capturedAfter;
                tab.repositoryDirectory = directory;
                sessionContext.addProjection(tab); activatePresentation(sessionContext.presentations().indexOf(tab)); focusDocument();
                notice().info(label); eventLoop.invalidate();
            }, failure -> { panel.failure(failure); eventLoop.invalidate(); }, panel::cancelled);
        eventLoop.invalidate();
    }

    private TerminalEditorApp.EditorTab fileHistorySource() {
        var presentation = sessionContext.activePresentation();
        if (presentation instanceof TerminalEditorApp.EditorTab editor && editor.uiState().log == null) return editor;
        if (presentation instanceof DiffTab diff && diff.historySource != null) {
            var editor = sessionContext.source(diff.historySource);
            if (editor != null && Objects.equals(uiSessionState.sidebar.history.file(),
                JvmDocumentStorage.boundPhysicalPath(editor.documentSession().document().binding()))) return editor;
        }
        var subject = currentDocumentSubject(); Path path = currentPresentationPath();
        for (var editor : tabs) if (editor.uiState().log == null && (subject != null && subject.documentId().equals(editor.documentSession().document().documentId())
            || path != null && path.equals(JvmDocumentStorage.boundPhysicalPath(editor.documentSession().document().binding())))) return editor;
        return null;
    }
    private void openGitCapabilities() {
        cancelGitQuery();
        var current = gitHistoryIntent(null);
        Path directory = directoryContext();
        var location = repository.observation().result() instanceof RepositoryService.Ready ready ? ready.snapshot().location()
            : gitOperationContext() ? gitOperation.current().operation().location() : null;
        pendingGitQuery = new PendingGitQuery(repository.capabilities(), current, reply -> {
            var result = ((dev.tuink.workbench.git.RepositoryCoordinator.CapabilitiesReply) reply).result();
            if (result instanceof dev.tuink.project.git.RepositoryCapabilities.Cancelled) return;
            for (var view : List.copyOf(sessionContext.presentations())) if (view instanceof GitCapabilitiesTab)
                closeView(sessionContext.presentations().indexOf(view));
            var tab = new GitCapabilitiesTab(result, repository.observation().generation(), directory, location, this::copyGitText);
            sessionContext.addProjection(tab); activatePresentation(sessionContext.presentations().indexOf(tab)); focusDocument();
            if (result instanceof dev.tuink.project.git.RepositoryCapabilities.Failure failure) notice().warning(failure.message());
        }, () -> {});
        notice().info(UiSymbols.label("Inspecting local Git capabilities…")); eventLoop.invalidate();
    }
    private void cancelGitQuery() {
        var old = pendingGitQuery; pendingGitQuery = null; repository.cancelQuery();
        if (old != null) old.cancelled().run();
    }
    private void addGitDiff(dev.tuink.project.git.RepositoryDiff subject, long generation) {
        addGitDiff(subject, generation, repositoryDirectory(repository));
    }
    private void addGitDiff(dev.tuink.project.git.RepositoryDiff subject, long generation, Path directory) {
        var tab = new DiffTab(subject, generation, text -> { host.clipboard.setText(text); systemClipboard.synchronize(); }, this::revealDiffSource);
        tab.repositoryDirectory = directory;
        sessionContext.addProjection(tab); activatePresentation(sessionContext.presentations().indexOf(tab));
        focusDocument(); notice().info(UiSymbols.label("Diff · ") + subject.label()); eventLoop.invalidate();
    }
    private java.util.function.BooleanSupplier gitHistoryIntent(GitTextTab owner) {
        var origin = owner == null ? currentRecipient() : UiRecipient.presentation(owner, UiRecipient.Flow.LOCAL);
        long intent = inputIntentRevision, generation = repository.observation().generation(), project = uiSessionState.project.generation();
        long epoch = owner == null ? 0 : owner.epoch();
        return () -> !disposed && current(origin) && sessionContext.activePresentation().presentationId().equals(origin.presentationId())
            && inputIntentRevision == intent && repository.observation().generation() == generation && uiSessionState.project.generation() == project
            && (owner == null || owner.contextCurrent && owner.epoch() == epoch)
            && modalState().isNone() && !ui().openFileMode;
    }
    private void openGitHistory(dev.tuink.project.git.RepositoryHistory.Target target, GitHistoryTab existing) {
        if (existing != null && !existing.contextCurrent) { notice().warning("Repository context changed; reopen history from the current folder"); return; }
        cancelGitQuery(); if (existing != null) existing.busy();
        long generation = repository.observation().generation(); var current = gitHistoryIntent(existing);
        pendingGitQuery = new PendingGitQuery(repository.openHistory(target), current, reply -> {
            if (!(reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.HistoryReply history)) return;
            if (history.result() instanceof dev.tuink.project.git.RepositoryHistory.PageReady ready) {
                if (existing != null) existing.reset(ready.page());
                else {
                    var tab = new GitHistoryTab(ready.page(), generation, this::copyGitText);
                    tab.repositoryDirectory = repositoryDirectory(repository);
                    tab.onMore(request -> loadGitHistoryPage(tab, request));
                    tab.onCommit(request -> openGitCommit(tab, request));
                    tab.onVersion(request -> openGitRevision(tab, request));
                    tab.onRefresh(() -> openGitHistory(tab.target(), tab));
                    tab.onScope(targetScope -> openGitHistory(targetScope, tab));
                    sessionContext.addProjection(tab); activatePresentation(sessionContext.presentations().indexOf(tab)); focusDocument();
                }
                notice().info(UiSymbols.label("History · ") + ready.page().request().target().label());
            } else if (history.result() instanceof dev.tuink.project.git.RepositoryHistory.Failure failed) {
                if (existing != null) existing.failure(failed.message()); notice().warning(failed.message());
            } else if (existing != null) existing.cancelled();
        }, existing == null ? () -> {} : existing::cancelled);
        notice().info(UiSymbols.label("Reading Git history…")); eventLoop.invalidate();
    }
    private void copyGitText(String text) { host.clipboard.setText(text); systemClipboard.synchronize(); }
    private void loadGitHistoryPage(GitHistoryTab tab, dev.tuink.project.git.RepositoryHistory.PageRequest request) {
        cancelGitQuery(); tab.busy();
        pendingGitQuery = new PendingGitQuery(repository.history(request), gitHistoryIntent(tab), reply -> {
            if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.HistoryReply history) {
                if (history.result() instanceof dev.tuink.project.git.RepositoryHistory.PageReady ready) tab.append(ready.page());
                else if (history.result() instanceof dev.tuink.project.git.RepositoryHistory.Failure failed) tab.failure(failed.message());
                else tab.cancelled();
            }
        }, tab::cancelled); eventLoop.invalidate();
    }
    private void openGitCommit(GitHistoryTab tab, dev.tuink.project.git.RepositoryHistory.CommitRequest request) {
        cancelGitQuery(); tab.busy();
        pendingGitQuery = new PendingGitQuery(repository.commitFiles(request), gitHistoryIntent(tab), reply -> {
            if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.CommitFilesReply files) {
                if (files.result() instanceof dev.tuink.project.git.RepositoryHistory.FilesReady ready) tab.accept(ready.files());
                else if (files.result() instanceof dev.tuink.project.git.RepositoryHistory.Failure failed) tab.failure(failed.message());
                else tab.cancelled();
            }
        }, tab::cancelled); eventLoop.invalidate();
    }
    /** Expanded files share one worker queue; completing a read never changes the active tab or focus. */
    private void readExpandedGitDiff() {
        var ordered = new java.util.ArrayList<WindowTab>(); ordered.add(sessionContext.activePresentation());
        for (var presentation : sessionContext.presentations()) if (!ordered.contains(presentation)) ordered.add(presentation);
        for (var presentation : ordered) {
            if (!(presentation instanceof GitTextTab owner) || !owner.contextCurrent) continue;
            var view = owner.diffFiles(); if (view == null || !view.requested()) continue;
            var load = view.takeRequest(); if (load == null) continue;
            if (load.input() instanceof GitDiffFiles.Direct direct) { view.accept(load, direct.diff()); eventLoop.invalidate(); return; }
            if (load.input() instanceof GitDiffFiles.Captured local) { view.acceptCaptured(load, local.content()); eventLoop.invalidate(); return; }
            long generation = repository.observation().generation();
            long id = load.input() instanceof GitDiffFiles.Commit commit ? repository.commitDiff(commit.request())
                : load.input() instanceof GitDiffFiles.Stash stash ? repository.stashFile(stash.request()) : load.input() instanceof GitDiffFiles.Trees tree ? repository.compareTreeFile(tree.request()) : repository.compareBranchFile(((GitDiffFiles.Branch) load.input()).request());
            pendingGitQuery = new PendingGitQuery(id,
                () -> !disposed && sessionContext.presentations().contains(owner) && owner.contextCurrent
                    && owner.diffFiles() == view && view.current(load) && repository.observation().generation() == generation,
                reply -> {
                    if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.CommitDiffReply diff) {
                        if (diff.result() instanceof dev.tuink.project.git.RepositoryHistory.DiffReady ready) view.accept(load, ready.diff());
                        else if (diff.result() instanceof dev.tuink.project.git.RepositoryHistory.Failure failed) view.failure(load, failed.message());
                        else view.cancelled(load);
                    } else if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.BranchFileReply diff) {
                        if (diff.result() instanceof dev.tuink.project.git.RepositoryBranches.FileReady ready) view.accept(load, ready.diff());
                        else if (diff.result() instanceof dev.tuink.project.git.RepositoryBranches.Failure failed) view.failure(load, failed.message());
                        else view.cancelled(load);
                    } else if(reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.StashFileReply stash) {
                        if(stash.result() instanceof dev.tuink.project.git.RepositoryStash.FileReady ready)view.accept(load,ready.diff());
                        else if(stash.result() instanceof dev.tuink.project.git.RepositoryStash.Failure failed)view.failure(load,failed.message());
                    } else if(reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.TreeFileReply tree) {
                        if(tree.result() instanceof dev.tuink.project.git.RepositoryInspect.FileReady ready)view.accept(load,ready.diff());
                        else if(tree.result() instanceof dev.tuink.project.git.RepositoryInspect.Failure failed)view.failure(load,failed.message());
                    } else view.failure(load, "File comparison is unavailable");
                }, () -> view.cancelled(load));
            eventLoop.invalidate(); return;
        }
    }
    private dev.tuink.project.git.RepositoryComparison.Request deletedFileRequest(Path file) {
        var entry = uiSessionState.sidebar.gitTree.deleted(file);
        if (entry == null || !(repository.observation().result() instanceof dev.tuink.project.git.RepositoryService.Ready ready)) {
            notice().warning("Deleted file information is unavailable; refresh Git status"); return null;
        }
        var kind = entry.index() == dev.tuink.project.git.RepositorySnapshot.Change.DELETED
            ? dev.tuink.project.git.RepositoryComparison.Kind.STAGED : dev.tuink.project.git.RepositoryComparison.Kind.UNSTAGED;
        return new dev.tuink.project.git.RepositoryComparison.Request(ready.snapshot().location(), ready.snapshot().head(), entry, kind);
    }

    private void openDeletedFile(Path file, boolean restore) {
        var request = deletedFileRequest(file); if (request == null) return;
        for (var presentation : sessionContext.presentations()) if (presentation instanceof DeletedGitFileTab existing
            && existing.contextCurrent && !existing.restored && existing.saved.request().equals(request)) {
            activatePresentation(sessionContext.presentations().indexOf(existing)); focusDocument();
            if (restore) restoreDeletedFile(existing); return;
        }
        focusDocument(); cancelGitQuery();
        long generation = repository.observation().generation();
        pendingGitQuery = new PendingGitQuery(repository.deletedFile(request), gitHistoryIntent(null), reply -> {
            if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.DeletedFileReply deleted) {
                if (deleted.result() instanceof dev.tuink.project.git.RepositoryDeletedFile.Ready ready) {
                    var tab = new DeletedGitFileTab(ready.content(), generation, this::copyGitText);
                    tab.repositoryDirectory = repositoryDirectory(repository);
                    sessionContext.addProjection(tab); activatePresentation(sessionContext.presentations().indexOf(tab)); focusDocument();
                    if (restore) restoreDeletedFile(tab);
                } else if (deleted.result() instanceof dev.tuink.project.git.RepositoryDeletedFile.Failure failed) notice().warning(failed.message());
            }
            eventLoop.invalidate();
        }, () -> {});
        notice().info(UiSymbols.label("Reading last saved file version…")); eventLoop.invalidate();
    }

    private void restoreDeletedFile(DeletedGitFileTab tab) {
        if (tab.closed() || tab.restored || tab.restoring) return;
        if (!tab.contextCurrent) { notice().warning("Repository context changed; reopen the deleted file from Files"); return; }
        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED); cancelGitQuery();
        tab.restoring = true;
        long generation = repository.observation().generation(), project = uiSessionState.project.generation(), intent = inputIntentRevision;
        var recipient = UiRecipient.presentation(tab, UiRecipient.Flow.LOCAL);
        pendingGitQuery = new PendingGitQuery(repository.restoreDeletedFile(tab.saved),
            () -> !disposed && !tab.closed() && sessionContext.presentations().contains(tab)
                && repository.observation().generation() == generation && uiSessionState.project.generation() == project,
            reply -> {
                tab.restoring = false;
                if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.DeletedFileReply deleted) {
                    if (deleted.result() instanceof dev.tuink.project.git.RepositoryDeletedFile.Restored restored) {
                        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED); tab.restored = true;
                        var tree = uiSessionState.sidebar.tree; if (tree != null) tree.refresh(); repository.refresh();
                        notice(recipient).info("File restored to the working tree; index unchanged");
                        if (sessionContext.activePresentation() == tab && inputIntentRevision == intent && modalState().isNone() && !ui().openFileMode) {
                            var result = FilePickerOpenWorkflow.apply(new OpenFileInputRouter.OpenFile(Path.of(java.net.URI.create(restored.uri()))), tree,
                                host.toTabSessions(tabs), sessionContext.activeTabIndex(), () -> TuiDocumentSession.create(host.clipboard));
                            applyExplorerOpenResult(currentRecipient(), result, -1);
                        }
                    } else if (deleted.result() instanceof dev.tuink.project.git.RepositoryDeletedFile.Failure failed) notice(recipient).warning(failed.message());
                }
                eventLoop.invalidate();
            }, () -> { tab.restoring = false; eventLoop.invalidate(); });
        eventLoop.invalidate();
    }

    private void openGitRevision(GitHistoryTab tab, dev.tuink.project.git.RepositoryHistory.VersionRequest request) {
        cancelGitQuery(); tab.busy();
        pendingGitQuery = new PendingGitQuery(repository.historicalFile(request), gitHistoryIntent(tab), reply -> {
            tab.cancelled();
            if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.HistoricalFileReply version) {
                if (version.result() instanceof dev.tuink.project.git.RepositoryHistory.VersionReady ready) {
                    var revision = new GitRevisionTab(ready.version(), tab.repositoryGeneration, this::copyGitText);
                    revision.repositoryDirectory = tab.repositoryDirectory;
                    sessionContext.addProjection(revision); activatePresentation(sessionContext.presentations().indexOf(revision)); focusDocument();
                    notice().info(UiSymbols.label("Historical file · ") + ready.version().path().label());
                } else if (version.result() instanceof dev.tuink.project.git.RepositoryHistory.Failure failed) tab.failure(failed.message());
            }
        }, tab::cancelled); eventLoop.invalidate();
    }
    private void readGitBranches(dev.tuink.project.git.RepositoryBranches.Request request) {
        cancelGitQuery(); var browser = uiSessionState.sidebar.branches;
        browser.catalogStarted(); long generation = repository.observation().generation();
        pendingGitQuery = new PendingGitQuery(repository.branches(request),
            () -> !disposed && uiSessionState.sidebar.gitEnabled() && repository.observation().generation() == generation,
            reply -> {
                if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.BranchesReply branches) {
                    if (branches.result() instanceof dev.tuink.project.git.RepositoryBranches.CatalogReady ready) browser.accept(ready.catalog());
                    else if (branches.result() instanceof dev.tuink.project.git.RepositoryBranches.Failure failed) browser.failure(failed.message());
                    else browser.failure("Branch read cancelled; refresh branches");
                }
            }, browser::cancelled);
    }
    private void readGitPaletteHistory() {
        var browser = uiSessionState.sidebar.branches;
        var request = browser.takeHistoryRequest(); if (request == null) return;
        long generation = repository.observation().generation(), epoch = browser.historyEpoch();
        pendingGitQuery = new PendingGitQuery(repository.history(request),
            () -> !disposed && uiSessionState.sidebar.gitEnabled() && repository.observation().generation() == generation
                && browser.historyEpoch() == epoch,
            reply -> {
                if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.HistoryReply history) {
                    if (history.result() instanceof dev.tuink.project.git.RepositoryHistory.PageReady ready) browser.accept(ready.page());
                    else if (history.result() instanceof dev.tuink.project.git.RepositoryHistory.Failure failed) browser.historyFailure(failed.message());
                    else browser.historyCancelled(epoch);
                }
            }, () -> browser.historyCancelled(epoch));
    }
    private void openGitTreeCommit(dev.tuink.project.git.RepositoryHistory.CommitRequest request) {
        cancelGitQuery(); var browser = uiSessionState.sidebar.branches; browser.busy();
        long generation = repository.observation().generation(); var current = gitBrowserIntent();
        pendingGitQuery = new PendingGitQuery(repository.commitFiles(request), current, reply -> {
            browser.cancelled();
            if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.CommitFilesReply files) {
                if (files.result() instanceof dev.tuink.project.git.RepositoryHistory.FilesReady ready) {
                    var tab = new GitHistoryTab(request.page(), generation, this::copyGitText);
                    tab.repositoryDirectory = repositoryDirectory(repository);
                    tab.onMore(page -> loadGitHistoryPage(tab, page));
                    tab.onCommit(value -> openGitCommit(tab, value));
                    tab.onVersion(value -> openGitRevision(tab, value));
                    tab.onRefresh(() -> openGitHistory(tab.target(), tab));
                    tab.onScope(scope -> openGitHistory(scope, tab));
                    tab.accept(ready.files());
                    sessionContext.addProjection(tab); activatePresentation(sessionContext.presentations().indexOf(tab)); focusDocument();
                    notice().info(ready.files().label());
                } else if (files.result() instanceof dev.tuink.project.git.RepositoryHistory.Failure failed) browser.failure(failed.message());
            }
        }, browser::cancelled);
        eventLoop.invalidate();
    }
    private java.util.function.BooleanSupplier gitBrowserIntent() {
        var origin = currentRecipient(); long intent = inputIntentRevision, project = uiSessionState.project.generation();
        long generation = repository.observation().generation(), epoch = uiSessionState.sidebar.branches.epoch();
        return () -> !disposed && current(origin) && sessionContext.activePresentation().presentationId().equals(origin.presentationId())
            && inputIntentRevision == intent && uiSessionState.project.generation() == project
            && repository.observation().generation() == generation && uiSessionState.sidebar.gitEnabled()
            && uiSessionState.sidebar.branches.epoch() == epoch && modalState().isNone() && !ui().openFileMode;
    }
    private void compareGitBranches(dev.tuink.project.git.RepositoryBranches.ComparisonRequest request) {
        cancelGitQuery(); var browser = uiSessionState.sidebar.branches; browser.busy();
        var current = gitBrowserIntent();
        pendingGitQuery = new PendingGitQuery(repository.compareBranches(request), current, reply -> {
            if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.ChangesReply changes) {
                if (changes.result() instanceof dev.tuink.project.git.RepositoryBranches.ComparisonReady ready) browser.accept(ready.comparison());
                else if (changes.result() instanceof dev.tuink.project.git.RepositoryBranches.Failure failed) browser.failure(failed.message());
                else browser.failure("Comparison cancelled; select a branch again");
            }
        }, browser::cancelled);
    }
    private void openGitBranchFile(dev.tuink.project.git.RepositoryBranches.FileRequest request) {
        cancelGitQuery(); var browser = uiSessionState.sidebar.branches; browser.busy();
        long generation = repository.observation().generation(); var current = gitBrowserIntent();
        pendingGitQuery = new PendingGitQuery(repository.compareBranchFile(request), current, reply -> {
            browser.cancelled();
            if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.BranchFileReply file) {
                if (file.result() instanceof dev.tuink.project.git.RepositoryBranches.FileReady ready) addGitDiff(ready.diff(), generation);
                else if (file.result() instanceof dev.tuink.project.git.RepositoryBranches.Failure failed) browser.failure(failed.message());
                else browser.failure("File comparison cancelled; select the file again");
            }
        }, browser::cancelled);
    }

    private void openGitDiff(GitPanel.Selection selected) { openGitDiff(selected, repositoryDirectory(repository)); }
    private void openGitDiff(GitPanel.Selection selected, Path directory) {
        if(selected.request().entry().conflict()){gitMerge.open(selected.request().entry().path());return;}
        if (disposed || !modalState().isNone() || ui().openFileMode || selected.generation() != repository.observation().generation()) return;
        var origin = currentRecipient(); long intent = inputIntentRevision, project = uiSessionState.project.generation();
        java.util.function.BooleanSupplier current = () -> !disposed && current(origin)
            && sessionContext.activePresentation().presentationId().equals(origin.presentationId())
            && inputIntentRevision == intent && uiSessionState.project.generation() == project
            && repository.observation().generation() == selected.generation() && modalState().isNone() && !ui().openFileMode;
        cancelGitQuery();
        pendingGitQuery = new PendingGitQuery(repository.compare(selected.request()), current, reply -> {
            if (reply instanceof dev.tuink.workbench.git.RepositoryCoordinator.DiffReply diff) {
                if (diff.result() instanceof dev.tuink.project.git.RepositoryComparison.Ready ready) addGitDiff(ready.snapshot(), selected.generation(), directory);
                else if (diff.result() instanceof dev.tuink.project.git.RepositoryComparison.Failure failed) notice().warning(failed.message());
            }
        }, () -> {});
        notice().info(UiSymbols.label("Reading Diff…")); eventLoop.invalidate();
    }

    private FocusScope<String, ListView.Action> gitTextPointerScope(GitTextTab tab) {
        return FocusScope.single("diff-content", FocusResetPolicy.CLEARED,
            new RoutedTarget<>("content", tab.placement, FocusSpace.root(new Rect(0, 0, cols, rows)), false, true));
    }

    private boolean routeGitTextInput(TuiInputEvent event) {
        if (!(sessionContext.activePresentation() instanceof GitTextTab tab) || !modalState().isNone() || ui().openFileMode
            || topMenu.isOpen() || tab.placement == null) return false;
        if (event instanceof PointerEvent pointer) {
            if (!tab.placement.bounds().contains(pointer.column(), pointer.row())) return false;
            focusDocument();
        } else if (uiSessionState.sidebar.focused) return false;
        var result = tab.placement.handle(event, new FocusContext(true, true, FocusSpace.root(new Rect(0, 0, cols, rows))));
        pointerCapture.observe(this, gitTextPointerScope(tab), "content", result);
        eventLoop.invalidate(); return true;
    }

    private boolean handleGitTextCommand(GitTextTab tab, TuinkCommand command) {
        if (command == TuinkCommand.UI_ESCAPE) {
            if (tab.searchOpen()) tab.commands().search().execute(PresentationCommands.SearchAction.CLOSE);
            else tab.escape();
            return true;
        }
        if (tab.searchOpen() && tab.queryFocused && tab.placement != null && tab.placement.search != null) {
            boolean queryField = tab.queryFieldFocused();
            var result = SearchInputRouter.routeCommand(tab.searchFocus, tab.placement.search, command, host.clipboard);
            tab.applySearchAction(result.action());
            if (result.consumed()) {
                if (queryField && command == TuinkCommand.EDIT_INSERT_NEWLINE) tab.queryFocused = false;
                return true;
            }
        }
        if (command == TuinkCommand.EDIT_INSERT_TAB || command == TuinkCommand.SEARCH_FOCUS_NEXT) {
            if (tab.searchOpen()) tab.queryFocused = true; return true;
        }
        if (tab.commands().dispatch(command)) return true;
        if (command.name().startsWith("CURSOR_") || ControlCommandRouter.unsupportedLocally(command)) {
            ControlCommandRouter.eventFor(command).ifPresent(tab::scroll); return true;
        }
        return false;
    }

    private void revealDiffSource(DiffTab tab) {
        if (disposed || sessionContext.activePresentation() != tab || !modalState().isNone()) return;
        if (tab.repositoryGeneration != repository.observation().generation()) {
            notice().warning("Repository context changed; open Diff from the current Git palette"); return;
        }
        var comparison = tab.snapshot; if (comparison == null) return; var source = comparison.source(); int line = tab.selected().sourceLine();
        if (source == null || line < 0 || line >= source.lines().size()) {
            notice().warning("This row has no unchanged working-file location; select a mapped line or view the unstaged Diff"); return;
        }
        Path path = Path.of(java.net.URI.create(source.uri()));
        var baseline = new dev.tuink.storage.jvm.FileBaseline(path, source.digest(), source.byteSize());
        ResourceRangeOpenRequest.Version version = ResourceRangeOpenRequest.Version.disk(baseline);
        for (var editor : tabs) if (path.equals(JvmDocumentStorage.boundPhysicalPath(editor.documentSession().document().binding()))) {
            var document = editor.documentSession().document();
            version = new ResourceRangeOpenRequest.Version(document.documentId(), document.snapshot().revision(), document.status().recoveryRevision(),
                baseline, document.binding().resource().id()); break;
        }
        var recipient = UiRecipient.presentation(tab, UiRecipient.Flow.LOCAL);
        long project = uiSessionState.project.generation(), generation = repository.observation().generation();
        var request = new ResourceRangeOpenRequest(path, dev.tuink.editor.storage.DocumentOpenMode.DETECT, version,
            (snapshot, operation) -> {
                if (!repositoryService.comparisonCurrent(comparison, operation::cancelled)) throw new IOException("Diff inputs changed; refresh Git status and reopen Diff");
                var text = snapshot.forRead(operation);
                if (text.lineCount() > 12001) throw new IOException("The buffer exceeds the bounded Diff navigation limit");
                boolean same = text.lineCount() == source.lines().size()
                    || text.lineCount() == source.lines().size() + 1 && text.lineText(text.lineCount() - 1).isEmpty();
                int found = -1, count = 0; long work = 0;
                for (int index = 0; index < text.lineCount(); index++) {
                    operation.checkCancelled(); String actual = text.lineText(index).toString();
                    work += actual.length(); if (work > 2L * 1024 * 1024) throw new IOException("The buffer exceeds the bounded Diff navigation limit");
                    if (index < source.lines().size() && !actual.equals(source.lines().get(index))) same = false;
                    if (actual.equals(source.lines().get(line))) { found = index; count++; }
                }
                int target = same ? line : count == 1 ? found : -1;
                if (target < 0) throw new IOException("The buffer changed this location; the unsaved text has been kept");
                var from = new TextPosition(target, 0);
                return new dev.tuink.editor.document.TextRange(from, new TextPosition(target, text.lineText(target).length()));
            }, () -> !disposed && current(recipient) && sessionContext.activePresentation() == tab
                && uiSessionState.project.generation() == project && repository.observation().generation() == generation,
            () -> notice().warning("Diff location is stale; refresh Git status or select an unchanged source line"));
        openResourceRange(request, new RangePresentation() {
            public void source(TerminalEditorApp.EditorTab editor, ResourceRangeOpenRequest.Target target) {
                activateTab(sessionContext.indexOf(editor.documentSession().viewId()));
                editor.documentSession().execute(new DocumentCommand.Select(DocumentCommand.SelectionAction.RESTORE, target.range().end(), target.range().start()));
                editor.uiState().searchResultTarget = null; editor.viewportController().onEditorTextInteraction();
                focusDocument(); eventLoop.invalidate();
            }
        });
    }

    private boolean handleGitCommand(TuinkCommand command) {
        if (command != TuinkCommand.FILE_HISTORY && command != TuinkCommand.GIT_OPEN && command != TuinkCommand.GIT_OPEN_ROOT && command != TuinkCommand.GIT_REFRESH
            && command != TuinkCommand.GIT_BRANCHES && command != TuinkCommand.GIT_HISTORY) return false;
        updateRepository();
        if (command == TuinkCommand.GIT_REFRESH) { gitStash.refresh();gitMerge.refresh();repository.refresh(); fileHistoryRepository.refresh(); }
        if (command == TuinkCommand.GIT_OPEN_ROOT) {
            if (!activeSurface().allows(command)) return true;
            var result = repository.observation().result() instanceof dev.tuink.project.git.RepositoryService.Ready ready ? ready
                : fileHistoryRepository.observation().result() instanceof dev.tuink.project.git.RepositoryService.Ready ready ? ready : null;
            if (result == null) notice().info("No Git repository in this context");
            else {
                topMenu.close(); openFolder(Path.of(java.net.URI.create(result.snapshot().location().workTree())));
                uiSessionState.sidebar.activate(SidebarState.Content.FOLDERS); eventLoop.invalidate();
            }
            return true;
        }
        if (command == TuinkCommand.FILE_HISTORY) {
            if (!uiSessionState.fileHistoryAvailable) {
                var observation = fileHistoryRepository.observation(); Path folder = gitPaletteDirectory(command);
                if (folder != null && (observation.result() == null || observation.refreshing())) {
                    pendingGitPalette = command; pendingGitPaletteIntent = inputIntentRevision; pendingGitDirectory = folder;
                    notice().info(UiSymbols.label("Detecting repository for this file…"));
                } else notice().info(folder == null ? "Open a saved file to view its history"
                    : observation.result() instanceof dev.tuink.project.git.RepositoryService.Failure failure ? failure.message() : "No Git repository for this file");
                return true;
            }
            topMenu.close(); selectSidebarPanel(SidebarState.Content.HISTORY); uiSessionState.sidebar.history.focusList();
            updateFileHistory(); eventLoop.invalidate(); return true;
        }
        if (command == TuinkCommand.GIT_REFRESH && (fileHistoryFocused() || !uiSessionState.gitAvailable && uiSessionState.fileHistoryAvailable)) {
            uiSessionState.sidebar.history.refresh(); updateFileHistory(); eventLoop.invalidate(); return true;
        }
        if (command == TuinkCommand.GIT_REFRESH && !uiSessionState.gitAvailable && directoryContext() != null) {
            pendingGitPalette = command; pendingGitPaletteIntent = inputIntentRevision; pendingGitDirectory = directoryContext();
            notice().info(UiSymbols.label("Refreshing Git status…")); repository.refresh(); updateRepository(); eventLoop.invalidate(); return true;
        }
        if (!uiSessionState.gitAvailable) {
            var observation = repository.observation();
            if (directoryContext() != null && (observation.result() == null || observation.refreshing())) {
                pendingGitPalette = command; pendingGitPaletteIntent = inputIntentRevision; pendingGitDirectory = directoryContext();
                notice().info(UiSymbols.label("Detecting repository…"));
            } else notice().info(observation.result() instanceof dev.tuink.project.git.RepositoryService.Failure failure
                ? failure.message() : "No Git repository in this directory");
            return true;
        }
        var access = activeSurface().availability(command);
        if (!access.enabled()) { notice().warning(access.reason()); return true; }
        topMenu.close(); var sidebar = uiSessionState.sidebar;
        if (command == TuinkCommand.GIT_OPEN) {
            selectSidebarPanel(SidebarState.Content.GIT); repository.refresh();
        }
        if (command == TuinkCommand.GIT_BRANCHES || command == TuinkCommand.GIT_HISTORY) {
            selectSidebarPanel(SidebarState.Content.GIT_BRANCHES);
            sidebar.headerFocused = false;
            if (command == TuinkCommand.GIT_HISTORY) sidebar.branches.showHistory();
            else if (!sidebar.branches.loading()
                && !sidebar.branches.catalogRequested()) sidebar.branches.requestCatalog();
        }
        if (command == TuinkCommand.GIT_REFRESH) {
            if (fileHistoryFocused()) { sidebar.history.refresh(); updateFileHistory(); eventLoop.invalidate(); return true; }
            cancelGitQuery(); sidebar.branches.requestCatalog(); repository.refresh();
            if (!gitFocused() && sessionContext.activePresentation() instanceof GitHistoryTab history) openGitHistory(history.target(), history);
        }
        updateRepository(); eventLoop.invalidate(); return true;
    }

    private boolean gitFocused() {
        var sidebar = uiSessionState.sidebar;
        return sidebar.visible && sidebar.focused && (sidebar.content == SidebarState.Content.GIT || sidebar.content == SidebarState.Content.GIT_BRANCHES);
    }

    private boolean routeGitInput(TuiInputEvent event, TuinkCommand binding) {
        if (fileHistoryFocused()) {
            if (!modalState().isNone() || ui().openFileMode || topMenu.isOpen() || event instanceof PointerEvent) return false;
            if (routeSidebarHeader(event, binding)) return true;
            if (binding != null) return false;
            deliverFileHistoryInput(event); return true;
        }
        if (!gitFocused() || !modalState().isNone() || ui().openFileMode || topMenu.isOpen() || event instanceof PointerEvent) return false;
        if (routeSidebarHeader(event, binding)) return true;
        if (binding != null) return false;
        deliverGitInput(event); return true;
    }

    private void deliverGitInput(TuiInputEvent event) {
        var sidebar = uiSessionState.sidebar; var placement = sidebar.placement;
        if (placement == null) return;
        boolean branches = sidebar.content == SidebarState.Content.GIT_BRANCHES;
        if (branches ? placement.branches() == null : placement.git() == null) return;
        var context = new FocusContext(true, true, FocusSpace.root(placement.bounds()));
        var result = branches ? placement.branches().handle(event, context) : placement.git().handle(event, context);
        pointerCapture.observe(this, branches ? placement.branchesScope() : placement.gitScope(), branches ? "branches" : "git", result);
        eventLoop.invalidate();
    }
    private boolean fileHistoryFocused() {
        var sidebar = uiSessionState.sidebar;
        return sidebar.visible && sidebar.focused && sidebar.content == SidebarState.Content.HISTORY;
    }
    private void deliverFileHistoryInput(TuiInputEvent event) {
        var placement = uiSessionState.sidebar.placement;
        if (placement == null || placement.history() == null) return;
        var result = placement.history().handle(event, new FocusContext(true, true, FocusSpace.root(placement.bounds())));
        pointerCapture.observe(this, placement.historyScope(), "history", result); eventLoop.invalidate();
    }

    private void selectSidebarPanel(SidebarState.Content content) {
        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        cancelDocumentPointerInteraction();
        var sidebar = uiSessionState.sidebar;
        sidebar.activate(content);
        tabStrip.invalidateLayout(); eventLoop.invalidate();
    }

    private void chooseFolderForPalette(SidebarState.Content content) {
        handleExplorerCommand(TuinkCommand.FOLDER_OPEN);
        folderPickerPalette = content; folderPickerPaletteOwner = ui();
    }

    private boolean handleProjectSearchCommand(TuinkCommand command) {
        if (command == TuinkCommand.PROJECT_SEARCH_OPEN || command == TuinkCommand.PROJECT_SEARCH_IN_FOLDER) {
            topMenu.close();
            if (uiSessionState.project.root() == null) { chooseFolderForPalette(SidebarState.Content.SEARCH); return true; }
            if (command == TuinkCommand.PROJECT_SEARCH_IN_FOLDER) {
                var selected = uiSessionState.sidebar.selectedEntry();
                if (selected == null || !selected.directory()) return true;
                uiSessionState.sidebar.search.scope = selected.path();
                projectSearch.changed(System.nanoTime());
            }
            selectSidebarPanel(SidebarState.Content.SEARCH);
            return true;
        }
        if (command == TuinkCommand.PROJECT_SEARCH_SETTINGS) {
            openProjectSearchSettings(); return true;
        }
        return false;
    }

    private boolean handleNotesCommand(TuinkCommand command) {
        var sidebar = uiSessionState.sidebar;
        if (sidebar.focused ? sidebar.notesFocused() : notes.catalog.contains(currentPresentationPath())) command = switch (command) {
            case TAB_NEW -> TuinkCommand.NOTES_CREATE;
            default -> command;
        };
        switch (command) {
            case NOTES_OPEN_FOLDER -> {
                handleExplorerCommand(TuinkCommand.FOLDER_OPEN); notesFolderPickerOwner = ui();
            }
            case NOTES_USE_CURRENT_FOLDER, NOTES_FOLDER_SETTINGS -> notes.settings(command == TuinkCommand.NOTES_USE_CURRENT_FOLDER);
            case NOTES_TOGGLE_AUTOMATIC -> notes.toggleAutomatic();
            case NOTES_EXIT_MODE -> handleExplorerCommand(TuinkCommand.EXPLORER_FOCUS);
            case NOTES_CREATE -> notes.create();
            case NOTES_PROPERTIES -> notes.properties(false);
            case NOTES_ATTACHMENTS -> notes.properties(true);
            case NOTES_TOGGLE_FAVORITE -> notes.metadata(value -> new dev.tuink.notes.NoteMetadata(value.title(), value.tags(), value.created(), value.modified(), !value.favorited(), value.deleted(), value.attachments()));
            case NOTES_TRASH -> notes.metadata(value -> new dev.tuink.notes.NoteMetadata(value.title(), value.tags(), value.created(), value.modified(), value.favorited(), true, value.attachments()));
            case NOTES_RESTORE -> notes.metadata(value -> new dev.tuink.notes.NoteMetadata(value.title(), value.tags(), value.created(), value.modified(), value.favorited(), false, value.attachments()));
            case NOTES_DELETE_PERMANENTLY -> notes.delete();
            case NOTES_REFRESH -> notes.refresh();
            case NOTES_SEARCH -> { if (uiSessionState.notesAvailable) { notes.mode(true); selectSidebarPanel(SidebarState.Content.NOTE_SEARCH); } }
            case NOTES_OVERVIEW -> { if (uiSessionState.notesAvailable) { notes.mode(true); selectSidebarPanel(SidebarState.Content.NOTES); } }
            case NOTES_SORT_TITLE, NOTES_SORT_CREATED, NOTES_SORT_MODIFIED, NOTES_SORT_REVERSE, NOTES_TOGGLE_DATES -> {
                var action = switch (command) {
                    case NOTES_SORT_TITLE -> NotesPanel.Command.SORT_TITLE;
                    case NOTES_SORT_CREATED -> NotesPanel.Command.SORT_CREATED;
                    case NOTES_SORT_MODIFIED -> NotesPanel.Command.SORT_MODIFIED;
                    case NOTES_SORT_REVERSE -> NotesPanel.Command.REVERSE;
                    default -> NotesPanel.Command.TOGGLE_DATES;
                };
                notes.action(sidebar.notes.command(action));
            }
            default -> { return false; }
        }
        topMenu.close(); eventLoop.invalidate(); return true;
    }

    private boolean routeNotesInput(TuiInputEvent event, TuinkCommand binding) {
        var sidebar = uiSessionState.sidebar;
        if (!sidebar.notesFocused() || !modalState().isNone() || ui().openFileMode || topMenu.isOpen()
            || sidebar.placement == null || event instanceof PointerEvent || !sidebar.focused || binding != null
            || sidebar.content == SidebarState.Content.GIT || sidebar.content == SidebarState.Content.HISTORY) return false;
        if (routeSidebarHeader(event, binding)) return true;
        deliverNotesInput(event); return true;
    }

    private void deliverNotesInput(TuiInputEvent event) {
        var sidebar = uiSessionState.sidebar; var placement = sidebar.placement;
        if (placement == null || routeSidebarHeader(event, null)) return;
        if (sidebar.content == SidebarState.Content.NOTE_SEARCH) {
            if (placement.notesSearch() != null) notes.searchAction(placement.notesSearch().handle(event, pointerCapture, this));
        } else if (placement.notes() != null) {
            var result = placement.notes().handle(event, new FocusContext(true, true, FocusSpace.root(placement.bounds())));
            pointerCapture.observe(this, placement.notesScope(), "notes", result);
            result.output().ifPresent(notes::action);
        }
        eventLoop.invalidate();
    }

    private void openProjectSearchSettings() {
        topMenu.close(); cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED); cancelDocumentPointerInteraction();
        uiSessionState.searchSettingsDialog = new ProjectSearchSettingsDialog.State(uiSessionState.searchPreferences);
        setModal(UiModalState.projectSearchSettings()); eventLoop.invalidate();
    }
    private void finishProjectSearchSettings(ProjectSearchSettingsDialog.Action action) {
        if (action == ProjectSearchSettingsDialog.Action.NONE) return;
        var draft = uiSessionState.searchSettingsDialog;
        if (action == ProjectSearchSettingsDialog.Action.APPLY) {
            try {
                var preferences = draft.preferences();
                uiSessionState.searchPreferences = preferences;
                uiSessionState.sidebar.search.preferences = preferences;
                uiSessionState.sidebar.notesSearch.preferences = preferences;
                notes.search.preferences(preferences.automatic(), preferences.maximumMatches());
                projectSearch.preferencesChanged(System.nanoTime());
            } catch (IllegalArgumentException invalid) { draft.error = invalid.getMessage(); eventLoop.invalidate(); return; }
        }
        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        uiSessionState.searchSettingsDialog = null; setModal(UiModalState.none()); eventLoop.invalidate();
    }

    private void applyPaletteAction(SidebarState.Content id, ToolPalette.Change change) {
        uiSessionState.sidebar.adopt(id, change);
        tabStrip.invalidateLayout(); eventLoop.invalidate();
    }

    private boolean routePaletteInput(TuiInputEvent event, TuinkCommand binding) {
        var sidebar = uiSessionState.sidebar;
        var placement = sidebar.placement;
        if (!modalState().isNone() || ui().openFileMode || topMenu.isOpen() || placement == null) return false;
        var menu = placement.menu();
        if (menu != null) {
            if (binding == TuinkCommand.APP_QUIT || binding == TuinkCommand.EXPLORER_FOCUS
                || binding == TuinkCommand.EXPLORER_TOGGLE || binding == TuinkCommand.PROJECT_SEARCH_OPEN
                || binding == TuinkCommand.GIT_OPEN || binding == TuinkCommand.GIT_OPEN_ROOT || binding == TuinkCommand.GIT_REFRESH || binding == TuinkCommand.GIT_BRANCHES || binding == TuinkCommand.GIT_HISTORY || binding == TuinkCommand.FILE_HISTORY) {
                sidebar.closeMenus(); return false;
            }
            var result = menu.view().handle(event, new FocusContext(true, true, FocusSpace.root(placement.bounds())));
            result.output().ifPresent(change -> applyPaletteAction(menu.id(), change));
            return true;
        }
        if (placement.branches() != null && placement.branches().popupOpen()) {
            if (openingChromeCommand(binding)) { sidebar.branches.dismissPopup(); return false; }
            deliverGitInput(event); return true;
        }
        if (placement.history() != null && placement.history().popupOpen()) {
            if (openingChromeCommand(binding)) { sidebar.history.dismissPopups(); return false; }
            deliverFileHistoryInput(event); return true;
        }
        var searchPopup = placement.search();
        if (placement.notesSearch() != null && placement.notesSearch().popupOpen()) {
            if (binding == TuinkCommand.APP_QUIT || binding == TuinkCommand.EXPLORER_FOCUS
                || binding == TuinkCommand.EXPLORER_TOGGLE || binding == TuinkCommand.PROJECT_SEARCH_OPEN
                || binding == TuinkCommand.GIT_OPEN || binding == TuinkCommand.GIT_OPEN_ROOT || binding == TuinkCommand.GIT_REFRESH || binding == TuinkCommand.GIT_BRANCHES || binding == TuinkCommand.GIT_HISTORY || binding == TuinkCommand.FILE_HISTORY) {
                sidebar.notesSearch.dismissPopups(); return false;
            }
            notes.searchAction(placement.notesSearch().handle(event, pointerCapture, this)); return true;
        }
        if (placement.notes() != null && sidebar.notes.menuOpen()) { deliverNotesInput(event); return true; }
        if (searchPopup != null && searchPopup.popupOpen()) {
            if (binding == TuinkCommand.APP_QUIT || binding == TuinkCommand.EXPLORER_FOCUS
                || binding == TuinkCommand.EXPLORER_TOGGLE || binding == TuinkCommand.PROJECT_SEARCH_OPEN
                || binding == TuinkCommand.GIT_OPEN || binding == TuinkCommand.GIT_OPEN_ROOT || binding == TuinkCommand.GIT_REFRESH || binding == TuinkCommand.GIT_BRANCHES || binding == TuinkCommand.GIT_HISTORY || binding == TuinkCommand.FILE_HISTORY) {
                sidebar.search.dismissPopups(); return false;
            }
            applyProjectSearchAction(searchPopup.handle(event, pointerCapture, this), searchPopup); return true;
        }
        if (event instanceof PointerEvent pointer) {
            if (searchPopup != null && !searchPopup.bounds().contains(pointer.column(), pointer.row())) sidebar.search.hoveredTarget = null;
            for (var header : placement.headers()) if (header.view().bounds().contains(pointer.column(), pointer.row())) {
                if (pointer.kind() == PointerEvent.Kind.PRESS) {
                    cancelDocumentPointerInteraction(); sidebar.closeMenus();
                    sidebar.content = header.id(); sidebar.focused = true; sidebar.headerFocused = true;
                }
                var result = header.view().handle(event, new FocusContext(sidebar.focused && sidebar.headerFocused,
                    true, FocusSpace.root(placement.bounds())));
                result.output().ifPresent(change -> applyPaletteAction(header.id(), change));
                pointerCapture.observe(this, header.scope(), "header", result);
                return true;
            }
            if (placement.divider().bounds().contains(pointer.column(), pointer.row())) {
                var result = placement.divider().handle(pointer, new FocusContext(false, true, FocusSpace.root(new Rect(0, 0, cols, rows))));
                result.output().ifPresent(sidebar::resize);
                pointerCapture.observe(this, placement.dividerScope(), "divider", result);
                eventLoop.invalidate(); return true;
            }
            for (var height : placement.heights()) if (height.view().bounds().contains(pointer.column(), pointer.row())) {
                var result = height.view().handle(pointer, new FocusContext(false, true, FocusSpace.root(placement.bounds())));
                result.output().ifPresent(change -> sidebar.resizeHeight(height, change));
                pointerCapture.observe(this, height.scope(), "height", result);
                eventLoop.invalidate(); return true;
            }
            for (var slot : placement.dock().slots()) if (slot.body().contains(pointer.column(), pointer.row())) {
                if (pointer.kind() == PointerEvent.Kind.PRESS && pointer.button() == PointerEvent.Button.LEFT
                    || pointer.kind() == PointerEvent.Kind.PRESS && pointer.button() == PointerEvent.Button.RIGHT) {
                    cancelDocumentPointerInteraction(); sidebar.content = slot.id(); sidebar.focused = true; sidebar.headerFocused = false;
                }
                if (slot.id() == SidebarState.Content.HISTORY) {
                    deliverFileHistoryInput(event);
                } else if (slot.id() == SidebarState.Content.GIT || slot.id() == SidebarState.Content.GIT_BRANCHES) {
                    deliverGitInput(event);
                } else if (slot.id() == SidebarState.Content.NOTES || slot.id() == SidebarState.Content.NOTE_SEARCH) {
                    if (slot.id() == SidebarState.Content.NOTE_SEARCH && placement.notesSearch() != null
                        && pointer.kind() == PointerEvent.Kind.PRESS && pointer.button() == PointerEvent.Button.RIGHT
                        && uiSessionState.rightClickClipboardSetting
                        && clipboardFieldPointer(pointer, placement.notesSearch().scope(), sidebar.notesSearch.focus,
                            id -> Optional.ofNullable(id == NotesSearchPanel.Target.QUERY ? sidebar.notesSearch.query() : null), () -> {})) return true;
                    deliverNotesInput(event);
                } else if (slot.id() == SidebarState.Content.SEARCH) {
                    var search = placement.search();
                    if (search != null && pointer.kind() == PointerEvent.Kind.PRESS && pointer.button() == PointerEvent.Button.RIGHT
                        && uiSessionState.rightClickClipboardSetting
                        && clipboardFieldPointer(pointer, search.scope(), sidebar.search.focus,
                            id -> Optional.ofNullable(id == ProjectSearchPanel.Target.QUERY ? sidebar.search.query
                                : id == ProjectSearchPanel.Target.INCLUDES ? sidebar.search.includes
                                : id == ProjectSearchPanel.Target.EXCLUDES ? sidebar.search.excludes : null), () -> {})) return true;
                    deliverProjectSearchInput(event);
                } else if (placement.tree() != null) deliverExplorerInput(event);
                else if (pointer.kind() == PointerEvent.Kind.PRESS && pointer.button() == PointerEvent.Button.LEFT)
                    handleExplorerCommand(TuinkCommand.FOLDER_OPEN);
                eventLoop.invalidate(); return true;
            }
            if (placement.bounds().contains(pointer.column(), pointer.row())) return true;
            if (pointer.kind() == PointerEvent.Kind.PRESS && placement.documentBounds().contains(pointer.column(), pointer.row())) {
                sidebar.focused = false; sidebar.closeMenus(); eventLoop.invalidate();
            }
            return false;
        }
        return routeSidebarHeader(event, binding);
    }

    private boolean routeSidebarHeader(TuiInputEvent event, TuinkCommand binding) {
        var sidebar = uiSessionState.sidebar;
        var placement = sidebar.placement;
        if (placement == null || !sidebar.focused || event instanceof PointerEvent) return false;
        if (sidebar.headerFocused && event instanceof TextInput text && " ".equals(text.text()))
            event = KeyStroke.of(KeyStroke.Key.SPACE);
        if (!(event instanceof KeyStroke key)) return sidebar.headerFocused;
        if (key.key() == KeyStroke.Key.TAB && (key.modifiers().isEmpty() || key.modifiers().equals(Set.of(KeyStroke.Modifier.SHIFT)))) {
            boolean reverse = key.modifiers().contains(KeyStroke.Modifier.SHIFT);
            if (sidebar.headerFocused) {
                var slot = placement.dock().slot(sidebar.content);
                if (!reverse && slot != null && !slot.body().isEmpty()) {
                    sidebar.headerFocused = false;
                    if (sidebar.content == SidebarState.Content.HISTORY) sidebar.history.focusControls();
                    if (sidebar.content == SidebarState.Content.GIT_BRANCHES) sidebar.branches.focusControls();
                    if (sidebar.content == SidebarState.Content.SEARCH || sidebar.content == SidebarState.Content.NOTE_SEARCH) focusSidebarQuery();
                } else focusPaletteHeader(sidebar.adjacent(sidebar.content, reverse ? -1 : 1));
                eventLoop.invalidate(); return true;
            }
            if (sidebar.content == SidebarState.Content.FOLDERS || sidebar.content == SidebarState.Content.NOTES) {
                focusPaletteHeader(reverse ? sidebar.content : sidebar.adjacent(sidebar.content, 1)); return true;
            }
            if (sidebar.content == SidebarState.Content.GIT) {
                focusPaletteHeader(reverse ? sidebar.content : sidebar.adjacent(sidebar.content, 1)); return true;
            }
            if (sidebar.content == SidebarState.Content.GIT_BRANCHES) {
                if (!sidebar.branches.moveFocus(reverse)) focusPaletteHeader(reverse ? sidebar.content : sidebar.adjacent(sidebar.content, 1));
                eventLoop.invalidate(); return true;
            }
            if (sidebar.content == SidebarState.Content.HISTORY) {
                if (!sidebar.history.moveFocus(reverse)) focusPaletteHeader(reverse ? SidebarState.Content.HISTORY : sidebar.adjacent(sidebar.content, 1));
                eventLoop.invalidate(); return true;
            }
            if (sidebar.content == SidebarState.Content.NOTE_SEARCH) {
                var ids = placement.notesSearch() == null ? List.<ProjectSearchPanel.Target>of() : placement.notesSearch().scope().tabOrder();
                var focused = sidebar.notesSearch.focus.focused().orElse(null);
                if (reverse && focused == NotesSearchPanel.Target.QUERY || !reverse && !ids.isEmpty() && focused == ids.getLast()) {
                    focusPaletteHeader(reverse ? sidebar.content : sidebar.adjacent(sidebar.content, 1)); return true;
                }
                return false;
            }
            var ids = placement.search() == null ? List.<ProjectSearchPanel.Target>of() : placement.search().scope().tabOrder();
            var focused = sidebar.search.focus.focused().orElse(null);
            if (reverse && focused == ProjectSearchPanel.Target.QUERY || !reverse && !ids.isEmpty() && focused == ids.getLast()) {
                focusPaletteHeader(reverse ? sidebar.content : sidebar.adjacent(sidebar.content, 1)); return true;
            }
            return false;
        }
        if (!sidebar.headerFocused) return false;
        if (key.modifiers().isEmpty() && (key.key() == KeyStroke.Key.ARROW_UP || key.key() == KeyStroke.Key.ARROW_DOWN)) {
            focusPaletteHeader(sidebar.adjacent(sidebar.content, key.key() == KeyStroke.Key.ARROW_UP ? -1 : 1));
            return true;
        }
        var header = placement.header(sidebar.content);
        if (header != null) {
            var result = header.view().handle(event, new FocusContext(true, true, FocusSpace.root(placement.bounds())));
            if (result.consumed()) {
                result.output().ifPresent(change -> applyPaletteAction(header.id(), change)); return true;
            }
        }
        if (key.modifiers().isEmpty() && key.key() == KeyStroke.Key.ARROW_RIGHT) {
            sidebar.headerFocused = false;
            if (sidebar.content == SidebarState.Content.SEARCH || sidebar.content == SidebarState.Content.NOTE_SEARCH) focusSidebarQuery();
            eventLoop.invalidate(); return true;
        }
        return binding == null;
    }

    private void focusPaletteHeader(SidebarState.Content id) {
        var sidebar = uiSessionState.sidebar;
        sidebar.closeMenus(); sidebar.content = id; sidebar.focused = true; sidebar.headerFocused = true;
        if (sidebar.maximized != null && sidebar.maximized != id) sidebar.maximized = null;
        eventLoop.invalidate();
    }

    private void focusSidebarQuery() {
        if (uiSessionState.sidebar.content == SidebarState.Content.NOTE_SEARCH) uiSessionState.sidebar.notesSearch.requestedFocus = NotesSearchPanel.Target.QUERY;
        else uiSessionState.sidebar.search.requestedFocus = ProjectSearchPanel.Target.QUERY;
    }

    private boolean routeProjectSearchInput(TuiInputEvent event, TuinkCommand binding) {
        var sidebar = uiSessionState.sidebar;
        if (!modalState().isNone() || ui().openFileMode || topMenu.isOpen() || sidebar.placement == null
            || sidebar.content != SidebarState.Content.SEARCH || event instanceof PointerEvent) return false;
        if (!sidebar.focused || binding != null) return false;
        deliverProjectSearchInput(event); return true;
    }

    private void deliverProjectSearchInput(TuiInputEvent event) {
        if (routeSidebarHeader(event, null)) return;
        var placement = uiSessionState.sidebar.placement;
        if (placement != null && placement.search() != null)
            applyProjectSearchAction(placement.search().handle(event, pointerCapture, this), placement.search());
        eventLoop.invalidate();
    }

    private void applyProjectSearchAction(ProjectSearchPanel.Kind action) {
        applyProjectSearchAction(action, null);
    }

    private void applyProjectSearchAction(ProjectSearchPanel.Kind action, ProjectSearchView.Placement frame) {
        if (action == ProjectSearchPanel.Kind.CHANGED || action == ProjectSearchPanel.Kind.FIND
            || action == ProjectSearchPanel.Kind.STOP || action == ProjectSearchPanel.Kind.ALL_FOLDER) clearSearchResultIntents();
        switch (action) {
            case CHANGED -> projectSearch.changed(System.nanoTime());
            case FIND -> projectSearch.request();
            case STOP -> projectSearch.stop();
            case OPEN -> {
                if (frame == null) openProjectSearchResult();
                else openProjectSearchResult(frame.openedMatch(), frame.generation());
            }
            case OPEN_FOLDER -> handleExplorerCommand(TuinkCommand.FOLDER_OPEN);
            case ALL_FOLDER -> { uiSessionState.sidebar.search.scope = null; projectSearch.changed(System.nanoTime()); }
            case REJECTED -> uiSessionState.sidebar.search.error = "Search input is limited to 4096 characters";
            default -> { }
        }
        eventLoop.invalidate();
    }

    private void openProjectSearchResult() {
        var match = uiSessionState.sidebar.search.selectedMatch();
        openProjectSearchResult(match, uiSessionState.sidebar.search.resultGeneration);
    }

    private void openProjectSearchResult(dev.tuink.project.search.ProjectSearch.Match match, long generation) {
        if (match == null) return;
        if (generation != projectSearch.generation()) {
            projectSearch.request(); eventLoop.invalidate(); return;
        }
        var panel = uiSessionState.sidebar.search;
        String query = panel.query.text(); var options = panel.options();
        Path scope = panel.scope; long projectGeneration = uiSessionState.project.generation();
        Path path = JvmDocumentStorage.pathOf(match.target().resource());
        if (path == null && match.target().documentId() == null
            || !(match.range() instanceof dev.tuink.project.search.ProjectSearch.LineRange range)) return;
        var expected = new ResourceRangeOpenRequest.Version(match.target().documentId(), match.target().revision(), -1,
            match.target().readVersion().version(), match.target().resource() == null ? null : match.target().resource().id());
        var request = new SearchResultOpenRequest(path, match.target().readVersion().mode(), expected, query, options, false, "",
            (snapshot, operation) -> {
                var text = snapshot.forRead(operation);
                var context = dev.tuink.core.SearchOperationContext.cancellable(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT, operation::cancelled);
                if (range.line() >= text.lineCount()
                    || !dev.tuink.core.SearchMatcher.compile(query, options, context)
                        .matchesRange(text.lineText(range.line()), range.start(), range.end(), context))
                    throw new IOException("The source no longer contains this match");
                return new dev.tuink.editor.document.TextRange(new TextPosition(range.line(), range.start()), new TextPosition(range.line(), range.end()));
            }, () -> uiSessionState.project.generation() == projectGeneration
                && generation == projectSearch.generation() && query.equals(panel.query.text()) && options.equals(panel.options())
                && Objects.equals(scope, panel.scope),
            () -> { projectSearch.markStale(); projectSearch.request();
                notice().warning("File changed since search; results are being refreshed. Select the current match."); });
        openSearchResult(request);
    }

    private void openNotesSource(NotesWorkbench.OpenRequest request) {
        if (!notes.current(request)) return;
        for (var tab : tabs) {
            Path path = JvmDocumentStorage.boundPhysicalPath(tab.documentSession().document().binding());
            if (request.path().equals(path)) {
                notes.opened(request, tab.documentSession()); return;
            }
        }
        if (documentIo.busy()) { notice().info("A file operation is already in progress"); return; }
        var mode = request.version() instanceof dev.tuink.notes.jvm.VaultScanner.Entry entry
            ? entry.openMode() : dev.tuink.editor.storage.DocumentOpenMode.DETECT;
        var result = FilePickerOpenWorkflow.apply(new OpenFileInputRouter.OpenFile(request.path()), uiSessionState.sidebar.tree,
            host.toTabSessions(tabs), sessionContext.activeTabIndex(), () -> TuiDocumentSession.create(host.clipboard), mode);
        applyOpenFileResult(currentRecipient(), result, -1,
            new FileOpenContext(FileOpenContext.Origin.NOTES, inputIntentRevision, null, request));
    }

    private static boolean notesReadVersion(NotesWorkbench.OpenRequest request, dev.tuink.editor.storage.ResourceVersion loaded) {
        Object expected = request.version() instanceof dev.tuink.notes.jvm.VaultScanner.Entry entry ? entry.version() : request.version();
        return expected instanceof dev.tuink.storage.jvm.FileBaseline baseline && loaded instanceof dev.tuink.storage.jvm.FileBaseline current
            && baseline.byteSize() == current.byteSize() && baseline.sha256().equals(current.sha256());
    }

    private record ResourceRead(dev.tuink.editor.storage.DocumentLoad loaded, FrozenDocumentSource source, ResourceRangeOpenRequest.Target target) {}

    private void clearSearchResultIntents() {
        searchNavigation.cancel();
        for (var tab : sessionContext.presentations()) {
            tab.uiState().searchResultTarget = null;
            tab.uiState().preview.clearResult();
        }
    }

    private interface RangePresentation {
        void source(TerminalEditorApp.EditorTab editor, ResourceRangeOpenRequest.Target target);
        default boolean snapshotOnly() { return false; }
        default void retained(PreviewTab tab, ResourceRangeOpenRequest.Target target) { throw new IllegalStateException("Source admission expected"); }
        default void snapshot(FrozenDocumentSource source, ResourceRangeOpenRequest.Target target) { throw new IllegalStateException("Source admission expected"); }
    }

    /** Search supplies decoration and Source/Preview policy to the common resource admission. */
    private void openSearchResult(SearchResultOpenRequest request) {
        boolean preview = MarkdownOpenPolicy.isMarkdown(request.path())
            && (request.notes() ? uiSessionState.notesMarkdownOpenInPreviewSetting : uiSessionState.markdownOpenInPreviewSetting);
        boolean both = MarkdownOpenPolicy.isMarkdown(request.path())
            && (request.notes() ? uiSessionState.notesMarkdownOpenBothTabsSetting : uiSessionState.markdownOpenBothTabsSetting);
        openResourceRange(request.resource(), new RangePresentation() {
            private SearchResultTarget decorated(ResourceRangeOpenRequest.Target target) {
                return new SearchResultTarget(target.documentId(), target.revision(), target.range(), request.query(), request.options());
            }
            public boolean snapshotOnly() { return preview && !both; }
            public void source(TerminalEditorApp.EditorTab editor, ResourceRangeOpenRequest.Target target) {
                presentSearchResult(editor, decorated(target), request, preview, both);
            }
            public void retained(PreviewTab tab, ResourceRangeOpenRequest.Target target) {
                activatePresentation(sessionContext.presentations().indexOf(tab));
                tab.uiState().preview.revealResult(decorated(target)); resultNotice(request, tab.uiState().preview);
                focusDocument(); eventLoop.invalidate();
            }
            public void snapshot(FrozenDocumentSource source, ResourceRangeOpenRequest.Target target) {
                var tab = PreviewTab.standalone(source);
                tab.uiState().preview.notesBodyOnly(request.notes());
                if (!tab.uiState().preview.initialize(source, tab.generation(), markdownPreview)) {
                    tab.close(); notice().warning("Not enough memory to open Markdown preview"); return;
                }
                host.documentPaths.opened(source.text().documentId(), true);
                sessionContext.addStandalonePreview(tab);
                retained(tab, target);
            }
        });
    }

    private void openResourceRange(ResourceRangeOpenRequest request, RangePresentation presentation) {
        if (disposed || !request.current().getAsBoolean()) return;
        if (documentIo.busy() || !windowModal.isNone() || !modalState().isNone()) {
            notice().info("Finish the current document operation before opening a result"); return;
        }
        long intent = inputIntentRevision;
        var origin = currentRecipient();
        java.util.function.BooleanSupplier currentIntent = () -> !disposed && current(origin) && inputIntentRevision == intent
            && request.current().getAsBoolean() && windowModal.isNone() && modalState().isNone();
        var expected = request.version();
        TerminalEditorApp.EditorTab live = null;
        for (var tab : tabs) {
            var document = tab.documentSession().document();
            if (expected.documentId() != null && expected.documentId().equals(document.documentId())
                || request.path() != null && request.path().equals(JvmDocumentStorage.boundPhysicalPath(document.binding()))
                || expected.disk() instanceof dev.tuink.storage.jvm.FileBaseline baseline
                    && baseline.target().equals(JvmDocumentStorage.boundPhysicalPath(document.binding()))) { live = tab; break; }
        }
        if (live != null) {
            var editor = live; var source = editor.documentSession(); var document = source.document();
            if (editor.uiState().log != null || editor.uiState().partialView != null || replacingViewBusy(editor)) {
                notice().info("Finish the document operation before opening this result"); return;
            }
            var snapshot = document.snapshot(); var binding = document.binding();
            boolean version = expected.documentId() != null
                ? expected.documentId().equals(snapshot.documentId()) && expected.revision() == snapshot.revision()
                    && expected.bindingMatches(binding)
                    && (expected.stateRevision() < 0 || expected.stateRevision() == document.status().recoveryRevision())
                : !source.view().state().isDirty() && expected.diskMatches(binding.version());
            if (!version) { request.stale().run(); return; }
            searchNavigation.perform(operation -> request.resolve(snapshot, operation),
                () -> currentIntent.getAsBoolean() && sessionContext.source(source.viewId()) != null
                    && sessionContext.source(source.viewId()).documentSession() == source
                    && snapshot.revision() == source.view().model().revision() && binding.equals(document.binding())
                    && expected.bindingMatches(document.binding())
                    && (expected.stateRevision() < 0 || expected.stateRevision() == document.status().recoveryRevision()),
                target -> pagedText.executeInput(() -> {
                    if (!currentIntent.getAsBoolean() || sessionContext.source(source.viewId()) == null
                        || snapshot.revision() != source.view().model().revision() || !binding.equals(document.binding())) return;
                    presentation.source(editor, target);
                }, 128), failure -> resourceRangeFailed(request, failure));
            return;
        }
        if (expected.documentId() != null) { request.stale().run(); return; }
        if (presentation.snapshotOnly()) {
            for (var tab : sessionContext.presentations()) {
                if (!(tab instanceof PreviewTab retained) || !(retained.source() instanceof PreviewTab.ClosedSnapshot frozen)) continue;
                var source = frozen.source();
                if (!retained.provesRead(source) || frozen.subject().hasLocalEdits() || frozen.subject().io().busy()
                    || !expected.diskMatches(source.binding().version())
                    || !request.path().equals(JvmDocumentStorage.boundPhysicalPath(source.binding()))
                    || request.mode() != dev.tuink.editor.storage.DocumentOpenMode.DETECT && request.mode() != source.reopenMode()) continue;
                var recipient = UiRecipient.presentation(retained, UiRecipient.Flow.LOCAL);
                searchNavigation.perform(operation -> request.resolve(source.text(), operation),
                    () -> currentIntent.getAsBoolean() && current(recipient)
                        && ((PreviewTab.ClosedSnapshot) ((PreviewTab) sessionContext.presentation(retained.presentationId())).source()).source() == source,
                    target -> {
                        presentation.retained(retained, target);
                    }, failure -> resourceRangeFailed(request, failure));
                return;
            }
        }
        var prepared = new dev.tuink.editor.session.document.PreparedDocumentOpen(JvmDocumentStorage.resource(request.path()),
            request.mode(), false, uiSessionState.resourceModeSetting);
        searchNavigation.perform(operation -> {
            operation.checkCancelled();
            var loaded = prepared.read(); operation.checkCancelled();
            if (!expected.diskMatches(loaded.baseline())) throw new IOException("Resource version changed before admission");
            var snapshot = dev.tuink.editor.document.DocumentSnapshot.fromSource(
                new dev.tuink.editor.document.DocumentId(java.util.UUID.randomUUID().toString()), 0, loaded.source());
            var captured = new FrozenDocumentSource(snapshot, loaded.metadata(),
                new dev.tuink.editor.storage.ResourceBinding(loaded.resource(), loaded.disposition(), loaded.baseline()),
                dev.tuink.editor.storage.DocumentOpenMode.forMetadata(loaded.metadata()));
            return new ResourceRead(loaded, captured, request.resolve(snapshot, operation));
        }, () -> {
            boolean current = currentIntent.getAsBoolean();
            if (!current) prepared.cancel();
            return current;
        }, read -> {
            // A live owner admitted by another operation always takes precedence over this disk read.
            for (var tab : tabs) if (request.path().equals(JvmDocumentStorage.boundPhysicalPath(tab.documentSession().document().binding()))) {
                prepared.cancel(); openResourceRange(request, presentation); return;
            }
            var loaded = prepared.accept(read.loaded());
            if (loaded == null) return;
            if (presentation.snapshotOnly()) {
                presentation.snapshot(read.source(), read.target());
            } else {
                var document = TuiDocumentSession.create(host.clipboard).openPrepared(loaded);
                var editor = new TerminalEditorApp.EditorTab(document, document.newRenderPlanBuilder(
                    host.resolveHighlighter(JvmDocumentStorage.pathOf(loaded.resource()), sourceSyntax())));
                host.documentPaths.opened(document.document().documentId(), true);
                sessionContext.addAll(List.of(editor));
                // The editing owner gives the same admitted bytes its own stable document identity.
                var target = new ResourceRangeOpenRequest.Target(document.document().documentId(), document.view().model().revision(), read.target().range());
                presentation.source(editor, target);
            }
        }, failure -> { prepared.cancel(); resourceRangeFailed(request, failure); }, prepared::cancel);
        notice().info(UiSymbols.label("Opening resource…")); eventLoop.invalidate();
    }

    private void resourceRangeFailed(ResourceRangeOpenRequest request, IOException failure) {
        if (!request.current().getAsBoolean()) return;
        request.stale().run(); notice().warning("Cannot open this result: " + failure.getMessage()); eventLoop.invalidate();
    }

    private void presentSearchResult(TerminalEditorApp.EditorTab editor, SearchResultTarget target,
            SearchResultOpenRequest request, boolean focusPreview, boolean both) {
        if (!target.matches(editor.documentSession().document().documentId(), editor.documentSession().view().model().revision())) return;
        if (focusPreview || both) {
            var preview = ensureMarkdownPreview(editor);
            if (preview != null && focusPreview) {
                preview.uiState().preview.notesBodyOnly(request.notes());
                activatePresentation(sessionContext.presentations().indexOf(preview));
                preview.uiState().preview.revealResult(target); resultNotice(request, preview.uiState().preview);
                focusDocument(); eventLoop.invalidate(); return;
            }
        }
        activateTab(sessionContext.indexOf(editor.documentSession().viewId()));
        editor.documentSession().execute(new DocumentCommand.Select(DocumentCommand.SelectionAction.RESTORE, target.range().end(), target.range().start()));
        editor.uiState().searchResultTarget = target;
        editor.uiState().searchResultNavigationRevision = editor.tabSession().engine().navigationRevision();
        editor.viewportController().onEditorTextInteraction();
        if (!request.notice().isEmpty()) notice().info(request.notice());
        focusDocument(); eventLoop.invalidate();
    }

    private void resultNotice(SearchResultOpenRequest request, MarkdownPreviewState state) {
        if (!request.notice().isEmpty()) notice().info(request.notice());
        else if (!state.resultNotice().isEmpty()) notice().info(state.resultNotice());
    }

    private void navigateProjectSearchResult(ViewId viewId, FileOpenContext.SearchNavigation navigation) {
        if (sessionContext.source(viewId) != null) openProjectSearchResult(navigation.match(), navigation.generation());
    }

    private boolean handleExplorerCommand(TuinkCommand command) {
        var explorer = uiSessionState.sidebar;
        switch (command) {
            case EXPLORER_NEW_FILE, EXPLORER_NEW_DIRECTORY, EXPLORER_RENAME, EXPLORER_COPY,
                EXPLORER_MOVE, EXPLORER_DELETE, EXPLORER_TRASH -> {
                var selected = explorer.selectedEntry();
                if (selected == null || explorer.mutating || documentIo.busy()) {
                    notice().info("Select an entry and wait for file operations to finish"); return true;
                }
                if (selected.virtual()) { notice().warning("Restore the deleted file before applying filesystem operations"); return true; }
                if ((command == TuinkCommand.EXPLORER_MOVE || command == TuinkCommand.EXPLORER_DELETE
                    || command == TuinkCommand.EXPLORER_RENAME || command == TuinkCommand.EXPLORER_TRASH) && explorer.selectedRoot()) {
                    notice().info("The open root folder cannot be renamed, moved or deleted"); return true;
                }
                if (command == TuinkCommand.EXPLORER_COPY && selected.path().getFileName() == null) {
                    notice().info("The filesystem root cannot be copied"); return true;
                }
                if (selected.kind() != dev.tuiframe.explorer.file.FileTreeModel.Kind.FILE
                    && selected.kind() != dev.tuiframe.explorer.file.FileTreeModel.Kind.DIRECTORY) return true;
                var action = switch (command) {
                    case EXPLORER_NEW_FILE -> dev.tuiframe.explorer.file.ExplorerFileService.Action.CREATE_FILE;
                    case EXPLORER_NEW_DIRECTORY -> dev.tuiframe.explorer.file.ExplorerFileService.Action.CREATE_DIRECTORY;
                    case EXPLORER_RENAME -> dev.tuiframe.explorer.file.ExplorerFileService.Action.RENAME;
                    case EXPLORER_COPY -> dev.tuiframe.explorer.file.ExplorerFileService.Action.COPY;
                    case EXPLORER_MOVE -> dev.tuiframe.explorer.file.ExplorerFileService.Action.MOVE;
                    case EXPLORER_TRASH -> dev.tuiframe.explorer.file.ExplorerFileService.Action.TRASH;
                    default -> dev.tuiframe.explorer.file.ExplorerFileService.Action.DELETE;
                };
                Path parent = selected.directory() ? selected.path() : selected.path().getParent();
                if (action == dev.tuiframe.explorer.file.ExplorerFileService.Action.MOVE
                    || action == dev.tuiframe.explorer.file.ExplorerFileService.Action.COPY) parent = selected.path().getParent();
                topMenu.close();
                cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                cancelDocumentPointerInteraction();
                explorerFiles.open(action, selected.path(), parent, uiSessionState.project.root());
                globalUi.explorerDialog = explorerFiles.dialog();
                setModal(UiModalState.explorerFiles());
            }
            case EXPLORER_UNDO, EXPLORER_REDO -> {
                if (explorer.tree == null || explorer.mutating || documentIo.busy()) return true;
                topMenu.close();
                fileOperationIntent = inputIntentRevision;
                explorerFiles.history(command == TuinkCommand.EXPLORER_REDO);
                explorer.mutating = explorerFiles.mutating();
                eventLoop.invalidate();
            }
            case DOCUMENT_DISMISS_DELETED_NOTICE -> {
                host.deletedNotices.dismiss(TerminalEditorApp.documentId(sessionContext.activePresentation()));
                topMenu.close(); eventLoop.invalidate();
            }
            case EXPLORER_CYCLE_WIDTH -> {
                cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                explorer.preferredWidth = explorer.preferredWidth < 24 ? 24 : explorer.preferredWidth < 30 ? 30
                    : explorer.preferredWidth < 40 ? 40 : 24;
                tabStrip.invalidateLayout();
            }
            case FOLDER_OPEN -> {
                notesFolderPickerOwner = null; folderPickerPalette = null; folderPickerPaletteOwner = null;
                cancelFolderInspection(currentRecipient());
                topMenu.close();
                ui().choosingFolder = true;
                ui().openFileMode = true;
                ui().pickerNotice = null;
                ui().lastPickerDirectoryFailure = null;
                openFileTree().setRoot(uiSessionState.project.root() == null
                    ? FilePickerOpenWorkflow.initialRoot(currentPresentationPath()) : uiSessionState.project.root());
                ui().openFileFocusState.resetLocation(openFileTree().root());
                ui().openFileFocusState.focus(OpenFileInputRouter.Focus.LIST);
            }
            case FOLDER_CLOSE -> {
                if (uiSessionState.project.root() == null) return true;
                notesFolderSetupPending = false;
                notesFolderPickerOwner = null;
                cancelFolderInspection(null);
                cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                folderPaletteIntent = -1; folderPickerPalette = null; folderPickerPaletteOwner = null;
                uiSessionState.project.close();
                notes.openProject(null);
                explorer.close();
                explorer.visible = false;
                projectSearch.reset();
                explorer.search.scope = null;
                tabStrip.invalidateLayout();
            }
            case EXPLORER_TOGGLE -> {
                if (!explorer.hasPalettes()) { notice().info("Open a folder to use file palettes"); return true; }
                cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                explorer.visible = !explorer.visible;
                if (!explorer.visible && explorer.focused) focusDocument();
                tabStrip.invalidateLayout();
            }
            case EXPLORER_FOCUS -> {
                if (uiSessionState.project.root() == null) { chooseFolderForPalette(SidebarState.Content.FOLDERS); return true; }
                cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                cancelDocumentPointerInteraction();
                explorer.activate(SidebarState.Content.FOLDERS);
                tabStrip.invalidateLayout();
            }
            case EXPLORER_TOGGLE_HIDDEN -> {
                if (explorer.notesFocused()) return true;
                cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                uiSessionState.showHiddenExplorerSetting = !(explorer.tree == null
                    ? uiSessionState.showHiddenExplorerSetting : explorer.tree.showHiddenFiles());
                explorer.showHiddenFiles(uiSessionState.showHiddenExplorerSetting);
                reportTemporaryPreferencesChange();
                notice().info(uiSessionState.showHiddenExplorerSetting
                    ? "Hidden files and folders shown" : "Hidden files and folders hidden");
            }
            case EXPLORER_TOGGLE_COMPACT_SIZES -> {
                if (explorer.notesFocused()) return true;
                cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                uiSessionState.showExplorerSizesSetting = !uiSessionState.showExplorerSizesSetting;
                explorer.showCompactSizes(uiSessionState.showExplorerSizesSetting);
                reportTemporaryPreferencesChange();
                notice().info(uiSessionState.showExplorerSizesSetting ? "Compact file sizes shown" : "Compact file sizes hidden");
            }
            case EXPLORER_REFRESH -> {
                if (explorer.tree != null) explorer.tree.refresh();
                checkCurrentResourcePresence();
            }
            case FILE_BROWSER_TOGGLE_HIDDEN -> {
                if (!explorer.focused || explorer.tree == null || explorer.content != SidebarState.Content.FOLDERS) return false;
                return handleExplorerCommand(TuinkCommand.EXPLORER_TOGGLE_HIDDEN);
            }
            default -> { return false; }
        }
        eventLoop.invalidate();
        return true;
    }

    ExplorerFileDialogView.State explorerFileDialog() { return explorerFiles.dialog(); }

    private void closeExplorerFileDialog() {
        if (explorerFiles.mutating()) return;
        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        explorerFiles.close();
        globalUi.explorerDialog = null;
        setModal(UiModalState.none());
        uiSessionState.sidebar.focused = uiSessionState.sidebar.visible;
        eventLoop.invalidate();
    }

    private void confirmExplorerOperation() {
        if (!documentIo.busy() && !explorerFiles.mutating()) fileOperationIntent = inputIntentRevision;
        explorerFiles.confirm();
    }

    private List<ExplorerFileController.Binding> fileOperationBindings() {
        var captured = new java.util.ArrayList<ExplorerFileController.Binding>();
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<dev.tuink.editor.session.document.DocumentSaveSubject, Boolean>());
        for (var tab : tabs) {
            var subject = tab.documentSession().document();
            if (seen.add(subject) && subject.binding().resource() != null)
                captured.add(new ExplorerFileController.Binding(subject, subject.binding()));
        }
        for (WindowTab presentation : sessionContext.presentations()) {
            if (presentation instanceof PreviewTab preview && preview.source() instanceof PreviewTab.ClosedSnapshot frozen
                && seen.add(frozen.subject()) && frozen.subject().binding().resource() != null)
                captured.add(new ExplorerFileController.Binding(frozen.subject(), frozen.subject().binding()));
        }
        return List.copyOf(captured);
    }

    private void acceptFileOperation(ExplorerFileController.Outcome outcome) { acceptFileOperation(outcome, true); }

    private void acceptFileOperation(ExplorerFileController.Outcome outcome, boolean filesUi) {
        for (var update : outcome.bindings()) {
            var subject = update.binding().subject();
            if (subject.relocateResource(update.binding().expected(), update.replacement()) && update.replacement().resource() == null) {
                Path removed = JvmDocumentStorage.pathOf(update.binding().expected().resource());
                host.deletedNotices.show(subject.documentId(), removed,
                    outcome.result().action() == dev.tuiframe.explorer.file.ExplorerFileService.Action.TRASH
                        ? "File moved to Trash" : "File deleted");
                host.externalNotices.clear(subject.documentId());
            }
        }
        refreshRelocatedPresentations(outcome.bindings().stream().map(ExplorerFileController.Relocated::binding).toList());
        uiSessionState.sidebar.mutating = false;
        if (disposed || closingFileOperations) return;
        var result = outcome.result();
        var vault = notes.catalog.configuration();
        if (vault != null) {
            Path notesRoot = vault.configuration().notesRoot();
            Path attachments = vault.configuration().attachmentsRoot();
            if (java.util.stream.Stream.of(result.source(), result.destination()).filter(Objects::nonNull)
                .map(path -> path.toAbsolutePath().normalize()).anyMatch(path -> !path.startsWith(attachments)
                    && (path.startsWith(notesRoot) || notesRoot.startsWith(path)))) notes.refresh();
        }
        var tree = uiSessionState.sidebar.tree;
        // The mutation receipt belongs to the captured documents even after a
        // folder change. Its tree, modal and focus effects require the old owner.
        if (!filesUi || fileOperationIntent != inputIntentRevision || uiSessionState.sidebar.notesFocused()
            || tree == null || tree.operations() != outcome.operations()) {
            if (!result.succeeded()) notice().error(fileOperationFailure(result));
            eventLoop.invalidate(); return;
        }
        boolean dialogOwnsFailure = modalState().isExplorerFiles() && explorerFiles.dialog() != null
            && globalUi.explorerDialog == explorerFiles.dialog();
        boolean panelOwnsFailure = !dialogOwnsFailure && uiSessionState.sidebar.visible && modalState().isNone();
        tree.acceptOperation(result, outcome.historyAction(), uiSessionState.showFileHistoryNotificationsSetting,
            System.nanoTime(), panelOwnsFailure);
        if (!result.succeeded() && !dialogOwnsFailure && !panelOwnsFailure)
            notice().error(fileOperationFailure(result));
        if (result.succeeded()) {
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            globalUi.explorerDialog = null;
            setModal(UiModalState.none());
            uiSessionState.sidebar.focused = uiSessionState.sidebar.visible;
            if (result.action() == dev.tuiframe.explorer.file.ExplorerFileService.Action.CREATE_FILE) {
                var opened = FilePickerOpenWorkflow.apply(new OpenFileInputRouter.OpenFile(result.destination()), tree,
                    host.toTabSessions(tabs), sessionContext.activeTabIndex(), () -> TuiDocumentSession.create(host.clipboard));
                applyExplorerOpenResult(currentRecipient(), opened, -1);
            }
        }
        eventLoop.invalidate();
    }

    private static String fileOperationFailure(dev.tuiframe.explorer.file.ExplorerFileService.Result result) {
        String action = switch (result.action()) {
            case CREATE_FILE -> "Create file"; case CREATE_DIRECTORY -> "Create folder";
            case COPY -> "Copy"; case MOVE -> "Move"; case RENAME -> "Rename";
            case DELETE -> "Delete"; case TRASH -> "Move to Trash";
        };
        return action + " failed: " + (result.destination() == null ? result.source() : result.destination())
            + ": " + (result.failure() == null ? "Unknown failure" : result.failure().getMessage());
    }

    private void refreshRelocatedPresentations(List<ExplorerFileController.Binding> bindings) {
        for (WindowTab presentation : List.copyOf(sessionContext.presentations())) {
            if (presentation instanceof PreviewTab preview && bindings.stream().anyMatch(binding ->
                preview.source() instanceof PreviewTab.ClosedSnapshot frozen ? frozen.subject() == binding.subject()
                    : ((PreviewTab.LiveSource) preview.source()).documentId().equals(binding.subject().documentId()))) {
                PreviewTab next = preview.saved();
                sessionContext.updatePreview(next);
                var source = previewSource(next);
                next.uiState().preview.updateBinding(source.binding(), source.reopenMode(), next.generation());
            }
        }
        if (!bindings.isEmpty()) refreshHighlighters(tab -> bindings.stream().anyMatch(binding ->
            binding.subject().documentId().equals(tab.documentSession().document().documentId())));
    }

    private boolean routeExplorerInput(TuiInputEvent event, TuinkCommand binding) {
        var explorer = uiSessionState.sidebar;
        if (explorer.notesFocused()) return false;
        if (!modalState().isNone() || ui().openFileMode || topMenu.isOpen() || explorer.placement == null) return false;
        if (explorer.content != SidebarState.Content.FOLDERS) return false;
        if (explorer.focused && (binding == TuinkCommand.EDIT_UNDO || binding == TuinkCommand.EDIT_REDO)) {
            handleExplorerCommand(binding == TuinkCommand.EDIT_UNDO ? TuinkCommand.EXPLORER_UNDO : TuinkCommand.EXPLORER_REDO);
            return true;
        }
        var placement = explorer.placement;
        if (routeSidebarHeader(event, binding)) return true;
        if (event instanceof PointerEvent) return false;
        if (explorer.focused && !explorer.headerFocused && event instanceof KeyStroke stroke
            && stroke.key() == KeyStroke.Key.DELETE
            && (stroke.modifiers().isEmpty() || stroke.modifiers().equals(Set.of(KeyStroke.Modifier.SHIFT)))) {
            handleExplorerCommand(stroke.has(KeyStroke.Modifier.SHIFT)
                ? TuinkCommand.EXPLORER_DELETE : TuinkCommand.EXPLORER_TRASH);
            eventLoop.invalidate();
            return true;
        }
        if (!explorer.focused || binding != null) return false;
        if (event instanceof KeyStroke stroke && stroke.equals(KeyStroke.of(KeyStroke.Key.PERIOD, KeyStroke.Modifier.ALT))) {
            if (explorer.tree != null) handleExplorerCommand(TuinkCommand.EXPLORER_TOGGLE_HIDDEN);
        } else deliverExplorerInput(event);
        eventLoop.invalidate();
        return true;
    }

    private void deliverExplorerInput(TuiInputEvent event) {
        if (routeSidebarHeader(event, null)) return;
        var explorer = uiSessionState.sidebar;
        if (explorer.placement == null) return;
        if (explorer.placement.tree() == null) {
            if (event instanceof KeyStroke stroke && stroke.key() == KeyStroke.Key.ENTER)
                handleExplorerCommand(TuinkCommand.FOLDER_OPEN);
            return;
        }
        if (event instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS
            && pointer.button() == PointerEvent.Button.RIGHT && pointer.modifiers().isEmpty() && explorer.tree != null) {
            var entry = explorer.tree.entryAt(pointer.row(), pointer.column());
            if (entry != null && entry.virtual() && entry.kind() == FileTreeModel.Kind.FILE) {
                cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                explorer.tree.select(entry.path()); explorer.focused = true;
                topMenu.openFor(CommandInvocation.of(TuinkCommand.MENU_EXPLORER.id())); eventLoop.invalidate(); return;
            }
        }
        var result = explorer.placement.tree().handle(event, System.nanoTime(), TerminalEditorApp.OPEN_DIALOG_DOUBLE_CLICK_NANOS);
        pointerCapture.observe(this, explorer.placement.treeScope(), "tree", result);
        result.output().ifPresent(this::applyExplorerAction);
        eventLoop.invalidate();
    }

    private void applyExplorerAction(FileTreeView.Action action) {
        var explorer = uiSessionState.sidebar;
        if (explorer.tree == null) return;
        explorer.tree.adopt(action.state());
        if (action instanceof FileTreeView.MoveRequested move) {
            if (!documentIo.busy() && !explorer.mutating) {
                fileOperationIntent = inputIntentRevision;
                explorerFiles.move(move.expected(), move.destination());
                explorer.mutating = explorerFiles.mutating();
            }
            return;
        }
        if (action instanceof FileTreeView.ToggleRequested toggle) explorer.tree.requestExpansion(toggle.id(), toggle.expand());
        if (action instanceof FileTreeView.FileRequested open) {
            var entry = explorer.selectedEntry();
            if (entry != null && entry.virtual() && entry.kind() == FileTreeModel.Kind.FILE) {
                openDeletedFile(open.file(), false); return;
            }
            if (documentIo.busy()) { notice().info("A file operation is already in progress"); return; }
            explorer.focused = false;
            var result = FilePickerOpenWorkflow.apply(new OpenFileInputRouter.OpenFile(open.file()), explorer.tree,
                host.toTabSessions(tabs), sessionContext.activeTabIndex(), () -> TuiDocumentSession.create(host.clipboard));
            applyExplorerOpenResult(currentRecipient(), result, -1);
        }
    }

    private void applyExplorerOpenResult(UiRecipient recipient, FilePickerOpenWorkflow.Result result, long noticeRevision) {
        uiSessionState.sidebar.focused = false;
        applyOpenFileResult(recipient, result, noticeRevision,
            new FileOpenContext(FileOpenContext.Origin.EXPLORER, inputIntentRevision));
    }

    private void applyPickerIntent(OpenFileInputRouter.Intent intent) {
        if (ui().choosingFolder) {
            if (intent instanceof OpenFileInputRouter.ChangeRoot || intent instanceof OpenFileInputRouter.MoveToParentRoot)
                cancelFolderInspection(currentRecipient());
            if (intent instanceof OpenFileInputRouter.ChooseDirectory choose) {
                inspectFolder(choose.directory(), true); return;
            }
            if (intent instanceof OpenFileInputRouter.OpenLocation location) {
                try { inspectFolder(openFileTree().root().resolve(dev.tuink.tui.flow.SavePathInput.parse(location.value()))
                    .toAbsolutePath().normalize(), location.chooseDirectory()); }
                catch (IllegalArgumentException failure) {
                    ui().pickerNotice = new FilePickerOpenWorkflow.Notice("Invalid folder path", null);
                }
                return;
            }
            if (intent instanceof OpenFileInputRouter.OpenFile) return;
            if (intent instanceof OpenFileInputRouter.CloseDialog) {
                cancelFolderInspection(currentRecipient());
                ui().choosingFolder = false;
                if (notesFolderPickerOwner == ui()) notesFolderPickerOwner = null;
                if (folderPickerPaletteOwner == ui()) { folderPickerPalette = null; folderPickerPaletteOwner = null; }
            }
        }
        applyOpenFileResult(FilePickerOpenWorkflow.apply(intent, openFileTree(),
            host.toTabSessions(tabs), sessionContext.activeTabIndex(),
            () -> TuiDocumentSession.create(host.clipboard), ui().pickerOpenMode));
    }

    private void inspectFolder(Path target, boolean choose) {
        if (documentIo.busy()) { notice().info("A file operation is already in progress"); return; }
        UiRecipient recipient = currentRecipient();
        var owner = recipient.state();
        String submittedLocation = owner.openFileFocusState.location().text();
        Path submittedDirectory = owner.openFileFocusState.selectedDirectory();
        var attempt = new FolderInspection(recipient);
        pendingFolderInspection = attempt;
        documentIo.submit(() -> {
            if (!java.nio.file.Files.readAttributes(target, java.nio.file.attribute.BasicFileAttributes.class).isDirectory())
                throw new IOException("Select a directory");
            // Verify enumeration access as well as the directory type before replacing the root.
            try (var entries = java.nio.file.Files.newDirectoryStream(target)) { return target; }
        }, completion -> {
            boolean currentAttempt = pendingFolderInspection == attempt;
            if (currentAttempt) pendingFolderInspection = null;
            if (!disposed && currentAttempt && current(recipient) && owner.openFileMode && owner.choosingFolder
                && submittedLocation.equals(owner.openFileFocusState.location().text())
                && Objects.equals(submittedDirectory, owner.openFileFocusState.selectedDirectory())) {
                if (completion.failure() != null)
                    owner.pickerNotice = new FilePickerOpenWorkflow.Notice("Cannot open folder", target);
                else if (choose) {
                    boolean notesFolder = notesFolderPickerOwner == owner;
                    var palette = folderPickerPaletteOwner == owner ? folderPickerPalette : null;
                    folderPickerPalette = null; folderPickerPaletteOwner = null;
                    notesFolderPickerOwner = null;
                    owner.openFileMode = false;
                    owner.choosingFolder = false;
                    openFolder(completion.value());
                    notesFolderSetupPending = notesFolder;
                    if (palette != null) { folderPaletteIntent = -1; selectSidebarPanel(palette); }
                    if (background(recipient)) uiSessionState.sidebar.focused = false;
                } else {
                    openFileTree(recipient).setRoot(completion.value());
                    owner.pickerNotice = null;
                    owner.openFileFocusState.focus(OpenFileInputRouter.Focus.LIST);
                }
            }
            eventLoop.invalidate();
        });
        if (pendingFolderInspection == attempt) attempt.operation = documentIo.pendingOperation();
    }

    private void cancelFolderInspection(UiRecipient recipient) {
        var attempt = pendingFolderInspection;
        if (attempt == null || recipient != null && attempt.recipient.state() != recipient.state()) return;
        pendingFolderInspection = null;
        if (attempt.operation != null && documentIo.pendingOperation() == attempt.operation) documentIo.cancelRead();
    }

    private void executeResolvedCommand(WindowInput.Command key, boolean readSystemClipboard) {
        if (!currentInput(key)) return;
        eventLoop.invalidate();
        TuinkCommand availability = key.route() instanceof CommandRouter.ActivateTab ? TuinkCommand.TAB_ACTIVATE
            : ((CommandRouter.RoutedAction) key.route()).action();
        availability = previewSearchIntent(availability);
        if(gitChangingFiles&&modalState().isNone()&&availability!=TuinkCommand.MENU_GIT&&availability!=TuinkCommand.GIT_OPERATION_DETAILS
                &&availability!=TuinkCommand.GIT_OPERATION_STOP&&availability!=TuinkCommand.GIT_OPERATION_CHECK&&availability!=TuinkCommand.UI_ESCAPE
                &&!(sessionContext.activePresentation() instanceof GitTextTab))return;
        if (availability == TuinkCommand.SEARCH_OPEN || availability == TuinkCommand.SEARCH_NEXT
            || availability == TuinkCommand.SEARCH_PREVIOUS || availability == TuinkCommand.SEARCH_REPLACE
            || availability == TuinkCommand.SEARCH_REPLACE_ALL) ui().searchResultTarget = null;
        if (modalState().isNone() && switch (availability) {
            case DOCUMENT_SAVE, DOCUMENT_SAVE_AS, TAB_CLOSE, APP_QUIT -> true;
            default -> false;
        }) notesSave.beginIntent(executingInputIntent >= 0 ? executingInputIntent : inputIntentRevision);
        var readOnly = readOnlyView();
        if (readOnly != null && modalState().isNone() && !topMenu.isOpen() && !ui().openFileMode
            && !uiSessionState.sidebar.focused) {
            if (readSystemClipboard && availability == TuinkCommand.EDIT_PASTE && readOnly.searchOpen()) {
                systemClipboard.paste(clipboardTarget(key, activeSurface()), () -> executeResolvedCommand(key, false)); return;
            }
            if (handleReadOnlyCommand(readOnly, availability)) return;
        }
        if (modalState().isGitDialog()) {
            var draft = uiSessionState.gitDialog; var surface = activeSurface();
            if (draft == null) { setModal(UiModalState.none()); return; }
            if (availability == TuinkCommand.UI_ESCAPE || availability == TuinkCommand.APP_QUIT) { cancelGitDialog(); return; }
            if(draft.mode==GitDialogs.Mode.AUTH&&(availability==TuinkCommand.EDIT_COPY||availability==TuinkCommand.EDIT_CUT))return;
            if (draft.busy || draft.loading) return;
            String previousFieldText=draft.focusedField()==null?null:draft.focusedField().text();
            if (readSystemClipboard && availability == TuinkCommand.EDIT_PASTE && surface.editableField()) {
                systemClipboard.paste(clipboardTarget(key, surface), () -> executeResolvedCommand(key, false)); return;
            }
            if (availability == TuinkCommand.EDIT_PASTE && draft.descriptionFocused()) {
                if ((long) draft.description.text().length() + host.clipboard.text().length() > 64 * 1024 || !draft.description.paste(host.clipboard.text())) draft.error = "Text input exceeds 64 KiB";
            } else {
                var editing = FieldInputDispatcher.command(availability, draft.focusedField(), host.clipboard, 64 * 1024);
                if (editing instanceof FieldInputDispatcher.Applied applied) {
                    if (applied.inputRejected()) draft.error = "Text input exceeds 64 KiB";
                    if(!Objects.equals(previousFieldText,draft.focusedField()==null?null:draft.focusedField().text()))draft.networkPlan=null;draft.mergePlan=null;
                } else if (editing instanceof FieldInputDispatcher.Forward forward && windowLayers != null && windowLayers.gitDialog() != null)
                    handleGitDialog(windowLayers.gitDialog().handle(forward.event(), pointerCapture, this));
            }
            eventLoop.invalidate(); return;
        }
        if (modalState().isNotesDialog()) {
            var surface = activeSurface(); var draft = uiSessionState.notesDialog;
            if (draft == null) { setModal(UiModalState.none()); return; }
            if (availability == TuinkCommand.APP_QUIT || availability == TuinkCommand.UI_ESCAPE) { notes.cancel(); return; }
            if (draft.busy) return;
            if (readSystemClipboard && availability == TuinkCommand.EDIT_PASTE && surface.editableField()) {
                systemClipboard.paste(clipboardTarget(key, surface), () -> executeResolvedCommand(key, false)); return;
            }
            var editing = FieldInputDispatcher.command(availability, draft.focusedField(), host.clipboard, 16 * 1024);
            if (editing instanceof FieldInputDispatcher.Applied applied) {
                if (applied.inputRejected()) draft.error = "Input too large";
            } else if (editing instanceof FieldInputDispatcher.Forward forward && windowLayers != null && windowLayers.notesDialog() != null)
                notes.dialog(windowLayers.notesDialog().handle(forward.event(), pointerCapture, this));
            eventLoop.invalidate(); return;
        }
        if (modalState().isProjectSearchSettings()) {
            var surface = activeSurface();
            if (readSystemClipboard && availability == TuinkCommand.EDIT_PASTE && surface.editableField()) {
                systemClipboard.paste(clipboardTarget(key, surface), () -> executeResolvedCommand(key, false)); return;
            }
            var draft = uiSessionState.searchSettingsDialog;
            var editing = FieldInputDispatcher.command(availability, draft.focusedField(), host.clipboard, 4096);
            if (editing instanceof FieldInputDispatcher.Applied applied) {
                if (applied.inputRejected()) draft.error = "Input too large";
            } else if (availability == TuinkCommand.UI_ESCAPE || availability == TuinkCommand.APP_QUIT)
                finishProjectSearchSettings(ProjectSearchSettingsDialog.Action.CANCEL);
            else if (editing instanceof FieldInputDispatcher.Forward forward && windowLayers != null && windowLayers.searchSettings() != null)
                finishProjectSearchSettings(windowLayers.searchSettings().handle(forward.event(), pointerCapture, this));
            eventLoop.invalidate(); return;
        }
        if (modalState().isNone() && !ui().openFileMode) {
            if (pendingGitQuit != null && availability == TuinkCommand.UI_ESCAPE) {
                pendingGitQuit = null; notice().info("Quit cancelled; Git result is still being checked"); return;
            }
            if (availability == TuinkCommand.GIT_OPERATION_DETAILS || availability == TuinkCommand.GIT_OPERATION_STOP
                    || availability == TuinkCommand.GIT_OPERATION_CHECK) {
                topMenu.close(); gitOperationCommand(availability, key.invocation()); return;
            }
            if (availability == TuinkCommand.GIT_REFRESH && sessionContext.activePresentation() instanceof GitOperationTab details) {
                topMenu.close(); gitOperationCommand(TuinkCommand.GIT_OPERATION_DETAILS,
                    new CommandInvocation(TuinkCommand.GIT_OPERATION_DETAILS.id(), java.util.Map.of("operation", details.operationId))); return;
            }
            if (availability == TuinkCommand.SETTINGS_GIT_CAPABILITIES) {
                topMenu.close(); openGitCapabilities(); return;
            }
            if (availability == TuinkCommand.GIT_STAGE_SAVED) {
                topMenu.close(); stageGitSelection(key.invocation()); return;
            }
            if (availability == TuinkCommand.GIT_STAGE_FILE || availability == TuinkCommand.GIT_UNSTAGE) {
                topMenu.close(); var request = gitSelection.stage(key.invocation());
                if (request != null) gitWorkflow.stage(request, false); return;
            }
            if(handleLocalGitCommand(availability)){topMenu.close();return;}
            if(availability==TuinkCommand.GIT_REFLOG){topMenu.close();gitRecovery.reflog();return;}
            if(availability==TuinkCommand.GIT_RESET){topMenu.close();gitRecovery.reset(uiSessionState.gitSelection.refTarget());return;}
            if(availability==TuinkCommand.GIT_REFRESH&&sessionContext.activePresentation() instanceof GitReflogTab reflog){topMenu.close();gitRecovery.refresh(reflog);return;}
            if(handleStashCommand(availability))return;
            if(handleMergeCommand(availability))return;
            if(availability==TuinkCommand.GIT_REMOTES){topMenu.close();gitNetwork.remotes();return;}
            if(availability==TuinkCommand.GIT_REMOTE_ADD||availability==TuinkCommand.GIT_REMOTE_EDIT||availability==TuinkCommand.GIT_REMOTE_REMOVE){topMenu.close();gitNetwork.remote(availability==TuinkCommand.GIT_REMOTE_ADD?dev.tuink.project.git.RepositoryNetwork.ConfigAction.ADD:availability==TuinkCommand.GIT_REMOTE_EDIT?dev.tuink.project.git.RepositoryNetwork.ConfigAction.EDIT:dev.tuink.project.git.RepositoryNetwork.ConfigAction.REMOVE);return;}
            if(availability==TuinkCommand.GIT_CLONE||availability==TuinkCommand.GIT_INIT){topMenu.close();gitNetwork.creation(availability==TuinkCommand.GIT_CLONE?dev.tuink.project.git.RepositoryNetwork.CreationKind.CLONE:dev.tuink.project.git.RepositoryNetwork.CreationKind.INIT);return;}
            var networkAction=switch(availability){case GIT_FETCH->dev.tuink.project.git.RepositoryNetwork.Action.FETCH;case GIT_FETCH_ALL->dev.tuink.project.git.RepositoryNetwork.Action.FETCH_ALL;case GIT_PUSH->dev.tuink.project.git.RepositoryNetwork.Action.PUSH;case GIT_PUSH_LEASE->dev.tuink.project.git.RepositoryNetwork.Action.PUSH_LEASE;case GIT_PUSH_TAGS->dev.tuink.project.git.RepositoryNetwork.Action.PUSH_TAGS;case GIT_PULL_FF->dev.tuink.project.git.RepositoryNetwork.Action.PULL_FF;case GIT_PULL_MERGE->dev.tuink.project.git.RepositoryNetwork.Action.PULL_MERGE;case GIT_PULL_REBASE->dev.tuink.project.git.RepositoryNetwork.Action.PULL_REBASE;case GIT_DELETE_REMOTE_BRANCH->dev.tuink.project.git.RepositoryNetwork.Action.DELETE_BRANCH;case GIT_DELETE_REMOTE_TAG->dev.tuink.project.git.RepositoryNetwork.Action.DELETE_TAG;default->null;};
            if(networkAction!=null){topMenu.close();gitNetwork.operation(networkAction);return;}
            if(availability==TuinkCommand.GIT_AMEND){topMenu.close();gitWorkflow.commit(RepositoryCommit.Mode.AMEND_MESSAGE,null);return;}
            if(availability==TuinkCommand.GIT_COMPARE_COMMITS){topMenu.close();gitWorkflow.compare(gitCompareA,gitCompareB);return;}
            if(availability==TuinkCommand.GIT_HISTORY_FILTERS){topMenu.close();openHistoryFilters();return;}
            if(availability==TuinkCommand.GIT_CLEAR_HISTORY_FILTERS){topMenu.close();applyHistoryFilters(dev.tuink.project.git.RepositoryHistory.Filters.NONE);return;}
            if(availability==TuinkCommand.GIT_BLAME_TOGGLE){topMenu.close();toggleBlame();return;}
            if(availability==TuinkCommand.GIT_BLAME_DETAILS||availability==TuinkCommand.GIT_BLAME_PREVIOUS){topMenu.close();blameAction(availability);return;}
            if (availability == TuinkCommand.GIT_COMMIT) { topMenu.close(); gitWorkflow.commit(); return; }
            if(availability==TuinkCommand.GIT_CONTENT_ACTION) { topMenu.close();gitSelection.content(key.invocation());return; }
            if(availability==TuinkCommand.GIT_REF_ACTION) {
                var target=gitSelection.refTarget(key.invocation());topMenu.close();
                if(target!=null)try {gitWorkflow.refs(RepositoryRefs.Action.valueOf(key.invocation().argument("action").orElse("")),target);}
                catch(IllegalArgumentException invalid){notice().warning("Unknown branch/tag action");}return;
            }
            if (availability == TuinkCommand.SETTINGS_GIT_IDENTITY) { topMenu.close(); gitWorkflow.identity(); return; }
            if (availability == TuinkCommand.SETTINGS_TOGGLE_GIT_AUTO_STAGE) {
                topMenu.close();
                toggleGitAutoStage();
                return;
            }
            if (availability == TuinkCommand.GIT_STAGE_ALL || availability == TuinkCommand.GIT_UNSTAGE_ALL) {
                topMenu.close(); gitWorkflow.batch(availability == TuinkCommand.GIT_STAGE_ALL ? dev.tuink.project.git.RepositoryStage.Action.STAGE : dev.tuink.project.git.RepositoryStage.Action.UNSTAGE); return;
            }
            if (availability == TuinkCommand.GIT_SELECTION_OPEN || availability == TuinkCommand.GIT_SELECTION_MERGE_BASE) {
                topMenu.close();
                long intent = inputIntentRevision;
                gitSelection.execute(availability, key.invocation(), () -> !disposed && inputIntentRevision == intent);
                return;
            }
            if (availability.supportsValueArgument() && key.invocation().argument("value").isPresent()) {
                applyMenuValue(availability, key.invocation().argument("value").orElseThrow());
                return;
            }
            if (handleAutoformat(availability)) return;
            if (handleLanguageNavigation(availability)) return;
            if (handleGitCommand(availability)) return;
            if (fileHistoryFocused() && ControlCommandRouter.owns(availability)) {
                if (availability == TuinkCommand.UI_ESCAPE || availability == TuinkCommand.SEARCH_CLOSE) focusDocument();
                else ControlCommandRouter.eventFor(availability).ifPresent(this::deliverFileHistoryInput);
                return;
            }
            if (gitFocused() && uiSessionState.sidebar.content == SidebarState.Content.GIT_BRANCHES && availability == TuinkCommand.SEARCH_OPEN) {
                uiSessionState.sidebar.branches.focusFilter(); return;
            }
            if (gitFocused() && ControlCommandRouter.owns(availability)) {
                var browser = uiSessionState.sidebar.content == SidebarState.Content.GIT_BRANCHES ? uiSessionState.sidebar.branches : null;
                if (availability == TuinkCommand.UI_ESCAPE || availability == TuinkCommand.SEARCH_CLOSE) {
                    if (browser == null || !browser.escape()) focusDocument();
                } else {
                    var field = browser == null ? null : browser.focusedField();
                    if (readSystemClipboard && availability == TuinkCommand.EDIT_PASTE && field != null) {
                        systemClipboard.paste(clipboardTarget(key, activeSurface()), () -> executeResolvedCommand(key, false)); return;
                    }
                    var editing = FieldInputDispatcher.command(availability, field, host.clipboard, 4096);
                    if (editing instanceof FieldInputDispatcher.Applied applied) {
                        if (browser != null && applied.valueChanged()) browser.changed();
                    } else ControlCommandRouter.eventFor(availability).ifPresent(this::deliverGitInput);
                }
                return;
            }
            if (handleNotesCommand(availability)) return;
            if (uiSessionState.sidebar.notesFocused() && uiSessionState.sidebar.focused && ControlCommandRouter.owns(availability)) {
                if (availability == TuinkCommand.UI_ESCAPE || availability == TuinkCommand.SEARCH_CLOSE) { focusDocument(); return; }
                var sidebar = uiSessionState.sidebar;
                TextField field = sidebar.headerFocused || sidebar.content != SidebarState.Content.NOTE_SEARCH ? null : sidebar.notesSearch.focusedField();
                if (readSystemClipboard && availability == TuinkCommand.EDIT_PASTE && field != null) {
                    systemClipboard.paste(clipboardTarget(key, activeSurface()), () -> executeResolvedCommand(key, false)); return;
                }
                var editing = FieldInputDispatcher.command(availability, field, host.clipboard, 4096);
                if (editing instanceof FieldInputDispatcher.Applied applied) {
                    if (applied.inputRejected()) notice().warning("Search input is limited to 4096 characters");
                    else if (applied.valueChanged()) notes.searchChanged();
                } else if (editing instanceof FieldInputDispatcher.Forward forward) deliverNotesInput(forward.event());
                return;
            }
            if (handleProjectSearchCommand(availability)) return;
            if (projectSearchFocused() && ControlCommandRouter.owns(availability)) {
                if (availability == TuinkCommand.UI_ESCAPE || availability == TuinkCommand.SEARCH_CLOSE) { focusDocument(); return; }
                var surface = activeSurface();
                if (readSystemClipboard && availability == TuinkCommand.EDIT_PASTE && surface.editableField()) {
                    systemClipboard.paste(clipboardTarget(key, surface), () -> executeResolvedCommand(key, false)); return;
                }
                var editing = FieldInputDispatcher.command(availability, uiSessionState.sidebar.headerFocused ? null
                    : uiSessionState.sidebar.search.focusedField(), host.clipboard, 4096);
                if (editing instanceof FieldInputDispatcher.Applied applied) {
                    if (applied.inputRejected()) applyProjectSearchAction(ProjectSearchPanel.Kind.REJECTED);
                    else if (applied.valueChanged()) applyProjectSearchAction(ProjectSearchPanel.Kind.CHANGED);
                } else if (editing instanceof FieldInputDispatcher.Forward forward) deliverProjectSearchInput(forward.event());
                return;
            }
            if (uiSessionState.sidebar.focused && uiSessionState.sidebar.content == SidebarState.Content.FOLDERS
                && (availability == TuinkCommand.EDIT_UNDO || availability == TuinkCommand.EDIT_REDO)) {
                handleExplorerCommand(availability == TuinkCommand.EDIT_UNDO ? TuinkCommand.EXPLORER_UNDO : TuinkCommand.EXPLORER_REDO);
                return;
            }
            if (handleExplorerCommand(availability)) return;
            if (uiSessionState.sidebar.focused && availability == TuinkCommand.SEARCH_OPEN) {
                uiSessionState.sidebar.focused = false;
                executeCommonContentCommand(TuinkCommand.SEARCH_OPEN);
                return;
            }
            if (uiSessionState.sidebar.focused && ControlCommandRouter.owns(availability)) {
                if (availability == TuinkCommand.UI_ESCAPE || availability == TuinkCommand.SEARCH_CLOSE) focusDocument();
                else ControlCommandRouter.eventFor(availability).ifPresent(this::deliverExplorerInput);
                return;
            }
            if (uiSessionState.sidebar.focused && switch (availability) {
                case SEARCH_REPLACE, SEARCH_REPLACE_ALL, SEARCH_NEXT, SEARCH_PREVIOUS -> true;
                default -> false;
            }) return;
            if (availability == TuinkCommand.SEARCH_OPEN || availability == TuinkCommand.DOCUMENT_OPEN
                || availability == TuinkCommand.DOCUMENT_OPEN_ENCODING)
                uiSessionState.sidebar.focused = false;
        }
        ActiveSurface surface = activeSurface();
        if (isFocusTraversalCommand(availability) && !modalState().isDocumentFormat()) {
            if (modalState().isExplorerFiles()) {
                if (windowLayers != null && windowLayers.explorerDialog() != null)
                    windowLayers.explorerDialog().handle(KeyStroke.of(KeyStroke.Key.TAB), pointerCapture, this);
                eventLoop.invalidate(); return;
            }
            if (TerminalEditorApp.modalInputKind(modalState(), ui().openFileMode) != ModalInputPolicy.Kind.NONE) {
                advanceBlockingFocus(KeyStroke.of(KeyStroke.Key.TAB)); return;
            }
            if (searchVisible()) {
                if (surface.allows(TuinkCommand.SEARCH_FOCUS_NEXT)) advanceSearchFocus(KeyStroke.of(KeyStroke.Key.TAB));
                return;
            }
        }
        if (surface.focus() != ActiveSurface.Focus.CONTENT && ControlCommandRouter.unsupportedLocally(availability)) return;
        var access = surface.availability(availability);
        if (!access.enabled()) { notice().warning(access.reason()); return; }
        if (availability == TuinkCommand.VIEW_TEXT_OPTIONS || availability == TuinkCommand.VIEW_TEXT_TOGGLE
            || availability == TuinkCommand.VIEW_TEXT_BACK) {
            if (availability == TuinkCommand.VIEW_TEXT_BACK) {
                topMenu.back();
            } else {
                try {
                    var featureName = key.invocation().argument("feature").orElse(null);
                    if (featureName == null) { notice().warning("Choose a text display option in View"); return; }
                    var feature = dev.tuink.tui.flow.TextViewPreferences.Feature.valueOf(featureName);
                    if (availability == TuinkCommand.VIEW_TEXT_TOGGLE) {
                        var viewName = key.invocation().argument("view").orElse(null);
                        if (viewName == null) return;
                        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                        cancelDocumentPointerInteraction();
                        var view = dev.tuink.tui.flow.TextViewPreferences.View.valueOf(viewName);
                        uiSessionState.toggleTextOption(view, feature);
                        reportTemporaryPreferencesChange();
                    }
                    if (availability == TuinkCommand.VIEW_TEXT_OPTIONS || topMenu.textOptionsPage() != feature)
                        topMenu.openTextOptions(feature);
                    if (availability == TuinkCommand.VIEW_TEXT_TOGGLE)
                        topMenu.adopt(topMenu.state().withSelection(
                            dev.tuink.tui.flow.TextViewPreferences.View.valueOf(key.invocation().argument("view").orElseThrow()).ordinal(),
                            topMenu.state().firstVisibleEntryIndex()));
                } catch (IllegalArgumentException invalid) {
                    notice().warning("Unknown text display option or view; choose it from View");
                }
            }
            eventLoop.invalidate(); return;
        }
        if (availability == TuinkCommand.VIEW_REVEAL_SOURCE) { executeCommonContentCommand(availability); return; }
        if (sessionContext.activePresentation() instanceof GitTextTab diff && modalState().isNone() && !ui().openFileMode
            && !uiSessionState.sidebar.focused) {
            if (readSystemClipboard && availability == TuinkCommand.EDIT_PASTE && diff.queryFieldFocused()) {
                systemClipboard.paste(clipboardTarget(key, surface), () -> executeResolvedCommand(key, false)); return;
            }
            if (handleGitTextCommand(diff, availability)) return;
        }
        if (availability == TuinkCommand.DOCUMENT_UPDATE_EXTERNAL) {
            requestExternalReload();
            return;
        }
        if (surface.focus() == ActiveSurface.Focus.CONTENT
            && (availability == TuinkCommand.EDIT_UNDO || availability == TuinkCommand.EDIT_REDO)) {
            if (presentationCommandTarget().dispatch(availability, sessionContext, globalUi)) return;
        }
        if (readSystemClipboard && availability == TuinkCommand.EDIT_PASTE
            && surface.focus() != ActiveSurface.Focus.CONTROL) {
            var target = clipboardTarget(key, surface);
            systemClipboard.paste(target, () -> executeResolvedCommand(key, false));
            return;
        }
        if (key.route() instanceof CommandRouter.ActivateTab tab) {
            if (tab.tabIndex() >= 0 && tab.tabIndex() < sessionContext.presentations().size())
                activatePresentation(tab.tabIndex());
            return;
        }
        TuinkCommand resolvedCommand = ((CommandRouter.RoutedAction) key.route()).action();
        if (modalState().isExplorerFiles()) {
            var editing = surface.editableField() ? FieldInputDispatcher.command(resolvedCommand,
                explorerFiles.dialog().field, host.clipboard, FieldInputDispatcher.MEMORY_BOUNDED)
                : FieldInputDispatcher.Unhandled.INSTANCE;
            if (editing instanceof FieldInputDispatcher.Applied applied) {
                explorerFiles.dialog().error = applied.inputRejected() ? "Text input rejected" : null;
            } else if (resolvedCommand == TuinkCommand.APP_QUIT || resolvedCommand == TuinkCommand.UI_ESCAPE) {
                closeExplorerFileDialog();
            } else if (windowLayers != null && windowLayers.explorerDialog() != null) {
                KeyStroke control = editing instanceof FieldInputDispatcher.Forward forward
                    ? forward.event() : ControlCommandRouter.eventFor(resolvedCommand).orElse(null);
                if (control != null) {
                    var action = windowLayers.explorerDialog().handle(control, pointerCapture, this);
                    if (action == ExplorerFileDialogView.Action.CANCEL) closeExplorerFileDialog();
                    else if (action == ExplorerFileDialogView.Action.APPLY) confirmExplorerOperation();
                }
            }
            eventLoop.invalidate(); return;
        }
        if (executeTabCommand(resolvedCommand, key.invocation())) return;
        if (modalState().isDocumentFormat()) {
            if (resolvedCommand == TuinkCommand.APP_QUIT) closeFormatDialog();
            else if (handleFormatCommand(resolvedCommand)) return;
            else {
                var editing = FieldInputDispatcher.command(resolvedCommand, ui().formatDialog.focusedField(), host.clipboard, 16);
                if (editing instanceof FieldInputDispatcher.Applied applied) {
                    ui().formatDialog.error = applied.inputRejected() ? "Input too large" : null;
                    eventLoop.invalidate(); return;
                }
                KeyStroke control = editing instanceof FieldInputDispatcher.Forward forward ? forward.event()
                    : ControlCommandRouter.eventFor(resolvedCommand).orElse(null);
                if (control != null && formatPlacement != null) {
                    var action = formatPlacement.handle(control, pointerCapture, this);
                    if (action != DocumentFormatDialogView.Action.NONE)
                        handleFormatCommand(action == DocumentFormatDialogView.Action.APPLY
                            ? TuinkCommand.DOCUMENT_FORMAT_APPLY : TuinkCommand.DOCUMENT_FORMAT_CANCEL);
                }
                eventLoop.invalidate(); return;
            }
        }
        if (ui().openFileMode) {
            if (openFileDialogPlacement != null) {
                String before = ui().openFileFocusState.location().text();
                var input = OpenFileInputRouter.routeCommand(openFileDialogPlacement, ui().openFileFocusState,
                    resolvedCommand, host.clipboard);
                if (!before.equals(ui().openFileFocusState.location().text())) ui().pickerNotice = null;
                openFileTree().adopt(input.state());
                if (input.intent() != null) applyPickerIntent(input.intent());
            }
            return;
        }
        if (modalState().isHelpHints() || modalState().isHelpLicenses() || modalState().isHelpAuthor()) {
            KeyStroke control = ControlCommandRouter.eventFor(resolvedCommand).orElse(null);
            if (control != null) {
                var input = host.routeHelpOverlayInput(currentHelpOverlay(), control, pointerCapture, this);
                if (input.closeRequested()) { host.helpFocusManager().deactivate(HelpOverlayInputRouter.Scope.HELP); setModal(UiModalState.none()); }
                if (input.consumed()) return;
            }
        }
        if (modalState().isSaveAs() && !focusUi().blockingContentFocused && ControlCommandRouter.owns(resolvedCommand)) {
            if (saveAsBarPlacement == null) return;
            String before = ui().saveAsInput.text();
            var input = SaveAsInputRouter.routeCommand(host.saveAsFocusManager(), saveAsBarPlacement, resolvedCommand, host.clipboard);
            TuinkCommand intent = applySaveAsFieldAction(input.action(), before);
            if (input.consumed() && intent == null) return;
            if (intent != null) resolvedCommand = intent;
        }
        if (resolvedCommand == TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW
            && modalState().isNone() && !ui().openFileMode) { switchMarkdownPresentation(); return; }
        if (modalState().isSettingsConfirm() && resolvedCommand == TuinkCommand.APP_QUIT) {
            if (!startupRecoveryEntries.isEmpty() && !postponeRecovery()) return;
            settingsSession.postponeUnsupportedSettings();
            setModal(UiModalState.none());
            requestWindowClose(currentRecipient());
            return;
        }
        if (modalState().isRecoveryConfirm() && resolvedCommand == TuinkCommand.APP_QUIT) {
            // Release the offered drafts before the ordinary close workflow,
            // including when the content was focused or a custom binding invoked Quit.
            cancelRecoveryRestore();
            if (!postponeRecovery()) return;
            setModal(UiModalState.none());
            requestWindowClose(currentRecipient());
            return;
        }
        if (focusUi().blockingContentFocused
            && TerminalEditorApp.modalInputKind(modalState(), ui().openFileMode) != ModalInputPolicy.Kind.NONE) {
            if (!handleApplicationCommand(resolvedCommand)) dispatchContentInput(key);
            return;
        }
        ConfirmChoice routedConfirmDecision = resolvedCommand == null ? null : confirmationChoice(resolvedCommand);
        if (snapshotCloses.containsKey(sessionContext.activePresentation().presentationId())
            && modalState().isCloseTabConfirm() && routedConfirmDecision != null) {
            chooseSnapshotClose(routedConfirmDecision);
            return;
        }
        if (sessionContext.activePresentation() instanceof PreviewTab selected && !globalModal(modalState())) {
            if (routedConfirmDecision != null || saveAsMode) {
                if (resolvedCommand != null) handlePreviewSaveCommand(selected, resolvedCommand);
                return;
            }
        }
        if (TerminalEditorApp.searchOwnsRawInput(ui().searchMode, modalState(), ui().openFileMode, topMenu.isOpen())
            && ui().searchEditorFocused
            && resolvedCommand == TuinkCommand.UI_ESCAPE) {
            ui().searchMode = false;
            host.searchFocusManager().deactivate(TerminalEditorApp.SEARCH_SCOPE_ID);
            return;
        }
        if (modalState().isHelpHints()) {
            HelpHintsController.Result helpHintsResult = HelpHintsController.handle(
                key,
                true
            );
            if (helpHintsResult.consumed()) {
                if (!helpHintsResult.helpHintsMode()) {
                    host.helpFocusManager().deactivate(HelpOverlayInputRouter.Scope.HELP);
                }
                setModal(helpHintsResult.helpHintsMode() ? UiModalState.helpHints() : UiModalState.none());
                return;
            }
        }

        if (modalState().isHelpLicenses()) {
            TuinkCommand action = resolvedCommand;
            if (action == TuinkCommand.UI_ESCAPE
                || action == TuinkCommand.EDIT_INSERT_NEWLINE
                || action == TuinkCommand.HELP_LICENSES) {
                host.helpFocusManager().deactivate(HelpOverlayInputRouter.Scope.HELP);
                setModal(UiModalState.none());
            }
            return;
        }

        if (modalState().isHelpAuthor()) {
            TuinkCommand action = resolvedCommand;
            if (action == TuinkCommand.UI_ESCAPE
                || action == TuinkCommand.EDIT_INSERT_NEWLINE
                || action == TuinkCommand.HELP_AUTHOR) {
                host.helpFocusManager().deactivate(HelpOverlayInputRouter.Scope.HELP);
                setModal(UiModalState.none());
            }
            return;
        }

        if (modalState().isSettingsConfirm()) {
            if (routedConfirmDecision != null) resolveUnsupportedSettings(routedConfirmDecision);
            return;
        }

        if (modalState().isRecoveryConfirm()) {
            if (routedConfirmDecision != null) {
                if (routedConfirmDecision == ConfirmChoice.SAVE) {
                    startRecoveryRestore();
                    return;
                } else if (routedConfirmDecision == ConfirmChoice.DISCARD) {
                    cancelRecoveryRestore();
                    TerminalEditorApp.RecoveryAutosaveManager.DeletionResult deletion =
                        recoveryAutosave.deleteEntries(startupRecoveryEntries);
                    startupRecoveryEntries.clear();
                    startupRecoveryEntries.addAll(deletion.failedEntries());
                    if (!deletion.successful()) {
                        notice().error(deletion.failureMessage());
                        return;
                    }
                    notice().info("Recovery snapshots discarded");
                } else {
                    cancelRecoveryRestore();
                    if (!postponeRecovery()) return;
                }
                setModal(UiModalState.none());
                return;
            }
        }

        if (modalState().isSaveAs()) {
            if (resolvedCommand == TuinkCommand.UI_ESCAPE || resolvedCommand == TuinkCommand.APP_QUIT) {
                cancelPendingSave(activeEditingView());
            }
            applySaveResult(SaveWorkflow.saveAsInput(saveContext(), resolvedCommand, modalState(), ui().saveAsInput.text()));
            return;
        }
        if (routedConfirmDecision != null) {
            if (modalState().isOpenUtf16Confirm()) {
                completeOpenEncodingChoice(routedConfirmDecision);
                return;
            }
            if (modalState().isSaveUtf8Confirm()) {
                applySaveResult(SaveWorkflow.encodingChoice(modalState(), routedConfirmDecision));
                return;
            }
            if (modalState().isSaveOverwriteConfirm()) {
                applySaveResult(SaveWorkflow.overwrite(saveContext(), modalState(), routedConfirmDecision));
                return;
            }
            if (modalState().isQuitConfirm()) {
                if (routedConfirmDecision == ConfirmChoice.SAVE && finishPendingDialogsBeforeQuit()) return;
                applyCloseDecision(ApplicationCloseWorkflow.choose(closeState, switch (routedConfirmDecision) {
                    case SAVE -> ApplicationCloseWorkflow.Choice.SAVE;
                    case DISCARD -> ApplicationCloseWorkflow.Choice.DISCARD;
                    case CANCEL -> ApplicationCloseWorkflow.Choice.CANCEL;
                }));
                if (routedConfirmDecision != ConfirmChoice.SAVE) applySaveResult(SaveWorkflow.quit(saveContext(), routedConfirmDecision));
                return;
            }
            if (modalState().isCloseTabConfirm()) {
                applySaveResult(SaveWorkflow.closeTab(saveContext(), modalState(), routedConfirmDecision));
                return;
            }
        }

        if (ui().searchMode && !ui().searchEditorFocused && resolvedCommand == TuinkCommand.SEARCH_OPEN) {
            executeSearchDocumentCommand(TuinkCommand.SEARCH_NEXT); return;
        }
        CommandRecipient recipient = CommandRecipient.resolve(resolvedCommand,
            ui().searchMode, ui().searchEditorFocused);
        if (recipient == CommandRecipient.SEARCH_CONTROL) {
            if (searchBarPlacement != null) {
                SearchInputRouter.Result result = SearchInputRouter.routeCommand(host.searchFocusManager(),
                    searchBarPlacement, resolvedCommand, host.clipboard);
                if (!consumeSearchControlAction(result.action())) {
                    TuinkCommand intent = TerminalEditorApp.searchCommand(result.action());
                    if (intent != null) executeSearchDocumentCommand(intent);
                }
            }
            return;
        }
        if (recipient == CommandRecipient.SEARCH_DOCUMENT) {
            executeSearchDocumentCommand(resolvedCommand);
            return;
        }

        if (ui().preview.active && ui().preview.searchVisible && routePreviewSearchOwner(key)) return;
        if (handleApplicationCommand(resolvedCommand)) return;
        if (resolvedCommand == TuinkCommand.UI_ESCAPE) { cancelCurrentOperation(); return; }
        dispatchContentInput(key);
    }

    /** The single content target for ordinary, captured and modal-content delivery. */
    private void dispatchContentInput(WindowInput key) {
        if (!currentInput(key)) return;
        if (key instanceof WindowInput.Gesture gesture) {
            if (gesture.motion() instanceof WindowInput.Pointer pointer) {
                if (ui().preview.active) {
                    if (pointer.event().kind() == PointerEvent.Kind.PRESS && pointer.event().button() == PointerEvent.Button.LEFT)
                        focusDocument();
                    ui().preview.pointer(pointer.event());
                }
                else if (sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab)
                    runDocumentPointerAction(() -> handleDocumentPointer(pointer.event()));
            } else if (ui().preview.active && gesture.motion() instanceof WindowInput.Pan pan)
                ui().preview.scroll(pan.rows(), pan.columns());
            else if (gesture.motion() instanceof WindowInput.Pan) ui().searchResultTarget = null;
            eventLoop.invalidate();
            return;
        }
        TuinkCommand resolvedCommand = key instanceof WindowInput.Command resolved
            && resolved.route() instanceof CommandRouter.RoutedAction action ? action.action() : null;
        if (resolvedCommand != null && presentationCommandTarget().dispatch(resolvedCommand, sessionContext, globalUi)) return;
        if (ui().preview.active) {
            if (resolvedCommand != null) handlePreviewContentCommand(resolvedCommand);
            return;
        }
        if (!(sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab)) return;
        if (key instanceof WindowInput.Text text && text.pasted()) {
            if (text.truncated()) {
                notice().error("Paste is too large and was not inserted");
                return;
            }
            if (modalState().isNone() && !ui().openFileMode && !topMenu.isOpen()) {
                if (rejectSavingDocumentEdit()) return;
                if (uiSessionState.readingModeSetting) {
                    notice().warning("Reading mode: editing is disabled");
                } else {
                    long revisionBefore = model.revision();
                    Position cursorBefore = state.getCursor();
                    try {
                        activeDocument().execute(new DocumentCommand.Paste(text.value()));
                    } catch (DocumentEditLimitException limit) {
                        notice().error(limit.getMessage());
                        return;
                    }
                    if (revisionBefore != model.revision() || !cursorBefore.equals(state.getCursor()))
                        viewportController.onEditorTextInteraction();
                }
            }
            return;
        }
        if (key instanceof WindowInput.Text charInput) {
            if (rejectSavingDocumentEdit()) {
                return;
            } else if (uiSessionState.readingModeSetting) {
                notice().warning("Reading mode: editing is disabled");
            } else {
                long revisionBefore = model.revision();
                Position cursorBefore = state.getCursor();
                try {
                    activeDocument().execute(new DocumentCommand.Input(charInput.value()));
                } catch (DocumentEditLimitException limit) {
                    notice().error(limit.getMessage());
                    return;
                }
                if (revisionBefore != model.revision() || !cursorBefore.equals(state.getCursor())) {
                    viewportController.onEditorTextInteraction();
                }
            }
            return;
        }

        TuinkCommand action = resolvedCommand;
        if (action.editsDocumentText() && rejectSavingDocumentEdit()) return;
        if (handleFormatCommand(action)) return;
        InputActionDispatcher.DispatchResult dispatchResult = dispatchInputAction(action);
        if (dispatchResult.handled()) {
            viewportController.onCommandResult(dispatchResult.viewportPolicy());
            applyUiIntent(dispatchResult.intent());
            if (dispatchResult.statusMessage() != null && !dispatchResult.statusMessage().isBlank()) {
                if (dispatchResult.statusLevel() == InputActionDispatcher.StatusLevel.ERROR) {
                    notice().error(dispatchResult.statusMessage());
                } else if (dispatchResult.statusLevel() == InputActionDispatcher.StatusLevel.WARNING) {
                    notice().warning(dispatchResult.statusMessage());
                } else {
                    notice().info(dispatchResult.statusMessage());
                }
            }
            reportTemporaryPreferencesChange();
            return;
        }
    }

    private void resolveUnsupportedSettings(ConfirmChoice choice) {
        try {
            switch (choice) {
                case SAVE -> {
                    applySessionSettings(settingsSession.repairUnsupportedSettings());
                    notice().success("Settings fixed");
                }
                case DISCARD -> {
                    applySessionSettings(settingsSession.deleteUnsupportedSettings());
                    notice().info("Settings file deleted; using defaults");
                }
                case CANCEL -> {
                    settingsSession.postponeUnsupportedSettings();
                    notice().persistentWarning(settingsSession.saveUnavailableWarning());
                }
            }
            setModal(startupRecoveryEntries.isEmpty() ? UiModalState.none() : UiModalState.recoveryConfirm());
        } catch (IOException failure) {
            notice().error(failure.getMessage());
        }
    }

    private void applySessionSettings(AppSettings settings) {
        uiSessionState.apply(settings);
        host.applyTheme(settings.theme());
        renderer.setTheme(settings.theme());
        terminal.setMouseTracking(settings.mouseMode());
        refreshMarkdownHighlighters();
        applyMarkdownOpenPolicy(sessionContext.active(), true);
        eventLoop.invalidate();
    }

    /** Both Later and application exit retain the offered copies and release only their claims. */
    private boolean postponeRecovery() {
        var release = recoveryAutosave.releaseEntries(startupRecoveryEntries);
        startupRecoveryEntries.clear();
        startupRecoveryEntries.addAll(release.failedEntries());
        if (!release.successful()) {
            notice().error(release.failureMessage());
            return false;
        }
        notice().info("Recovery postponed; snapshots kept for next launch or File > Recover drafts");
        return true;
    }

    private void reopenRecovery() {
        if (disposed) return;
        if (documentIo.busy()) {
            notice().info("A file operation is already in progress; try Recover drafts again when it finishes");
            return;
        }
        Object request = new Object();
        UiRecipient recipient = currentRecipient();
        UiRecipient window = UiRecipient.window(globalUi, null);
        pendingRecoveryDiscovery = request;
        notice(recipient).info(UiSymbols.label("Looking for recovery drafts…"));
        documentIo.submit(recoveryAutosave::discoverAvailable, completion -> {
            var discovered = completion.value();
            if (pendingRecoveryDiscovery != request || disposed) {
                if (discovered != null) documentIo.dispose(discovered, recoveryAutosave::releaseDiscovered);
                return;
            }
            pendingRecoveryDiscovery = null;
            if (completion.failure() != null) {
                if (current(recipient)) notice(recipient).error("Could not discover recovery drafts: " + completion.failure().getMessage());
                afterDocumentIo();
                return;
            }
            if (!windowModal.isNone() || current(recipient)
                && (!modalState(recipient).isNone() || recipient.state().openFileMode || recipient.state().searchMode)) {
                documentIo.dispose(discovered, recoveryAutosave::releaseDiscovered);
                if (current(recipient)) notice(recipient).info("Finish the current dialog, then choose File > Recover drafts again");
                afterDocumentIo();
                return;
            }
            var knownIds = startupRecoveryEntries.stream().map(RecoveryStore.PendingSnapshot::id)
                .collect(java.util.stream.Collectors.toSet());
            for (var entry : discovered.entries()) {
                if (knownIds.add(entry.id())) startupRecoveryEntries.add(entry);
            }
            if (!startupRecoveryEntries.isEmpty()) {
                setModal(window, UiModalState.recoveryConfirm());
            } else if (discovered.skipped().isEmpty()) {
                if (current(recipient)) notice(recipient).info("No recovery drafts available");
            }
            if (!discovered.skipped().isEmpty()) {
                if (current(recipient)) notice(windowModal.isRecoveryConfirm() ? window : recipient).warning("Skipped " + discovered.skipped().size()
                    + " incompatible recovery snapshot(s); their data was kept");
            }
            afterDocumentIo();
        }, recoveryAutosave::releaseDiscovered);
    }

    private void cancelRecoveryDiscovery() {
        if (pendingRecoveryDiscovery == null) return;
        pendingRecoveryDiscovery = null;
        documentIo.cancelRead();
    }

    private void startRecoveryRestore() {
        if (pendingRecoveryRestore != null) {
            notice().info("Recovery is preparing; Esc cancels and keeps the drafts"); return;
        }
        if (documentIo.busy()) {
            notice().info("Wait for the current file operation before restoring drafts"); return;
        }
        var request = new RecoveryRestoreRequest(List.copyOf(startupRecoveryEntries), currentRecipient(),
            new dev.tuink.editor.storage.StorageOperation(dev.tuink.editor.storage.StorageOperation.Phase.STAGING),
            inputIntentRevision);
        pendingRecoveryRestore = request;
        recoveryRestoreProgress = null;
        List<RecoveryStore.PendingSnapshot> entries = request.entries();
        var operation = request.operation();
        Runnable signal = eventLoop::invalidate;
        notice().info(UiSymbols.label("Preparing recovery drafts… Esc cancels"));
        documentIo.submit(() -> {
            try { return PreparedRecoveryRestore.read(entries, operation); }
            finally { signal.run(); }
        }, completion -> {
            if (pendingRecoveryRestore != request) return;
            pendingRecoveryRestore = null;
            recoveryRestoreProgress = null;
            if (disposed || request.operation().cancelled() || !current(request.recipient())
                    || !modalState(request.recipient()).isRecoveryConfirm() || !sameRecoveryOffer(request.entries())) return;
            if (!completion.succeeded()) {
                notice(request.recipient()).error("Could not read recovery drafts; data kept: " + completion.failure().getMessage());
                afterDocumentIo(); return;
            }
            var read = completion.value();
            boolean activate = inputIntentRevision == request.intent();
            var restored = host.restorePreparedRecoveredTabs(read.entries(), sessionContext, recoveryAutosave,
                System.nanoTime(), activate);
            var failedIds = new java.util.HashSet<String>();
            read.failed().forEach(entry -> failedIds.add(entry.id()));
            restored.failedEntries().forEach(entry -> failedIds.add(entry.id()));
            startupRecoveryEntries.clear();
            for (var entry : request.entries()) if (failedIds.contains(entry.id())) startupRecoveryEntries.add(entry);
            var details = new java.util.ArrayList<>(read.failureDetails());
            details.addAll(restored.failureDetails());
            if (restored.restoredCount() > 0) {
                refreshMarkdownHighlighters();
                if (sessionContext.active() != null) {
                    activeTabIndex = sessionContext.activeTabIndex(); state = sessionContext.state();
                    openFileTree().setRoot(FilePickerOpenWorkflow.initialRoot(JvmDocumentStorage.pathOf(state.getCurrentResource())));
                }
                notice(request.recipient()).info("Recovered " + restored.restoredCount() + " tab(s)");
            } else notice(request.recipient()).info("No recovery snapshots restored");
            if (!startupRecoveryEntries.isEmpty()) {
                notice(request.recipient()).error("Could not restore " + startupRecoveryEntries.size()
                    + " snapshot(s); data kept. Choose Later or Delete. " + String.join("; ", details));
            } else setModal(request.recipient(), UiModalState.none());
            afterDocumentIo();
        });
        eventLoop.invalidate();
    }

    private boolean sameRecoveryOffer(List<RecoveryStore.PendingSnapshot> entries) {
        if (startupRecoveryEntries.size() != entries.size()) return false;
        for (int index = 0; index < entries.size(); index++) if (startupRecoveryEntries.get(index) != entries.get(index)) return false;
        return true;
    }

    private void cancelRecoveryRestore() {
        var request = pendingRecoveryRestore;
        if (request == null) return;
        pendingRecoveryRestore = null; recoveryRestoreProgress = null;
        request.operation().requestCancellation();
        documentIo.cancelRead();
        eventLoop.invalidate();
    }

    private String recoveryRestoreCaption() {
        var progress = pendingRecoveryRestore.operation().snapshot();
        long mib = progress.completedBytes() / (1024 * 1024);
        String total = progress.totalBytes() < 0 ? "" : " / " + progress.totalBytes() / (1024 * 1024);
        return "Recovering drafts: " + mib + total + UiSymbols.label(" MiB — Esc cancels");
    }

    private boolean handleFormatCommand(TuinkCommand command) {
        DocumentFormatDialogView.Purpose purpose = switch (command) {
            case DOCUMENT_FORMAT -> DocumentFormatDialogView.Purpose.FORMAT;
            case DOCUMENT_OPEN_ENCODING -> DocumentFormatDialogView.Purpose.OPEN;
            case DOCUMENT_REOPEN_ENCODING -> DocumentFormatDialogView.Purpose.REOPEN;
            default -> null;
        };
        if (purpose != null) {
            var presentation = sessionContext.activePresentation();
            var source = presentation instanceof TerminalEditorApp.EditorTab editor ? editor : null;
            if (source == null && purpose != DocumentFormatDialogView.Purpose.OPEN) {
                notice().info("Use the source tab to change or reopen its format"); return true;
            }
            if (documentIo.busy() || source != null && source.documentSession().document().io().busy()) {
                notice().info("A file operation is already in progress");
                return true;
            }
            if (purpose == DocumentFormatDialogView.Purpose.REOPEN && state.getCurrentResource() == null) {
                notice().info("Save this document before reopening it with an encoding");
                return true;
            }
            topMenu.close();
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            ui().openFileMode = false;
            dev.tuink.editor.format.DocumentFormatSummary summary;
            if (presentation instanceof PreviewTab preview) {
                FrozenDocumentSource captured = previewSource(preview);
                boolean finalNewline = captured.text().lineCount() > 1
                    && captured.text().lineText(captured.text().lineCount() - 1).isEmpty();
                summary = dev.tuink.editor.format.DocumentFormatSummary.from(captured.metadata(), finalNewline);
            } else if (source != null) summary = source.documentSession().document().formatSummary();
            else summary = dev.tuink.editor.format.DocumentFormatSummary.from(
                dev.tuink.editor.storage.DocumentFileMetadata.newDocument(1), false);
            String indentation = purpose == DocumentFormatDialogView.Purpose.FORMAT
                ? source.tabSession().model().indentationStyle().label() : "";
            ui().formatDialog = new DocumentFormatDialogView.State(purpose, summary, DocumentFormatDialogView.Target.ENCODING,
                indentation, uiSessionState.tabWidthSetting,
                purpose == DocumentFormatDialogView.Purpose.FORMAT ? source.tabSession().model().spaceIndentStep() : 0,
                dev.tuink.language.LanguageModules.detect(
                    source == null || source.state().getCurrentResource() == null ? null : source.state().getCurrentResource().nameHint(),
                    source == null ? "" : source.tabSession().model().lineText(0)));
            if (purpose == DocumentFormatDialogView.Purpose.FORMAT) ui().formatDialog.analysis(source.tabSession().model().indentationSummary());
            UiModalState modal = UiModalState.documentFormat();
            setModal(activeEditingView() == null ? modal : modal.bindTo(activeEditingView()));
            cancelDocumentPointerInteraction();
            eventLoop.invalidate();
            return true;
        }
        if (command != TuinkCommand.DOCUMENT_FORMAT_APPLY && command != TuinkCommand.DOCUMENT_FORMAT_CANCEL) return false;
        if (!modalState().isDocumentFormat() || ui().formatDialog == null) return true;
        if (command == TuinkCommand.DOCUMENT_FORMAT_CANCEL) {
            closeFormatDialog();
            return true;
        }
        var draft = ui().formatDialog;
        if (draft.busy) return true;
        String validation = draft.validationError();
        if (validation != null) {
            draft.error = validation;
            eventLoop.invalidate(); return true;
        }
        var access = DocumentFormatPolicy.apply(draft.purpose, activeSurface());
        if (!access.allowed()) {
            draft.error = access.refusal();
            notice().warning(access.refusal());
            eventLoop.invalidate();
            return true;
        }
        if (draft.purpose == DocumentFormatDialogView.Purpose.OPEN) {
            var mode = draft.openMode();
            closeFormatDialog();
            ui().pickerOpenMode = mode;
            ui().openFileMode = true;
            ui().pickerNotice = null;
            ui().lastPickerDirectoryFailure = null;
            openFileTree().setRoot(FilePickerOpenWorkflow.initialRoot(currentPresentationPath()));
            ui().openFileFocusState.focus(OpenFileInputRouter.Focus.LIST);
            eventLoop.invalidate();
            return true;
        }
        if (draft.purpose == DocumentFormatDialogView.Purpose.REOPEN && state.isDirty() && !draft.confirmDiscard) {
            draft.confirmDiscard = true;
            draft.requestedFocus = DocumentFormatDialogView.Target.CANCEL;
            eventLoop.invalidate();
            return true;
        }
        UiRecipient recipient = currentRecipient();
        TabUiState owner = recipient.state();
        TuiDocumentSession document = activeDocument();
        long submittedNoticeRevision = notice(recipient).revision();
        formatWorkflow.apply(document, draft, uiSessionState.resourceModeSetting,
            () -> !disposed && current(recipient) && owner.formatDialog == draft,
            loaded -> WorkspaceDocuments.findOpenFile(tabs.stream()
                .filter(tab -> tab.documentSession().document() != document.document())
                .map(TerminalEditorApp.EditorTab::tabSession).toList(), -1,
                ((dev.tuink.storage.jvm.FileBaseline) loaded.baseline()).target()) < 0,
            outcome -> {
                if (!current(recipient) || owner.formatDialog != draft) return;
                if (outcome.succeeded()) {
                    if (draft.purpose == DocumentFormatDialogView.Purpose.REOPEN)
                        host.externalNotices.clear(document.document().documentId());
                    owner.formatDialog = null;
                    setModal(recipient, UiModalState.none());
                    UiEffects.notice(notice(recipient), SaveWorkflow.Notice.success(outcome.message()), submittedNoticeRevision);
                } else {
                    MessageRouting.deliver(outcome.message(), !background(recipient) && modalState().isDocumentFormat(),
                        message -> draft.error = message,
                        message -> {
                            Path path = JvmDocumentStorage.pathOf(document.view().state().getCurrentResource());
                            notice().error("Document format" + (path == null ? "" : " (" + path + ")") + ": " + message);
                        });
                }
                eventLoop.invalidate();
            });
        eventLoop.invalidate();
        return true;
    }

    private void closeFormatDialog() {
        if (sessionContext.active() != null && formatWorkflow.affects(sessionContext.active().documentSession())) formatWorkflow.cancel();
        cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
        ui().formatDialog = null;
        formatPlacement = null;
        setModal(UiModalState.none());
        eventLoop.invalidate();
    }

    private void applyOpenFileResult(FilePickerOpenWorkflow.Result result) {
        applyOpenFileResult(currentRecipient(), result);
    }

    private void applyOpenFileResult(UiRecipient recipient, FilePickerOpenWorkflow.Result result) {
        applyOpenFileResult(recipient, result, -1);
    }

    private void applyOpenFileResult(UiRecipient recipient, FilePickerOpenWorkflow.Result result, long submittedNoticeRevision) {
        applyOpenFileResult(recipient, result, submittedNoticeRevision,
            new FileOpenContext(FileOpenContext.Origin.PICKER, inputIntentRevision));
    }

    private void applyOpenFileResult(UiRecipient recipient, FilePickerOpenWorkflow.Result result,
        long submittedNoticeRevision, FileOpenContext context) {
        if (!current(recipient)) return;
        if (context == null) context = new FileOpenContext(FileOpenContext.Origin.PICKER, inputIntentRevision);
        if (context.notes() != null && (!notes.current(context.notes()) || context.intentRevision() != inputIntentRevision
            || result.openedDocument() != null && !notesReadVersion(context.notes(), result.openedDocument().document().binding().version()))) {
            if (result.pendingOpen() != null) result.pendingOpen().cancel();
            if (result.openedDocument() != null && sessionContext.source(result.openedDocument().viewId()) == null) {
                result.openedDocument().document().io().stop();
                result.openedDocument().document().detachView(result.openedDocument().viewId());
            }
            if (notes.current(context.notes())) { notes.refresh(); notice().warning("The note changed since selection; refresh and select it again"); }
            return;
        }
        final FileOpenContext openContext = context;
        TabUiState owner = recipient.state();
        boolean publishToOpenedView = !background(recipient) && windowModal.isNone()
            && context.intentRevision() == inputIntentRevision;
        if (result.pendingOpen() != null) {
            if (documentIo.busy()) {
                result.pendingOpen().cancel();
                notice(recipient).info("A file operation is already in progress"); return;
            }
            startPickerOpen(recipient, result.pendingOpen(), openContext);
            return;
        }
        boolean newerPickerActive = owner.openFileMode && context.intentRevision() != inputIntentRevision;
        UiModalState modal = modalState(recipient);
        boolean documentPromptActive = !modal.isNone() || newerPickerActive;
        boolean restorePicker = result.openFileMode() && !context.fromExplorer();
        boolean newerControlFocused = context.intentRevision() != inputIntentRevision && !background(recipient)
            && (topMenu.isOpen() || activeSurface().focus() != ActiveSurface.Focus.CONTENT);
        if ((documentPromptActive || newerControlFocused) && (restorePicker || result.pendingExplicitOpenPath() != null)) {
            owner.deferredOpenResult = result;
            owner.deferredOpenContext = context;
            if (result.noticeKind() == FilePickerOpenWorkflow.NoticeKind.ERROR) {
                if (owner.announcedOpenResult != result) notice(recipient).error(result.message());
                owner.announcedOpenResult = result;
            }
            else UiEffects.information(notice(recipient), "Finish the current dialog to choose the file encoding", submittedNoticeRevision);
            return;
        }
        if (result.navigateDirectory() != null) {
            openFileTree(recipient).setRoot(result.navigateDirectory());
            owner.openFileFocusState.focus(OpenFileInputRouter.Focus.LIST);
            owner.pickerNotice = null;
        }
        ViewId openedView = null;
        if (result.openedDocument() != null) {
            TuiDocumentSession document = result.openedDocument();
            host.documentPaths.opened(document.document().documentId(), context.fromExplorer());
            RenderPlanBuilder builder = document.newRenderPlanBuilder(
                host.resolveHighlighter(JvmDocumentStorage.pathOf(document.view().state().getCurrentResource()),
                    sourceSyntax()));
            if (sessionContext.source(document.viewId()) == null)
                sessionContext.addAll(List.of(new TerminalEditorApp.EditorTab(document, builder)));
            else sessionContext.replaceRenderPlanBuilder(document.viewId(), builder);
            if (!documentPromptActive && publishToOpenedView) {
                openedView = document.viewId();
                activateTab(sessionContext.indexOf(openedView));
            }
        } else if (result.activateViewId() != null && !documentPromptActive && publishToOpenedView) {
            openedView = result.activateViewId();
            activateTab(sessionContext.indexOf(openedView));
        }
        if (!newerPickerActive) owner.openFileMode = restorePicker;
        if (result.pendingExplicitOpenPath() != null) {
            owner.encodingOpenContext = context;
            setModal(recipient, UiModalState.openUtf16Confirm(result.pendingExplicitOpenPath()));
        }
        if (!owner.openFileMode) owner.pickerNotice = null;
        switch (result.noticeKind()) {
            case UNCHANGED -> { }
            case SUCCESS -> {
                if (documentPromptActive && result.activateTabIndex() >= 0)
                    UiEffects.information(notice(recipient), "File is already open in tab " + (result.activateTabIndex() + 1), submittedNoticeRevision);
                else UiEffects.notice(notice(recipient), SaveWorkflow.Notice.success(result.message()), submittedNoticeRevision);
            }
            case WARNING -> {
                if (owner.openFileMode) owner.pickerNotice = result.notice();
                else if (!UiEffects.preserveNotice(notice(recipient), submittedNoticeRevision)) notice(recipient).warning(result.message());
            }
            case ERROR -> {
                if (owner.openFileMode) owner.pickerNotice = result.notice();
                else if (owner.announcedOpenResult != result) notice(recipient).error(result.message());
                owner.announcedOpenResult = null;
            }
        }
        // Foreground Open intentionally hands its success to the opened ViewId.
        if (result.noticeKind() == FilePickerOpenWorkflow.NoticeKind.SUCCESS && openedView != null
            && !Objects.equals(openedView, recipient.viewId())) {
            var opened = sessionContext.source(openedView);
            if (opened != null) {
                var destination = notice(UiRecipient.presentation(opened, UiRecipient.Flow.LOCAL));
                if (!destination.requiresAttention()) destination.success(result.message());
            }
        }
        if (result.openedDocument() != null && context.notes() == null && context.search() == null) {
            var newlyOpened = sessionContext.source(result.openedDocument().viewId());
            applyMarkdownOpenPolicy(newlyOpened, !documentPromptActive && publishToOpenedView);
        }
        if (context.origin() == FileOpenContext.Origin.REFERENCE && pendingLanguageAnchor != null
            && pendingLanguageAnchor.intent() == context.intentRevision() && openedView != null) {
            var opened = sessionContext.source(openedView);
            Path actual = opened == null ? currentPresentationPath() : JvmDocumentStorage.pathOf(opened.state().getCurrentResource());
            if (actual != null) pendingLanguageAnchor = new LanguageAnchor(actual, pendingLanguageAnchor.anchor(), pendingLanguageAnchor.intent());
        }
        if (context.fromExplorer() && openedView != null) {
            focusDocument();
            var original = sessionContext.presentation(recipient.presentationId());
            var opened = sessionContext.source(openedView);
            if (publishToOpenedView && original instanceof DeletedGitFileTab deleted && deleted.restored && opened != null
                && deleted.captionPath().equals(JvmDocumentStorage.boundPhysicalPath(opened.documentSession().document().binding()))) {
                cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                sessionContext.removePresentation(deleted.presentationId()); deleted.close();
            }
        }
        var pendingVersion=pendingVersionUse;
        if(pendingVersion!=null&&pendingVersion.intent()==context.intentRevision()) {
            pendingVersionUse=null;
            var opened=openedView==null?null:sessionContext.source(openedView);
            if(opened!=null&&context.intentRevision()==inputIntentRevision
                    &&pendingVersion.path().equals(JvmDocumentStorage.boundPhysicalPath(opened.documentSession().document().binding())))
                applyFileVersion(opened.documentSession().document(),pendingVersion.content());
        }
        if (context.search() != null && openedView != null && context.intentRevision() == inputIntentRevision)
            navigateProjectSearchResult(openedView, context.search());
        if (context.notes() != null && openedView != null && context.intentRevision() == inputIntentRevision) {
            var opened = sessionContext.source(openedView);
            if (opened != null && notes.opened(context.notes(), opened.documentSession())
                && result.openedDocument() != null && context.notes().applyOpeningPreferences())
                applyMarkdownOpenPolicy(opened, !documentPromptActive && publishToOpenedView);
        }
    }

    /** Queued/opaque reads keep the old view usable; an actual preview gets its own owner. */
    private void startPickerOpen(UiRecipient origin, FilePickerOpenWorkflow.OpenRequest selected, FileOpenContext context) {
        origin.state().deferredOpenResult = null;
        origin.state().announcedOpenResult = null;
        origin.state().deferredOpenContext = null;
        origin.state().encodingOpenContext = null;
        origin.state().openFileMode = false;
        var request = new FilePickerOpenWorkflow.OpenRequest(selected.path(), selected.mode(),
            new dev.tuink.editor.session.document.PreparedDocumentOpen(selected.operation().resource(), selected.mode(),
                selected.operation().allowMissing(), uiSessionState.resourceModeSetting,
                (long) uiSessionState.logAutoThresholdMiBSetting * 1024 * 1024), selected.location());
        pendingOpen = request;
        origin.state().pendingOpen = request;
        openingUi = new OpeningUi(request, origin, null);
        notice(origin).info(UiSymbols.label("Opening document…"));
        long noticeRevision = notice(origin).revision();
        documentIo.submit(request::inspect, completion -> finishOpeningWhenSafe(request, () -> {
            if (context.notes() != null && (!notes.current(context.notes()) || context.intentRevision() != inputIntentRevision)) {
                if (pendingOpen == request) cancelPendingOpen(); else request.cancel();
                afterDocumentIo(); return;
            }
            if (context.notes() != null && completion.succeeded() && completion.value().document() != null
                && !notesReadVersion(context.notes(), completion.value().document().baseline())) {
                if (pendingOpen == request) cancelPendingOpen(); else request.cancel();
                notes.refresh(); notice().warning("The note changed since selection; refresh and select it again");
                afterDocumentIo(); return;
            }
            adoptOpeningLog(request);
            OpeningPreviewView.Anchor anchor = openingAnchor(request);
            var opening = openingUi != null && openingUi.request == request ? openingUi : null;
            UiRecipient recipient = opening == null ? origin : opening.recipient;
            ViewId createdView = opening == null ? null : opening.createdView;
            var openingOwner = opening == null || recipient.viewId() == null ? null : sessionContext.source(recipient.viewId());
            // A sampled preview does not prove that its owner was allocated for this open.
            // In particular, a reconciled sample can arrive before the worker's final receipt.
            boolean reusableOwner = openingOwner != null && (opening.createdView != null || recipient.state().log != null
                || openingOwner.state().getCurrentResource() == null && !openingOwner.state().isDirty()
                    && openingOwner.tabSession().model().lineCount() == 1 && openingOwner.tabSession().model().getLine(0).isEmpty());
            var destination = reusableOwner ? openingOwner : null;
            boolean currentAttempt = pendingOpen == request && recipient.state().pendingOpen == request;
            if (currentAttempt) { pendingOpen = null; recipient.state().pendingOpen = null; openingUi = null; }
            if (!disposed && currentAttempt && current(recipient)) {
                if (!completion.succeeded() && recipient.state().log != null) {
                    request.cancel();
                    recipient.state().log.preparationFailed(completion.failure().getMessage());
                    if (opening != null) opening.partial.close();
                    afterDocumentIo(); return;
                }
                var completed = FilePickerOpenWorkflow.completeInspected(request, completion.value(), completion.failure(),
                    host.toTabSessions(tabs), viewIndex(recipient), () -> destination == null
                        ? TuiDocumentSession.create(host.clipboard) : destination.documentSession());
                UiRecipient receiver = recipient;
                if (completed.openedDocument() == null && recipient.state().log != null) {
                    recipient.state().log.close();
                    recipient.state().log = null;
                    recipient.state().logNotification = null;
                }
                if (completed.openedDocument() == null && createdView != null && sessionContext.source(createdView) != null) {
                    host.closeTab(sessionContext, createdView, saveAsSuggestions);
                    receiver = current(origin) ? origin : currentRecipient();
                }
                applyOpenFileResult(receiver, completed, noticeRevision, context);
                if (completed.openedDocument() != null) {
                    var opened = sessionContext.source(completed.openedDocument().viewId());
                    if (opened != null && opened.uiState().log != null)
                        opened.uiState().log.preparedBase(completion.value().document(), request.operation().logBaseGeneration(),
                            request.operation().logBaseBytes(), request.operation().readyRange());
                    else {
                        restoreOpeningAnchor(opened, anchor);
                        if (opening != null) admitPartialSearch(opened, opening.partial, request.operation().readyRange());
                    }
                }
            } else {
                request.cancel();
                disposeAbandonedLog(request.operation());
            }
            if (opening != null && !opening.partial.admitted()) opening.partial.close();
            afterDocumentIo();
        }));
        eventLoop.invalidate();
    }

    private void completeOpenEncodingChoice(ConfirmChoice choice) {
        Path target = modalState().pendingOpenPath();
        FileOpenContext previous = ui().encodingOpenContext;
        ui().encodingOpenContext = null;
        setModal(UiModalState.none());
        FileOpenContext.Origin origin = previous == null ? FileOpenContext.Origin.PICKER : previous.origin();
        if (choice == ConfirmChoice.SAVE) {
            applyOpenFileResult(currentRecipient(), FilePickerOpenWorkflow.openAsUtf16(target,
                host.toTabSessions(tabs), sessionContext.activeTabIndex(),
                () -> TuiDocumentSession.create(host.clipboard)), -1, previous == null ? new FileOpenContext(origin, inputIntentRevision)
                    : new FileOpenContext(origin, inputIntentRevision, previous.search(), previous.notes()));
        } else {
            ui().openFileMode = origin == FileOpenContext.Origin.PICKER;
        }
    }

    private TuiDocumentSession activeDocument() {
        return tabs.get(activeEditingIndex()).documentSession();
    }

    private ViewId activeEditingView() {
        WindowTab selected = sessionContext.activePresentation();
        return selected instanceof TerminalEditorApp.EditorTab source ? source.documentSession().viewId()
            : selected instanceof PreviewTab preview && preview.source() instanceof PreviewTab.LiveSource live ? live.viewId() : null;
    }

    private int activeEditingIndex() {
        ViewId view = activeEditingView();
        return view == null ? -1 : sessionContext.indexOf(view);
    }

    private SaveWorkflow.Context saveContext() { return saveContext(currentRecipient()); }

    private SaveWorkflow.Context saveContext(UiRecipient recipient) {
        java.util.Map<ViewId, Integer> displayNumbers = new java.util.HashMap<>();
        for (int index = 0; index < sessionContext.presentations().size(); index++) {
            WindowTab presentation = sessionContext.presentations().get(index);
            if (presentation instanceof TerminalEditorApp.EditorTab source)
                displayNumbers.put(source.documentSession().viewId(), index + 1);
            else if (presentation instanceof PreviewTab preview && preview.replacesSource())
                displayNumbers.put(((PreviewTab.LiveSource) preview.source()).viewId(), index + 1);
        }
        return new SaveWorkflow.Context(tabs.stream().map(TerminalEditorApp.EditorTab::documentSession).toList(),
            viewIndex(recipient), saveAsSuggestions, recipient.state().overwriteApproval, displayNumbers).withPrepareSave(notesSave);
    }

    private boolean applyFilenameEffect(SaveFlowController.TextInputEffect effect) {
        return applyFilenameEffect(currentRecipient(), effect);
    }

    private boolean applyFilenameEffect(UiRecipient recipient, SaveFlowController.TextInputEffect effect) {
        if (!current(recipient)) return false;
        if (UiEffects.filename(recipient.state(), effect)) return true;
        setModal(recipient, UiModalState.none());
        if (!background(recipient)) saveAsBarPlacement = null;
        if (recipient.flow() == UiRecipient.Flow.WINDOW) closeState = ApplicationCloseWorkflow.cancel(closeState);
        recipient.state().saveAsFocusManager.deactivate(TerminalEditorApp.SAVE_AS_SCOPE_ID);
        notice(recipient).error("Not enough memory to open Save As; the filename was not changed");
        return false;
    }

    private void applySaveResult(SaveWorkflow.Result result) { applySaveResult(currentRecipient(), result, null); }

    private void applySaveResult(UiRecipient origin, SaveWorkflow.Result result, DocumentId savedDocumentId) {
        ViewId view = result.modalState().targetViewId();
        if (view == null && result.pendingSave() != null) view = result.pendingSave().session().viewId();
        if (view == null && result.activateTabIndex() >= 0 && result.activateTabIndex() < tabs.size())
            view = tabs.get(result.activateTabIndex()).documentSession().viewId();
        boolean global = origin.flow() == UiRecipient.Flow.WINDOW || globalModal(modalState(origin))
            || result.modalState().saveContinuation() == SaveContinuation.QUIT
            || result.pendingSave() != null && isGlobalSave(result.pendingSave());
        UiRecipient recipient;
        boolean dismissWindow = globalModal(modalState(origin)) && result.modalState().isNone()
            && result.activateTabIndex() < 0 && result.closeTabIndex() < 0 && result.pendingSave() == null
            && result.filename().kind() == SaveFlowController.TextInputEffectKind.NONE;
        if (dismissWindow) recipient = UiRecipient.window(globalUi, origin.viewId());
        else if (view == null) recipient = origin;
        else if (global) recipient = saveRecipient(view, UiRecipient.Flow.WINDOW);
        else if (view.equals(origin.viewId()) && origin.scope() == UiRecipient.Scope.PRESENTATION) recipient = origin;
        else recipient = saveRecipient(view, UiRecipient.Flow.LOCAL);
        if (!current(recipient)) {
            if (result.pendingSave() != null) result.pendingSave().session().document().io().cancel(result.pendingSave().operation());
            return;
        }
        applySaveResultOnOwner(recipient, result, savedDocumentId, -1, false);
    }

    private void applySaveResultOnOwner(UiRecipient recipient, SaveWorkflow.Result result, DocumentId savedDocumentId,
        long submittedNoticeRevision, boolean preserveFilename) {
        if (result.refreshSavedHighlighter() && (savedDocumentId != null || viewIndex(recipient) >= 0))
            refreshSavedHighlighter(savedDocumentId == null
                ? tabs.get(viewIndex(recipient)).documentSession().document().documentId() : savedDocumentId);
        WindowTab owner = recipient.presentationId() == null ? null : sessionContext.presentation(recipient.presentationId());
        if (result.activateTabIndex() >= 0 && result.activateTabIndex() < tabs.size() && !background(recipient)
            && (recipient.flow() == UiRecipient.Flow.WINDOW || !(owner instanceof PreviewTab))) {
            var target = tabs.get(result.activateTabIndex());
            if (target.uiState().replacingPreview != null)
                activatePresentation(sessionContext.presentationIndex(target.documentSession().viewId()));
            else activateTab(result.activateTabIndex());
        }
        if (result.closeTabIndex() >= 0) {
            ViewId closing = tabs.get(result.closeTabIndex()).documentSession().viewId();
            boolean closingActive = closing.equals(activeEditingView());
            if (closingActive) { cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED); cancelDocumentPointerInteraction(); }
            host.closeTab(sessionContext, closing, saveAsSuggestions);
            if (closingActive) {
                searchBarPlacement = null; saveAsBarPlacement = null; confirmBarPlacement = null;
                openFileDialogPlacement = null; openFileTreePlacement = null; helpOverlayPlacement = null;
            }
        }
        if (!current(recipient)) return;
        if (!preserveFilename && !applyFilenameEffect(recipient, result.filename())) return;
        UiRecipient noticeOwner = recipient.flow() == UiRecipient.Flow.WINDOW && globalModal(result.modalState())
            ? UiRecipient.window(globalUi, recipient.viewId()) : recipient;
        applySaveNotice(noticeOwner, result.notice(), submittedNoticeRevision);
        if (recipient.flow() == UiRecipient.Flow.WINDOW || result.modalState().isQuitConfirm()
            || result.pendingSave() != null && isGlobalSave(result.pendingSave())) {
            boolean continuesQuit = result.modalState().saveContinuation() == SaveContinuation.QUIT
                || result.pendingSave() != null && isGlobalSave(result.pendingSave());
            var progress = !result.running() ? ApplicationCloseWorkflow.SaveProgress.FINISHED
                : result.modalState().isQuitConfirm() ? ApplicationCloseWorkflow.SaveProgress.CONFIRM
                : continuesQuit ? ApplicationCloseWorkflow.SaveProgress.CONTINUE
                : ApplicationCloseWorkflow.SaveProgress.CANCELLED;
            closeState = ApplicationCloseWorkflow.saveProgress(closeState, recipient, progress);
        }
        if (submittedNoticeRevision < 0 || !UiEffects.preserveModal(modalState(recipient), result.modalState(), preserveFilename))
            setModal(recipient, result.modalState().bindTo(recipient.viewId()));
        recipient.state().overwriteApproval = result.overwriteApproval();
        if (result.focusFilename()) UiEffects.focusFilename(recipient.state());
        if (result.pendingSave() != null && !disposed)
            startSave(recipient, result.pendingSave(), submittedNoticeRevision);
    }

    private PreviewTab livePreviewOf(DocumentId documentId) {
        for (WindowTab tab : sessionContext.presentations()) {
            if (tab instanceof PreviewTab preview && preview.source() instanceof PreviewTab.LiveSource live
                && live.documentId().equals(documentId)) return preview;
        }
        return null;
    }

    private void refreshLivePreviewBinding(SaveWorkflow.SaveRequest request) {
        PreviewTab preview = livePreviewOf(request.session().document().documentId());
        if (preview == null) return;
        PreviewTab next = preview.saved();
        sessionContext.updatePreview(next);
        var saved = request.session().document().freezeSource();
        next.uiState().preview.updateBinding(saved.binding(), saved.reopenMode(), next.generation());
    }

    private void refreshSavedHighlighter(DocumentId savedDocumentId) {
        refreshHighlighters(tab -> tab.documentSession().document().documentId().equals(savedDocumentId));
    }

    private void refreshMarkdownHighlighters() {
        refreshHighlighters(tab -> MarkdownOpenPolicy.isMarkdown(JvmDocumentStorage.pathOf(tab.state().getCurrentResource())));
    }

    private void refreshHighlighters(java.util.function.Predicate<TerminalEditorApp.EditorTab> selected) {
        for (int index = 0; index < tabs.size(); index++) {
            TerminalEditorApp.EditorTab tab = tabs.get(index);
            if (selected.test(tab)) {
                var resource = tab.state().getCurrentResource();
                var module = dev.tuink.language.LanguageModules.detect(resource == null ? null : resource.nameHint(), tab.tabSession().model().lineText(0));
                RenderPlanBuilder builder = tab.documentSession().newRenderPlanBuilder(
                    new dev.tuink.render.SemanticHighlighterAdapter(module.highlighter(sourceSyntax().codeLanguages())));
                sessionContext.update(tab.withRenderPlanBuilder(builder));
                if (sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab
                    && index == sessionContext.activeTabIndex()) renderPlanBuilder = builder;
            }
        }
    }

    /** Resolve retained dialog identities before painting or consuming their next input. */
    private void synchronizeModalTarget() {
        ViewId currentView = activeEditingView();
        if (currentView != null) setModal(modalState().bindTo(currentView));
        ViewId target = modalState().targetViewId();
        if (target == null) return;
        int index = sessionContext.indexOf(target);
        if (index < 0) {
            if (ui().overwriteApproval != null && target.equals(ui().overwriteApproval.request().session().viewId())) {
                ui().overwriteApproval.request().session().document().io().cancel(ui().overwriteApproval.inspection());
                ui().overwriteApproval = null;
            }
            setModal(UiModalState.none());
            notice().info("The document view for this dialog was closed");
        } else if (modalState().isCloseTabConfirm()
                || modalState().saveContinuation() == SaveContinuation.CLOSE_TAB) {
            setModal(modalState().withCloseTabIndex(index));
        }
    }

    private void startSave(SaveWorkflow.SaveRequest request) { startSave(currentRecipient(), request); }

    private void startSave(UiRecipient origin, SaveWorkflow.SaveRequest unsubmitted) {
        startSave(origin, unsubmitted, -1);
    }

    private void startSave(UiRecipient origin, SaveWorkflow.SaveRequest unsubmitted, long originalNoticeRevision) {
        if (disposed) { unsubmitted.session().document().io().stop(); return; }
        var subject = unsubmitted.session().document();
        var bound = subject.binding().resource();
        if (!unsubmitted.externalOverwrite() && !unsubmitted.inspecting() && host.externalNotices.visible(subject.documentId())
            && bound != null && (unsubmitted.purpose() != SaveWorkflow.SavePurpose.SAVE_AS
                || bound.id().equals(unsubmitted.operation().resource().id()))) {
            subject.io().cancel(unsubmitted.operation());
            try { unsubmitted = unsubmitted.inspectExternalOverwrite(); }
            catch (IOException failure) { notice(origin).error(failure.getMessage()); return; }
        }
        boolean global = origin.flow() == UiRecipient.Flow.WINDOW || isGlobalSave(unsubmitted);
        UiRecipient recipient = !global && origin.scope() == UiRecipient.Scope.PRESENTATION
            && Objects.equals(origin.viewId(), unsubmitted.session().viewId()) ? origin
            : saveRecipient(unsubmitted.session().viewId(), global ? UiRecipient.Flow.WINDOW : UiRecipient.Flow.LOCAL);
        if (!current(recipient)) { unsubmitted.session().document().io().cancel(unsubmitted.operation()); return; }
        SaveWorkflow.SaveRequest request = unsubmitted.submission() == null
            ? unsubmitted.submitted(recipient.state().saveAsInput.text(), recipient.state().filenameRevision) : unsubmitted;
        if (documentIo.busy()) {
            request.session().document().io().cancel(request.operation());
            notice(recipient).info("A file operation is already in progress; retry saving after it finishes");
            setModal(recipient, request.origin()); return;
        }
        pendingSave = request;
        var notice = notice(recipient);
        String progress = SaveProgressPresentation.message(request.operation().progress(), saveEscapeAvailable(recipient));
        if (originalNoticeRevision < 0) notice.info(progress);
        else UiEffects.information(notice, progress, originalNoticeRevision);
        String metadataWarning = notesSave.warning(request.session().document().documentId());
        boolean metadataWarningShown = metadataWarning != null && (originalNoticeRevision < 0 || !UiEffects.preserveNotice(notice, originalNoticeRevision));
        if (metadataWarningShown)
            notice.warning(progress + UiSymbols.label(" · ") + metadataWarning);
        var autoStage = request.purpose() == SaveWorkflow.SavePurpose.CURRENT && !request.inspecting()
            && request.origin().saveContinuation() == SaveContinuation.NONE ? gitAutoStage(subject) : null;
        SaveUiAttempt attempt = new SaveUiAttempt(request, recipient,
            originalNoticeRevision < 0 || metadataWarningShown ? notice.revision() : originalNoticeRevision, autoStage);
        pendingSaveUi = attempt;
        documentIo.submitSave(() -> GitAutoStage.perform(autoStage, request::perform), completion -> {
            boolean currentAttempt = pendingSave == request && pendingSaveUi == attempt;
            if (currentAttempt) { pendingSave = null; pendingSaveUi = null; }
            // Domain receipts are processed even when their UI address retired.
            var work = completion.value();
            var transition = request.accept(work == null ? null : work.completion(), completion.failure());
            if (transition instanceof DocumentIoCoordinator.Saved saved) {
                refreshExplorerAfterSave(saved);
                if (work.stage() instanceof dev.tuink.project.git.RepositoryStage.AutoStaged) repository.refreshAfterWrite();
            }
            else {
                if (!(transition instanceof DocumentIoCoordinator.Approval) && pendingGitSave != null && pendingGitSave.document().equals(request.session().document().documentId())) pendingGitSave = null;
                if (transition instanceof DocumentIoCoordinator.Failed) resourcePresence.schedule(request.session().document());
            }
            closeOperationCompleted(completion.operation(), transition instanceof DocumentIoCoordinator.Saved
                ? ApplicationCloseWorkflow.Outcome.SAVED : transition instanceof DocumentIoCoordinator.Ignored
                ? ApplicationCloseWorkflow.Outcome.CANCELLED : ApplicationCloseWorkflow.Outcome.FAILED);
            if (transition instanceof DocumentIoCoordinator.Ignored) {
                if (currentAttempt && !disposed && current(recipient)
                    && work != null && work.completion().cancelled()) notice(recipient).info("Save cancelled");
                afterDocumentIo(); return;
            }
            if (disposed) {
                if (current(recipient) && transition instanceof DocumentIoCoordinator.Failed failed)
                    notice(recipient).error(SaveTargetPolicy.saveErrorMessage(failed.failure()));
                return;
            }
            if (currentAttempt && current(recipient)) {
                boolean performed = completion.succeeded() && work.completion().succeeded();
                pagedText.executeInput(() -> completeSaveOnOwner(attempt, transition, performed, work), 128);
            } else {
                if (transition instanceof DocumentIoCoordinator.Approval approval) request.session().document().io().cancel(approval.confirmation());
                if (transition instanceof DocumentIoCoordinator.Saved) {
                    refreshLivePreviewBinding(request); refreshSavedHighlighter(request.session().document().documentId());
                    if (currentAttempt && isGlobalSave(request) && closeState.phase() == ApplicationCloseWorkflow.Phase.SAVING) {
                        UiRecipient window = UiRecipient.window(globalUi, null);
                        pagedText.executeInput(() -> applySaveResult(window, SaveWorkflow.quit(saveContext(window), ConfirmChoice.SAVE),
                            request.session().document().documentId()), 128);
                    }
                } else if (currentAttempt && isGlobalSave(request) && transition instanceof DocumentIoCoordinator.Failed failed) {
                    UiRecipient window = UiRecipient.window(globalUi, null);
                    applySaveResult(window, new SaveWorkflow.Result(true, UiModalState.quitConfirm(), -1, -1,
                        SaveFlowController.TextInputEffect.none(), SaveWorkflow.Notice.error(SaveTargetPolicy.saveErrorMessage(failed.failure())),
                        false, false), null);
                }
            }
            afterDocumentIo();
        });
    }

    private static boolean isGlobalSave(SaveWorkflow.SaveRequest request) {
        return request.purpose() == SaveWorkflow.SavePurpose.QUIT || request.origin().saveContinuation() == SaveContinuation.QUIT;
    }

    private void completeSaveOnOwner(SaveUiAttempt attempt, DocumentIoCoordinator.Transition transition, boolean performed,
                                     GitAutoStage.Save work) {
        if (!current(attempt.recipient())) return;
        SaveWorkflow.SaveRequest request = attempt.request();
        UiRecipient recipient = attempt.recipient();
        SaveWorkflow.Result result = SaveWorkflow.complete(saveContext(recipient), request, transition);
        boolean succeeded = performed && result.notice().kind() != SaveWorkflow.NoticeKind.ERROR;
        if (transition instanceof DocumentIoCoordinator.Saved saved) {
            PreviewTab previous = livePreviewOf(request.session().document().documentId());
            refreshLivePreviewBinding(request);
            if (previous != null && previous.presentationId().equals(recipient.presentationId()))
                recipient = recipient.afterAcceptedSaveRebind(livePreviewOf(request.session().document().documentId()), request.operation(), saved);
        }
        boolean standalone = request.purpose() == SaveWorkflow.SavePurpose.CURRENT
            || request.purpose() == SaveWorkflow.SavePurpose.SAVE_AS && request.origin().saveContinuation() == SaveContinuation.NONE;
        long filenameRevision = request.submission().filenameRevision();
        boolean sameFilename = recipient.state() == attempt.recipient().state()
            && recipient.state().filenameRevision == filenameRevision
            && recipient.state().saveAsInput.text().equals(request.submission().filename());
        if (request.inspecting() && succeeded && result.pendingSave() != null && standalone) {
            startSave(recipient, result.pendingSave(), attempt.noticeRevision());
        } else if (!request.inspecting() && succeeded && standalone) {
            if (result.refreshSavedHighlighter()) refreshSavedHighlighter(request.session().document().documentId());
            if (sameFilename) applyFilenameEffect(recipient, result.filename());
            applySaveNotice(recipient, work.notice(result.notice()), attempt.noticeRevision());
        } else {
            // Continuations may address another document. Resolve that stable
            // target explicitly; the completed owner's edited fields remain its own.
            ViewId nextView = result.modalState().targetViewId();
            if (nextView == null && result.pendingSave() != null) nextView = result.pendingSave().session().viewId();
            if (nextView == null && result.activateTabIndex() >= 0 && result.activateTabIndex() < tabs.size())
                nextView = tabs.get(result.activateTabIndex()).documentSession().viewId();
            UiRecipient next = nextView == null || Objects.equals(nextView, recipient.viewId()) ? recipient
                : saveRecipient(nextView, recipient.flow());
            if (!current(next)) {
                if (result.pendingSave() != null) result.pendingSave().session().document().io().cancel(result.pendingSave().operation());
                return;
            }
            boolean sameOwner = next.state() == recipient.state();
            applySaveResultOnOwner(next, result, request.session().document().documentId(), sameOwner ? attempt.noticeRevision() : -1,
                sameOwner && !sameFilename);
        }
        String metadataWarning = notesSave.warning(request.session().document().documentId());
        if (transition instanceof DocumentIoCoordinator.Saved && metadataWarning != null && current(recipient)
            && !notice(recipient).isError() && !UiEffects.preserveNotice(notice(recipient), attempt.noticeRevision()))
            notice(recipient).warning(work.notice(SaveWorkflow.Notice.success("Saved")).message() + UiSymbols.label(" · ") + metadataWarning);
    }

    private void applySaveNotice(UiRecipient recipient, SaveWorkflow.Notice effect, long submittedRevision) {
        if (current(recipient)) UiEffects.notice(notice(recipient), effect, submittedRevision);
    }

    private boolean rejectSavingDocumentEdit() {
        if (formatWorkflow.affects(activeDocument())) {
            notice().info("A format operation is in progress; cancel it to resume editing");
            return true;
        }
        if (!activeDocument().document().io().busy()) {
            return false;
        }
        notice().info("Saving this document; editing will resume when the write finishes");
        return true;
    }

    /** Revoke publication rights before dropping a preparation worker's late reply. */
    private DocumentIoCoordinator.CancelResult cancelPendingSave(ViewId owner) {
        if (pendingGitSave != null && (owner == null || sourceView(pendingGitSave.document()) == null
            || sourceView(pendingGitSave.document()).documentSession().viewId().equals(owner))) pendingGitSave = null;
        SaveWorkflow.SaveRequest request = pendingSave;
        if (request == null || owner != null && !owner.equals(request.session().viewId())) {
            return DocumentIoCoordinator.CancelResult.IDLE;
        }
        SaveUiAttempt attempt = pendingSaveUi;
        DocumentIoCoordinator.CancelResult result = request.session().document().io().cancel(request.operation());
        if (result == DocumentIoCoordinator.CancelResult.CANCELLED) {
            documentIo.cancelSave();
            pendingSave = null;
            if (pendingSaveUi == attempt) pendingSaveUi = null;
            if (closeState.phase() != ApplicationCloseWorkflow.Phase.CANCELLING)
                closeState = ApplicationCloseWorkflow.cancel(closeState);
            reportSaveStatus(attempt, () -> "Save cancelled", false);
        } else if (result == DocumentIoCoordinator.CancelResult.DRAINING_WRITE) {
            reportSaveStatus(attempt, () -> UiSymbols.label("Finishing save…"), false);
        }
        return result;
    }

    private void updateSaveProgress() {
        SaveUiAttempt attempt = pendingSaveUi;
        if (attempt == null || pendingSave != attempt.request() || disposed) return;
        SaveWorkflow.SaveRequest request = attempt.request();
        if (isGlobalSave(request) && request.operation().publishing())
            applyCloseDecision(ApplicationCloseWorkflow.publishing(closeState, documentIo.pendingOperation(), System.nanoTime()));
        reportSaveStatus(attempt,
            () -> SaveProgressPresentation.message(request.operation().progress(), saveEscapeAvailable(attempt.recipient())), true);
    }

    private boolean saveEscapeAvailable(UiRecipient recipient) {
        return !recipient.state().searchMode && !recipient.state().openFileMode && modalState(recipient).isNone()
            && (background(recipient) || !topMenu.isOpen());
    }

    private void reportSaveStatus(SaveUiAttempt attempt, Supplier<String> text, boolean preserveAlerts) {
        if (attempt == null || !current(attempt.recipient())) return;
        var notice = notice(attempt.recipient());
        if (preserveAlerts && notice.requiresAttention() || UiEffects.preserveNotice(notice, attempt.noticeRevision())) return;
        String message = text.get();
        boolean changed = !message.equals(notice.message);
        if (changed) { notice.info(message); eventLoop.invalidate(); }
    }

    private void afterDocumentIo() { eventLoop.invalidate(); }

    private void disposeAbandonedLog(dev.tuink.editor.session.document.PreparedDocumentOpen prepared) {
        if (prepared.hasUnclaimedLogOpening())
            documentIo.dispose(prepared, dev.tuink.editor.session.document.PreparedDocumentOpen::disposeLogOpening);
    }

    private void cancelPendingOpen() {
        FilePickerOpenWorkflow.OpenRequest request = pendingOpen;
        if (request == null) return;
        request.cancel();
        documentIo.cancelRead();
        disposeAbandonedLog(request.operation());
        pendingOpen = null;
        OpeningUi cancelledOpening = openingUi;
        closeOpeningUi();
        if (cancelledOpening != null && cancelledOpening.recipient.state().log != null) {
            cancelledOpening.recipient.state().log.close();
            cancelledOpening.recipient.state().log = null;
            cancelledOpening.recipient.state().logNotification = null;
        }
        if (initialOpenRequest == request) {
            initialOpenRequest = null; initialOpenView = null; initialOpenProgress = null;
        }
        for (TabUiState owner : knownUiStates) {
            if (owner.pendingOpen == request) owner.pendingOpen = null;
        }
        for (TerminalEditorApp.EditorTab tab : tabs) {
            if (tab.uiState().pendingOpen == request) tab.uiState().pendingOpen = null;
        }
        if (cancelledOpening != null && cancelledOpening.createdView != null
            && sessionContext.source(cancelledOpening.createdView) != null)
            host.closeTab(sessionContext, cancelledOpening.createdView, saveAsSuggestions);
    }

    /** Cancel preparation and bound publication waiting before final recovery capture. */
    void closeDocumentIo() {
        if (disposed) return;
        closingFileOperations = true;
        pagedText.close();
        searchNavigation.dispose(searchNavigator::clear);
        searchNavigation.close();
        if (partialClipboardOperation != null) partialClipboardOperation.requestCancellation();
        partialClipboard.close(0);
        gutterPreparation.close();
        if (documentIo.pendingOperation() != null && documentIo.pendingOperation().kind() == DocumentIoController.Kind.MUTATION)
            documentIo.close();
        explorerFiles.close();
        syncFrozenRecovery();
        resourcePresence.close();
        projectSearch.close();
        gitOperation.close();
        gitGutter.close();
        gitBlameReads.close(0);
        gitAdvanced.close();gitLocalTools.close();gitRecovery.close();gitRewrite.close();gitStash.close();gitMerge.close();gitNetwork.close();gitWorkflow.close(); gitSavePreparation.close(0); pendingGitSave = null;
        gitWrites.close(java.util.concurrent.TimeUnit.SECONDS.toNanos(15));
        repository.close();
        fileHistoryRepository.close();
        gitSelection.close();
        historyComparisons.close();
        notes.close();
        searchWorker.close();
        externalChanges.close();
        externalFiles.close();
        disposed = true;
        pendingFolderInspection = null;
        uiSessionState.project.close();
        uiSessionState.sidebar.close();
        systemClipboard.close();
        cancelPreviewReopen();
        markdownPreview.close();
        host.closeFileAccess();
        snapshotSaves.close();
        cancelRecoveryDiscovery();
        cancelRecoveryRestore();
        formatWorkflow.cancel();
        for (TabUiState owner : knownUiStates) owner.close();
        for (WindowTab tab : sessionContext.presentations()) {
            if (tab instanceof PreviewTab preview) preview.close();
            else if (tab instanceof GitTextTab git) git.close();
            else tab.uiState().close();
        }
        globalUi.close();
        cancelPendingOpen();
        SaveWorkflow.SaveRequest stoppingSave = pendingSave;
        DocumentIoCoordinator.CancelResult stoppedSave = stoppingSave == null
            ? DocumentIoCoordinator.CancelResult.IDLE : stoppingSave.session().document().io().stop();
        for (TerminalEditorApp.EditorTab tab : tabs) tab.documentSession().document().io().stop();
        if (stoppingSave != null && stoppedSave == DocumentIoCoordinator.CancelResult.CANCELLED) {
            documentIo.cancelSave();
            pendingSave = null;
            pendingSaveUi = null;
        }
        documentIo.close();
    }

    private void syncFrozenRecovery() {
        recoveryAutosave.syncFrozen(sessionContext.presentations().stream()
            .filter(tab -> tab instanceof PreviewTab preview && preview.source() instanceof PreviewTab.ClosedSnapshot)
            .map(tab -> ((PreviewTab.ClosedSnapshot) ((PreviewTab) tab).source()).subject()).toList());
    }

    private void handlePreviewSaveCommand(PreviewTab preview, TuinkCommand command) {
        ConfirmChoice choice = confirmationChoice(command);
        if (modalState().isOpenUtf16Confirm()) {
            completeOpenEncodingChoice(choice);
            return;
        }
        if (preview.source() instanceof PreviewTab.ClosedSnapshot) {
            if (snapshotCloses.containsKey(preview.presentationId())
                && (command == TuinkCommand.UI_ESCAPE || command == TuinkCommand.APP_QUIT
                    || choice == ConfirmChoice.CANCEL)) cancelSnapshotClose(preview.presentationId());
            if (choice != null) snapshotSaves.confirm(preview, choice);
            else if (command != null) snapshotSaves.input(preview, command);
            return;
        }
        ViewId owner = ((PreviewTab.LiveSource) preview.source()).viewId();
        savePresentationOwners.put(owner, preview.presentationId());
        UiRecipient recipient = UiRecipient.presentation(preview, UiRecipient.Flow.LOCAL);
        UiModalState modal = modalState(recipient);
        if (modal.isSaveAs()) {
            if (command == TuinkCommand.UI_ESCAPE || command == TuinkCommand.APP_QUIT) cancelPendingSave(owner);
            applySaveResult(recipient, SaveWorkflow.saveAsInput(saveContext(recipient), command, modal,
                recipient.state().saveAsInput.text()), null);
        } else if (modal.isSaveOverwriteConfirm() && choice != null)
            applySaveResult(recipient, SaveWorkflow.overwrite(saveContext(recipient), modal, choice), null);
        else if (modal.isSaveUtf8Confirm() && choice != null)
            applySaveResult(recipient, SaveWorkflow.encodingChoice(modal, choice), null);
        else if (modal.isCloseTabConfirm() && choice != null)
            applySaveResult(recipient, SaveWorkflow.closeTab(saveContext(recipient), modal, choice), null);
    }

    private void rangeSearchShortcut(KeyStroke key, OpeningPreviewView view, PartialSearchController search, TextField query) {
        switch (key.key()) {
            case F5 -> search.refresh();
            case F6 -> search.togglePolicy();
            case F7 -> ui().searchUi = SearchController.toggleFocusedSearchOption(ui().searchUi, SearchFocus.CASE);
            case F8 -> {
                var modes = SearchOptions.MatchMode.values();
                ui().searchUi = SearchController.withMode(ui().searchUi, modes[(ui().searchUi.matchMode().ordinal() + 1) % modes.length]);
            }
            case F9 -> ui().searchUi = SearchController.toggleFocusedSearchOption(ui().searchUi, SearchFocus.WORD);
            default -> { }
        }
        view.enableSearchReveal(); search.update(view.searchAvailable(), query.text(), SearchController.toSearchOptions(ui().searchUi));
    }

    private boolean handleReadOnlyCommand(ReadOnlyView target, TuinkCommand command) {
        if (command == null) return true;
        if (openingChromeCommand(command) || target.log != null && (command == TuinkCommand.DOCUMENT_OPEN
            || command == TuinkCommand.DOCUMENT_OPEN_ENCODING || command == TuinkCommand.DOCUMENT_RECOVER_DRAFTS))
            return false;
        if (target.log != null && command == TuinkCommand.CURSOR_DOCUMENT_END) {
            target.log.history = false; target.searchOpen(false); target.search().cancel();
            target.log.view.resumeFollowing(); target.view().resumeFollowing(); target.log.refreshNow();
            return true;
        }
        if (command == TuinkCommand.SEARCH_OPEN) {
            target.searchOpen(true); target.pause(); target.query().selectAll(); return true;
        }
        if ((target.searchOpen() || target.log != null)
            && (command == TuinkCommand.SEARCH_CLOSE || command == TuinkCommand.UI_ESCAPE)) {
            target.view().finishSearch(); target.projection().cancel();
            target.searchOpen(false); target.search().cancel();
            if (target.log != null) {
                target.log.view.clearSelection(); target.view().clearSelection();
            } else {
                target.query().set("");
                if (target.partial.admitted()) {
                    restoreOpeningAnchor(sessionContext.active(), target.view().anchor());
                    ui().partialView = null; target.partial.close();
                }
            }
            return true;
        }
        if (target.searchOpen() && (command == TuinkCommand.EDIT_COPY || command == TuinkCommand.EDIT_CUT
            || command == TuinkCommand.EDIT_PASTE)) {
            if (FieldInputDispatcher.command(command, target.query(), host.clipboard, 4096)
                instanceof FieldInputDispatcher.Applied applied && applied.valueChanged()) {
                target.pause(); target.view().enableSearchReveal();
                target.search().update(target.view().searchAvailable(), target.query().text(),
                    SearchController.toSearchOptions(ui().searchUi));
            }
            return true;
        }
        if (handleRangeSearchCommand(command, target.view(), target.search(), target.query(), target.searchOpen()))
            return true;
        if (command == TuinkCommand.EDIT_COPY) {
            copyRangeSelection(target.view(), target.search()); return true;
        }
        if (target.view().navigate(command)) {
            if (command == TuinkCommand.EDIT_SELECT_ALL) target.pause();
            else target.navigated(command);
        }
        return true;
    }

    private boolean handleRangeSearchCommand(TuinkCommand command, OpeningPreviewView view,
        PartialSearchController search, TextField query, boolean open) {
        if (command == TuinkCommand.SEARCH_NEXT || command == TuinkCommand.SEARCH_PREVIOUS
            || open && command == TuinkCommand.EDIT_INSERT_NEWLINE) {
            view.enableSearchReveal(); search.navigate(command == TuinkCommand.SEARCH_PREVIOUS); return true;
        }
        if (!open) return false;
        boolean changed = false;
        switch (command) {
            case EDIT_BACKSPACE, SEARCH_FIELD_BACKSPACE -> { query.backspace(); changed = true; }
            case EDIT_DELETE_FORWARD, SEARCH_FIELD_DELETE -> { query.deleteForward(); changed = true; }
            case CURSOR_LEFT, SEARCH_NAVIGATE_LEFT -> query.moveLeft();
            case CURSOR_RIGHT, SEARCH_NAVIGATE_RIGHT -> query.moveRight();
            case CURSOR_HOME, SEARCH_FIELD_HOME -> query.moveHome();
            case CURSOR_END, SEARCH_FIELD_END -> query.moveEnd();
            case EDIT_SELECT_ALL -> query.selectAll();
            default -> { return false; }
        }
        if (changed) {
            view.enableSearchReveal();
            search.update(view.searchAvailable(), query.text(), SearchController.toSearchOptions(ui().searchUi));
        }
        return true;
    }

    private void copyRangeSelection(OpeningPreviewView view, PartialSearchController search) {
        var selection = view.selection();
        var hit = search.selected(); var scope = search.selectedScope();
        if (selection == null && (hit == null || scope == null)) return;
        if (partialClipboardOperation != null) partialClipboardOperation.requestCancellation();
        if (partialClipboard.busy()) partialClipboard.cancelRead();
        var operation = new StorageOperation(StorageOperation.Phase.STAGING);
        partialClipboardOperation = operation;
        partialClipboard.submit(() -> {
            try {
                if (selection != null) return selection.selectedText(operation, 8 * 1024 * 1024);
                int row = hit.tail() ? scope.tailFirst() + hit.line() - scope.tailSkip : hit.line();
                return new OpeningPreviewView.Selection(scope, row, hit.start(), row, hit.end())
                    .selectedText(operation, 8 * 1024 * 1024);
            } finally { eventLoop.invalidate(); }
        }, result -> {
            if (result.succeeded()) { host.clipboard.setText(result.value()); systemClipboard.synchronize(); }
            else notice().warning(result.failure().getMessage());
            eventLoop.invalidate();
        });
    }

    private boolean handleApplicationCommand(TuinkCommand command) {
        if (command == TuinkCommand.DOCUMENT_RESTORE_DELETED) {
            topMenu.close();
            if (sessionContext.activePresentation() instanceof DeletedGitFileTab deleted) restoreDeletedFile(deleted);
            else notice().warning("The active tab is not a deleted file version");
            return true;
        }
        if (command == TuinkCommand.EXPLORER_OPEN_DELETED || command == TuinkCommand.EXPLORER_DIFF_DELETED
            || command == TuinkCommand.EXPLORER_RESTORE_DELETED) {
            topMenu.close();
            var entry = uiSessionState.sidebar.selectedEntry();
            if (entry == null || !entry.virtual() || entry.kind() != FileTreeModel.Kind.FILE) {
                notice().warning("Select a deleted file in Files"); return true;
            }
            if (command == TuinkCommand.EXPLORER_DIFF_DELETED) {
                var request = deletedFileRequest(entry.path());
                if (request != null) { focusDocument(); openGitDiff(new GitPanel.Selection(request, repository.observation().generation())); }
            } else openDeletedFile(entry.path(), command == TuinkCommand.EXPLORER_RESTORE_DELETED);
            return true;
        }
        if (command == TuinkCommand.VIEW_PALETTES_SINGLE || command == TuinkCommand.VIEW_PALETTES_EQUAL
            || command == TuinkCommand.VIEW_PALETTES_CUSTOM) {
            cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
            cancelDocumentPointerInteraction();
        }
        if (command == TuinkCommand.VIEW_TOGGLE_LOG) {
            topMenu.close(); toggleLogMode(); eventLoop.invalidate(); return true;
        }
        if (command == TuinkCommand.SETTINGS_LOG_MODE) {
            topMenu.openLogOptions(); eventLoop.invalidate(); return true;
        }
        if (command == TuinkCommand.SETTINGS_LOG_AUTO_THRESHOLD) {
            topMenu.openLogAutoThresholds(); eventLoop.invalidate(); return true;
        }
        if (command == TuinkCommand.SETTINGS_LOG_REFRESH_INTERVAL) {
            topMenu.openLogRefreshIntervals(); eventLoop.invalidate(); return true;
        }
        if (command != null && command.name().startsWith("SETTINGS_LOG_AUTO_")) {
            uiSessionState.logAutoThresholdMiBSetting = switch (command) {
                case SETTINGS_LOG_AUTO_100_MIB -> 100;
                case SETTINGS_LOG_AUTO_250_MIB -> 250;
                case SETTINGS_LOG_AUTO_500_MIB -> 500;
                case SETTINGS_LOG_AUTO_1000_MIB -> 1000;
                default -> 0;
            };
            topMenu.close(); reportTemporaryPreferencesChange(); eventLoop.invalidate(); return true;
        }
        if (command != null && command.name().startsWith("SETTINGS_LOG_REFRESH_")) {
            uiSessionState.logRefreshIntervalMsSetting = switch (command) {
                case SETTINGS_LOG_REFRESH_100_MS -> 100;
                case SETTINGS_LOG_REFRESH_500_MS -> 500;
                case SETTINGS_LOG_REFRESH_1000_MS -> 1000;
                case SETTINGS_LOG_REFRESH_2000_MS -> 2000;
                default -> 250;
            };
            for (var tab : tabs) if (tab.uiState().log != null) tab.uiState().log.refreshNow();
            topMenu.close(); reportTemporaryPreferencesChange(); eventLoop.invalidate(); return true;
        }
        if (command == TuinkCommand.SETTINGS_RESOURCE_MODE) {
            topMenu.openResourceModes(); eventLoop.invalidate(); return true;
        }
        if (command == TuinkCommand.SETTINGS_RESOURCE_AUTO || command == TuinkCommand.SETTINGS_RESOURCE_MEMORY
            || command == TuinkCommand.SETTINGS_RESOURCE_TIME) {
            uiSessionState.resourceModeSetting = command == TuinkCommand.SETTINGS_RESOURCE_MEMORY
                ? dev.tuink.editor.storage.ResourceMode.MEMORY : command == TuinkCommand.SETTINGS_RESOURCE_TIME
                ? dev.tuink.editor.storage.ResourceMode.TIME : dev.tuink.editor.storage.ResourceMode.AUTO;
            topMenu.close(); reportTemporaryPreferencesChange();
            notice().info("Resource mode applies to subsequently opened documents");
            eventLoop.invalidate(); return true;
        }
        boolean readingBefore = uiSessionState.readingModeSetting;
        boolean mouseBefore = uiSessionState.mouseModeSetting;
        var result = ApplicationCommandHandler.decide(command, uiSessionState, activeSurface(), topMenu,
            terminal::setMouseTracking, () -> {
                if (sessionContext.activePresentation() instanceof TerminalEditorApp.EditorTab source) {
                    source.state().setTopWrapSegment(0); source.state().setLeftColumn(0); source.state().setLeftVisualColumn(0);
                }
            });
        if (!result.handled()) return false;
        if (readingBefore != uiSessionState.readingModeSetting) settingsSession.readingModeChanged();
        if (mouseBefore != uiSessionState.mouseModeSetting) settingsSession.mouseModeChanged();
        if (command == TuinkCommand.SETTINGS_TOGGLE_MARKDOWN_CODE_SYNTAX) refreshMarkdownHighlighters();
        if (command == TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY) { synchronizeLocalHistory(); updateRepository(); }
        applyUiIntent(result.ui().intent());
        if (result.ui().statusMessage() != null) {
            switch (result.ui().statusLevel()) {
                case ERROR -> notice().error(result.ui().statusMessage());
                case WARNING -> notice().warning(result.ui().statusMessage());
                default -> notice().info(result.ui().statusMessage());
            }
        }
        switch (result.action()) {
            case NONE -> { }
            case OPEN -> {
                topMenu.close();
                ui().openFileMode = true; ui().pickerNotice = null; ui().lastPickerDirectoryFailure = null;
                ui().pickerOpenMode = dev.tuink.editor.storage.DocumentOpenMode.DETECT;
                ui().choosingFolder = false;
                openFileTree().setRoot(FilePickerOpenWorkflow.initialRoot(currentPresentationPath()));
                ui().openFileFocusState.focus(OpenFileInputRouter.Focus.LIST);
            }
            case OPEN_ENCODING -> handleFormatCommand(command);
            case RECOVER -> reopenRecovery();
            case THEME -> {
                var effect = EditorActionController.decide(command, running(), modalState(), false, false, false,
                    -1, currentPresentationPath(), false);
                host.applyEditorActionResult(effect, sessionContext, tabs, -1, notice(), saveAsSuggestions, renderer);
                settingsSession.themeChanged();
            }
            case QUIT -> requestWindowClose(currentRecipient());
            case SAVE, SAVE_AS -> executeSaveCommand(command);
            case COPY, SELECT_ALL, FIND -> executeCommonContentCommand(command);
        }
        reportTemporaryPreferencesChange();
        pointerCapture.reconcile(pointerFrame());
        eventLoop.invalidate();
        return true;
    }

    private void applyMenuValue(TuinkCommand command, String value) {
        var access = activeSurface().availability(command);
        if (!access.enabled()) { notice().warning(access.reason()); return; }
        try {
            String message = switch (command) {
                case SETTINGS_GIT_REFRESH, SETTINGS_GIT_ENTRIES, SETTINGS_GIT_HISTORY, SETTINGS_GIT_DIFF, SETTINGS_GIT_LOG -> {
                    String key = switch (command) {
                        case SETTINGS_GIT_REFRESH -> "refresh";
                        case SETTINGS_GIT_ENTRIES -> "entries";
                        case SETTINGS_GIT_HISTORY -> "history";
                        case SETTINGS_GIT_DIFF -> "diff";
                        default -> "log";
                    };
                    var before = uiSessionState.gitPreferences;
                    uiSessionState.gitPreferences = before.with(key, Integer.parseInt(value));
                    updateRepository();
                    if (!before.limits().equals(uiSessionState.gitPreferences.limits())) {
                        repository.refresh(); fileHistoryRepository.refresh();
                        if (before.maximumEntries() != uiSessionState.gitPreferences.maximumEntries()) uiSessionState.sidebar.branches.requestCatalog();
                    }
                    yield UiSymbols.label("Git settings updated · limits apply to subsequent reads and operations");
                }
                case VIEW_CYCLE_THEME -> {
                    var theme = dev.tuink.tui.style.UiStyles.Theme.valueOf(value);
                    host.applyTheme(theme);
                    renderer.setTheme(theme);
                    settingsSession.themeChanged();
                    yield "Theme: " + theme.label();
                }
                case VIEW_TOGGLE_WHITESPACE -> {
                    var mode = dev.tuink.tui.flow.WhitespaceMode.valueOf(value);
                    uiSessionState.whitespaceModeSetting = mode;
                    yield "Whitespace: " + mode.label();
                }
                case VIEW_UI_SYMBOLS -> {
                    var symbols = dev.tuiframe.text.UiSymbols.valueOf(value);
                    cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                    uiSessionState.textViews = uiSessionState.textViews.withUiSymbols(symbols);
                    settingsSession.uiSymbolsChanged();
                    tabStrip.invalidateLayout();
                    yield symbols == dev.tuiframe.text.UiSymbols.ASCII ? "ASCII symbols" : "Unicode symbols";
                }
                case VIEW_CYCLE_GUTTER_DIFF -> {
                    var mode = dev.tuink.core.GutterDiffMode.valueOf(value);
                    uiSessionState.gutterDiffModeSetting = mode;
                    yield "Gutter diff: " + mode.label();
                }
                case VIEW_CYCLE_TAB_WIDTH -> {
                    int width = Integer.parseInt(value);
                    if (width != 2 && width != 4) throw new IllegalArgumentException("tab width");
                    uiSessionState.tabWidthSetting = width;
                    yield "Tab width: " + width;
                }
                case SETTINGS_CYCLE_TAB_INSERT_MODE -> {
                    var mode = dev.tuink.core.TabInsertMode.valueOf(value);
                    uiSessionState.tabInsertModeSetting = mode;
                    yield "Tab insertion: " + mode.label();
                }
                case EXPLORER_CYCLE_WIDTH -> {
                    int width = Integer.parseInt(value);
                    if (width != 24 && width != 30 && width != 40 && width != uiSessionState.sidebar.preferredWidth)
                        throw new IllegalArgumentException("sidebar width");
                    cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                    uiSessionState.sidebar.preferredWidth = width;
                    tabStrip.invalidateLayout();
                    yield "Sidebar width: " + width;
                }
                default -> throw new IllegalArgumentException("setting");
            };
            topMenu.close();
            notice().info(message);
            reportTemporaryPreferencesChange();
        } catch (IllegalArgumentException invalid) {
            notice().warning("Unknown setting value; choose it from the menu");
        }
        eventLoop.invalidate();
    }

    private void reportTemporaryPreferencesChange() {
        if (settingsSession.canSavePreferences()) return;
        if (settingsSession.temporaryPreferencesChanged(uiSessionState.settingsSnapshot(host.theme))
                && !notice().isError()) {
            notice().persistentWarning(settingsSession.saveUnavailableWarning());
        }
    }

    private void cancelCurrentOperation() {
        if (formatWorkflow.autoformatting() && sessionContext.active() != null && formatWorkflow.affects(activeDocument())) {
            formatWorkflow.cancel(); notice().info("Indentation formatting cancelled; current text kept"); return;
        }
        if (pendingRecoveryRestore != null) {
            cancelRecoveryRestore(); notice().info("Recovery preparation cancelled; drafts were kept"); return;
        }
        if (externalChanges.busy()) { externalChanges.close(); notice().info("External update cancelled; current text kept"); return; }
        if (pendingPreviewReopen != null) { cancelPreviewReopen(); return; }
        if (pendingRecoveryDiscovery != null) {
            cancelRecoveryDiscovery(); notice().info("Recovery lookup cancelled; drafts were kept"); return;
        }
        if (sessionContext.activePresentation() instanceof PreviewTab preview
            && preview.source() instanceof PreviewTab.ClosedSnapshot) snapshotSaves.cancel(preview);
        else cancelPendingSave(activeEditingView());
    }

    private void executeSaveCommand(TuinkCommand command) {
        presentationCommandTarget().dispatch(command, sessionContext, globalUi);
    }

    private void executeDocumentSaveCommand(TuinkCommand command) {
        WindowTab presentation = sessionContext.activePresentation();
        if (presentation instanceof PreviewTab preview && preview.source() instanceof PreviewTab.ClosedSnapshot) {
            if (documentIo.busy()) { notice().info("A file operation is already in progress"); return; }
            if (command == TuinkCommand.DOCUMENT_SAVE_AS) snapshotSaves.openSaveAs(preview);
            else snapshotSaves.saveCurrent(preview);
            return;
        }
        ViewId owner = activeEditingView();
        var source = sessionContext.source(owner);
        if (source == null) return;
        boolean preview = presentation instanceof PreviewTab;
        if (source.documentSession().document().io().busy() || formatWorkflow.affects(source.documentSession())
            || documentIo.busy() && (preview || command == TuinkCommand.DOCUMENT_SAVE && currentPresentationPath() != null)) {
            notice().info("A file operation is already in progress"); return;
        }
        if (preview) savePresentationOwners.put(owner, presentation.presentationId());
        else savePresentationOwners.remove(owner);
        UiRecipient recipient = currentRecipient();
        Path path = currentPresentationPath();
        var action = EditorActionController.decide(command, running(), modalState(recipient),
            uiSessionState.confirmOnCloseSetting, host.hasDirtyTabs(tabs), false, viewIndex(recipient), path,
            path != null && SaveTargetPolicy.isReadOnlyFile(path));
        setModal(recipient, action.modalState().bindTo(owner));
        if (action.notificationError() != null) notice(recipient).error(action.notificationError());
        applyFilenameEffect(recipient, SaveWorkflow.initialFilename(saveContext(recipient), action.saveAsPreset()));
        if (action.requestSaveCurrent()) applySaveResult(recipient, SaveWorkflow.saveCurrent(saveContext(recipient)), null);
    }

    private void executeCommonContentCommand(TuinkCommand command) {
        presentationCommandTarget().dispatch(command, sessionContext, globalUi);
    }

    private PresentationCommands.Target presentationCommandTarget() {
        var presentation = sessionContext.activePresentation();
        return new PresentationCommands.Target(UiRecipient.presentation(presentation, UiRecipient.Flow.LOCAL),
            presentationCommands(presentation));
    }

    /** Only these adapters know the concrete presentation; the common router knows typed ports. */
    private PresentationCommands presentationCommands(WindowTab presentation) {
        if (presentation instanceof TerminalEditorApp.EditorTab source) {
            return new PresentationCommands(
                action -> executeSourceContentCommand(action == PresentationCommands.CopyAction.COPY
                    ? TuinkCommand.EDIT_COPY : TuinkCommand.EDIT_SELECT_ALL),
                action -> {
                    switch (action) {
                        case OPEN -> executeSourceContentCommand(TuinkCommand.SEARCH_OPEN);
                        case NEXT, PREVIOUS -> {
                            if (source.uiState().searchMode) executeSearchDocumentCommand(action == PresentationCommands.SearchAction.NEXT
                                ? TuinkCommand.SEARCH_NEXT : TuinkCommand.SEARCH_PREVIOUS);
                        }
                        case CLOSE -> {
                            source.uiState().searchMode = false;
                            source.uiState().searchFocusManager.deactivate(TerminalEditorApp.SEARCH_SCOPE_ID);
                        }
                    }
                },
                action -> executeDocumentSaveCommand(action == PresentationCommands.SaveAction.SAVE
                    ? TuinkCommand.DOCUMENT_SAVE : TuinkCommand.DOCUMENT_SAVE_AS), null, null,
                new PresentationCommands.History(PresentationCommands.HistoryOwner.DOCUMENT_TEXT,
                    () -> true, () -> true,
                    action -> executeSourceContentCommand(action == PresentationCommands.HistoryAction.UNDO
                        ? TuinkCommand.EDIT_UNDO : TuinkCommand.EDIT_REDO)));
        }
        if (presentation instanceof PreviewTab tab) {
            var preview = tab.uiState().preview;
            var subject = tab.source() instanceof PreviewTab.ClosedSnapshot frozen ? frozen.subject() : null;
            return new PresentationCommands(
                action -> {
                    if (action == PresentationCommands.CopyAction.SELECT_ALL) preview.selectAll();
                    else copyPreviewContent(preview);
                },
                action -> {
                    switch (action) {
                        case OPEN -> {
                            preview.beginSearch(); tab.uiState().searchEditorFocused = false;
                            tab.uiState().pendingSearchFocus = SearchFocus.FIND;
                        }
                        case NEXT -> preview.nextMatch(false);
                        case PREVIOUS -> preview.nextMatch(true);
                        case CLOSE -> {
                            preview.searchVisible = false;
                            tab.uiState().searchFocusManager.deactivate(TerminalEditorApp.SEARCH_SCOPE_ID);
                        }
                    }
                },
                action -> executeDocumentSaveCommand(action == PresentationCommands.SaveAction.SAVE
                    ? TuinkCommand.DOCUMENT_SAVE : TuinkCommand.DOCUMENT_SAVE_AS), null,
                () -> revealPreviewSource(tab),
                subject == null ? null : new PresentationCommands.History(PresentationCommands.HistoryOwner.FROZEN_SUBJECT,
                    subject::canUndoExternal, subject::canRedoExternal, action -> {
                        try {
                            if (action == PresentationCommands.HistoryAction.UNDO ? subject.undoExternal() : subject.redoExternal())
                                refreshExternalPresentations(subject);
                        } catch (DocumentEditLimitException exhausted) {
                            notice().error("Not enough memory to restore the preview snapshot; current text and history were kept");
                        }
                        eventLoop.invalidate();
                    }));
        }
        return presentation.commands();
    }

    private void copyPreviewContent(MarkdownPreviewState preview) {
        if (!preview.ready()) return;
        String copied;
        try {
            copied = preview.copyText(uiSessionState.markdownVisualCopySetting);
        } catch (dev.tuink.render.markdown.MarkdownVisualCopy.LimitException | OutOfMemoryError refused) {
            notice().error("The selected Markdown is too large to copy; clipboard unchanged");
            return;
        }
        host.clipboard.setText(copied);
        notice().info("Copied Markdown preview text");
    }

    private void executeSourceContentCommand(TuinkCommand command) {
        var result = dispatchInputAction(command);
        viewportController.onCommandResult(result.viewportPolicy());
        if (result.intent() == InputActionDispatcher.Intent.FIND) {
            ui().searchMode = true; ui().searchEditorFocused = false;
            String selectedQuery = SearchSelection.prefill(model, state);
            if (selectedQuery != null && !ui().searchQueryInput.set(selectedQuery)) {
                ui().searchMode = false; host.searchFocusManager().deactivate(TerminalEditorApp.SEARCH_SCOPE_ID);
                searchBarPlacement = null; notice().error("Not enough memory to open Find with the selected text"); return;
            }
            host.focusSearch(searchBarPlacement, SearchFocus.FIND);
        }
        if (result.statusMessage() != null) {
            switch (result.statusLevel()) {
                case ERROR -> notice().error(result.statusMessage());
                case WARNING -> notice().warning(result.statusMessage());
                default -> notice().info(result.statusMessage());
            }
        }
    }

    private TuinkCommand applySaveAsFieldAction(SaveAsBarView.Action action, String before) {
        if (action == SaveAsBarView.Action.SUBMIT_REJECTED) {
            if (notice().message == null) notice().warning("Enlarge terminal to show the filename before saving");
        } else if (action == SaveAsBarView.Action.INPUT_REJECTED) notice().error("Text is too large; nothing changed");
        else if (action == SaveAsBarView.Action.VALUE_CHANGED) {
            if (!before.equals(ui().saveAsInput.text())) { ui().filenameRevision++; notice().clear(); }
            if (sessionContext.active() != null) saveAsSuggestions.rememberDraft(sessionContext.active().tabSession(), ui().saveAsInput.text());
        } else if (action == SaveAsBarView.Action.SUBMITTED) return TuinkCommand.EDIT_INSERT_NEWLINE;
        else if (action == SaveAsBarView.Action.CANCELLED) return TuinkCommand.UI_ESCAPE;
        return null;
    }

    private void requestWindowClose(UiRecipient recipient) {
        if (disposed) return;
        if (gitWrites.busy()) {
            pendingGitQuit = recipient;
            gitOperation.stop(gitOperation.view().id());
            notice().persistentInfo(UiSymbols.label("Finishing Git operation before quitting…")); eventLoop.invalidate(); return;
        }
        for (var request : List.copyOf(snapshotCloses.values()))
            if (request.quit()) cancelSnapshotClose(request.presentation());
        applyCloseDecision(ApplicationCloseWorkflow.request(closeState, recipient, documentIo.pendingOperation()));
    }

    private boolean confirmDirtyDocuments() {
        return uiSessionState.confirmOnCloseSetting && (host.hasDirtyTabs(tabs)
            || sessionContext.presentations().stream().anyMatch(this::unsavedSnapshot));
    }

    private boolean unsavedSnapshot(WindowTab tab) {
        return tab instanceof PreviewTab preview && preview.source() instanceof PreviewTab.ClosedSnapshot frozen
            && (host.deletedNotices.hasUnsavedRemoval(frozen.subject().documentId()) || frozen.subject().unsavedExternalChanges());
    }

    private void cancelSnapshotClose(PresentationId presentation) {
        var request = snapshotCloses.remove(presentation);
        if (request != null && request.quit()) closeState = ApplicationCloseWorkflow.cancel(closeState);
    }

    private void chooseSnapshotClose(ConfirmChoice choice) {
        var request = snapshotCloses.get(sessionContext.activePresentation().presentationId());
        WindowTab current = sessionContext.presentation(request.presentation());
        if (!(current instanceof PreviewTab preview) || !(preview.source() instanceof PreviewTab.ClosedSnapshot frozen)
            || frozen.subject() != request.subject()) { cancelSnapshotClose(request.presentation()); setModal(UiModalState.none()); return; }
        setModal(UiModalState.none());
        switch (choice) {
            case CANCEL -> cancelSnapshotClose(request.presentation());
            case DISCARD -> {
                snapshotCloses.remove(request.presentation());
                closeView(sessionContext.presentations().indexOf(preview), true);
            }
            case SAVE -> saveSnapshotForClose(preview);
        }
        eventLoop.invalidate();
    }

    private void saveAllForWindow() {
        pagedText.executeInput(this::saveAllForWindowOnOwner, 128);
    }

    private void saveAllForWindowOnOwner() {
        for (WindowTab tab : List.copyOf(sessionContext.presentations())) {
            if (!unsavedSnapshot(tab)) continue;
            var preview = (PreviewTab) tab;
            snapshotCloses.put(preview.presentationId(), new SnapshotClose(preview.presentationId(), ((PreviewTab.ClosedSnapshot) preview.source()).subject(), true));
            clearWindowModal();
            activatePresentation(sessionContext.presentations().indexOf(preview));
            saveSnapshotForClose(preview);
            eventLoop.invalidate();
            return;
        }
        UiRecipient window = UiRecipient.window(globalUi, null);
        applySaveResult(window, SaveWorkflow.quit(saveContext(window), ConfirmChoice.SAVE), null);
    }

    private void saveSnapshotForClose(PreviewTab preview) {
        var subject = ((PreviewTab.ClosedSnapshot) preview.source()).subject();
        if (subject.binding().resource() == null) snapshotSaves.openSaveAs(preview);
        else snapshotSaves.saveCurrent(preview);
    }

    /** Ordered cancellation precedes any dirty decision or publication wait. */
    private void prepareWindowClose() {
        cancelRecoveryRestore();
        externalChanges.close();
        cancelPreviewReopen();
        cancelRecoveryDiscovery();
        formatWorkflow.cancel();
        cancelPendingOpen();
        documentIo.cancelRead();
        snapshotSaves.cancelPendingForClose();
        for (WindowTab tab : sessionContext.presentations()) {
            if (tab instanceof PreviewTab preview && preview.source() instanceof PreviewTab.ClosedSnapshot)
                snapshotSaves.cancel(preview);
        }
        cancelPendingSave(null);
        var operation = documentIo.pendingOperation();
        var policy = operation != null && operation == snapshotSaves.pendingOperation()
            ? ApplicationCloseWorkflow.Policy.SNAPSHOT_RETAIN : ApplicationCloseWorkflow.Policy.LIVE_RECOVERY;
        var continuation = pendingSave != null && isGlobalSave(pendingSave)
            ? ApplicationCloseWorkflow.Continuation.SAVE_ALL : ApplicationCloseWorkflow.Continuation.RECHECK_DOCUMENTS;
        applyCloseDecision(ApplicationCloseWorkflow.prepared(closeState, operation, policy, continuation,
            System.nanoTime(), confirmDirtyDocuments()));
    }

    private void applyCloseDecision(ApplicationCloseWorkflow.Decision<UiRecipient, DocumentIoController.Operation> decision) {
        if (disposed || decision.effect() == ApplicationCloseWorkflow.Effect.NONE && decision.state() == closeState) return;
        if (decision.effect() == ApplicationCloseWorkflow.Effect.EXPIRE_LIVE_SAVE) {
            // expireSave may collect a just-ready receipt and run a replacement
            // operation. Keep the old WAITING state until that check resolves.
            try { documentIo.expireSave(decision.state().waiting().operation()); }
            catch (IllegalStateException unknown) { closeState = decision.state(); throw unknown; }
            return;
        }
        closeState = decision.state();
        switch (decision.effect()) {
            case NONE, EXIT -> { }
            case CANCEL_PREPARATION -> prepareWindowClose();
            case CONFIRM -> setModal(UiRecipient.window(globalUi, null), UiModalState.quitConfirm());
            case SAVE_ALL -> saveAllForWindow();
            case WAIT -> {
                if (current(closeState.recipient())) notice(closeState.recipient()).info(
                    closeState.waiting().policy() == ApplicationCloseWorkflow.Policy.SNAPSHOT_RETAIN
                        ? UiSymbols.label("Finishing snapshot save before quitting…") : UiSymbols.label("Finishing save…"));
            }
            case RETAIN_SNAPSHOT -> {
                if (current(closeState.recipient())) notice(closeState.recipient()).warning(
                    "Snapshot save outcome is still pending; the preview stays open. Verify the file before retrying quit.");
            }
            case EXPIRE_LIVE_SAVE -> throw new IllegalStateException("Live expiry must check its exact worker first");
        }
        eventLoop.invalidate();
    }

    void checkWindowCloseDeadline(long now) {
        var decision = ApplicationCloseWorkflow.tick(closeState, documentIo.pendingOperation(), now);
        if ((decision.effect() == ApplicationCloseWorkflow.Effect.RETAIN_SNAPSHOT
            || decision.effect() == ApplicationCloseWorkflow.Effect.EXPIRE_LIVE_SAVE)
            && documentIo.collect(decision.state().waiting().operation())) return;
        applyCloseDecision(decision);
    }

    private void closeOperationCompleted(DocumentIoController.Operation operation, ApplicationCloseWorkflow.Outcome outcome) {
        if (!disposed) applyCloseDecision(ApplicationCloseWorkflow.completed(closeState, operation, outcome, confirmDirtyDocuments()));
    }

    private void snapshotSaveCompleted(SnapshotSaveController.Completion completion) {
        if (completion.transition() instanceof DocumentIoCoordinator.Saved saved) refreshExplorerAfterSave(saved);
        else if (completion.transition() instanceof DocumentIoCoordinator.Failed) checkCurrentResourcePresence();
        DocumentId completed = switch (completion.transition()) {
            case DocumentIoCoordinator.Saved saved -> saved.documentId();
            case DocumentIoCoordinator.Failed failed -> failed.documentId();
            case DocumentIoCoordinator.Ignored ignored -> ignored.documentId();
            case null, default -> null;
        };
        for (var request : List.copyOf(snapshotCloses.values())) {
            if (!request.subject().documentId().equals(completed)
                || !(sessionContext.presentation(request.presentation()) instanceof PreviewTab preview)
                || !(preview.source() instanceof PreviewTab.ClosedSnapshot frozen) || frozen.subject() != request.subject()) continue;
            if (completion.transition() instanceof DocumentIoCoordinator.Saved) {
                snapshotCloses.remove(request.presentation());
                if (request.quit()) saveAllForWindow();
                else closeView(sessionContext.presentations().indexOf(preview), true);
                eventLoop.invalidate();
                return;
            }
            if (completion.transition() instanceof DocumentIoCoordinator.Failed
                || completion.transition() instanceof DocumentIoCoordinator.Ignored) cancelSnapshotClose(request.presentation());
        }
        closeOperationCompleted(completion.operation(), completion.transition() instanceof DocumentIoCoordinator.Saved
            ? ApplicationCloseWorkflow.Outcome.SAVED : ApplicationCloseWorkflow.Outcome.FAILED);
        eventLoop.invalidate();
    }

    private void refreshExplorerAfterSave(DocumentIoCoordinator.Saved saved) {
        stageAfterGitSave(saved);
        var refSave=pendingRefSave;
        if(refSave!=null&&refSave.document().equals(saved.documentId())) {
            pendingRefSave=null;
            if(refSave.project()==uiSessionState.project.generation()&&gitWorkflowCurrent(refSave.request().location()))pendingRefContinuation=refSave.request();
            else refSave.request().close();
        }
        host.deletedNotices.saved(saved.documentId());
        repository.refresh();
        fileHistoryRepository.refreshAfterWrite();
        host.externalNotices.saved(saved.documentId());
        Path path = JvmDocumentStorage.pathOf(saved.receipt().resource());
        if (path != null) notes.saved(saved.receipt().baseline() instanceof dev.tuink.storage.jvm.FileBaseline baseline ? baseline.target() : path);
        if (uiSessionState.sidebar.tree == null) return;
        if (path != null) {
            var operations = uiSessionState.sidebar.tree.operations();
            documentIo.dispose(path, savedPath -> {
                if (operations.refreshIdentityAfterSave(savedPath)) eventLoop.invalidate();
            });
            if (path.getParent() != null && saved.receipt().publicationKind() == dev.tuink.editor.storage.PublicationKind.EXCLUSIVE_CREATE)
                uiSessionState.sidebar.tree.refreshDirectory(path.getParent());
        }
    }

    private boolean handlePreviewContentCommand(TuinkCommand command) {
        MarkdownPreviewState preview = ui().preview;
        boolean extend = command.name().startsWith("CURSOR_SELECT_");
        switch (command) {
            case CURSOR_UP, CURSOR_SELECT_UP -> preview.moveSelection(PreviewSelection.Move.UP, extend);
            case CURSOR_DOWN, CURSOR_SELECT_DOWN -> preview.moveSelection(PreviewSelection.Move.DOWN, extend);
            case CURSOR_PAGE_UP -> preview.moveSelection(PreviewSelection.Move.PAGE_UP, false);
            case CURSOR_PAGE_DOWN -> preview.moveSelection(PreviewSelection.Move.PAGE_DOWN, false);
            case CURSOR_LEFT, CURSOR_SELECT_LEFT, CURSOR_WORD_LEFT -> preview.moveSelection(PreviewSelection.Move.LEFT, extend);
            case CURSOR_RIGHT, CURSOR_SELECT_RIGHT, CURSOR_WORD_RIGHT -> preview.moveSelection(PreviewSelection.Move.RIGHT, extend);
            case CURSOR_HOME, CURSOR_SELECT_HOME -> preview.moveSelection(PreviewSelection.Move.HOME, extend);
            case CURSOR_END, CURSOR_SELECT_END -> preview.moveSelection(PreviewSelection.Move.END, extend);
            case CURSOR_DOCUMENT_START, CURSOR_SELECT_DOCUMENT_START -> preview.moveSelection(PreviewSelection.Move.START, extend);
            case CURSOR_DOCUMENT_END, CURSOR_SELECT_DOCUMENT_END -> preview.moveSelection(PreviewSelection.Move.DOCUMENT_END, extend);
            case VIEW_PREVIEW_NEXT_HEADING, VIEW_PREVIEW_PREVIOUS_HEADING -> {
                if (preview.ready()) {
                    var headings = dev.tuink.markdown.MarkdownNavigation.headings(preview.result.document());
                    boolean previous = command == TuinkCommand.VIEW_PREVIEW_PREVIOUS_HEADING;
                    dev.tuink.markdown.MarkdownNavigation.Heading target = null;
                    for (var heading : headings) {
                        if (previous && heading.projectionOffset() < preview.cursorOffset()) target = heading;
                        if (!previous && heading.projectionOffset() > preview.cursorOffset()) { target = heading; break; }
                    }
                    if (target != null) preview.selectAt(preview.result.rowForProjectionOffset(target.projectionOffset()), 0, false);
                }
            }
            case VIEW_PREVIEW_FOLLOW_LINK -> {
                if (preview.ready()) {
                    var link = dev.tuink.markdown.MarkdownNavigation.linkAt(preview.result.document(), preview.cursorOffset());
                    var heading = link == null ? null : dev.tuink.markdown.MarkdownNavigation.resolveAnchor(preview.result.document(), link.destination());
                    if (heading != null) preview.selectAt(preview.result.rowForProjectionOffset(heading.projectionOffset()), 0, false);
                    else notice().info("No local heading target at this position");
                }
            }
            case VIEW_PREVIEW_COPY_SOURCE -> {
                if (preview.ready()) {
                    var target = MarkdownPreviewActions.source(preview.result.document(), preview.sourceForFreeze().text(), preview.cursorOffset());
                    if (target != null) { host.clipboard.setText(target.text()); notice().info("Copied " + target.kind() + " source"); }
                }
            }
            case VIEW_PREVIEW_COPY_TABLE_TSV -> {
                if (preview.ready()) {
                    String tsv = MarkdownPreviewActions.table(preview.result.document(), preview.cursorOffset());
                    if (tsv != null) { host.clipboard.setText(tsv); notice().info("Copied table as TSV"); }
                    else notice().info("Select a table first");
                }
            }
            case DOCUMENT_FORMAT, DOCUMENT_FORMAT_APPLY -> notice().warning("Return to source to change document format");
            default -> {
                if (!command.editsDocumentText()) return false;
                notice().warning("Markdown preview: return to source to edit");
            }
        }
        eventLoop.invalidate();
        return true;
    }

    /** Contextual intent after validation of the original command, before its capability gate. */
    private TuinkCommand previewSearchIntent(TuinkCommand command) {
        if (ui().preview.active && ui().preview.searchVisible && modalState().isNone()
            && !ui().openFileMode && !topMenu.isOpen() && !uiSessionState.sidebar.focused
            && (command == TuinkCommand.EDIT_INSERT_NEWLINE && (previewQueryFocused() || ui().searchEditorFocused)
                || command == TuinkCommand.SEARCH_OPEN
                && (!ui().preview.searchQuery.isEmpty() || previewQueryFocused())))
            return TuinkCommand.SEARCH_NEXT;
        return command;
    }

    private boolean routePreviewSearchOwner(WindowInput input) {
        MarkdownPreviewState preview = ui().preview;
        var bar = preview.searchBar();
        if (!preview.searchVisible || bar == null || !modalState().isNone() || ui().openFileMode || topMenu.isOpen()) return false;
        SearchInputRouter.Result result;
        if (input instanceof WindowInput.Command resolved && resolved.route() instanceof CommandRouter.RoutedAction action) {
            TuinkCommand intent = previewSearchIntent(action.action());
            if (intent == TuinkCommand.UI_ESCAPE || intent == TuinkCommand.SEARCH_CLOSE) {
                cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);
                ui().searchFocusManager.deactivate(TerminalEditorApp.SEARCH_SCOPE_ID);
                preview.searchVisible = false; preview.searchField.cancelMouseSelection(); return true;
            }
            if (intent == TuinkCommand.SEARCH_NEXT || intent == TuinkCommand.SEARCH_PREVIOUS) {
                preview.nextMatch(intent == TuinkCommand.SEARCH_PREVIOUS); return true;
            }
            if (ui().searchEditorFocused) return false;
            result = SearchInputRouter.routeCommand(ui().searchFocusManager, bar, intent, host.clipboard);
        } else if (input instanceof WindowInput.Gesture gesture && gesture.motion() instanceof WindowInput.Pointer pointer) {
            result = SearchInputRouter.route(ui().searchFocusManager, bar, pointer.event(), pointerCapture, this);
            if (pointer.event().kind() == PointerEvent.Kind.PRESS && pointer.event().button() == PointerEvent.Button.LEFT) {
                if (result.consumed()) { ui().searchEditorFocused = false; uiSessionState.sidebar.focused = false; }
            }
        } else if (input instanceof WindowInput.Text text) {
            if (ui().searchEditorFocused) return false;
            TuiInputEvent event = text.pasted() ? new dev.tuiframe.input.PasteEvent(text.value(), text.truncated())
                : new dev.tuiframe.input.TextInput(text.value());
            result = SearchInputRouter.route(ui().searchFocusManager, bar, event, pointerCapture, this);
        } else return false;
        applyPreviewSearchAction(result.action());
        return result.consumed() || !(input instanceof WindowInput.Command);
    }

    private void applyPreviewSearchAction(SearchBarView.Action action) {
        if (action == null) return;
        var preview = ui().preview;
        switch (action) {
            case QUERY_CHANGED -> preview.setSearchQuery(preview.searchField.text());
            case FIND_NEXT -> preview.nextMatch(false);
            case FIND_PREVIOUS -> preview.nextMatch(true);
            case CLOSE_REQUESTED -> {
                preview.searchVisible = false;
                ui().searchFocusManager.deactivate(TerminalEditorApp.SEARCH_SCOPE_ID);
            }
            case INPUT_REJECTED -> notice().warning("Preview search input was rejected");
            case TOGGLE_CASE, TOGGLE_WORD -> {
                ui().searchUi = SearchController.toggleFocusedSearchOption(ui().searchUi, TerminalEditorApp.toggleTarget(action));
                preview.setSearchOptions(SearchController.toSearchOptions(ui().searchUi));
            }
            case MODE_CHANGED -> {
                ui().searchUi = SearchController.withMode(ui().searchUi, preview.searchBar().modeValue());
                preview.setSearchOptions(SearchController.toSearchOptions(ui().searchUi));
            }
            default -> { /* Preview never modifies document text. */ }
        }
        eventLoop.invalidate();
    }

    private InputActionDispatcher.DispatchResult dispatchInputAction(TuinkCommand command) {
        if (ui().preview.active && command.editsDocumentText())
            return InputActionDispatcher.DispatchResult.handled("Markdown preview: return to source to edit");
        boolean readingBefore = uiSessionState.readingModeSetting;
        boolean mouseBefore = uiSessionState.mouseModeSetting;
        TerminalEditorApp.EditorTab target = tabs.get(activeEditingIndex());
        TabSession view = target.tabSession();
        InputActionDispatcher.DispatchResult result = InputActionDispatcher.dispatchDocument(command, uiSessionState,
            new InputActionDispatcher.DispatchContext(view.engine(), contentRows, contentCols, target.navigation(), target.documentSession()));
        if (uiSessionState.readingModeSetting != readingBefore) {
            settingsSession.readingModeChanged();
        }
        if (uiSessionState.mouseModeSetting != mouseBefore) {
            settingsSession.mouseModeChanged();
        }
        return result;
    }
}
