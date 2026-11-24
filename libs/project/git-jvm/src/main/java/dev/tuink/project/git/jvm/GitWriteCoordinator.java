package dev.tuink.project.git.jvm;

import dev.tuink.project.git.RepositoryService.Problem;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/** All service instances and linked worktrees in this process share a repository write gate. */
final class GitWriteCoordinator {
    private static final HashMap<Path, Gate> GATES = new HashMap<>();
    private static final class Gate {
        final ReentrantLock lock = new ReentrantLock(true);
        int users;
    }
    @FunctionalInterface interface Work<T> { T run() throws IOException, InterruptedException; }

    static <T> T run(Path commonDirectory, long deadline, BooleanSupplier cancelled, Work<T> work)
            throws IOException, InterruptedException {
        Path key = commonDirectory.toRealPath();
        Gate gate;
        synchronized (GATES) { gate = GATES.computeIfAbsent(key, ignored -> new Gate()); gate.users++; }
        boolean held = false;
        try {
            do {
                check(deadline, cancelled);
                held = gate.lock.tryLock(50, TimeUnit.MILLISECONDS);
            } while (!held);
            check(deadline, cancelled);
            return work.run();
        } finally {
            if (held) gate.lock.unlock();
            synchronized (GATES) { if (--gate.users == 0) GATES.remove(key, gate); }
        }
    }

    static void check(long deadline, BooleanSupplier cancelled) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new InterruptedException();
        if (System.nanoTime() - deadline >= 0) throw new GitProcess.Failure(Problem.TIMEOUT, "Git write timed out");
    }
}
