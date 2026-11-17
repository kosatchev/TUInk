import com.sun.management.ThreadMXBean;
import dev.tuink.core.EditorState;
import dev.tuink.core.SimpleLineBuffer;
import dev.tuink.core.TextModel;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.render.RenderPlan;
import dev.tuink.render.RenderPlanBuilder;
import dev.tuink.render.TerminalEditorTextLayout;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Opt-in render-plan allocation diagnostic using the public API shared by frozen
 * baseline and current jars. It does not rasterize cells or emulate terminal input.
 *
 * javac -cp 'INSTALL_DIST/lib/*' -d PROBE_CLASSES RenderPlanAllocationProbe.java
 * java -cp 'PROBE_CLASSES:INSTALL_DIST/lib/*' RenderPlanAllocationProbe [NEW_JSON [WARMUP=500]]
 *
 * Add JVM -XX:StartFlightRecording=filename=NEW_RECORDING.jfr,settings=profile
 * when caller-stack samples are wanted. JFR and JVM compilation can affect timing;
 * allocated bytes are current-thread totals, not retained heap or native RSS.
 */
public final class RenderPlanAllocationProbe {
    private static final int TEXT_ROWS = 20, TEXT_COLUMNS = 80;
    private static final int TERMINAL_ROWS = 22, TERMINAL_COLUMNS = 100;
    private static volatile RenderPlan lastPlan;
    private static volatile long blackhole;

    public static void main(String[] args) throws Exception {
        if (args.length > 2) throw new IllegalArgumentException("[NEW_JSON [WARMUP=500]]");
        Path output = args.length == 0 ? null : Path.of(args[0]).toAbsolutePath();
        int warmup = args.length < 2 ? 500 : Integer.parseInt(args[1]);
        if (warmup < 1 || warmup > 100_000 || output != null && Files.exists(output))
            throw new IllegalArgumentException("A bounded positive warmup and new output are required");
        var base = ManagementFactory.getThreadMXBean();
        if (!(base instanceof ThreadMXBean counters) || !counters.isThreadAllocatedMemorySupported())
            throw new IllegalStateException("This JVM does not expose thread allocation counters");
        counters.setThreadAllocatedMemoryEnabled(true);
        boolean cpu = counters.isCurrentThreadCpuTimeSupported();
        if (cpu) counters.setThreadCpuTimeEnabled(true);

        List<Map<String, Object>> samples = new ArrayList<>();
        for (String query : List.of("", "a")) {
            Fixture fixture = new Fixture(query);
            fixture.frames(warmup);
            for (int frames : new int[] {500, 1000}) {
                System.gc();
                long heapBefore = usedHeap();
                long allocated = counters.getThreadAllocatedBytes(Thread.currentThread().threadId());
                long cpuBefore = cpu ? counters.getCurrentThreadCpuTime() : 0;
                long started = System.nanoTime();
                long checksum = fixture.frames(frames);
                long elapsed = System.nanoTime() - started;
                long cpuElapsed = cpu ? counters.getCurrentThreadCpuTime() - cpuBefore : -1;
                long bytes = counters.getThreadAllocatedBytes(Thread.currentThread().threadId()) - allocated;
                System.gc();
                var sample = new LinkedHashMap<String, Object>();
                sample.put("query", query);
                sample.put("frames", frames);
                sample.put("allocated_bytes", bytes);
                sample.put("allocated_bytes_per_frame", (double) bytes / frames);
                sample.put("wall_nanos", elapsed);
                sample.put("cpu_nanos", cpuElapsed);
                sample.put("heap_before_after_gc", heapBefore);
                sample.put("heap_after_after_gc", usedHeap());
                sample.put("expected_search_spans_per_frame", query.isEmpty() ? 0 : TEXT_ROWS * TEXT_COLUMNS);
                sample.put("checksum", checksum);
                samples.add(sample);
            }
        }
        var report = new LinkedHashMap<String, Object>();
        report.put("kind", "jvm-render-plan-thread-allocation-diagnostic");
        report.put("java_runtime", System.getProperty("java.runtime.version"));
        report.put("java_vm", System.getProperty("java.vm.name"));
        report.put("jvm_arguments", ManagementFactory.getRuntimeMXBean().getInputArguments());
        report.put("heap_limit_bytes", Runtime.getRuntime().maxMemory());
        report.put("warmup_frames_per_query", warmup);
        report.put("text_rows", TEXT_ROWS);
        report.put("text_columns", TEXT_COLUMNS);
        report.put("terminal_rows", TERMINAL_ROWS);
        report.put("terminal_columns", TERMINAL_COLUMNS);
        report.put("phases", samples);
        report.put("notes", "One fixed in-memory ASCII model, query and viewport per phase. Only the status count changes. "
            + "The empty-query control uses its own identically shaped warmed builder. "
            + "Every frame validates complete visible text and search span counts; the plan escapes through a volatile field. "
            + "Warmup, forced GC, validation setup and JSON writing are outside allocation intervals. "
            + "Current-thread allocation and forced-GC heap are distinct from native RSS and UI latency. "
            + "No file reads, CellBuffer rasterization, widgets or terminal output occur in measured frames.");
        String rendered = json(report) + "\n";
        if (output != null) {
            Files.createDirectories(output.getParent());
            Files.writeString(output, rendered, StandardOpenOption.CREATE_NEW);
        }
        System.out.print(rendered);
    }

