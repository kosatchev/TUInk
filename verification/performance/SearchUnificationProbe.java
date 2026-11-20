import com.sun.management.ThreadMXBean;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NotesSearch;
import dev.tuink.project.search.ProjectSearch;
import dev.tuink.project.search.jvm.JvmSearchSources;
import dev.tuink.storage.jvm.FileBaseline;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Compile ONCE against the immutable baseline jars; run the same class files with both runtimes. */
public final class SearchUnificationProbe {
    private static final int NOTES = 32, LINES = 768, WARMUPS = 3, SAMPLES = 5;
    private static final List<String> QUERIES = List.of("needle", "σίσυφος", "absent-probe");
    private final ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private final com.sun.management.OperatingSystemMXBean operating =
        (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private final List<Map<String, Object>> rows = new ArrayList<>();
    private final Map<String, List<String>> oracles = new LinkedHashMap<>();
    private final List<Path> notes = new ArrayList<>();
    private Path corpus;
    private Map<String, Object> sourceBefore;

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("NEW_OUTPUT_JSON CORPUS");
        Path output = Path.of(args[0]).toAbsolutePath().normalize();
        if (Files.exists(output)) throw new IOException("Refusing to overwrite " + output);
        Files.createDirectories(output.getParent());
        new SearchUnificationProbe().run(output, Path.of(args[1]).toAbsolutePath().normalize());
    }

    private void run(Path output, Path root) throws Exception {
        corpus = root;
        Files.createDirectories(corpus);
        threads.setThreadCpuTimeEnabled(true); threads.setThreadAllocatedMemoryEnabled(true);
        prepare();
        Map<String, Object> runtimeBefore = runtime();
        sourceBefore = sourceProofs();
        var result = new LinkedHashMap<String, Object>();
        Throwable failure = null;
        try {
            for (String mode : List.of("notes", "files")) {
                for (int round = 0; round < WARMUPS; round++)
                    for (String query : QUERIES) sample(mode, query, round, true);
                for (int round = 0; round < SAMPLES; round++)
                    for (String query : QUERIES) sample(mode, query, round, false);
            }
            Map<String, Object> after = sourceProofs();
            Map<String, Object> runtimeAfter = runtime();
            require(sourceBefore.equals(after), "source bytes, identity and mtime remain unchanged");
            require(runtimeBefore.equals(runtimeAfter), "runtime jars and helper bytecode remain unchanged");
            result.put("source_after", after); result.put("runtime_after", runtimeAfter);
            result.put("accepted", true);
        } catch (Throwable problem) {
            failure = problem; result.put("accepted", false); result.put("failure", problem.toString());
        } finally {
            result.put("kind", "paired-synchronous-search-engine");
            result.put("java", System.getProperty("java.runtime.version"));
            result.put("max_heap_bytes", Runtime.getRuntime().maxMemory());
            result.put("corpus", corpus.toString());
            result.put("configuration", Map.of("notes", NOTES, "text_files", NOTES, "body_lines_per_file", LINES,
                "warmups_per_query", WARMUPS, "samples_per_query", SAMPLES, "queries", QUERIES));
            result.put("runtime_before", runtimeBefore); result.put("source_before", sourceBefore);
            result.put("cpu_affinity", procStatus().getOrDefault("Cpus_allowed_list", "unknown"));
            result.put("samples", rows); result.put("summary", summary());
            result.put("limitations", List.of(
                "Synchronous engine and adapters only; no terminal, coordinator or Preview measurement.",
                "Strict case-sensitive queries only; Regex/Wildcard/Word semantics are unit-tested separately.",
                "All measured runs follow corpus creation/hash proof and warmups: warm OS cache, not cold disk.",
                "Source reads count one complete provider read, not individual read syscalls; bytes count verified input bytes.",
                "/proc IO includes metric reads and runtime activity; read_bytes zero does not prove no logical file reads.",
                "RSS/HWM includes JVM, JIT, GC and earlier phases; no per-scenario retained-RAM or cap claim.",
                "Allocation/thread CPU are the synchronous engine thread; process CPU includes JVM background threads."));
            Files.writeString(output, json(result) + "\n", StandardOpenOption.CREATE_NEW);
        }
        System.out.println(json(Map.of("output", output.toString(), "accepted", failure == null, "samples", rows.size(), "summary", summary())));
        if (failure != null) throw new AssertionError("Probe failed; see " + output, failure);
    }

