package dev.tuink.tui;

import dev.tuiframe.explorer.file.ExplorerNavigation;
import dev.tuink.workbench.open.DocumentOpenWorkflow;
import dev.tuink.core.TabSession;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.session.document.PreparedDocumentOpen;
import dev.tuink.storage.jvm.FileBaseline;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuiframe.explorer.file.FileFailureReason;
import dev.tuink.tui.ui.NotificationPresentation;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/** Applies picker intents without owning window focus, renderers, or the tab collection. */
final class FilePickerOpenWorkflow {
    private FilePickerOpenWorkflow() {}

    enum NoticeKind { UNCHANGED, SUCCESS, WARNING, ERROR }

    record Result(boolean openFileMode, TuiDocumentSession openedDocument, int activateTabIndex,
                  NoticeKind noticeKind, String message, Notice notice, Path pendingExplicitOpenPath,
                  OpenRequest pendingOpen, ViewId activateViewId, Path navigateDirectory) {
        Result(boolean openFileMode, TuiDocumentSession openedDocument, int activateTabIndex,
               NoticeKind noticeKind, String message, Notice notice, Path pendingExplicitOpenPath,
               OpenRequest pendingOpen, ViewId activateViewId) {
            this(openFileMode, openedDocument, activateTabIndex, noticeKind, message, notice,
                pendingExplicitOpenPath, pendingOpen, activateViewId, null);
        }
        Result(boolean openFileMode, TuiDocumentSession openedDocument, int activateTabIndex,
               NoticeKind noticeKind, String message, Notice notice, Path pendingExplicitOpenPath,
               OpenRequest pendingOpen) {
            this(openFileMode, openedDocument, activateTabIndex, noticeKind, message, notice,
                pendingExplicitOpenPath, pendingOpen, null);
        }
        Result(boolean openFileMode, TuiDocumentSession openedDocument, int activateTabIndex,
               NoticeKind noticeKind, String message) {
            this(openFileMode, openedDocument, activateTabIndex, noticeKind, message,
                message == null ? null : new Notice(message, null), null, null);
        }

        Result(boolean openFileMode, TuiDocumentSession openedDocument, int activateTabIndex,
               NoticeKind noticeKind, String message, Notice notice) {
            this(openFileMode, openedDocument, activateTabIndex, noticeKind, message, notice, null, null);
        }
    }

    /** The worker owns decoding; publishing this result belongs to the UI thread. */
    record OpenRequest(Path path, DocumentOpenMode mode, PreparedDocumentOpen operation, boolean location) {
        OpenRequest(Path path, DocumentOpenMode mode, PreparedDocumentOpen operation) {
            this(path, mode, operation, false);
        }
        OpenRequest(Path path, DocumentOpenMode mode) {
            this(path, mode, new PreparedDocumentOpen(JvmDocumentStorage.resource(path), mode, false), false);
        }

        OpenRequest {
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(mode, "mode");
            Objects.requireNonNull(operation, "operation");
        }

        DocumentLoad read() throws IOException {
            return operation.read();
        }

        /** Filesystem inspection belongs to the same worker as decoding, never the field/router. */
        OpenTarget inspect() throws IOException {
            if (location && !operation.cancelled()
                && Files.readAttributes(path, BasicFileAttributes.class).isDirectory()) {
                return new OpenTarget(null, path);
            }
            return new OpenTarget(read(), null);
        }

        void cancel() { operation.cancel(); }
    }

    record OpenTarget(DocumentLoad document, Path directory) {
        OpenTarget {
            if ((document == null) == (directory == null)) throw new IllegalArgumentException("one open target required");
        }
    }

    /** Plain failure data; the dialog owns its terminal presentation. */
    record Notice(String summary, Path path) {}

    static Path initialRoot(Path currentFile) {
        if (currentFile != null) {
            Path parent = currentFile.toAbsolutePath().normalize().getParent();
            if (parent != null) {
                return parent;
            }
        }
        return Path.of(".").toAbsolutePath().normalize();
    }

    static Result apply(OpenFileInputRouter.Intent intent, ExplorerNavigation tree,
                        List<TabSession> tabs, int activeTabIndex,
                        Supplier<TuiDocumentSession> newDocument) {
        return apply(intent, tree, tabs, activeTabIndex, newDocument, DocumentOpenMode.DETECT);
    }

    static Result apply(OpenFileInputRouter.Intent intent, ExplorerNavigation tree,
                        List<TabSession> tabs, int activeTabIndex,
                        Supplier<TuiDocumentSession> newDocument, DocumentOpenMode mode) {
        if (intent == null) {
            return unchanged(true);
        }
        if (intent instanceof OpenFileInputRouter.ToggleDirectory toggle) {
            tree.requestExpansion(toggle.id(), toggle.expand());
            return unchanged(true);
        }
        if (intent instanceof OpenFileInputRouter.ChangeRoot root) {
            tree.setRoot(root.root());
            return unchanged(true);
        }
        if (intent instanceof OpenFileInputRouter.MoveToParentRoot) {
            tree.moveToParentRoot();
            return unchanged(true);
        }
        if (intent instanceof OpenFileInputRouter.ToggleHidden) {
            tree.toggleHiddenFiles();
            return unchanged(true);
        }
        if (intent instanceof OpenFileInputRouter.CloseDialog) {
            return unchanged(false);
        }
        if (intent instanceof OpenFileInputRouter.SelectionRejected rejected) {
            return new Result(true, null, -1, NoticeKind.WARNING,
                switch (rejected.reason()) {
                    case ERROR -> "The selected tree entry cannot be opened";
                    case INPUT_TOO_LARGE -> "Text is too large; nothing changed";
                    default -> "Select a file";
                });
        }
        if (intent instanceof OpenFileInputRouter.OpenLocation location) {
            if (location.value().isEmpty()) {
                return new Result(true, null, -1, NoticeKind.WARNING, "Enter a file or directory path");
            }
            try {
                Path target = tree.root().resolve(Path.of(location.value())).toAbsolutePath().normalize();
                return new Result(false, null, -1, NoticeKind.UNCHANGED, null, null, null,
                    new OpenRequest(target, mode,
                        new PreparedDocumentOpen(JvmDocumentStorage.resource(target), mode, false), true));
            } catch (InvalidPathException failure) {
                return new Result(true, null, -1, NoticeKind.WARNING, "Invalid file or directory path");
            }
        }
        if (intent instanceof OpenFileInputRouter.OpenFile open) {
            return open(open.file(), mode, tabs, activeTabIndex);
        }
        throw new IllegalStateException("Unsupported open-file intent: " + intent);
    }

