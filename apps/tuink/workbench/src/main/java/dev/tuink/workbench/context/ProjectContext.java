package dev.tuink.workbench.context;

import java.util.Objects;

/** Owner-managed project lifetime, independent of resource addressing and frontend controls. */
public final class ProjectContext<R> {
    public record Token<R>(R root, long generation) {}
    private R root;
    private long generation;
    public R root() { return root; }
    public long generation() { return generation; }
    public Token<R> capture() { return new Token<>(root, generation); }
    public boolean current(Token<R> token) {
        return token != null && token.generation() == generation && Objects.equals(root, token.root());
    }
    public void open(R root) { this.root = Objects.requireNonNull(root); generation++; }
    public void close() { root = null; generation++; }
}
