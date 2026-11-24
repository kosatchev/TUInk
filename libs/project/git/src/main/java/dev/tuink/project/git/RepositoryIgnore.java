package dev.tuink.project.git;

import java.util.*;

/** A proposed ordinary-document edit; Git and disk are not changed by preparing it. */
public final class RepositoryIgnore {
    private RepositoryIgnore() {}
    public record Rule(RepositoryBranches.Request context,GitPath selected,String rulesFile,String pattern,String scope,boolean directory,boolean tracked) {}
    public sealed interface Result permits Ready,Failure {}
    public record Ready(Rule rule) implements Result {}
    public record Failure(RepositoryService.Problem problem,String message) implements Result {}
}
