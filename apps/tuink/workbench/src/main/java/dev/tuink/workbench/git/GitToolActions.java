package dev.tuink.workbench.git;

import dev.tuink.project.git.RepositoryLocal;
import java.util.function.Function;
import java.util.function.Predicate;

/** Admission after a local/extended tool review, including open-document guards before dirty choices. */
public final class GitToolActions {
    private GitToolActions() {}
    public sealed interface Decision permits Prepare, Refused, Confirm, Write {}
    public record Prepare() implements Decision {}
    public record Refused(String message) implements Decision {}
    public record Confirm(RepositoryLocal.Request plan) implements Decision {}
    public record Write(RepositoryLocal.Request plan) implements Decision {}
    public static Decision apply(RepositoryLocal.Request reviewed, boolean matches, boolean reviewVisible,
        Function<RepositoryLocal.Request, String> guard, Predicate<RepositoryLocal.Request> dirty) {
        if (reviewed == null || !matches) return new Prepare();
        String refusal = guard.apply(reviewed);
        if (!refusal.isEmpty()) return new Refused(refusal);
        if (dirty.test(reviewed) || !reviewVisible) return new Confirm(reviewed);
        return new Write(reviewed);
    }
}
