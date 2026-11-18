package dev.tuink.tui;

import com.sun.management.ThreadMXBean;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.PrefixLineSource;
import dev.tuink.editor.document.TextChunkCursor;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.Recording;

/** Real provider + preview-cache diagnostic. End acknowledgment deliberately precedes the other rows' far viewport work. */
public final class PreviewHomeProbe {
    @Name("tuink.PreviewHomePhase") @Label("Preview Home diagnostic phase")
    static final class PhaseEvent extends Event { String phase; }

    private static final int FIRST = 1, ROWS = 20, WIDTH = 108;
    private final ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private final List<Map<String, Object>> phases = new ArrayList<>();
    private final Map<Long, Long> cpuBefore = new LinkedHashMap<>(), allocatedBefore = new LinkedHashMap<>();
    private final List<EndProof> endProofs = new ArrayList<>();
    private final Map<String, Object> retention = new LinkedHashMap<>();
    private PreviewReadCache cache;
    private CountedSource source;
    private AvailableText text;
    private int count;

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 3) throw new IllegalArgumentException("NEW_OUTPUT INPUT [profile|timing]");
        Path output = Path.of(args[0]).toAbsolutePath(), input = Path.of(args[1]).toAbsolutePath();
        boolean profiling = args.length < 3 || args[2].equals("profile");
        if (args.length == 3 && !List.of("profile", "timing").contains(args[2])) throw new IllegalArgumentException("profile|timing");
        Files.createDirectories(output.getParent()); Files.createDirectory(output);
        new PreviewHomeProbe().run(input, output, profiling);
    }

    private void run(Path input, Path output, boolean profiling) throws Exception {
        bean.setThreadCpuTimeEnabled(true); bean.setThreadAllocatedMemoryEnabled(true);
        var identity = Files.readAttributes(input, java.nio.file.attribute.BasicFileAttributes.class);
        String inputSha = sha(input);
        var resource = JvmDocumentStorage.resource(input);
        var loaded = resource.storage().load(resource, DocumentOpenMode.UTF_8, false,
            new DocumentOpenContext(ResourceMode.AUTO, StorageOperation.untracked(), false));
        require(loaded.source() != null && loaded.source().lineCount() > FIRST + 1, "real file-backed source");
        source = new CountedSource(loaded.source());
        source.releaseRebuildableCaches();
        text = AvailableText.capture(null, new DocumentReadyRange(source, identity.size(), identity.size(),
            loaded.metadata().charset().name(), 1, 1, true), null);
        count = Math.min(ROWS, source.lineCount() - FIRST);
        System.gc();
        try (Recording recording = profiling ? recording() : null; var active = new PreviewReadCache()) {
            cache = active;
            if (recording != null) recording.start();
            sample("initial-head", () -> {
                cache.prepare(text, FIRST, count, 0, WIDTH, -1, -1);
                await(this::headsReady, () -> cache.prepare(text, FIRST, count, 0, WIDTH, -1, -1));
            });
            for (int repeat = 0; repeat < 2; repeat++) {
                int[] endLeft = {-1};
                sample("end-" + repeat, () -> {
                    cache.prepare(text, FIRST, count, 0, WIDTH, FIRST, Integer.MAX_VALUE);
                    await(() -> cache.suggestedLeft(text, FIRST, Integer.MAX_VALUE) >= 0,
                        () -> cache.prepare(text, FIRST, count, 0, WIDTH, FIRST, Integer.MAX_VALUE));
                    endLeft[0] = cache.suggestedLeft(text, FIRST, Integer.MAX_VALUE);
                    var geometry = cache.geometry(text, FIRST, endLeft[0], WIDTH);
                    require(geometry != null && cache.endKnown(text, FIRST), "exact End geometry");
                    endProofs.add(new EndProof(endLeft[0], geometry.visible(endLeft[0], WIDTH)));
                });
                sample("immediate-home-" + repeat, () -> {
                    // The native view schedules these other rows after adopting End's global horizontal position.
                    cache.prepare(text, FIRST, count, endLeft[0], WIDTH, -1, -1);
                    cache.prepare(text, FIRST, count, 0, WIDTH, -1, -1);
                    await(this::headsReady, () -> cache.prepare(text, FIRST, count, 0, WIDTH, -1, -1));
                });
            }
            sample("settled-home", () -> {
                long until = System.nanoTime() + 250_000_000L;
                while (System.nanoTime() < until) { cache.collect(); Thread.sleep(1); }
                require(!cache.busy(), "Home worker settled");
                require(headsReady(), "settled Home geometry");
            });
            // This is component retention diagnostics, outside the input/worker timing intervals.
            System.gc();
            retention.put("cache_live_heap_after_gc", heapUsed());
            retention.put("cache_live_retained_utf16_units", cache.retainedUtf16Units());
            JvmDocumentStorage.cacheMetrics(source.delegate).ifPresent(metrics -> retention.put("provider_cache_live", Map.of(
                "interactive_bytes", metrics.interactiveCacheBytes(), "streaming_bytes", metrics.streamingCacheBytes(),
                "cache_limit_bytes", metrics.cacheLimitBytes(), "index_bytes", metrics.indexBytes())));
            // Validate after timers: canonical full lines are intentionally not used to warm the measured path.
            for (EndProof proof : endProofs) {
                ImmutableText full = source.delegate.readLine(FIRST, StorageOperation.untracked());
                var canonical = new LogTailView.LineGeometry(full).visible(proof.left(), WIDTH);
                require(canonical.equals(proof.visible()), "End glyphs/coordinates equal canonical full geometry");
            }
            for (int line = FIRST; line < FIRST + count; line++) {
                ImmutableText full = source.delegate.readLine(line, StorageOperation.untracked());
                var canonical = new LogTailView.LineGeometry(full).visible(0, WIDTH);
                require(canonical.equals(cache.geometry(text, line, 0, WIDTH).visible(0, WIDTH)),
                    "Home glyphs/coordinates equal canonical full geometry on every visible row");
            }
            if (recording != null) { recording.stop(); recording.dump(output.resolve("cpu.jfr")); }
        }
        source.releaseRebuildableCaches();
        System.gc();
        retention.put("cache_closed_provider_released_heap_after_gc", heapUsed());
        var after = Files.readAttributes(input, java.nio.file.attribute.BasicFileAttributes.class);
        require(identity.size() == after.size() && identity.lastModifiedTime().equals(after.lastModifiedTime())
            && java.util.Objects.equals(identity.fileKey(), after.fileKey()) && inputSha.equals(sha(input)), "source unchanged");
        var result = new LinkedHashMap<String, Object>();
        result.put("kind", "jvm-real-preview-home"); result.put("java", System.getProperty("java.runtime.version"));
        result.put("jvm_arguments", ManagementFactory.getRuntimeMXBean().getInputArguments());
        result.put("input", input.toString()); result.put("input_bytes", identity.size()); result.put("input_sha256", inputSha);
        result.put("source_unchanged", true); result.put("lines", source.lineCount());
        result.put("first_line_zero_based", FIRST); result.put("visible_rows", count); result.put("width", WIDTH);
        result.put("jfr_enabled", profiling); result.put("phases", phases); result.put("retention", retention); result.put("outcome", "ok");
        result.put("notes", "Real storage load, then releaseRebuildableCaches outside viewport timing. One cache/worker, two End/Home cycles. "
            + "Immediate Home competes with previously scheduled far viewport. Canonical all-row glyph validation outside timers. "
            + "Provider counters are API calls/decoded UTF-16 units, not physical disk I/O. Worker counters exclude terminated threads. "
            + "Timed phase heap includes uncollected garbage; separate live/released System.gc retention diagnostics run outside phase timers. "
            + "This is not native RSS or terminal response. Input is expected strict UTF-8.");
        Files.writeString(output.resolve("result.json"), json(result) + "\n", StandardOpenOption.CREATE_NEW);
        System.out.println(json(result));
    }

    private boolean headsReady() {
        for (int row = FIRST; row < FIRST + count; row++) if (cache.geometry(text, row, 0, WIDTH) == null) return false;
        return true;
    }

    private void await(BooleanSupplier condition, Runnable prepare) throws Exception {
        long deadline = System.nanoTime() + 120_000_000_000L;
        while (true) {
            cache.collect();
            if (cache.failure() != null) throw new IOException(cache.failure());
            if (condition.getAsBoolean()) return;
            require(System.nanoTime() < deadline, "preview worker deadline");
            prepare.run(); Thread.sleep(1);
        }
    }

    private void sample(String name, Action action) throws Exception {
        PhaseEvent event = new PhaseEvent(); event.phase = name; event.begin();
        cpuBefore.clear(); allocatedBefore.clear();
        for (long id : bean.getAllThreadIds()) {
            var info = bean.getThreadInfo(id);
            if (info != null && (info.getThreadName().equals("tuink-document-io") || id == Thread.currentThread().threadId())) {
                cpuBefore.put(id, Math.max(0, bean.getThreadCpuTime(id)));
                allocatedBefore.put(id, Math.max(0, bean.getThreadAllocatedBytes(id)));
            }
        }
        Map<String, Long> before = source.counters();
        long start = System.nanoTime(), process = processCpu();
        action.run();
        long wall = System.nanoTime() - start, usedCpu = processCpu() - process;
        long workerCpu = 0, workerAllocated = 0;
        for (long id : bean.getAllThreadIds()) {
            var info = bean.getThreadInfo(id);
            if (info != null && info.getThreadName().equals("tuink-document-io")) {
                workerCpu += Math.max(0, bean.getThreadCpuTime(id) - cpuBefore.getOrDefault(id, 0L));
                workerAllocated += Math.max(0, bean.getThreadAllocatedBytes(id) - allocatedBefore.getOrDefault(id, 0L));
            }
        }
        var values = new LinkedHashMap<String, Object>();
        values.put("phase", name); values.put("wall_nanos", wall); values.put("process_cpu_nanos", usedCpu);
        values.put("worker_cpu_nanos", workerCpu); values.put("worker_allocated_bytes", workerAllocated);
        values.put("retained_utf16_units", cache.retainedUtf16Units()); values.put("retained_source_count", cache.retainedSourceCount());
        values.put("heap_used", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        var delta = new LinkedHashMap<String, Long>(); source.counters().forEach((key,value) -> delta.put(key, value - before.get(key)));
        values.put("provider_delta", delta); phases.add(values); event.end(); event.commit();
    }

    private static Recording recording() {
        var r = new Recording(); r.enable(PhaseEvent.class);
        r.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(10)).withStackTrace();
        r.enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(10)).withStackTrace();
        r.enable("jdk.ObjectAllocationSample").withStackTrace(); r.enable("jdk.GarbageCollection");
        return r;
    }

    private record EndProof(int left, LogTailView.VisibleLine visible) {}
    @FunctionalInterface private interface Action { void run() throws Exception; }
    private static long processCpu() { return ProcessHandle.current().info().totalCpuDuration().orElseThrow().toNanos(); }
    private static long heapUsed() { return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory(); }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    private static String sha(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(path)) { byte[] block = new byte[65536]; int n; while ((n = input.read(block)) >= 0) digest.update(block, 0, n); }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static final class CountedSource implements PrefixLineSource {
        private final ImmutableLineSource delegate;
        private final AtomicLong full = new AtomicLong(), prefix = new AtomicLong(), chunks = new AtomicLong(), units = new AtomicLong();
        CountedSource(ImmutableLineSource delegate) { this.delegate = delegate; }
        @Override public int lineCount() { return delegate.lineCount(); }
        @Override public long utf16Length() { return delegate.utf16Length(); }
        @Override public int residentLineLength(int line) { return delegate.residentLineLength(line); }
        @Override public ImmutableText lineText(int line) { return delegate.lineText(line); }
        @Override public Object contentIdentity() { return delegate.contentIdentity(); }
        @Override public void releaseRebuildableCaches() { delegate.releaseRebuildableCaches(); }
        @Override public ImmutableText readLine(int line, TextReadOperation operation) throws IOException {
            full.incrementAndGet(); var text = delegate.readLine(line, operation); units.addAndGet(text.length()); return text;
        }
        @Override public LinePrefix readLinePrefix(int line, int maximum, TextReadOperation operation) throws IOException {
            prefix.incrementAndGet();
            LinePrefix read = delegate instanceof PrefixLineSource capable ? capable.readLinePrefix(line, maximum, operation)
                : new LinePrefix(delegate.readLine(line, operation), true);
            units.addAndGet(read.text().length()); return read;
        }
        @Override public TextChunkCursor openLineChunks(int line, int maximum, TextReadOperation operation) throws IOException {
            chunks.incrementAndGet(); var read = delegate.openLineChunks(line, maximum, operation);
            return new TextChunkCursor() {
                @Override public boolean next() throws IOException { boolean value = read.next(); if (value) units.addAndGet(read.text().length()); return value; }
                @Override public int startUtf16() { return read.startUtf16(); }
                @Override public CharSequence text() { return read.text(); }
                @Override public boolean complete() { return read.complete(); }
                @Override public void close() throws IOException { read.close(); }
            };
        }
        Map<String, Long> counters() { return Map.of("full_reads", full.get(), "prefix_reads", prefix.get(), "chunk_cursors", chunks.get(), "returned_utf16_units", units.get()); }
    }

    private static String json(Object value) {
        if (value == null || value instanceof Number || value instanceof Boolean) return String.valueOf(value);
        if (value instanceof Map<?, ?> map) return map.entrySet().stream().map(e -> json(e.getKey().toString()) + ":" + json(e.getValue()))
            .collect(java.util.stream.Collectors.joining(",", "{", "}"));
        if (value instanceof Iterable<?> values) { var list = new ArrayList<String>(); for (Object x : values) list.add(json(x)); return "[" + String.join(",", list) + "]"; }
        return "\"" + value.toString().replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }
}