    private void prepare() throws Exception {
        for (String mode : List.of("notes", "files")) for (String query : QUERIES) oracles.put(mode + ":" + query, new ArrayList<>());
        for (int note = 0; note < NOTES; note++) {
            String stem = String.format("note-%02d", note), title = (note % 4 == 0 ? "needle " : "") + "Topic " + note;
            String prefix = "\uFEFF---\r\ntitle: '" + title + "'\r\ntags: [probe]\r\ncustom: 'needle excluded metadata'\r\n---\r\n";
            var body = new StringBuilder();
            for (int line = 0; line < LINES; line++) {
                String text = "row " + line + " document " + note + " plain αβγ résumé"
                    + (line % 31 == 0 ? " needle" : "") + (line % 47 == 0 ? " σίσυφος" : "") + " 😀 café end";
                int offset = prefix.length() + body.length();
                for (String query : QUERIES) {
                    addOracle("notes", query, stem + ".md", "BODY", text, offset, -1);
                    addOracle("files", query, stem + ".txt", "SOURCE", text, 0, line);
                }
                body.append(text).append("\r\n");
            }
            for (String query : QUERIES) addOracle("notes", query, stem + ".md", "TITLE", title, 0, -1);
            Path md = corpus.resolve(stem + ".md"), txt = corpus.resolve(stem + ".txt");
            putCorpus(md, prefix + body); putCorpus(txt, body.toString()); notes.add(md);
        }
        for (List<String> values : oracles.values()) Collections.sort(values);
        try (var paths = Files.list(corpus)) { require(paths.count() == NOTES * 2L, "corpus contains exactly the expected files"); }
    }
    private static void putCorpus(Path path, String text) throws Exception {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (!Files.exists(path)) Files.write(path, bytes, StandardOpenOption.CREATE_NEW);
        require(Files.size(path) == bytes.length && sha(Files.readAllBytes(path)).equals(sha(bytes)), "deterministic corpus " + path);
    }
    private void addOracle(String mode, String query, String id, String kind, String text, int base, int line) {
        for (int offset = text.indexOf(query); offset >= 0; offset = text.indexOf(query, offset + query.length()))
            oracles.get(mode + ":" + query).add(signature(id, kind, line, base + offset, base + offset + query.length()));
    }

    private static final class Counters { long reads, bytes, parses; }
    private static final class Hits {
        final List<NotesSearch.Hit> notes = new ArrayList<>();
        final List<ProjectSearch.Match> files = new ArrayList<>();
        NotesSearch.Finished notesFinished;
        ProjectSearch.Finished filesFinished;
    }
    private void search(String mode, String query, Counters counters, Hits hits) {
        if (mode.equals("notes")) {
            List<NotesSearch.Source> sources = new ArrayList<>();
            for (Path path : notes) sources.add(new NotesSearch.Source() {
                public String id() { return path.getFileName().toString(); }
                public NotesSearch.Input read(NotesSearch.Control control) throws IOException {
                    control.checkpoint(); BasicFileAttributes before = attributes(path);
                    counters.reads++; String raw = Files.readString(path, StandardCharsets.UTF_8);
                    byte[] bytes = raw.getBytes(StandardCharsets.UTF_8); counters.bytes += bytes.length;
                    String fingerprint = digest(bytes);
                    counters.parses++; NoteDocument parsed = NoteDocument.parse(raw, path.getFileName().toString());
                    BasicFileAttributes after = attributes(path);
                    require(before.size() == bytes.length && before.size() == after.size()
                        && before.lastModifiedTime().equals(after.lastModifiedTime()) && Objects.equals(before.fileKey(), after.fileKey()),
                        "note read version confirmed");
                    control.checkpoint();
                    return new NotesSearch.Input(parsed, new FileBaseline(path, fingerprint, bytes.length));
                }
            });
            NotesSearch.run(new NotesSearch.Request(query, true, 10_000), sources, () -> false, event -> {
                if (event instanceof NotesSearch.Matches batch) hits.notes.addAll(batch.hits());
                else if (event instanceof NotesSearch.Finished terminal) hits.notesFinished = terminal;
            });
        } else {
            var real = new JvmSearchSources(corpus, corpus,
                new JvmSearchSources.Options("*.txt", "", false, true, DocumentOpenMode.UTF_8, 64), List.of());
            ProjectSearch.Sources counted = (control, visitor) -> real.visit(control, source -> visitor.accept(new ProjectSearch.Source() {
                public String key() { return source.key(); }
                public String label() { return source.label(); }
                public DocumentResource resource() { return source.resource(); }
                public ProjectSearch.ReadVersion read(ProjectSearch.Control operation, ProjectSearch.Lines lines) throws IOException {
                    counters.reads++; var version = source.read(operation, lines);
                    require(version.version() instanceof FileBaseline, "real file fingerprint");
                    counters.bytes += ((FileBaseline) version.version()).byteSize(); return version;
                }
            }));
            ProjectSearch.run(new ProjectSearch.Request(query, new SearchOptions(false, SearchOptions.MatchMode.SUBSTRING, false), 10_000),
                counted, () -> false, event -> {
                    if (event instanceof ProjectSearch.Matches batch) hits.files.addAll(batch.matches());
                    else if (event instanceof ProjectSearch.Finished terminal) hits.filesFinished = terminal;
                });
        }
    }

