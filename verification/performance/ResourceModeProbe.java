import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.session.document.PreparedDocumentOpen;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.storage.jvm.PagedTextMetrics;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Opt-in JVM storage experiment, not terminal-response or CPU-stack profiling.
 * Compile against the built editor runtime classpath, then run a fresh process:
 * ResourceModeProbe CORPUS AUTO|MEMORY|TIME NEW_JSON [WORKING_SET_MIB=96] [ROUNDS=3].
 * lineText misses are prepared on a detached worker; readLine's independent
 * two-page streaming cache must not replace the interactive-cache experiment.
 */
public final class ResourceModeProbe {
    private static final long MIB = 1L << 20;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final StorageOperation reads = new StorageOperation(StorageOperation.Phase.STAGING);
    private final List<Map<String, Object>> phases = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        if (args.length < 3 || args.length > 5) throw new IllegalArgumentException(
            "CORPUS AUTO|MEMORY|TIME NEW_JSON [WORKING_SET_MIB=96] [ROUNDS=3]");
        Path input = Path.of(args[0]).toAbsolutePath(), output = Path.of(args[2]).toAbsolutePath();
        ResourceMode mode = ResourceMode.valueOf(args[1].toUpperCase(Locale.ROOT));
        long workingSet = Math.multiplyExact(args.length > 3 ? Long.parseLong(args[3]) : 96L, MIB);
        int rounds = args.length > 4 ? Integer.parseInt(args[4]) : 3;
        if (workingSet < MIB || rounds < 1 || rounds > 100 || Files.exists(output))
            throw new IllegalArgumentException("positive bounded experiment parameters and a new output path required");
        var probe = new ResourceModeProbe();
        try {
            Map<String, Object> result = probe.run(input, mode, workingSet, rounds);
            Files.createDirectories(output.getParent());
            Files.writeString(output, json(result) + "\n", java.nio.file.StandardOpenOption.CREATE_NEW);
            System.out.println(json(result));
        } finally { probe.worker.shutdownNow(); }
    }

    private Map<String, Object> run(Path input, ResourceMode mode, long workingSet, int rounds) throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("kind", "jvm-storage-cache-experiment");
        result.put("input", input.toString()); result.put("bytes", Files.size(input));
        result.put("resource_mode", mode.name().toLowerCase(Locale.ROOT));
        result.put("heap_limit_bytes", Runtime.getRuntime().maxMemory());
        result.put("working_set_target_bytes", workingSet); result.put("rounds", rounds);
        result.put("notes", "Storage mailbox readiness and owner lookup + worker page-fill cost; not visible UI latency. "
            + "Cache bytes are conservative retained weights, not RSS. Decode counters exclude initial copy/index; "
            + "page-read bytes are private-file reads, not physical device I/O. Process CPU has kernel-tick resolution.");
        var opening = new PreparedDocumentOpen(JvmDocumentStorage.resource(input), DocumentOpenMode.DETECT, false, mode);
        long started = System.nanoTime(), cpuStarted = cpuNanos();
        Double head = null, tail = null;
        var future = worker.submit(opening::read);
        while (!future.isDone()) {
            var preview = opening.preview();
            if (preview != null) {
                if (head == null && preview.headLines().contains("MEMORY_BEGIN")) head = elapsed(started);
                if (tail == null && preview.tailLines().contains("MEMORY_END")) tail = elapsed(started);
            }
            Thread.sleep(1);
        }
        DocumentLoad loaded = opening.accept(future.get());
        double full = elapsed(started);
        ImmutableLineSource source = loaded.source();
        require(lookup(source, 0).toString().equals("MEMORY_BEGIN"), "first sentinel");
        boolean end = worker.submit(() -> source.readLine(source.lineCount() - 1, reads).toString().equals("MEMORY_END")
            || source.lineCount() > 1 && source.readLine(source.lineCount() - 2, reads).toString().equals("MEMORY_END")).get();
        require(end, "last sentinel");
        result.put("first_head_available_ms", head == null ? full : head);
        result.put("first_tail_available_ms", tail == null ? full : tail);
        result.put("full_ready_ms", full); result.put("open_cpu_ms", (cpuNanos() - cpuStarted) / 1e6);
        result.put("lines", source.lineCount()); result.put("after_open", process());
        var optional = JvmDocumentStorage.cacheMetrics(source);
        if (optional.isEmpty()) {
            result.put("outcome", "resident-no-paged-cache"); return result;
        }
        PagedTextMetrics before = optional.orElseThrow();
        lookup(source, Math.max(1, source.lineCount() / 4));
        PagedTextMetrics after = metrics(source);
        long added = Math.max(1L, after.interactiveCacheBytes() - before.interactiveCacheBytes());
        double averageUnits = Math.max(1.0, source.utf16Length() / (double) source.lineCount());
        long decodedUnits = Math.max(0, after.decodedUtf16Units() - before.decodedUtf16Units());
        long estimatedVisit = Math.max(added, Math.round(8 * decodedUnits + 256 * decodedUnits / averageUnits
            + 4096L * (after.decodedPages() - before.decodedPages())));
        int visits = (int)Math.min(Math.min(512, source.lineCount() - 2L),
            Math.max(4L, (workingSet + estimatedVisit - 1) / estimatedVisit));
        require(visits > 1, "enough lines for a dispersed working set");
        int[] positions = new int[visits];
        for (int index = 0; index < visits; index++)
            positions[index] = (int)((index + 1L) * (source.lineCount() - 2L) / (visits + 1L));
        result.put("dispersed_positions", positions);
        result.put("estimated_disperse_working_set_bytes", Math.multiplyExact(estimatedVisit, visits));
        result.put("working_set_exceeds_cache_limit", estimatedVisit * visits > after.cacheLimitBytes());
        result.put("cache_after_calibration", metricMap(after));
        phase(source, "first-distant-pass", positions.length, i -> positions[i]);
        for (int round = 0; round < rounds; round++)
            phase(source, "forward-revisit-" + round, positions.length, i -> positions[i]);
        phase(source, "reverse-revisit", positions.length, i -> positions[positions.length - 1 - i]);
        int scrollLines = (int)Math.min(source.lineCount() - 2L,
            Math.max(2L, Math.round(workingSet / (256 + 8 * averageUnits))));
        int scrollStart = Math.max(1, (source.lineCount() - scrollLines) / 2);
        result.put("scroll_start_line_zero_based", scrollStart); result.put("scroll_line_count", scrollLines);
        for (int round = 0; round < rounds; round++)
            phase(source, "sequential-revisit-" + round, scrollLines, i -> scrollStart + i);
        result.put("outcome", "ok"); result.put("phases", phases);
        result.put("final_cache", metricMap(metrics(source))); result.put("final_process", process());
        return result;
    }

    private void phase(ImmutableLineSource source, String name, int requests,
                       java.util.function.IntUnaryOperator position) throws Exception {
        PagedTextMetrics before = metrics(source);
        int stride = Math.max(1, (requests + 2047) / 2048);
        double[] samples = new double[(requests + stride - 1) / stride];
        long cpu = cpuNanos(), started = System.nanoTime(), sum = 0;
        for (int index = 0, sample = 0; index < requests; index++) {
            long request = System.nanoTime();
            ImmutableText text = lookup(source, position.applyAsInt(index));
            if (index % stride == 0) samples[sample++] = elapsed(request);
            sum = sum * 31 + text.length() + (text.isEmpty() ? 0 : text.charAt(0));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", name); result.put("requests", requests);
        result.put("elapsed_ms", elapsed(started)); result.put("cpu_ms", (cpuNanos() - cpu) / 1e6);
        result.put("lookup_sample_stride", stride); result.put("lookup_samples", samples.length);
        result.put("lookup_p50_ms", percentile(samples, .5)); result.put("lookup_p95_ms", percentile(samples, .95));
        result.put("content_checksum", sum); result.put("before", metricMap(before));
        result.put("after", metricMap(metrics(source))); result.put("process", process());
        phases.add(result);
    }

    private ImmutableText lookup(ImmutableLineSource source, int line) throws Exception {
        for (int attempt = 0; attempt < 8; attempt++) {
            try { return source.lineText(line); }
            catch (TextReadPendingException pending) {
                worker.submit(() -> { pending.work().read(reads); return Boolean.TRUE; }).get();
            }
        }
        throw new AssertionError("Interactive page lookup did not converge");
    }

    private static PagedTextMetrics metrics(ImmutableLineSource source) {
        return JvmDocumentStorage.cacheMetrics(source).orElseThrow();
    }

    private static Map<String, Object> metricMap(PagedTextMetrics value) {
        return Map.ofEntries(Map.entry("mode", value.resourceMode().name()),
            Map.entry("cache_target_bytes", value.cacheTargetBytes()), Map.entry("cache_limit_bytes", value.cacheLimitBytes()),
            Map.entry("interactive_cache_bytes", value.interactiveCacheBytes()), Map.entry("streaming_cache_bytes", value.streamingCacheBytes()),
            Map.entry("index_bytes", value.indexBytes()), Map.entry("interactive_hits", value.interactiveHits()),
            Map.entry("interactive_misses", value.interactiveMisses()), Map.entry("worker_hits", value.workerHits()),
            Map.entry("worker_misses", value.workerMisses()), Map.entry("decoded_pages", value.decodedPages()),
            Map.entry("decoded_utf16_units", value.decodedUtf16Units()), Map.entry("page_read_bytes", value.pageReadBytes()),
            Map.entry("interactive_evictions", value.interactiveEvictions()), Map.entry("streaming_evictions", value.streamingEvictions()));
    }

    private static Map<String, Object> process() throws Exception {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String file : List.of("status", "io")) for (String line : Files.readAllLines(Path.of("/proc/self/" + file))) {
            String[] fields = line.trim().split("\\s+");
            if (fields.length >= 2 && (file.equals("io") || List.of("VmRSS:", "VmHWM:", "VmSwap:").contains(fields[0])))
                values.put(fields[0].replace(":", "") + (file.equals("status") ? "_kib" : ""), Long.parseLong(fields[1]));
        }
        values.put("cpu_ms", cpuNanos() / 1e6);
        return values;
    }

    private static long cpuNanos() {
        return ProcessHandle.current().info().totalCpuDuration().orElseThrow().toNanos();
    }
    private static double elapsed(long start) { return (System.nanoTime() - start) / 1e6; }
    private static double percentile(double[] values, double fraction) {
        double[] sorted = values.clone(); Arrays.sort(sorted);
        return sorted[(int)Math.ceil(fraction * sorted.length) - 1];
    }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }

    private static String json(Object value) {
        if (value == null || value instanceof Number || value instanceof Boolean) return String.valueOf(value);
        if (value instanceof Map<?, ?> map) {
            List<String> entries = new ArrayList<>();
            map.forEach((key, item) -> entries.add(json(key.toString()) + ":" + json(item)));
            return "{" + String.join(",", entries) + "}";
        }
        if (value instanceof int[] array) return Arrays.toString(array);
        if (value instanceof Iterable<?> items) {
            List<String> entries = new ArrayList<>(); items.forEach(item -> entries.add(json(item)));
            return "[" + String.join(",", entries) + "]";
        }
        return "\"" + value.toString().replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
    }
}
