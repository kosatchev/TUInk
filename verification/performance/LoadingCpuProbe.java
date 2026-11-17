package dev.tuink.storage.jvm;

import com.sun.management.ThreadMXBean;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.StorageOperation;
import java.io.BufferedInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.Recording;

/**
 * Opt-in full storage-open CPU/JFR diagnostic. No native RSS or UI latency claim.
 * Run the identical helper with frozen before/after jars and a fresh output directory.
 * Isolated copy/hash/decode/index phases are NOT an additive decomposition of full-open.
 */
public final class LoadingCpuProbe {
    @Name("tuink.LoadingCpuPhase") @Label("Loading CPU diagnostic phase")
    static final class PhaseEvent extends Event { @Label("Phase") String phase; }

    private final ThreadMXBean counters = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private final List<Map<String, Object>> phases = new ArrayList<>();
    private Path input, output;
    private Charset charset;
    private int bom;
    private long bytes;
    private String originalSha;
    private Oracle oracle;

    public static void main(String[] args) throws Exception {
        if (args.length < 4 || args.length > 6) throw new IllegalArgumentException(
            "NEW_OUTPUT INPUT OPEN_MODE EXPECTED_CHARSET [REPEATS=3] [profile|timing]");
        var probe = new LoadingCpuProbe();
        probe.output = Path.of(args[0]).toAbsolutePath();
        probe.input = Path.of(args[1]).toAbsolutePath();
        int repeats = args.length >= 5 ? Integer.parseInt(args[4]) : 3;
        String profiling = args.length >= 6 ? args[5] : "profile";
        if (repeats < 1 || repeats > 10 || !List.of("profile", "timing").contains(profiling))
            throw new IllegalArgumentException("repeats must be 1..10 and mode profile|timing");
        if (Files.exists(probe.output)) throw new IllegalArgumentException("Output must be new");
        Files.createDirectories(probe.output);
        probe.run(DocumentOpenMode.valueOf(args[2]), Charset.forName(args[3]), repeats, profiling.equals("profile"));
    }