    private static final class Fixture {
        private final TextModel model;
        private final EditorState state = new EditorState();
        private final RenderPlanBuilder builder;
        private final String query;
        private int progress;

        Fixture(String query) {
            this.query = query;
            SimpleLineBuffer buffer = new SimpleLineBuffer();
            String text = "a".repeat(TEXT_COLUMNS);
            buffer.setLine(0, text);
            for (int line = 1; line < TEXT_ROWS; line++) buffer.insertLine(line, text);
            model = new TextModel(buffer);
            builder = RenderPlanBuilder.standalone(line -> List.of(), new TerminalEditorTextLayout(model));
            builder.setSyntaxHighlightingEnabled(false);
            builder.setBracketMatchingEnabled(false);
            builder.setRainbowBracketsEnabled(false);
        }

        long frames(int count) {
            long checksum = 0;
            for (int frame = 0; frame < count; frame++) {
                String status = "Found: " + ++progress;
                RenderPlan plan = builder.build(model, state, TERMINAL_ROWS, TERMINAL_COLUMNS,
                    "Render allocation diagnostic", status, query, SearchOptions.DEFAULT,
                    null, null, null, null, false, false);
                if (plan.lines().size() != TEXT_ROWS) throw new AssertionError("Viewport row count changed");
                int matches = 0;
                for (var row : plan.lines()) {
                    if (row.sequence().length() != TEXT_COLUMNS) throw new AssertionError("Visible text was clipped");
                    matches += row.spans().size();
                }
                int expected = query.isEmpty() ? 0 : TEXT_ROWS * TEXT_COLUMNS;
                if (matches != expected) throw new AssertionError("Search spans: " + matches + " != " + expected);
                if (builder.hasPendingSearchWork()) throw new AssertionError("Short visible search did not finish");
                lastPlan = plan;
                checksum += matches + status.hashCode();
            }
            blackhole = checksum;
            return checksum;
        }
    }

    private static long usedHeap() {
        return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
    }

    private static String json(Object value) {
        if (value == null) return "null";
        if (value instanceof String text) return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
        if (value instanceof Map<?, ?> map) return map.entrySet().stream()
            .map(entry -> json(entry.getKey().toString()) + ":" + json(entry.getValue()))
            .collect(java.util.stream.Collectors.joining(",", "{", "}"));
        if (value instanceof Iterable<?> values) {
            var entries = new ArrayList<String>();
            for (Object entry : values) entries.add(json(entry));
            return "[" + String.join(",", entries) + "]";
        }
        return value.toString();
    }
}
