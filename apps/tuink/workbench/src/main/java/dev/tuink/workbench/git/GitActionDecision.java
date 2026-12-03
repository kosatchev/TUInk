package dev.tuink.workbench.git;

import dev.tuink.project.git.RepositoryWrite;
import java.util.function.Predicate;

/** Common review/apply transition. Dirty-document checks run on the owner, after the reviewed input matches. */
public sealed interface GitActionDecision<P extends RepositoryWrite.Request>
    permits GitActionDecision.Prepare, GitActionDecision.Confirm, GitActionDecision.Write {
    record Prepare<P extends RepositoryWrite.Request>() implements GitActionDecision<P> {}
    record Confirm<P extends RepositoryWrite.Request>(P plan) implements GitActionDecision<P> {}
    record Write<P extends RepositoryWrite.Request>(P plan) implements GitActionDecision<P> {}
    static <P extends RepositoryWrite.Request> GitActionDecision<P> decide(P reviewed, boolean matches, Predicate<P> dirty) {
        if (reviewed == null || !matches) return new Prepare<>();
        return dirty.test(reviewed) ? new Confirm<>(reviewed) : new Write<>(reviewed);
    }
}
