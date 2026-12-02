package dev.tuink.workbench.save;

import dev.tuink.editor.session.application.ApplicationCloseWorkflow;
import dev.tuink.editor.session.application.ApplicationCloseWorkflow.*;
import java.util.Objects;

/** Owns application close state; frontends execute effects and supply receipt identities and time. */
public final class SaveCloseWorkflow<R, O> {
    private State<R, O> state = State.open();

    public State<R, O> state() { return state; }
    public boolean running() { return state.running(); }
    public void cancel() { state = ApplicationCloseWorkflow.cancel(state); }

    /** Decisions are committed after the host gives a ready receipt priority over a deadline. */
    public void apply(Decision<R, O> decision) { state = Objects.requireNonNull(decision).state(); }
    public Decision<R, O> request(R recipient, O pending) { return ApplicationCloseWorkflow.request(state, recipient, pending); }
    public Decision<R, O> prepared(O pending, Policy policy, Continuation continuation, long now, boolean confirmDirty) {
        return ApplicationCloseWorkflow.prepared(state, pending, policy, continuation, now, confirmDirty);
    }
    public Decision<R, O> choose(Choice choice) { return ApplicationCloseWorkflow.choose(state, choice); }
    public Decision<R, O> publishing(O pending, long now) { return ApplicationCloseWorkflow.publishing(state, pending, now); }
    public Decision<R, O> completed(O operation, Outcome outcome, boolean confirmDirty) {
        return ApplicationCloseWorkflow.completed(state, operation, outcome, confirmDirty);
    }
    public Decision<R, O> tick(O pending, long now) { return ApplicationCloseWorkflow.tick(state, pending, now); }

    public void saveProgress(R recipient, DocumentSaveWorkflow.Result result) {
        boolean continuesQuit = result.question().continuation() == SaveQuestion.Continuation.QUIT
            || result.pendingSave() != null && isQuitSave(result.pendingSave());
        var progress = !result.running() ? SaveProgress.FINISHED
            : result.question().isQuit() ? SaveProgress.CONFIRM
            : continuesQuit ? SaveProgress.CONTINUE : SaveProgress.CANCELLED;
        state = ApplicationCloseWorkflow.saveProgress(state, recipient, progress);
    }

    public static boolean isQuitSave(DocumentSaveWorkflow.SaveRequest request) {
        return request.purpose() == DocumentSaveWorkflow.SavePurpose.QUIT
            || request.origin().continuation() == SaveQuestion.Continuation.QUIT;
    }
}
