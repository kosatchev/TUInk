package dev.tuink.storage.jvm;

import com.sun.management.ThreadMXBean;
import dev.tuink.core.SearchMatcher;
import dev.tuink.core.SearchOperationContext;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.StorageOperation;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jdk.jfr.Recording;

/** Opt-in real-provider JVM allocations/JFR; not native RSS or UI timing. */
public final class StorageAllocationProbe {
    private final ThreadMXBean counters = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private final long thread = Thread.currentThread().threadId();
    private final List<Map<String, Object>> phases = new ArrayList<>();
    private final List<ImmutableText> viewport = new ArrayList<>();
    private ImmutableLineSource source;
    private String mode;

    public static void main(String[] args) throws Exception {
        if (args.length < 3 || args.length > 4)
            throw new IllegalArgumentException("NEW_OUTPUT CORPUS EXPECTED_DENSE_COUNT [legacy|cursor|prefix]");
        Path output = Path.of(args[0]).toAbsolutePath(), input = Path.of(args[1]).toAbsolutePath();
        if (Files.exists(output)) throw new IllegalArgumentException("Output must be new");
        Files.createDirectories(output);
        new StorageAllocationProbe().run(output, input, Long.parseLong(args[2]), args.length == 3 ? "legacy" : args[3]);
    }

    private void run(Path output, Path input, long expected, String mode) throws Exception {
        if (!List.of("legacy", "cursor", "prefix").contains(mode)) throw new IllegalArgumentException("Unknown read mode");
        this.mode = mode;
        counters.setThreadAllocatedMemoryEnabled(true);
        counters.setThreadCpuTimeEnabled(true);
        try (var recording = new Recording()) {
            recording.enable("jdk.ObjectAllocationSample").withStackTrace();
            recording.enable("jdk.ObjectAllocationOutsideTLAB").withStackTrace();
            recording.start();
            sample("prepare", () -> {
                var loaded = PagedFileText.load(JvmDocumentStorage.resource(input), input,
                    DocumentOpenMode.UTF_8, Files.size(input), StorageOperation.untracked(),
                    output.resolve("cache"), ResourceMode.AUTO);
                source = loaded.source();
                return source.lineCount();
            });
            sample("retain-viewport", () -> {
                for (int line = 1; line < Math.min(source.lineCount(), 25); line++)
                    viewport.add(mode.equals("prefix") ? CurrentReaders.prefix(source, line)
                        : source.readLine(line, StorageOperation.untracked()));
                return viewport.stream().mapToLong(ImmutableText::length).sum();
            });
            for (String query : List.of("a", "SEARCH_RARE_EOF", "NOT_PRESENT_42")) {
                source.releaseRebuildableCaches();
                SearchMatcher matcher = SearchMatcher.compile(query, new SearchOptions(true, SearchOptions.MatchMode.SUBSTRING));
                long found = sample("count:" + query, () -> count(matcher));
                long wanted = query.equals("a") ? expected : query.equals("SEARCH_RARE_EOF") ? 1 : 0;
                if (found != wanted) throw new AssertionError(query + ": " + found + " != " + wanted);
            }
            viewport.clear(); source.releaseRebuildableCaches();
            sample("released-viewport", () -> 0);
            recording.stop(); recording.dump(output.resolve("allocations.jfr"));
        }
        var report = new LinkedHashMap<String, Object>();
        report.put("kind", "jvm-real-storage-allocation-diagnostic");
        report.put("java", System.getProperty("java.runtime.version"));
        report.put("jvm_arguments", ManagementFactory.getRuntimeMXBean().getInputArguments());
        report.put("heap_limit", Runtime.getRuntime().maxMemory());
        report.put("input", input.toString()); report.put("input_bytes", Files.size(input));
        report.put("mode", mode);
        report.put("expected_dense_count", expected); report.put("phases", phases);
        report.put("case_insensitive", true);
        report.put("notes", "Current-thread allocations; forced-GC heap includes retained provider caches and JFR. "
            + "JFR profile changes execution cost. No native RSS/UI claim. Source is an immutable private disk snapshot.");
        Files.writeString(output.resolve("result.json"), json(report) + "\n");
        System.out.println(json(report));
    }

    private long count(SearchMatcher matcher) throws Exception {
        if (!mode.equals("legacy")) return CurrentReaders.count(source, matcher);
        long total = 0;
        var operation = StorageOperation.untracked();
        var context = SearchOperationContext.unlimited();
        for (int line = 0; line < source.lineCount(); line++)
            total += matcher.countMatchesLong(source.readLine(line, operation), context);
        return total;
    }

    // Optional new API linkage is isolated so legacy mode also runs with the old baseline jars.
    private static final class CurrentReaders {
        static ImmutableText prefix(ImmutableLineSource source, int line) throws Exception {
            return source instanceof dev.tuink.editor.document.PrefixLineSource prefixes
                ? prefixes.readLinePrefix(line, 8192, StorageOperation.untracked()).text()
                : source.readLine(line, StorageOperation.untracked());
        }
        static long count(ImmutableLineSource source, SearchMatcher matcher) throws Exception {
            var counter = matcher.lineCounter();
            long count = 0;
            try (var lines = source.openLineCursor(0, source.lineCount(), StorageOperation.untracked())) {
                while (lines.next()) count += counter.count(lines.line(), SearchOperationContext.unlimited());
            }
            return count;
        }
    }

    private long sample(String name, Action action) throws Exception {
        System.gc();
        var work = ImmutableText.work();
        long allocated = counters.getThreadAllocatedBytes(thread), cpu = counters.getCurrentThreadCpuTime();
        long started = System.nanoTime(), result = action.run(), wall = System.nanoTime() - started;
        long allocation = counters.getThreadAllocatedBytes(thread) - allocated;
        long usedCpu = counters.getCurrentThreadCpuTime() - cpu;
        var after = ImmutableText.work();
        System.gc();
        var row = new LinkedHashMap<String, Object>();
        row.put("phase", name); row.put("result", result); row.put("allocated_bytes", allocation);
        row.put("cpu_nanos", usedCpu); row.put("wall_nanos", wall);
        row.put("heap_used_after_gc", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        row.put("copied_code_units", after.copiedCodeUnits() - work.copiedCodeUnits());
        row.put("tree_nodes", after.allocatedNodes() - work.allocatedNodes());
        row.put("materialized_code_units", after.materializedCodeUnits() - work.materializedCodeUnits());
        phases.add(row);
        return result;
    }

    @FunctionalInterface private interface Action { long run() throws Exception; }
    private static String json(Object value) {
        if (value == null) return "null";
        if (value instanceof String text) return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
        if (value instanceof Map<?, ?> map) return map.entrySet().stream()
            .map(entry -> json(entry.getKey().toString()) + ":" + json(entry.getValue()))
            .collect(java.util.stream.Collectors.joining(",", "{", "}"));
        if (value instanceof Iterable<?> values) {
            var entries = new ArrayList<String>(); for (Object entry : values) entries.add(json(entry));
            return String.join(",", entries).transform(text -> "[" + text + "]");
        }
        return value.toString();
    }
}