    private void sample(String mode, String query, int round, boolean warmup) throws Exception {
        var counters = new Counters(); var hits = new Hits();
        Map<String, Long> ioBefore = io(), memoryBefore = memory(); long gcBefore = gc();
        long thread = Thread.currentThread().threadId();
        long allocated = threads.getThreadAllocatedBytes(thread), threadCpu = threads.getCurrentThreadCpuTime();
        long processCpu = operating.getProcessCpuTime(), start = System.nanoTime();
        search(mode, query, counters, hits);
        long wall = System.nanoTime() - start, processUsed = operating.getProcessCpuTime() - processCpu;
        long threadUsed = threads.getCurrentThreadCpuTime() - threadCpu, allocatedUsed = threads.getThreadAllocatedBytes(thread) - allocated;
        Map<String, Long> ioAfter = io(), memoryAfter = memory(); long gcAfter = gc();
        List<String> actual = validate(mode, query, counters, hits);
        var row = new LinkedHashMap<String, Object>();
        row.put("mode", mode); row.put("query", query); row.put("round", round); row.put("warmup", warmup);
        row.put("source_reads", counters.reads); row.put("source_bytes", counters.bytes); row.put("parse_count", counters.parses);
        row.put("matches", actual.size()); row.put("result_sha256", sha(String.join("\n", actual).getBytes(StandardCharsets.UTF_8)));
        row.put("wall_nanos", wall); row.put("process_cpu_nanos", processUsed); row.put("thread_cpu_nanos", threadUsed);
        row.put("thread_allocated_bytes", allocatedUsed); row.put("process_io_delta", delta(ioBefore, ioAfter));
        row.put("memory_before", memoryBefore); row.put("memory_after", memoryAfter); row.put("gc_collections", gcAfter - gcBefore);
        row.put("exact_oracle", true); rows.add(row);
    }
    private List<String> validate(String mode, String query, Counters counters, Hits hits) throws Exception {
        var actual = new ArrayList<String>();
        long bytes = 0;
        for (Path path : notes) bytes += Files.size(mode.equals("notes") ? path : corpus.resolve(path.getFileName().toString().replace(".md", ".txt")));
        require(counters.reads == NOTES && counters.bytes == bytes && counters.parses == (mode.equals("notes") ? NOTES : 0), "exact source read/byte/parse count");
        if (mode.equals("notes")) {
            require(hits.notesFinished != null && hits.notesFinished.outcome() == NotesSearch.Outcome.COMPLETE
                && hits.notesFinished.skipped() == 0 && hits.notesFinished.notes() == NOTES && hits.notesFinished.matches() == hits.notes.size(), "complete Notes result");
            for (var hit : hits.notes) {
                require(hit.version() instanceof FileBaseline, "versioned note hit");
                require(hit.start() - hit.snippetOffset() >= 0 && hit.end() - hit.snippetOffset() <= hit.snippet().length()
                    && query.equals(hit.snippet().substring(hit.start() - hit.snippetOffset(), hit.end() - hit.snippetOffset())), "exact note snippet");
                actual.add(signature(hit.id(), hit.kind().name(), -1, hit.start(), hit.end()));
            }
        } else {
            require(hits.filesFinished != null && hits.filesFinished.outcome() == ProjectSearch.Outcome.COMPLETE
                && hits.filesFinished.skipped() == 0 && hits.filesFinished.files() == NOTES && hits.filesFinished.matches() == hits.files.size(), "complete Files result");
            for (var hit : hits.files) {
                require(hit.target().readVersion().version() instanceof FileBaseline, "versioned file hit");
                require(query.equals(hit.snippet().substring(hit.start() - hit.snippetOffset(), hit.end() - hit.snippetOffset())), "exact file snippet");
                actual.add(signature(hit.target().label(), "SOURCE", hit.line(), hit.start(), hit.end()));
            }
        }
        Collections.sort(actual); require(oracles.get(mode + ":" + query).equals(actual), "exact immutable hit oracle " + mode + " " + query);
        return actual;
    }
    private static String signature(String id, String kind, int line, int start, int end) {
        return id + "|" + kind + "|" + line + "|" + start + "|" + end;
    }

