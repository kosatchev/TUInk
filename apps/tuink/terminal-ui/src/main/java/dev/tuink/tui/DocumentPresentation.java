package dev.tuink.tui;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.session.document.DocumentSaveSubject;

/** A document owner is optional: a comparison or other projection need not invent one. */
interface DocumentPresentation extends WindowTab {
    DocumentId documentId();
    DocumentSaveSubject documentSubject(TerminalEditorApp.SessionContext workspace);
}