    private void run(DocumentOpenMode mode, Charset expected, int repeats, boolean profiling) throws Exception {
        counters.setThreadCpuTimeEnabled(true);
        counters.setThreadAllocatedMemoryEnabled(true);
        BasicFileAttributes before = Files.readAttributes(input, BasicFileAttributes.class);
        bytes = before.size();
        originalSha = sha(input);
        charset = expected;
        byte[] first;
        try (InputStream raw = Files.newInputStream(input)) { first = raw.readNBytes(3); }
        bom = expected.equals(StandardCharsets.UTF_8) && first.length >= 3
            && first[0] == (byte) 0xef && first[1] == (byte) 0xbb && first[2] == (byte) 0xbf ? 3
            : expected.equals(StandardCharsets.UTF_16LE) || expected.equals(StandardCharsets.UTF_16BE) ? 2 : 0;
        oracle = reference(); // Independent strict decoding and canonical SHA, outside measurement.
        try (Recording recording = profiling ? recording() : null) {
            if (recording != null) recording.start();
            for (int round = 0; round < repeats; round++) {
                DocumentLoad[] loaded = new DocumentLoad[1];
                sample("full-open-" + round, () -> {
                    var resource = JvmDocumentStorage.resource(input);
                    loaded[0] = resource.storage().load(resource, mode, false,
                        new DocumentOpenContext(ResourceMode.AUTO, StorageOperation.untracked(), true));
                    return loaded[0].source() == null ? loaded[0].lines().size() : loaded[0].source().lineCount();
                });
                try { validate(loaded[0]); }
                finally {
                    // Read-only probe owns the result and never publishes it to a session.
                    if (loaded[0].source() instanceof PagedFileText paged) paged.discardUnpublished();
                }
            }
            for (int round = 0; round < repeats; round++) {
                Path copy = output.resolve("copy-" + round + ".bin");
                sample("copy-only-" + round, () -> copy(copy));
                require(sha(copy).equals(originalSha), "copy SHA");
                Files.delete(copy);
                sample("sha-only-" + round, () -> {
                    require(sha(input).equals(originalSha), "hash-only SHA");
                    return bytes;
                });
                sample("decode-only-" + round, this::decode);
                sample("index-only-" + round, () -> {
                    try (InputStream stream = new BufferedInputStream(Files.newInputStream(input), 64 * 1024)) {
                        var index = PagedTextIndex.scan(stream, charset, bom, bytes, Integer.MAX_VALUE / 2L,
                            StorageOperation.untracked());
                        require(index.byteSize == bytes && index.lineCount == oracle.lines
                            && index.utf16Length == oracle.units, "index metadata");
                        return index.lineCount;
                    }
                });
            }
            if (recording != null) {
                recording.stop();
                recording.dump(output.resolve("cpu.jfr"));
            }
        }
        BasicFileAttributes after = Files.readAttributes(input, BasicFileAttributes.class);
        require(before.size() == after.size() && java.util.Objects.equals(before.fileKey(), after.fileKey())
            && before.lastModifiedTime().equals(after.lastModifiedTime()) && originalSha.equals(sha(input)),
            "input unchanged bytes/SHA/identity");
        var report = new LinkedHashMap<String, Object>();
        report.put("kind", "jvm-loading-cpu-diagnostic");
        report.put("java", System.getProperty("java.runtime.version"));
        report.put("jvm_arguments", ManagementFactory.getRuntimeMXBean().getInputArguments());
        report.put("heap_limit", Runtime.getRuntime().maxMemory());
        report.put("input", input.toString()); report.put("input_bytes", bytes); report.put("input_sha256", originalSha);
        report.put("input_file_key", String.valueOf(before.fileKey())); report.put("input_unchanged", true);
        report.put("open_mode", mode.name()); report.put("expected_charset", charset.name());
        report.put("canonical_sha256", oracle.sha); report.put("logical_lines", oracle.lines);
        report.put("utf16_units_excluding_separators", oracle.units); report.put("jfr_enabled", profiling);
        report.put("repeats", repeats); report.put("phases", phases); report.put("outcome", "ok");
        report.put("notes", "Full-open uses production preview, policy, capture, SHA, strict decoding, index and first/last pages. "
            + "Independent strict reference + every complete loaded cursor verify canonical SHA and metadata outside timed phases. "
            + "Copy/hash/decode/index diagnostic phases are independent passes, NOT additive or physical-device I/O measurements. "
            + "CPU is current thread and process; JFR samples change execution cost. No UI/native/cold-cache claim.");
        Files.writeString(output.resolve("result.json"), json(report) + "\n", StandardOpenOption.CREATE_NEW);
        System.out.println(json(report));
    }