    private static Result unchanged(boolean open) {
        return new Result(open, null, -1, NoticeKind.UNCHANGED, null);
    }

    private static Result failure(String reason, Path target) {
        return new Result(true, null, -1, NoticeKind.ERROR,
            "Open failed: " + reason + ": " + NotificationPresentation.path(target), new Notice(reason, target));
    }

    static Result openAsUtf16(Path path, List<TabSession> tabs, int activeTabIndex,
                              Supplier<TuiDocumentSession> newDocument) {
        return open(path, DocumentOpenMode.UTF_16LE, tabs, activeTabIndex);
    }

    private static Result open(Path target, DocumentOpenMode mode, List<TabSession> tabs, int activeTabIndex) {
        var decision = DocumentOpenWorkflow.begin(new PreparedDocumentOpen(JvmDocumentStorage.resource(target), mode, false),
            lookup(tabs, activeTabIndex));
        return adapt(target, mode, decision, tabs, null);
    }

    static Result complete(OpenRequest request, DocumentLoad loaded, IOException failure,
                           List<TabSession> tabs, int activeTabIndex,
                           Supplier<TuiDocumentSession> newDocument) {
        var decision = DocumentOpenWorkflow.complete(new DocumentOpenWorkflow.Request(request.operation()), loaded, failure,
            lookup(tabs, activeTabIndex));
        return adapt(request.path(), request.mode(), decision, tabs, newDocument);
    }

    private static DocumentOpenWorkflow.Existing lookup(List<TabSession> tabs, int activeTabIndex) {
        return (requested, loaded) -> {
            Path identity = loaded == null ? JvmDocumentStorage.pathOf(requested) : ((FileBaseline) loaded.baseline()).target();
            int index = WorkspaceDocuments.findOpenFile(tabs, activeTabIndex, identity);
            return index < 0 ? null : new ViewId(tabs.get(index).state().viewId());
        };
    }

    private static Result adapt(Path target, DocumentOpenMode mode, DocumentOpenWorkflow.Result decision,
        List<TabSession> tabs, Supplier<TuiDocumentSession> newDocument) {
        if (decision instanceof DocumentOpenWorkflow.Cancelled) return unchanged(false);
        if (decision instanceof DocumentOpenWorkflow.Activate selected) {
            for (int index = 0; index < tabs.size(); index++)
                if (tabs.get(index).state().viewId() == selected.view().value()) return switched(target, index, tabs.get(index));
            throw new IllegalStateException("The selected open view retired during owner admission");
        }
        if (decision instanceof DocumentOpenWorkflow.Read read)
            return new Result(false, null, -1, NoticeKind.UNCHANGED, null, null, null,
                new OpenRequest(target, mode, read.request().operation()));
        if (decision instanceof DocumentOpenWorkflow.Opened opened) {
            var document = newDocument.get().openPrepared(opened.loaded());
            return new Result(false, document, -1, NoticeKind.SUCCESS, "Opened " + NotificationPresentation.path(target));
        }
        if (decision instanceof DocumentOpenWorkflow.EncodingRequired)
            return new Result(false, null, -1, NoticeKind.UNCHANGED, null, null, target, null);
        var failure = ((DocumentOpenWorkflow.Failed) decision).failure();
        FileFailureReason.Description described = FileFailureReason.describe(failure);
        String reason = described.detail() == null ? "I/O error" : described.detail();
        if (described.canAttachPath()) return failure(reason, target);
        return new Result(true, null, -1, NoticeKind.ERROR, "Open failed: " + reason, new Notice(reason, null));
    }

    static Result completeInspected(OpenRequest request, OpenTarget target, IOException failure,
        List<TabSession> tabs, int activeTabIndex, Supplier<TuiDocumentSession> newDocument) {
        if (request.operation().cancelled()) return unchanged(false);
        if (target != null && target.directory() != null) {
            request.cancel();
            return new Result(true, null, -1, NoticeKind.UNCHANGED, null, null, null, null, null, target.directory());
        }
        return complete(request, target == null ? null : target.document(), failure, tabs, activeTabIndex, newDocument);
    }

    private static Result switched(Path target, int existing, TabSession view) {
        return new Result(false, null, existing, NoticeKind.SUCCESS,
            "Switched to " + NotificationPresentation.path(target), null, null, null,
            new ViewId(view.state().viewId()));
    }
}
