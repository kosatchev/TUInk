import com.sun.management.ThreadMXBean;
import dev.tuink.core.SearchMatcher;
import dev.tuink.core.SearchOperationContext;
import dev.tuink.editor.search.SearchOptions;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Opt-in JVM allocation diagnostic, not a native/UI latency benchmark.
 * Compile against installDist's lib/* with javac -d PROBE_CLASSES, then run:
 * java -cp 'PROBE_CLASSES:INSTALL_DIST/lib/*' SearchAllocationProbe
 *     [NEW_JSON [ITERATIONS=5 [WARMUP=3]]]
 * stdout is JSON; NEW_JSON, when supplied, is also written with CREATE_NEW.
 * Only an 8192-byte char block backs the virtual ASCII corpus. No full match
 * list or full virtual-text String is created. Source counters add CPU work;
 * compare allocation totals here, and confirm end-user timing separately.
 */
public final class SearchAllocationProbe {
    private static final int MIB = 1 << 20, WIDTH = 120, WINDOW_BUDGET = 512;
    private static final SearchOperationContext CONTEXT = SearchOperationContext.unlimited();
    private static volatile long blackhole;
    private final Counters counters = new Counters();
    private final List<Map<String, Object>> samples = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        if (args.length > 3) throw new IllegalArgumentException("[NEW_JSON [ITERATIONS=5 [WARMUP=3]]]");
        Path output = args.length == 0 ? null : Path.of(args[0]).toAbsolutePath();
        int iterations = args.length < 2 ? 5 : Integer.parseInt(args[1]);
        int warmup = args.length < 3 ? 3 : Integer.parseInt(args[2]);
        if (iterations < 1 || iterations > 100 || warmup < 1 || warmup > 100
            || output != null && Files.exists(output)) throw new IllegalArgumentException("bounded positive rounds and a new output required");
        String report = json(new SearchAllocationProbe().run(iterations, warmup)) + "\n";
        if (output != null) {
            Files.createDirectories(output.getParent());
            Files.writeString(output, report, StandardOpenOption.CREATE_NEW);
        }
        System.out.print(report);
    }

    private Map<String, Object> run(int iterations, int warmup) {
        var report = new LinkedHashMap<String, Object>();
        report.put("kind", "jvm-search-thread-allocation-diagnostic");
        report.put("java_version", System.getProperty("java.version"));
        report.put("java_runtime", System.getProperty("java.runtime.version"));
        report.put("java_vm", System.getProperty("java.vm.name"));
        report.put("jvm_arguments", ManagementFactory.getRuntimeMXBean().getInputArguments());
        report.put("heap_limit_bytes", Runtime.getRuntime().maxMemory());
        report.put("search_operation_context", "unlimited aggregate work; normal compilation/scratch admission still applies");
        report.put("thread_id", counters.threadId);
        report.put("thread_allocations_available", counters.allocations);
        report.put("thread_cpu_available", counters.cpu);
        report.put("iterations", iterations); report.put("warmup_rounds", warmup);
        report.put("notes", "Current-thread cumulative allocations, not live heap/RSS; GC does not erase allocated bytes. "
            + "Compilation and new-scanner allocations have separate phases. Compilation preflight is admission, not allocation. "
            + "ASCII units equal nominal UTF-8 bytes; virtual text is not a file. Counters add identical per-char overhead. "
            + "Cached-window phases reuse the preceding scanner; fresh phases include its construction. "
            + "Warmup and JSON/validation allocation are outside measured intervals; counter_control shows measurement overhead. "
            + "Only a bounded visible match list is permitted; virtual-text materialization is forbidden.");
        var source = new VirtualText(100 * MIB);
        sample("counter_control", "", source, () -> 0);
        SearchMatcher[] matchers = new SearchMatcher[2];
        String[] queries = {"a", "z"};
        for (int query = 0; query < queries.length; query++) {
            final int slot = query;
            String text = queries[query];
            var compiled = sample("compile_first_query_use", text, source, () -> {
                matchers[slot] = SearchMatcher.compile(text, SearchOptions.DEFAULT, CONTEXT); return 1;
            });
            compilationAllowance(compiled);
        }
        for (int round = 0; round < warmup; round++) {
            for (int query = 0; query < queries.length; query++) {
                SearchMatcher.compile(queries[query], SearchOptions.DEFAULT, CONTEXT);
                require(matchers[query].countMatchesLong(source, CONTEXT) == (query == 0 ? source.length() : 0), "warmup count");
                for (int size : new int[] {MIB, 8 * MIB}) {
                    var line = source.prefix(size);
                    var scanner = matchers[query].windowScanner();
                    var found = scanner.findIntersecting(line, size - 1024, size - 1024 + WIDTH, WINDOW_BUDGET, CONTEXT);
                    checkWindow(found, scanner, size - 1024, query == 0);
                    scanner.findIntersecting(line, size - 1024, size - 1024 + WIDTH, WINDOW_BUDGET, CONTEXT);
                }
            }
        }
        for (int round = 0; round < iterations; round++) {
            // Reverse order on alternate rounds to expose a consistent order bias.
            for (int index = 0; index < queries.length; index++) {
                int query = (round & 1) == 0 ? index : 1 - index;
                final int slot = query;
                String text = queries[query];
                var compiled = sample("compile_warm", text, source, () -> {
                    matchers[slot] = SearchMatcher.compile(text, SearchOptions.DEFAULT, CONTEXT); return 1;
                });
                compiled.put("round", round); compilationAllowance(compiled);
                SearchMatcher matcher = matchers[query];
                var count = sample("countMatchesLong", text, source, () -> matcher.countMatchesLong(source, CONTEXT));
                long expected = query == 0 ? source.length() : 0;
                require(((Long) count.get("result")) == expected, "measured count");
                count.put("expected_count", expected); count.put("round", round);
                for (int size : new int[] {MIB, 8 * MIB}) {
                    var line = source.prefix(size);
                    var window = new Window();
                    int start = size - 1024;
                    var fresh = sample("windowScanner_fresh_far_viewport", text, line, () -> {
                        window.scanner = matcher.windowScanner();
                        window.matches = window.scanner.findIntersecting(line, start, start + WIDTH, WINDOW_BUDGET, CONTEXT);
                        return window.matches.size();
                    });
                    checkWindow(window.matches, window.scanner, start, query == 0);
                    windowMetrics(fresh, window.scanner, 0, start, query == 0, round);
                    long scanned = window.scanner.scannedCodePoints();
                    var cached = sample("windowScanner_cached_same_viewport", text, line, () -> {
                        window.matches = window.scanner.findIntersecting(line, start, start + WIDTH, WINDOW_BUDGET, CONTEXT);
                        return window.matches.size();
                    });
                    checkWindow(window.matches, window.scanner, start, query == 0);
                    windowMetrics(cached, window.scanner, scanned, start, query == 0, round);
                }
            }
        }
        report.put("virtual_base_char_array_bytes", 4096 * Character.BYTES);
        report.put("virtual_count_utf16_units", source.length());
        report.put("samples", samples); report.put("blackhole", blackhole);
        return report;
    }

    private Map<String, Object> sample(String phase, String query, VirtualText source, LongSupplier action) {
        long reads = source.work.charAt, slices = source.work.subSequence;
        long admitted = Math.max(0, Runtime.getRuntime().maxMemory()
            - (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())) / 2;
        long allocated = counters.allocated(), cpu = counters.cpu(), started = System.nanoTime();
        long result = action.getAsLong();
        long wall = System.nanoTime() - started, usedCpu = counters.cpu(), usedAllocation = counters.allocated();
        blackhole ^= result;
        var row = new LinkedHashMap<String, Object>();
        row.put("phase", phase); row.put("query", query); row.put("source_utf16_units", source.length());
        row.put("nominal_ascii_utf8_bytes", source.length()); row.put("result", result);
        row.put("allocated_bytes", delta(allocated, usedAllocation)); row.put("cpu_nanos", delta(cpu, usedCpu));
        row.put("wall_nanos", wall); row.put("char_at_calls", source.work.charAt - reads);
        row.put("subsequence_calls", source.work.subSequence - slices);
        if (phase.startsWith("compile_")) row.put("compilation_admission_heap_estimate_bytes", admitted);
        samples.add(row); return row;
    }

    private static void compilationAllowance(Map<String, Object> row) {
        // Current SearchMatcher literal preflight: 128 KiB fixed + 12/code point.
        // Keep this visibly separate from ThreadMXBean's actual allocation total.
        row.put("compilation_preflight_model_bytes", 128 * 1024 + 12);
    }

    private static void windowMetrics(Map<String, Object> row, SearchMatcher.WindowScanner scanner,
        long before, int start, boolean dense, int round) {
        row.put("round", round); row.put("viewport_start_utf16", start); row.put("viewport_width_utf16", WIDTH);
        row.put("expected_count", dense ? WIDTH : 0); row.put("maximum_code_points_per_call", WINDOW_BUDGET);
        row.put("scanned_code_points", scanner.scannedCodePoints() - before);
        row.put("scanner_retained_bytes_estimate", scanner.retainedBytes());
        row.put("pending", scanner.pending()); row.put("refused", scanner.refused());
    }

    private static void checkWindow(List<SearchMatcher.Match> found, SearchMatcher.WindowScanner scanner, int start, boolean dense) {
        require(!scanner.pending() && !scanner.refused(), "viewport completed without refusal");
        require(found.size() == (dense ? WIDTH : 0), "visible count");
        for (int i = 0; i < found.size(); i++)
            require(found.get(i).startUtf16() == start + i && found.get(i).endUtf16() == start + i + 1, "visible offsets");
    }

    private static Long delta(long before, long after) { return before < 0 || after < 0 ? null : after - before; }
    private static void require(boolean condition, String detail) { if (!condition) throw new AssertionError(detail); }
    private static final class Window { SearchMatcher.WindowScanner scanner; List<SearchMatcher.Match> matches; }
    private static final class Work { long charAt, subSequence; }

    /** Immutable content, shared tiny array; only diagnostic work counters mutate. */
    private static final class VirtualText implements CharSequence {
        private final char[] block;
        private final int length, offset;
        private final Work work;
        VirtualText(int length) { this(new char[4096], length, 0, new Work()); Arrays.fill(block, 'a'); }
        private VirtualText(char[] block, int length, int offset, Work work) {
            this.block = block; this.length = length; this.offset = offset; this.work = work;
        }
        VirtualText prefix(int size) { return new VirtualText(block, size, offset, work); }
        @Override public int length() { return length; }
        @Override public char charAt(int index) {
            if (index < 0 || index >= length) throw new IndexOutOfBoundsException(index);
            work.charAt++; return block[(offset + index) & (block.length - 1)];
        }
        @Override public CharSequence subSequence(int start, int end) {
            if (start < 0 || end < start || end > length) throw new IndexOutOfBoundsException();
            work.subSequence++; return new VirtualText(block, end - start, offset + start, work);
        }
        @Override public String toString() { throw new UnsupportedOperationException("Virtual corpus materialization is forbidden"); }
    }

    private static final class Counters {
        final long threadId = Thread.currentThread().getId();
        final java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        final ThreadMXBean allocationBean = bean instanceof ThreadMXBean extended ? extended : null;
        final boolean allocations, cpu;
        Counters() {
            try { if (allocationBean != null && allocationBean.isThreadAllocatedMemorySupported()) allocationBean.setThreadAllocatedMemoryEnabled(true); }
            catch (SecurityException | UnsupportedOperationException unavailable) { /* Report null measurements. */ }
            try { if (bean.isCurrentThreadCpuTimeSupported()) bean.setThreadCpuTimeEnabled(true); }
            catch (SecurityException | UnsupportedOperationException unavailable) { /* Report null measurements. */ }
            allocations = allocationBean != null && allocationBean.isThreadAllocatedMemorySupported() && allocationBean.isThreadAllocatedMemoryEnabled();
            cpu = bean.isCurrentThreadCpuTimeSupported() && bean.isThreadCpuTimeEnabled();
        }
        long allocated() { return allocations ? allocationBean.getThreadAllocatedBytes(threadId) : -1; }
        long cpu() { return cpu ? bean.getCurrentThreadCpuTime() : -1; }
    }

    private static String json(Object value) {
        if (value == null) return "null";
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        if (value instanceof Map<?, ?> map) {
            var entries = new ArrayList<String>();
            map.forEach((key, item) -> entries.add(json(key.toString()) + ":" + json(item)));
            return "{" + String.join(",", entries) + "}";
        }
        if (value instanceof Iterable<?> values) {
            var entries = new ArrayList<String>(); for (Object item : values) entries.add(json(item));
            return "[" + String.join(",", entries) + "]";
        }
        var text = new StringBuilder("\"");
        for (char c : value.toString().toCharArray()) {
            if (c == '"' || c == '\\') text.append('\\').append(c);
            else if (c < 0x20) text.append(String.format("\\u%04x", (int) c));
            else text.append(c);
        }
        return text.append('"').toString();
    }
}
