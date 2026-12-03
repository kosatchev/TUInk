package dev.tuink.workbench.jvm.platform;

import dev.tuink.workbench.platform.ExternalTerminal;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Linux terminal providers share one cancellable process lifetime, independent of forms and authentication widgets. */
public final class LinuxTerminalLauncher implements ExternalTerminal {
    @FunctionalInterface public interface Starter { Process start(List<String> command) throws IOException; }
    private static final List<List<String>> DEFAULT_PREFIXES = List.of(
        List.of("konsole", "--separate", "--nofork", "-e"), List.of("x-terminal-emulator", "-e"), List.of("xterm", "-e"));
    private final List<List<String>> prefixes;
    private final Starter starter;
    private Request current;
    private boolean closed;

    public LinuxTerminalLauncher() { this(DEFAULT_PREFIXES, command -> new ProcessBuilder(command).start()); }
    public LinuxTerminalLauncher(List<List<String>> prefixes, Starter starter) {
        this.prefixes = prefixes.stream().map(List::copyOf).toList(); this.starter = Objects.requireNonNull(starter);
    }
    private final class Request implements Launch {
        final List<String> command;
        final AtomicBoolean started = new AtomicBoolean();
        boolean cancelled;
        Process child;
        Request(List<String> command) { this.command = List.copyOf(command); }
        @Override public boolean open() throws IOException, InterruptedException {
            if (!started.compareAndSet(false, true)) throw new IllegalStateException("Terminal request already performed");
            for (var prefix : prefixes) {
                synchronized (LinuxTerminalLauncher.this) { if (!active(this)) return false; }
                var arguments = new ArrayList<>(prefix); arguments.addAll(command);
                Process launched;
                try { launched = starter.start(List.copyOf(arguments)); }
                catch (IOException unavailable) { continue; }
                boolean adopted;
                synchronized (LinuxTerminalLauncher.this) {
                    adopted = active(this);
                    if (adopted) child = launched;
                }
                if (!adopted) { terminate(launched); return false; }
                boolean opened = !launched.waitFor(200, TimeUnit.MILLISECONDS) || launched.exitValue() == 0;
                synchronized (LinuxTerminalLauncher.this) { if (!active(this)) return false; }
                if (opened) return true;
            }
            return false;
        }
    }
    private boolean active(Request request) { return !closed && current == request && !request.cancelled; }
    @Override public Launch prepare(List<String> command) {
        Request request = new Request(command);
        if (request.command.isEmpty()) throw new IllegalArgumentException("External terminal command is empty");
        Process previous;
        synchronized (this) {
            if (closed) throw new IllegalStateException("External terminal is closed");
            previous = revoke(); current = request;
        }
        terminate(previous); return request;
    }
    private Process revoke() {
        if (current == null) return null;
        current.cancelled = true; Process child = current.child; current.child = null; current = null;
        return child;
    }
    @Override public void cancel() { Process child; synchronized (this) { child = revoke(); } terminate(child); }
    @Override public void close() { Process child; synchronized (this) { closed = true; child = revoke(); } terminate(child); }
    private static void terminate(Process process) {
        if (process == null || !process.isAlive()) return;
        try { process.toHandle().descendants().forEach(ProcessHandle::destroy); }
        catch (UnsupportedOperationException unsupported) { /* A supplied process provider can implement destroy directly. */ }
        process.destroy();
    }
}
