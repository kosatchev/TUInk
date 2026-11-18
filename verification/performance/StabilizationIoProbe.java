package dev.tuink.tui;

import com.sun.management.ThreadMXBean;
import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.command.DocumentCommandResult;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextLineCursor;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.storage.jvm.FileBaseline;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Compile once against frozen before jars, then run identical bytecode with both classpaths. */
public final class StabilizationIoProbe {
    private static final String WORKER_NAME = "stabilization-probe-worker";
    private static final int NAVIGATION_STEPS = 16;
    private final ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private final List<Map<String, Object>> phases = new ArrayList<>();
    private final List<Map<String, Object>> proofs = new ArrayList<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, WORKER_NAME); thread.setDaemon(true); return thread;
    });
    private DocumentLoad loaded;
    private CountedSource counted;

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 3)
            throw new IllegalArgumentException("NEW_OUTPUT CORPUS [all|external|navigation]");
        String scenario = args.length == 3 ? args[2] : "all";
        require(List.of("all", "external", "navigation").contains(scenario), "known scenario");
        Path output = Path.of(args[0]).toAbsolutePath().normalize();
        Path input = Path.of(args[1]).toAbsolutePath().normalize();
        Files.createDirectories(output.getParent()); Files.createDirectory(output);
        new StabilizationIoProbe().run(input, output, scenario);
    }

    private void run(Path input, Path output, String scenario) throws Exception {
        threads.setThreadCpuTimeEnabled(true); threads.setThreadAllocatedMemoryEnabled(true);
        Path physical = input.toRealPath();
        BasicFileAttributes before = Files.readAttributes(physical, BasicFileAttributes.class);
        String inputSha = sha(physical);
        try {
            sample("real-storage-load", () -> {
                loaded = onWorker(() -> {
                    var resource = JvmDocumentStorage.resource(input);
                    return resource.storage().load(resource, DocumentOpenMode.UTF_8, false,
                        new DocumentOpenContext(ResourceMode.TIME, StorageOperation.untracked(), false));
                });
            });
            require(loaded.source() != null && JvmDocumentStorage.cacheMetrics(loaded.source()).isPresent(),
                "a real file-backed source is required; use an ordinary UTF-8 corpus around 100 MiB");
            require(loaded.baseline() instanceof FileBaseline baseline
                && baseline.sha256().equals(inputSha) && baseline.byteSize() == before.size(),
                "loaded independent snapshot matches the full source fingerprint");
            if (!scenario.equals("navigation")) externalChecks(input, before.size());
            if (!scenario.equals("external")) partialNavigation(before.size());

            BasicFileAttributes after = Files.readAttributes(physical, BasicFileAttributes.class);
            String afterSha = sha(physical);
            require(input.toRealPath().equals(physical) && before.size() == after.size()
                && before.lastModifiedTime().equals(after.lastModifiedTime())
                && Objects.equals(before.fileKey(), after.fileKey()) && inputSha.equals(afterSha),
                "source path, bytes, identity, mtime and SHA remain unchanged");
            var result = new LinkedHashMap<String, Object>();
            result.put("kind", "jvm-real-stabilization-io"); result.put("outcome", "ok");
            result.put("java", System.getProperty("java.runtime.version"));
            result.put("jvm_arguments", ManagementFactory.getRuntimeMXBean().getInputArguments());
            result.put("scenario", scenario); result.put("input", input.toString());
            result.put("input_bytes", before.size()); result.put("input_sha256", inputSha);
            result.put("input_file_key", String.valueOf(before.fileKey()));
            result.put("source_unchanged", true); result.put("resource_mode", "time");
            result.put("lines", loaded.source().lineCount()); result.put("phases", phases); result.put("proofs", proofs);
            result.put("notes", "Real strict UTF-8 storage load and original file; no fake text or baseline. "
                + "A controlled clock changes only observation freshness, not measured wall/CPU time. "
                + "External phases use the pre-existing five-argument observer constructor. "
                + "Navigation count remains debounced so the finite navigation is isolated from a full count. "
                + "Warm navigation and deliberate provider-cache eviction are separate scenarios; eviction is outside command timers. "
                + "No forced GC. Thread allocation/CPU exclude terminated threads; process CPU can have OS tick granularity. "
                + "/proc/self/io includes probe reads and runtime metadata; rchar/syscr are logical process work, "
                + "read_bytes/write_bytes are storage accounting, not physical-device throughput. "
                + "Input SHA proof may warm the OS cache. This probe does not measure native UI latency or RSS.");
            Files.writeString(output.resolve("result.json"), json(result) + "\n", StandardOpenOption.CREATE_NEW);
            StringBuilder rows = new StringBuilder();
            for (var phase : phases) rows.append(json(phase)).append('\n');
            Files.writeString(output.resolve("phases.jsonl"), rows, StandardOpenOption.CREATE_NEW);
            System.out.println(json(result));
        } finally {
            worker.shutdown();
            if (!worker.awaitTermination(5, TimeUnit.SECONDS)) worker.shutdownNow();
        }
    }

    private void externalChecks(Path input, long bytes) throws Exception {
        var subject = EditorDocumentSession.create(new DocumentId("stabilization-probe:" + input), List.of(""));
        subject.openPrepared(loaded);
        // Prepare the true first page before editing; no command is retried after partial mutation.
        ImmutableText initialHead = prepareFirstPage(loaded.source());
        var queue = new Queued();
        var clock = new AtomicLong(1_000_000_000L);
        var loads = new AtomicLong();
        try (var observer = new ExternalFileObserver(queue, false, (resource, mode) -> {
            loads.incrementAndGet(); return resource.storage().load(resource, mode, false);
        }, () -> false, clock::get)) {
            long checkedRevision = subject.status().recoveryRevision();
            sample("external-initial-force", () -> {
                observer.schedule(subject); queue.runNext();
            });
            long completedAt = clock.get();
            sample("external-owner-input-undo", () -> {
                require(subject.execute(subject.defaultViewId(), new DocumentCommand.Input("x"))
                    instanceof DocumentCommandResult.Applied applied && applied.textChanged(), "real input applied");
                require(subject.undo(), "real Undo applied");
                require(!subject.status().dirty() && subject.status().recoveryRevision() != checkedRevision,
                    "Undo restores clean text but changes the captured revision");
            });
            require(subject.snapshot().lineText(0).contentEquals(initialHead), "Undo restored the original first line");
            clock.set(completedAt + 2 * ExternalFileObserver.CHECK_NANOS);
            sample("external-stale-poll", () -> {
                require(observer.poll().isEmpty(), "stale editor revision cannot publish an observation");
                require(queue.empty(), "no unrelated queued observer work");
            });
            sample("external-periodic-after-undo", () -> {
                observer.observe(subject, clock.get()); queue.runNext();
                unchanged(observer, subject);
            });
            sample("external-force-control", () -> {
                observer.schedule(subject); queue.runNext(); unchanged(observer, subject);
            });
            // The existing maximum interval is 30 minutes. Advance logical time only.
            clock.addAndGet(TimeUnit.MINUTES.toNanos(31));
            sample("external-expiry-control", () -> {
                observer.observe(subject, clock.get()); queue.runNext(); unchanged(observer, subject);
            });
            require(loads.get() == 0, "unchanged original never needs a second decoded document");
            for (String control : List.of("external-initial-force", "external-force-control", "external-expiry-control")) {
                var phase = phases.stream().filter(row -> row.get("phase").equals(control)).findFirst().orElseThrow();
                @SuppressWarnings("unchecked") var io = (Map<String, Long>) phase.get("process_io_delta");
                require(io.get("rchar") >= bytes, "force/expiry performs a complete real source read");
            }
            proofs.add(Map.of("scenario", "external", "input_undo_clean", true,
                "revision_changed", true, "stale_observation_rejected", true, "loader_calls", loads.get(),
                "force_and_expiry_full_reads", true));
        }
    }

    private void partialNavigation(long bytes) throws Exception {
        RowOracle oracle = onWorker(this::firstMatches);
        counted = new CountedSource(loaded.source());
        var available = AvailableText.capture(null, new DocumentReadyRange(counted, bytes, bytes,
            loaded.metadata().charset().name(), 1, 1, true), null);
        var counts = new Queued(); var navigation = new Queued();
        var now = new AtomicLong(1);
        try (var search = new PartialSearchController(new DocumentIoController(counts),
                new DocumentIoController(navigation), now::get, TimeUnit.SECONDS.toNanos(30))) {
            search.update(available, "a", SearchOptions.DEFAULT);
            sample("partial-navigation-initial", () -> {
                navigate(search, navigation, false); hit(search, available, oracle, 0);
            });
            sample("partial-navigation-warm-next", () -> {
                for (int i = 1; i <= NAVIGATION_STEPS; i++) {
                    navigate(search, navigation, false); hit(search, available, oracle, i);
                }
            });
            sample("partial-navigation-warm-previous", () -> {
                for (int i = NAVIGATION_STEPS - 1; i >= 0; i--) {
                    navigate(search, navigation, true); hit(search, available, oracle, i);
                }
            });
            for (int i = 1; i <= NAVIGATION_STEPS; i++) {
                loaded.source().releaseRebuildableCaches(); // Deliberate diagnostic, outside the timer.
                int expected = i;
                sample("partial-navigation-provider-evicted-next-" + i, () -> {
                    navigate(search, navigation, false); hit(search, available, oracle, expected);
                });
            }
            for (int i = NAVIGATION_STEPS - 1; i >= 0; i--) {
                loaded.source().releaseRebuildableCaches();
                int expected = i;
                sample("partial-navigation-provider-evicted-previous-" + i, () -> {
                    navigate(search, navigation, true); hit(search, available, oracle, expected);
                });
            }
            require(counts.empty(), "controlled clock must keep the full count outside navigation timings");
            proofs.add(Map.of("scenario", "partial-navigation", "query", "a", "line_zero_based", oracle.line(),
                "navigation_steps_each_direction", NAVIGATION_STEPS, "exact_hit_oracles", true,
                "full_count_executed", false, "provider_eviction_is_separate_diagnostic", true));
        } finally {
            navigation.drain(); counts.drain(); counted = null;
        }
    }

    private RowOracle firstMatches() throws IOException {
        for (int line = 0; line < loaded.source().lineCount(); line++) {
            ImmutableText value = loaded.source().readLine(line, StorageOperation.untracked());
            var positions = new ArrayList<Integer>();
            for (int at = 0; at < value.length() && positions.size() <= NAVIGATION_STEPS; at++)
                if (value.charAt(at) == 'a') positions.add(at);
            if (!positions.isEmpty()) {
                require(positions.size() > NAVIGATION_STEPS,
                    "the first matching row must contain at least 17 lowercase a characters");
                return new RowOracle(line, positions);
            }
        }
        throw new AssertionError("corpus has no lowercase a navigation row");
    }

    private record RowOracle(int line, List<Integer> positions) {}

    private static void hit(PartialSearchController search, AvailableText available, RowOracle oracle, int index) {
        int start = oracle.positions().get(index);
        require(new PartialSearchController.Hit(false, oracle.line(), start, start + 1).equals(search.selected())
            && search.selectedScope() == available, "exact immutable-scope navigation hit");
    }

    private static void unchanged(ExternalFileObserver observer, EditorDocumentSession subject) {
        var observations = observer.poll();
        require(observations.size() == 1, "one completed observer result");
        var observation = observations.getFirst();
        require(observation.kind() == ExternalFileObserver.Kind.UNCHANGED && observation.loaded() == null
            && observation.generation() == subject.status().recoveryRevision()
            && observation.expected().equals(subject.binding()), "current unchanged result without replacement text");
    }

    private void navigate(PartialSearchController search, Queued navigation, boolean backward) throws Exception {
        search.navigate(backward); navigation.runNext(); search.collect();
    }

    private ImmutableText prepareFirstPage(ImmutableLineSource source) throws Exception {
        for (int attempt = 0; attempt < 8; attempt++) {
            try { return source.lineText(0); }
            catch (TextReadPendingException pending) {
                onWorker(() -> { pending.work().read(StorageOperation.untracked()); return null; });
            }
        }
        throw new AssertionError("first page admission did not settle");
    }

    private final class Queued implements Executor {
        private final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable job) { jobs.addLast(job); }
        boolean empty() { return jobs.isEmpty(); }
        void runNext() throws Exception {
            require(!jobs.isEmpty(), "a queued worker job exists");
            Runnable job = jobs.removeFirst(); onWorker(() -> { job.run(); return null; });
        }
        void drain() throws Exception {
            for (int remaining = 32; !jobs.isEmpty(); remaining--) {
                require(remaining > 0, "bounded worker cleanup"); runNext();
            }
        }
    }

    private <T> T onWorker(Callable<T> action) throws Exception {
        return worker.submit(action).get(120, TimeUnit.SECONDS);
    }

    @FunctionalInterface private interface Action { void run() throws Exception; }
    private record ThreadSample(Map<Long, Long> cpu, Map<Long, Long> allocated) {}

    private ThreadSample threadSample() {
        var cpu = new LinkedHashMap<Long, Long>(); var allocated = new LinkedHashMap<Long, Long>();
        for (long id : threads.getAllThreadIds()) {
            var info = threads.getThreadInfo(id);
            if (info != null && (WORKER_NAME.equals(info.getThreadName()) || id == Thread.currentThread().threadId())) {
                cpu.put(id, Math.max(0, threads.getThreadCpuTime(id)));
                allocated.put(id, Math.max(0, threads.getThreadAllocatedBytes(id)));
            }
        }
        return new ThreadSample(cpu, allocated);
    }

    private void sample(String name, Action action) throws Exception {
        ThreadSample beforeThreads = threadSample();
        Map<String, Long> beforeProvider = providerCounters(), beforeCalls = callCounters(), beforeIo = io();
        long cpu = processCpu(), started = System.nanoTime();
        action.run();
        long wall = System.nanoTime() - started, usedCpu = processCpu() - cpu;
        Map<String, Long> afterIo = io(); ThreadSample afterThreads = threadSample();
        long owner = Thread.currentThread().threadId(), workerCpu = 0, workerAllocated = 0;
        for (var entry : afterThreads.cpu().entrySet()) if (entry.getKey() != owner) {
            workerCpu += entry.getValue() - beforeThreads.cpu().getOrDefault(entry.getKey(), 0L);
            workerAllocated += afterThreads.allocated().get(entry.getKey())
                - beforeThreads.allocated().getOrDefault(entry.getKey(), 0L);
        }
        var row = new LinkedHashMap<String, Object>(); row.put("phase", name);
        row.put("wall_nanos", wall); row.put("process_cpu_nanos", usedCpu);
        row.put("worker_cpu_nanos", workerCpu); row.put("worker_allocated_bytes", workerAllocated);
        row.put("owner_cpu_nanos", afterThreads.cpu().get(owner) - beforeThreads.cpu().getOrDefault(owner, 0L));
        row.put("owner_allocated_bytes", afterThreads.allocated().get(owner) - beforeThreads.allocated().getOrDefault(owner, 0L));
        row.put("process_io_before", beforeIo); row.put("process_io_after", afterIo);
        row.put("process_io_delta", delta(beforeIo, afterIo));
        row.put("provider_delta", delta(beforeProvider, providerCounters()));
        row.put("provider_calls_delta", delta(beforeCalls, callCounters()));
        row.put("provider_evicted_control", name.contains("provider-evicted")); phases.add(row);
    }

    private Map<String, Long> providerCounters() {
        if (loaded == null || loaded.source() == null) return Map.of();
        return JvmDocumentStorage.cacheMetrics(loaded.source()).map(value -> Map.of(
            "page_read_bytes", value.pageReadBytes(), "decoded_pages", value.decodedPages(),
            "decoded_utf16_units", value.decodedUtf16Units(), "worker_hits", value.workerHits(),
            "worker_misses", value.workerMisses())).orElseGet(Map::of);
    }

    private Map<String, Long> callCounters() {
        return counted == null ? Map.of() : Map.of("read_line", counted.calls.get(), "returned_utf16_units", counted.units.get());
    }

    private static Map<String, Long> delta(Map<String, Long> before, Map<String, Long> after) {
        var result = new LinkedHashMap<String, Long>();
        after.forEach((key, value) -> result.put(key, value - before.getOrDefault(key, 0L))); return result;
    }

    private static Map<String, Long> io() throws IOException {
        var result = new LinkedHashMap<String, Long>();
        for (String row : Files.readAllLines(Path.of("/proc/self/io"))) {
            String[] pair = row.split(":", 2); result.put(pair[0], Long.parseLong(pair[1].trim()));
        }
        return result;
    }

    private static long processCpu() {
        return ProcessHandle.current().info().totalCpuDuration().orElseThrow().toNanos();
    }

    private static final class CountedSource implements ImmutableLineSource {
        private final ImmutableLineSource delegate;
        private final AtomicLong calls = new AtomicLong(), units = new AtomicLong();
        CountedSource(ImmutableLineSource delegate) { this.delegate = delegate; }
        @Override public int lineCount() { return delegate.lineCount(); }
        @Override public long utf16Length() { return delegate.utf16Length(); }
        @Override public ImmutableText lineText(int line) { return delegate.lineText(line); }
        @Override public Object contentIdentity() { return delegate.contentIdentity(); }
        @Override public ImmutableText readLine(int line, TextReadOperation operation) throws IOException {
            calls.incrementAndGet(); var value = delegate.readLine(line, operation); units.addAndGet(value.length()); return value;
        }
        @Override public TextLineCursor openLineCursor(int first, int count, TextReadOperation operation) throws IOException {
            return delegate.openLineCursor(first, count, operation);
        }
    }

    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private static String sha(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(path)) {
            byte[] block = new byte[65536]; int count;
            while ((count = input.read(block)) >= 0) digest.update(block, 0, count);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String json(Object value) {
        if (value == null || value instanceof Number || value instanceof Boolean) return String.valueOf(value);
        if (value instanceof Map<?, ?> map) return map.entrySet().stream()
            .map(entry -> json(entry.getKey().toString()) + ":" + json(entry.getValue()))
            .collect(java.util.stream.Collectors.joining(",", "{", "}"));
        if (value instanceof Iterable<?> values) {
            var items = new ArrayList<String>(); for (Object item : values) items.add(json(item));
            return "[" + String.join(",", items) + "]";
        }
        var out = new StringBuilder("\"");
        for (char c : value.toString().toCharArray()) switch (c) {
            case '\\' -> out.append("\\\\"); case '"' -> out.append("\\\"");
            case '\n' -> out.append("\\n"); case '\r' -> out.append("\\r"); case '\t' -> out.append("\\t");
            default -> { if (c < 32) out.append(String.format("\\u%04x", (int) c)); else out.append(c); }
        }
        return out.append('"').toString();
    }
}
