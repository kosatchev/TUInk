package dev.tuink.workbench.git;

import java.util.function.UnaryOperator;
import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryOperation;
import dev.tuink.project.git.RepositoryStage;
import dev.tuink.project.git.RepositoryWrite;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Window-local operation state. Workers retain bounded diagnostics; only the owner publishes a receipt. */
public final class RepositoryOperationSession implements AutoCloseable {
    public static final int STREAM_BYTES = 16 * 1024, MAX_LINES = 256, MAX_CHARACTERS = 64 * 1024;
    public record View(String id, String target, RepositoryOperation.Phase phase, boolean busy,
            boolean canStop, boolean canCheck, boolean stopped, String message) {
        public static final View EMPTY = new View("", "", RepositoryOperation.Phase.FINISHED, false, false, false, false, "");
        public boolean available() { return !id.isEmpty(); }
    }
    public record Snapshot(View view, RepositoryStage.Request request, RepositoryStage.Execution execution,
            List<String> lines, long stdoutBytes, long stderrBytes, RepositoryWrite.Request operation, RepositoryWrite.Result receipt) {}

    public final class Run implements RepositoryOperation.Monitor {
        private final String id = UUID.randomUUID().toString();
        private final RepositoryStage.Request request;
        private final RepositoryWrite.Request operation;
        private RepositoryWrite.Result receipt;
        private final AtomicBoolean stop = new AtomicBoolean();
        private RepositoryOperation.Phase phase = RepositoryOperation.Phase.QUEUED;
        private final Ring stdout, stderr;
        private final ArrayDeque<String> phases = new ArrayDeque<>();
        private RepositoryStage.Execution execution;
        private boolean busy = true;
        private Run(RepositoryWrite.Request operation, int streamBytes) { this.operation = operation; this.request = operation instanceof RepositoryStage.Request stage ? stage : null; stdout = new Ring(streamBytes); stderr = new Ring(streamBytes); phases.add(phase.label()); }
        public RepositoryStage.Request request() { return request; }
        public RepositoryWrite.Request operation() { return operation; }
        public RepositoryWrite.Result receipt() { synchronized (RepositoryOperationSession.this) { return receipt; } }
        public String token() { synchronized (RepositoryOperationSession.this) { return receipt == null ? "" : receipt.token(); } }
        public String id() { return id; }
        public boolean stopRequested() { return stop.get(); }
        public String desiredIndexEntry() { synchronized (RepositoryOperationSession.this) { return execution == null ? "" : execution.desiredIndexEntry(); } }
        public RepositoryStage.Execution execution() { synchronized (RepositoryOperationSession.this) { return execution; } }
        @Override public void phase(RepositoryOperation.Phase next) {
            synchronized (RepositoryOperationSession.this) {
                if (closed || current != this) return;
                phase = next; phases.add(label(next)); if (phases.size() > 32) phases.removeFirst();
            }
            wakeup.run();
        }
        private String label(RepositoryOperation.Phase phase) {
            return phase == RepositoryOperation.Phase.RUNNING && !(operation instanceof RepositoryStage.Request)
                ? operation.label() : phase == RepositoryOperation.Phase.PUBLISHING && !(operation instanceof RepositoryStage.Request)
                    ? "Publishing changes" : phase.label();
        }
        @Override public void output(RepositoryOperation.Stream channel, byte[] bytes, int offset, int count) {
            synchronized (RepositoryOperationSession.this) {
                if (closed || current != this) return;
                (channel == RepositoryOperation.Stream.STDOUT ? stdout : stderr).append(bytes, offset, count);
            }
        }
    }
    private final Runnable wakeup;
    private final UnaryOperator<String> presentation;
    private Run current;
    private boolean closed;
    public RepositoryOperationSession(Runnable wakeup) { this(wakeup, UnaryOperator.identity()); }
    public RepositoryOperationSession(Runnable wakeup, UnaryOperator<String> presentation) {
        this.wakeup = Objects.requireNonNull(wakeup);
        this.presentation = Objects.requireNonNull(presentation);
    }

