package dev.tuink.tui;

/** Receives input and the operation id for the form currently on screen. */
interface GitDialogWorkflow {
    void action(GitDialogs.Action action);
    void cancel();
    void started(String operationId);
}
