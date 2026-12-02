package dev.tuink.workbench.git;

import dev.tuink.project.git.RepositoryNetwork.Authentication;
import dev.tuink.project.git.RepositoryNetwork.Prompt;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Authentication handoff between a worker and any frontend; retained responses belong to one workflow. */
public final class GitAuthenticationBroker implements Authentication, AutoCloseable {
    public static final class Challenge {
        private final Prompt prompt;
        private final CompletableFuture<char[]> answer = new CompletableFuture<>();
        private Challenge(Prompt prompt) { this.prompt = prompt; }
        public Prompt prompt() { return prompt; }
        public boolean answered() { return answer.isDone(); }
    }
    private final Runnable wakeup;
    private final Map<String, char[]> cache = new HashMap<>();
    private volatile Challenge pending;
    private volatile boolean closed;
    public GitAuthenticationBroker(Runnable wakeup) { this.wakeup = Objects.requireNonNull(wakeup); }
    public Challenge pending() { return pending; }
    @Override public char[] answer(Prompt prompt) throws IOException, InterruptedException {
        Challenge challenge;
        synchronized (this) {
            if (closed) throw new InterruptedIOException("Authentication closed");
            var cached = cache.get(prompt.message()); if (cached != null) return cached.clone();
            challenge = new Challenge(prompt); pending = challenge;
        }
        wakeup.run();
        try {
            while (!closed) {
                try { return challenge.answer.get(250, TimeUnit.MILLISECONDS); }
                catch (TimeoutException waiting) { }
            }
            throw new InterruptedIOException("Authentication closed");
        } catch (ExecutionException cancelled) { throw new IOException("Authentication cancelled"); }
    }
    /** Consumes the response array, clearing it when the addressed challenge has ended. */
    public void reply(long id, char[] answer) {
        synchronized (this) {
            var challenge = pending;
            if (!closed && challenge != null && challenge.prompt.id() == id) {
                var retained = answer.clone();
                if (challenge.answer.complete(answer)) {
                    var previous = cache.put(challenge.prompt.message(), retained);
                    if (previous != null) Arrays.fill(previous, '\0');
                } else { Arrays.fill(answer, '\0'); Arrays.fill(retained, '\0'); }
            } else Arrays.fill(answer, '\0');
        }
        wakeup.run();
    }
    @Override public boolean externalAnswer(long id, char[] answer) {
        synchronized (this) {
            var challenge = pending;
            if (closed || challenge == null || challenge.prompt.id() != id) return false;
            reply(id, answer.clone()); return true;
        }
    }
    @Override public Authentication nonInteractive() {
        return prompt -> {
            synchronized (this) {
                var value = cache.get(prompt.message());
                if (value == null || closed) throw new IOException("Authentication required for result verification");
                return value.clone();
            }
        };
    }
    @Override public void released(long id) {
        synchronized (this) { if (pending != null && pending.prompt.id() == id) pending = null; }
        wakeup.run();
    }
    public void cancel() {
        synchronized (this) {
            var challenge = pending; pending = null;
            if (challenge != null) challenge.answer.complete(null);
        }
        wakeup.run();
    }
    public synchronized void clear() { for (var value : cache.values()) Arrays.fill(value, '\0'); cache.clear(); }
    @Override public void close() { closed = true; cancel(); clear(); }
}
