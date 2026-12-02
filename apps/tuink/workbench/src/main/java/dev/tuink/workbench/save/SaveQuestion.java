package dev.tuink.workbench.save;

import dev.tuink.editor.storage.DocumentResource;
import java.util.Objects;

/** A resource/encoding/close decision for any frontend; retains no widget or input state. */
public record SaveQuestion(Kind kind, DocumentResource overwrite, DocumentSaveWorkflow.Owner closing,
                           Continuation continuation, Format format, DocumentSaveWorkflow.Owner target) {
    public enum Kind { NONE, TARGET, OVERWRITE, ENCODING, QUIT, CLOSE }
    public enum Continuation { NONE, QUIT, CLOSE }
    public enum Format { ORIGINAL, UTF8 }

    public SaveQuestion {
        Objects.requireNonNull(kind); Objects.requireNonNull(continuation); Objects.requireNonNull(format);
        if ((kind == Kind.OVERWRITE) != (overwrite != null)) throw new IllegalArgumentException("Overwrite requires a resource");
        if ((kind == Kind.CLOSE || continuation == Continuation.CLOSE) != (closing != null))
            throw new IllegalArgumentException("Close requires its stable owner");
    }
    public static SaveQuestion none() { return create(Kind.NONE, null, Continuation.NONE); }
    public static SaveQuestion targetName() { return create(Kind.TARGET, null, Continuation.NONE); }
    public static SaveQuestion targetForQuit() { return create(Kind.TARGET, null, Continuation.QUIT); }
    public static SaveQuestion targetForClose(DocumentSaveWorkflow.Owner owner) { return create(Kind.TARGET, owner, Continuation.CLOSE); }
    public static SaveQuestion quit() { return create(Kind.QUIT, null, Continuation.NONE); }
    public static SaveQuestion closeConfirm(DocumentSaveWorkflow.Owner owner) { return create(Kind.CLOSE, owner, Continuation.NONE); }
    private static SaveQuestion create(Kind kind, DocumentSaveWorkflow.Owner closing, Continuation continuation) {
        return new SaveQuestion(kind, null, closing, continuation, Format.ORIGINAL, null);
    }
    public boolean isNone() { return kind == Kind.NONE; }
    public boolean isTarget() { return kind == Kind.TARGET; }
    public boolean isOverwrite() { return kind == Kind.OVERWRITE; }
    public boolean isEncoding() { return kind == Kind.ENCODING; }
    public boolean isQuit() { return kind == Kind.QUIT; }
    public boolean isCloseConfirm() { return kind == Kind.CLOSE; }
    public SaveQuestion bindTo(DocumentSaveWorkflow.Owner owner) {
        return target != null || isNone() || isQuit() ? this
            : new SaveQuestion(kind, overwrite, closing, continuation, format, Objects.requireNonNull(owner));
    }
    public SaveQuestion backToTarget() { return new SaveQuestion(Kind.TARGET, null, closing, continuation, format, target); }
    public SaveQuestion offerUtf8() { return new SaveQuestion(Kind.ENCODING, null, closing, continuation, format, target); }
    public SaveQuestion utf8Target() { return new SaveQuestion(Kind.TARGET, null, closing, continuation, Format.UTF8, target); }
    public SaveQuestion confirmOverwrite(DocumentResource resource) {
        return new SaveQuestion(Kind.OVERWRITE, resource, closing, continuation, format, target);
    }
    public SaveQuestion withCloseOwner(DocumentSaveWorkflow.Owner owner) {
        return closing == null ? this : new SaveQuestion(kind, overwrite, owner, continuation, format, target);
    }
}
