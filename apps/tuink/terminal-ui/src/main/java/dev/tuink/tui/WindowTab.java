package dev.tuink.tui;

import dev.tuink.editor.document.PresentationGroupId;
import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.document.ViewId;

/** A visible workspace presentation; a projection is never an attached editing view. */
interface WindowTab {
    PresentationId presentationId();
    PresentationGroupId groupId();
    TabUiState uiState();
    default long generation() { return uiState().presentationGeneration; }
    default ViewId editingViewId() { return null; }
    default ActiveSurface.Kind kind() { return ActiveSurface.Kind.PROJECTION; }
    default java.nio.file.Path captionPath() { return null; }
    default String qualifier() { return "View"; }
    /** Additional projections supply ports here; the window adapts Source and Markdown subjects. */
    default PresentationCommands commands() { return PresentationCommands.NONE; }
}