    private Map<String, Object> sourceProofs() throws Exception {
        var result = new TreeMap<String, Object>();
        try (var paths = Files.list(corpus)) {
            for (Path path : paths.sorted().toList()) {
                var attributes = attributes(path);
                result.put(path.getFileName().toString(), Map.of("bytes", attributes.size(), "sha256", sha(Files.readAllBytes(path)),
                    "file_key", Objects.toString(attributes.fileKey()), "modified", attributes.lastModifiedTime().toString()));
            }
        }
        return result;
    }
    private static Map<String, Object> runtime() throws Exception {
        var result = new TreeMap<String, Object>();
        for (String entry : System.getProperty("java.class.path").split(java.io.File.pathSeparator)) {
            Path path = Path.of(entry);
            if (Files.isRegularFile(path)) result.put(path.getFileName().toString(), sha(Files.readAllBytes(path)));
            else if (Files.isDirectory(path)) try (var files = Files.list(path)) {
                for (Path helper : files.filter(file -> file.getFileName().toString().startsWith("SearchUnificationProbe")
                    && file.toString().endsWith(".class")).sorted().toList())
                    result.put(helper.getFileName().toString(), sha(Files.readAllBytes(helper)));
            }
        }
        require(result.keySet().stream().anyMatch(name -> name.endsWith(".jar")) && result.containsKey("SearchUnificationProbe.class"), "runtime and frozen helper hashes");
        return result;
    }
    private List<Map<String, Object>> summary() {
        var result = new ArrayList<Map<String, Object>>();
        for (String mode : List.of("notes", "files")) for (String query : QUERIES) {
            var samples = rows.stream().filter(row -> row.get("mode").equals(mode) && row.get("query").equals(query) && Boolean.FALSE.equals(row.get("warmup"))).toList();
            if (samples.isEmpty()) continue;
            var row = new LinkedHashMap<String, Object>(); row.put("mode", mode); row.put("query", query); row.put("samples", samples.size());
            for (String metric : List.of("wall_nanos", "process_cpu_nanos", "thread_cpu_nanos", "thread_allocated_bytes", "source_reads", "source_bytes", "parse_count", "matches")) {
                var sorted = samples.stream().mapToLong(value -> ((Number) value.get(metric)).longValue()).sorted().toArray();
                row.put(metric + "_median", sorted[sorted.length / 2]); row.put(metric + "_min", sorted[0]); row.put(metric + "_max", sorted[sorted.length - 1]);
            }
            result.add(row);
        }
        return result;
    }
    private static BasicFileAttributes attributes(Path path) throws IOException { return Files.readAttributes(path, BasicFileAttributes.class); }
    private static long gc() { return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(bean -> Math.max(0, bean.getCollectionCount())).sum(); }
    private static Map<String, String> procStatus() throws IOException {
        var result = new LinkedHashMap<String, String>();
        for (String line : Files.readAllLines(Path.of("/proc/self/status"))) { int colon = line.indexOf(':'); if (colon > 0) result.put(line.substring(0, colon), line.substring(colon + 1).trim()); }
        return result;
    }
    private static Map<String, Long> memory() throws IOException {
        var status = procStatus(); var result = new LinkedHashMap<String, Long>();
        for (String key : List.of("VmRSS", "VmHWM", "VmSwap")) result.put(key + "_bytes", Long.parseLong(status.get(key).split("\\s+")[0]) * 1024);
        result.put("heap_used_bytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        result.put("heap_committed_bytes", Runtime.getRuntime().totalMemory()); return result;
    }
    private static Map<String, Long> io() throws IOException {
        var result = new LinkedHashMap<String, Long>();
        for (String line : Files.readAllLines(Path.of("/proc/self/io"))) { String[] pair = line.split(":", 2); result.put(pair[0], Long.parseLong(pair[1].trim())); }
        return result;
    }
    private static Map<String, Long> delta(Map<String, Long> before, Map<String, Long> after) {
        var result = new LinkedHashMap<String, Long>(); after.forEach((key, value) -> result.put(key, value - before.getOrDefault(key, 0L))); return result;
    }
    private static String digest(byte[] value) { try { return sha(value); } catch (Exception failure) { throw new IllegalStateException(failure); } }
    private static String sha(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    private static void require(boolean accepted, String message) { if (!accepted) throw new AssertionError(message); }
    private static String json(Object value) {
        if (value == null || value instanceof Number || value instanceof Boolean) return String.valueOf(value);
        if (value instanceof Map<?, ?> map) return map.entrySet().stream().map(entry -> json(entry.getKey().toString()) + ":" + json(entry.getValue())).collect(java.util.stream.Collectors.joining(",", "{", "}"));
        if (value instanceof Iterable<?> iterable) { var parts = new ArrayList<String>(); for (Object item : iterable) parts.add(json(item)); return "[" + String.join(",", parts) + "]"; }
        var out = new StringBuilder("\"");
        for (char c : value.toString().toCharArray()) switch (c) {
            case '\\' -> out.append("\\\\"); case '"' -> out.append("\\\""); case '\n' -> out.append("\\n"); case '\r' -> out.append("\\r"); case '\t' -> out.append("\\t");
            default -> { if (c < 32) out.append(String.format("\\u%04x", (int) c)); else out.append(c); }
        }
        return out.append('"').toString();
    }
}
