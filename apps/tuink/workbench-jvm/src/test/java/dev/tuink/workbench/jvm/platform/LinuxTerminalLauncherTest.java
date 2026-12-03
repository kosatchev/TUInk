package dev.tuink.workbench.jvm.platform;

import static org.junit.jupiter.api.Assertions.*;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class LinuxTerminalLauncherTest {
    private static final class Child extends Process {
        volatile boolean alive;
        final int exit;
        Child(boolean alive, int exit) { this.alive = alive; this.exit = exit; }
        public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        public InputStream getInputStream() { return InputStream.nullInputStream(); }
        public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        public int waitFor() { return exit; }
        public boolean waitFor(long timeout, TimeUnit unit) { return !alive; }
        public int exitValue() { if (alive) throw new IllegalThreadStateException(); return exit; }
        public boolean isAlive() { return alive; }
        public void destroy() { alive = false; }
    }
    @Test void queuedLaunchIsRevokedBeforeAnyProcessStarts() throws Exception {
        var starts = new AtomicInteger();
        try (var terminals = new LinuxTerminalLauncher(List.of(List.of("terminal")), args -> { starts.incrementAndGet(); return new Child(true, 0); })) {
            var request = terminals.prepare(List.of("git", "authenticate")); terminals.cancel();
            assertFalse(request.open()); assertEquals(0, starts.get());
        }
    }
    @Test void cancellationDuringProcessCreationTerminatesTheLateChild() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var child = new Child(true, 0);
        try (var terminals = new LinuxTerminalLauncher(List.of(List.of("terminal")), args -> {
            entered.countDown();
            try { if (!release.await(3, TimeUnit.SECONDS)) throw new java.io.IOException("Start was not released"); }
            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException(); }
            return child;
        })) {
            var request = terminals.prepare(List.of("git", "authenticate"));
            var result = new FutureTask<>(request::open); var worker = new Thread(result); worker.setDaemon(true); worker.start();
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS)); terminals.cancel(); release.countDown();
                assertFalse(result.get(3, TimeUnit.SECONDS)); assertFalse(child.isAlive());
            } finally { release.countDown(); }
        }
    }
    @Test void fallbackPreservesArgumentBoundariesAndTheNextRequestOwnsItsOwnChild() throws Exception {
        var arguments = new ArrayList<List<String>>(); var first = new Child(true, 0); var second = new Child(true, 0);
        try (var terminals = new LinuxTerminalLauncher(List.of(List.of("missing"), List.of("desktop", "-e")), args -> {
            arguments.add(args); if (args.get(0).equals("missing")) throw new java.io.IOException("Not installed");
            return arguments.size() <= 2 ? first : second;
        })) {
            var command = new ArrayList<>(List.of("helper", "space and ; literal"));
            var initial = terminals.prepare(command); command.set(1, "edited"); assertTrue(initial.open());
            assertEquals(List.of("desktop", "-e", "helper", "space and ; literal"), arguments.get(1));
            var replacement = terminals.prepare(List.of("other")); assertFalse(first.isAlive()); assertTrue(replacement.open());
            terminals.close(); assertFalse(second.isAlive());
        }
    }
}