    public synchronized Run start(RepositoryStage.Request request) { return start((RepositoryWrite.Request) request, STREAM_BYTES); }
    public synchronized Run start(RepositoryStage.Request request, int streamBytes) { return start((RepositoryWrite.Request) request, streamBytes); }
    public synchronized Run start(RepositoryWrite.Request request, int streamBytes) {
        if (streamBytes < 1024 || streamBytes > 65536) throw new IllegalArgumentException("Git journal retention");
        if (closed || current != null && current.busy) throw new IllegalStateException("Git operation is unavailable");
        return current = new Run(Objects.requireNonNull(request), streamBytes);
    }
    public synchronized Run recheck(String id) {
        if (!matches(id) || current.busy || current.receipt == null
                || current.receipt.outcome() != RepositoryStage.Outcome.UNKNOWN) return null;
        current.busy = true; current.phase = RepositoryOperation.Phase.RECONCILING;
        current.phases.add("Checking result again"); if (current.phases.size() > 32) current.phases.removeFirst();
        return current;
    }
    public synchronized boolean stop(String id) {
        if (!matches(id) || !current.busy || !current.phase.stoppable() || current.stop.get()) return false;
        current.stop.set(true); current.phases.add("Stop requested"); if (current.phases.size() > 32) current.phases.removeFirst();
        return true;
    }
    public synchronized boolean finish(Run run, RepositoryStage.Execution result) {
        if (closed || current != run) return false;
        current.execution = Objects.requireNonNull(result);
        current.receipt = new RepositoryWrite.Result(result.state().outcome(), result.state().snapshot(), result.desiredIndexEntry(),
            resultMessage(result, run.operation.target(), presentation), "", result.stopRequested(), result.result() instanceof RepositoryStage.Staged
                && result.state().outcome() == RepositoryStage.Outcome.APPLIED, List.of()); current.busy = false;
        current.phase = RepositoryOperation.Phase.FINISHED;
        return true;
    }
    public synchronized boolean finish(Run run, RepositoryWrite.Result result) {
        if (closed || current != run) return false;
        current.receipt = Objects.requireNonNull(result); current.busy = false; current.phase = RepositoryOperation.Phase.FINISHED;
        return true;
    }
    public synchronized Run current() { return closed ? null : current; }
    private boolean matches(String id) { return !closed && current != null && current.id.equals(id); }
    public synchronized View view() {
        if (closed || current == null) return View.EMPTY;
        var value = current;
        String target = value.operation.target();
        boolean unknown = value.receipt != null && value.receipt.outcome() == RepositoryStage.Outcome.UNKNOWN;
        String message = value.busy ? (value.stop.get() ? presentation.apply("Stopping Git; checking the result…") : value.label(value.phase) + presentation.apply(" · ") + target)
            : value.receipt == null ? "Git result is unavailable; check before retrying" : value.receipt.message();
        return new View(value.id, target, value.phase, value.busy,
            value.busy && value.phase.stoppable() && !value.stop.get(), !value.busy && unknown, value.stop.get(), message);
    }
    public Snapshot capture(String id) {
        View view; RepositoryStage.Request request; RepositoryStage.Execution execution; RepositoryWrite.Request operation; RepositoryWrite.Result receipt;
        List<String> phases; byte[] out, err; long outCount, errCount;
        synchronized (this) {
            if (!matches(id)) return null;
            view = view(); request = current.request; execution = current.execution; operation = current.operation; receipt = current.receipt;
            phases = List.copyOf(current.phases); out = current.stdout.bytes(); err = current.stderr.bytes();
            outCount = current.stdout.total; errCount = current.stderr.total;
        }
        var lines = new ArrayList<String>();
        for (String phase : phases) lines.add(presentation.apply("· ") + phase);
        append(lines, "stdout", out, outCount); append(lines, "stderr", err, errCount);
        int characters = lines.stream().mapToInt(String::length).sum(), first = 0;
        while (lines.size() - first > MAX_LINES - 1 || characters > MAX_CHARACTERS - 64)
            characters -= lines.get(first++).length();
        var retained = new ArrayList<String>();
        if (first > 0) retained.add("[Earlier log entries omitted]");
        retained.addAll(lines.subList(first, lines.size()));
        return new Snapshot(view, request, execution, List.copyOf(retained), outCount, errCount, operation, receipt);
    }
    private void append(List<String> lines, String name, byte[] bytes, long count) {
        if (count == 0) return;
        lines.add("[" + name + presentation.apply(" · ") + count + " bytes" + (count > bytes.length ? "; earlier bytes omitted" : "") + "]");
        int start = 0;
        if (count > bytes.length) while (start < bytes.length && (bytes[start] & 0xc0) == 0x80) start++;
        String text = new String(bytes, start, bytes.length - start, StandardCharsets.UTF_8);
        for (String line : text.split("\n", -1)) {
            String safe = GitPath.display(line);
            // A single long diagnostic must not push every other row out of the bounded view.
            lines.add(safe.length() > 4096 ? presentation.apply("…") + safe.substring(safe.length() - 4096) : safe);
        }
    }
    public static String resultMessage(RepositoryStage.Execution result, String target) {
        return resultMessage(result, target, UnaryOperator.identity());
    }
    public static String resultMessage(RepositoryStage.Execution result, String target, UnaryOperator<String> presentation) {
        if (result == null) return "Git result is unavailable; check the result before retrying";
        return switch (result.state().outcome()) {
            case APPLIED -> result.result() instanceof RepositoryStage.Failure failure ? presentation.apply("Saved version is staged · ") + failure.message()
                : result.desiredIndexEntry().equals(result.result() instanceof RepositoryStage.Staged done ? done.request().version().index() : "")
                    ? presentation.apply("Index already contains the saved version · ") + target
                    : (result.stopRequested() ? presentation.apply("Stop requested; saved version is staged · ") : presentation.apply("Staged saved version · ")) + target;
            case UNKNOWN -> "Git result unknown; check the result before retrying";
            case CHANGED -> "Selected index entry changed; review Git Changes before retrying";
            case UNCHANGED -> result.result() instanceof RepositoryStage.Failure failed
                ? (result.stopRequested() ? presentation.apply("Stopped · selected index entry unchanged") : presentation.apply("Selected index entry unchanged · ") + failed.message())
                : "Selected index entry matches the earlier version; review Git Changes";
        };
    }
    @Override public synchronized void close() {
        if (current != null) current.stop.set(true);
        closed = true;
    }
    private static final class Ring {
        final byte[] buffer;
        Ring(int capacity) { buffer = new byte[capacity]; }
        int size, end; long total;
        void append(byte[] input, int offset, int count) {
            Objects.checkFromIndexSize(offset, count, input.length);
            total = Math.min(Long.MAX_VALUE - count, total) + count;
            if (count > buffer.length) { offset += count - buffer.length; count = buffer.length; }
            int first = Math.min(count, buffer.length - end);
            System.arraycopy(input, offset, buffer, end, first);
            System.arraycopy(input, offset + first, buffer, 0, count - first);
            end = (end + count) % buffer.length; size = Math.min(buffer.length, size + count);
        }
        byte[] bytes() {
            byte[] result = new byte[size]; int start = (end - size + buffer.length) % buffer.length;
            int first = Math.min(size, buffer.length - start);
            System.arraycopy(buffer, start, result, 0, first); System.arraycopy(buffer, 0, result, first, size - first);
            return result;
        }
    }
}