    private static Recording recording() {
        var recording = new Recording();
        recording.enable(PhaseEvent.class);
        recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(10)).withStackTrace();
        recording.enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(10)).withStackTrace();
        recording.enable("jdk.FileRead").withThreshold(Duration.ZERO).withStackTrace();
        recording.enable("jdk.FileWrite").withThreshold(Duration.ZERO).withStackTrace();
        recording.enable("jdk.GarbageCollection");
        return recording;
    }

    private void sample(String name, Action action) throws Exception {
        System.gc(); // Outside measured interval; diagnostic uses an identical protocol before/after.
        var event = new PhaseEvent(); event.phase = name; event.begin();
        long tid = Thread.currentThread().threadId();
        long allocated = counters.getThreadAllocatedBytes(tid), cpu = counters.getCurrentThreadCpuTime();
        long process = processCpu(), start = System.nanoTime();
        long result = action.run();
        long wall = System.nanoTime() - start, processElapsed = processCpu() - process;
        long cpuElapsed = counters.getCurrentThreadCpuTime() - cpu;
        long allocations = counters.getThreadAllocatedBytes(tid) - allocated;
        event.end(); event.commit();
        phases.add(Map.of("phase", name, "result", result, "thread_cpu_nanos", cpuElapsed,
            "process_cpu_nanos", processElapsed, "wall_nanos", wall, "allocated_bytes", allocations));
    }

    private long copy(Path target) throws Exception {
        long count = 0;
        try (InputStream stream = Files.newInputStream(input);
             FileChannel out = FileChannel.open(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = stream.read(buffer)) >= 0) {
                ByteBuffer chunk = ByteBuffer.wrap(buffer, 0, read);
                while (chunk.hasRemaining()) out.write(chunk);
                count += read;
            }
        }
        require(count == bytes, "copied byte size");
        return count;
    }

    private long decode() throws Exception {
        long units = 0;
        try (var reader = reader()) {
            char[] chars = new char[8192]; int read;
            while ((read = reader.read(chars)) >= 0) units += read;
        }
        require(units == oracle.decodedUnits, "decoded UTF-16 units");
        return units;
    }

    private java.io.Reader reader() throws Exception {
        InputStream stream = new BufferedInputStream(Files.newInputStream(input), 64 * 1024);
        try { stream.skipNBytes(bom); }
        catch (Exception failure) { stream.close(); throw failure; }
        return new InputStreamReader(stream, charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT));
    }

    private record Oracle(String sha, long lines, long units, long decodedUnits) {}
    private Oracle reference() throws Exception {
        MessageDigest digest = FileBaseline.digest();
        long lines = 1, units = 0, decoded = 0;
        boolean cr = false;
        try (var reader = reader(); Writer out = new OutputStreamWriter(
            new DigestOutputStream(OutputStream.nullOutputStream(), digest), StandardCharsets.UTF_8)) {
            char[] chars = new char[8192]; int read;
            while ((read = reader.read(chars)) >= 0) {
                decoded += read;
                int start = 0;
                for (int at = 0; at < read; at++) {
                    char c = chars[at];
                    if (c != '\r' && c != '\n') {
                        cr = false; units++; continue;
                    }
                    out.write(chars, start, at - start); start = at + 1;
                    if (c != '\n' || !cr) { out.write('\n'); lines++; }
                    cr = c == '\r';
                }
                out.write(chars, start, read - start);
            }
        }
        return new Oracle(HexFormat.of().formatHex(digest.digest()), lines, units, decoded);
    }

    private void validate(DocumentLoad load) throws Exception {
        require(load.metadata().charset().equals(charset), "loaded charset");
        var baseline = JvmDocumentStorage.baselineOf(load.baseline());
        require(baseline.byteSize() == bytes && baseline.sha256().equals(originalSha), "complete source fingerprint");
        MessageDigest digest = FileBaseline.digest();
        long lines = 0, units = 0;
        try (Writer out = new OutputStreamWriter(new DigestOutputStream(OutputStream.nullOutputStream(), digest),
                StandardCharsets.UTF_8)) {
            if (load.source() != null) {
                require(load.source().lineCount() == oracle.lines && load.source().utf16Length() == oracle.units,
                    "loaded source metadata");
                try (var cursor = load.source().openLineCursor(0, load.source().lineCount(), StorageOperation.untracked())) {
                    while (cursor.next()) {
                        if (lines++ > 0) out.write('\n');
                        String text = cursor.line().toString(); units += text.length(); out.write(text);
                    }
                }
            } else {
                for (String text : load.lines()) {
                    if (lines++ > 0) out.write('\n');
                    units += text.length(); out.write(text);
                }
            }
        }
        require(lines == oracle.lines && units == oracle.units
            && HexFormat.of().formatHex(digest.digest()).equals(oracle.sha), "full logical content SHA");
    }

    private static String sha(Path path) throws Exception {
        MessageDigest digest = FileBaseline.digest();
        try (InputStream stream = Files.newInputStream(path)) {
            byte[] buffer = new byte[64 * 1024]; int read;
            while ((read = stream.read(buffer)) >= 0) digest.update(buffer, 0, read);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
    private static long processCpu() { return ProcessHandle.current().info().totalCpuDuration().orElseThrow().toNanos(); }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    @FunctionalInterface private interface Action { long run() throws Exception; }
    private static String json(Object value) {
        if (value == null || value instanceof Number || value instanceof Boolean) return String.valueOf(value);
        if (value instanceof Map<?, ?> map) return map.entrySet().stream()
            .map(entry -> json(entry.getKey().toString()) + ":" + json(entry.getValue()))
            .collect(java.util.stream.Collectors.joining(",", "{", "}"));
        if (value instanceof Iterable<?> values) {
            var items = new ArrayList<String>(); for (Object entry : values) items.add(json(entry));
            return "[" + String.join(",", items) + "]";
        }
        return "\"" + value.toString().replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
    }
}
