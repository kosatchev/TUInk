package dev.tuink.workbench.concurrent;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One bounded executor per window; a cancelled blocking read must finish before another run starts. */
public final class SearchWorker implements AutoCloseable {
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(1), task -> {
            Thread thread = new Thread(task, "tuink-search"); thread.setDaemon(true); return thread;
        });
    private volatile boolean busy;
    public boolean idle() { return !busy; }
    public synchronized void execute(Runnable task, Runnable wakeup) {
        if (busy) throw new IllegalStateException("Search worker is still completing its previous run");
        busy = true;
        try {
            executor.submit(() -> {
                try { task.run(); }
                finally { busy = false; wakeup.run(); }
            });
        } catch (RuntimeException failure) { busy = false; throw failure; }
    }
    @Override public void close() { executor.shutdownNow(); }
}
