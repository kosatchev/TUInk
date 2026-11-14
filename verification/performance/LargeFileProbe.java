import dev.tuink.core.EditorEngine;
import dev.tuink.core.EditorState;
import dev.tuink.core.LogicalEditorTextLayout;
import dev.tuink.core.SimpleLineBuffer;
import dev.tuink.core.TextModel;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;

/** Opt-in real-file heap probe. Compile against the built editor runtime classpath. */
public final class LargeFileProbe {
    public static void main(String[] args) throws Exception {
        Path input = Path.of(args[0]), output = Path.of(args[1]);
        TextModel model = new TextModel(new SimpleLineBuffer());
        EditorState state = new EditorState();
        EditorEngine engine = new EditorEngine(model, state, new LogicalEditorTextLayout(model));
        engine.setAutoIndentEnabled(false);
        engine.setAutoListEnabled(false);
        engine.setAutoPairsEnabled(false);
        long start = System.nanoTime();
        var loaded = model.load(JvmDocumentStorage.resource(input));
        double open = elapsed(start);
        start = System.nanoTime();
        var source = model.captureLineSource();
        var snapshot = DocumentSnapshot.fromSource(new DocumentId("large-probe"), model.revision(), source);
        double capture = elapsed(start);
        require(snapshot.lineText(0).toString().equals("MEMORY_BEGIN"), "first sentinel");
        start = System.nanoTime();
        owner(() -> engine.moveDocumentEnd(false));
        double end = elapsed(start);
        require(state.getCursor().line() == model.lineCount() - 1, "EOF navigation");
        require(model.getLine(model.lineCount() - 1).isEmpty(), "trailing empty line");
        double[] edits = new double[20], undos = new double[20];
        for (int count = 0; count < edits.length; count++) {
            start = System.nanoTime();
            owner(() -> engine.insertInput("tail"));
            edits[count] = elapsed(start);
            require(model.getLine(model.lineCount() - 1).equals("tail"), "edit");
            require(snapshot.lineText(snapshot.lineCount() - 1).isEmpty(), "immutable old snapshot");
            start = System.nanoTime();
            owner(() -> require(engine.undo(), "undo"));
            undos[count] = elapsed(start);
        }
        start = System.nanoTime();
        model.save(JvmDocumentStorage.resource(output), model.fileMetadata(), SaveDisposition.CREATE_NEW);
        double save = elapsed(start);
        require(Files.size(input) == Files.size(output), "saved byte count");
        require(fingerprint(input).equals(fingerprint(output)), "saved SHA-256");
        int distant = model.lineCount() / 2;
        source.readLine(distant, StorageOperation.untracked());
        // Detached sequential readers must not displace the visible first/last pages.
        require(model.getLine(0).equals("MEMORY_BEGIN"), "viewport cache isolation");
        String memory = Files.readString(Path.of("/proc/self/status"));
        System.out.printf(Locale.ROOT,
            "{\"bytes\":%d,\"lines\":%d,\"heap_limit_mib\":%.1f,\"open_ms\":%.3f,"
            + "\"snapshot_ms\":%.3f,\"jump_end_ms\":%.3f,\"edit_p50_ms\":%.3f,\"edit_p95_ms\":%.3f,"
            + "\"undo_p50_ms\":%.3f,\"undo_p95_ms\":%.3f,\"save_ms\":%.3f,\"backing_retained_mib\":%.3f,"
            + "\"rss_mib\":%.3f,\"hwm_mib\":%.3f,\"sha256_equal\":true}%n",
            Files.size(input), model.lineCount(), Runtime.getRuntime().maxMemory() / 1048576.0,
            open, capture, end, percentile(edits, .5), percentile(edits, .95),
            percentile(undos, .5), percentile(undos, .95), save, loaded.source().retainedBytes() / 1048576.0,
            memoryMiB(memory, "VmRSS:"), memoryMiB(memory, "VmHWM:"));
    }

    private static void owner(Runnable action) throws Exception {
        for (int attempt = 0; attempt < 64; attempt++) {
            try { action.run(); return; }
            catch (TextReadPendingException pending) { pending.work().read(StorageOperation.untracked()); }
        }
        throw new AssertionError("Owner operation failed to converge");
    }

    private static double elapsed(long start) { return (System.nanoTime() - start) / 1_000_000.0; }
    private static double percentile(double[] samples, double fraction) {
        double[] sorted = samples.clone();
        Arrays.sort(sorted);
        return sorted[(int) Math.ceil(fraction * sorted.length) - 1];
    }
    private static double memoryMiB(String status, String key) {
        for (String line : status.split("\n")) {
            if (line.startsWith(key)) return Long.parseLong(line.trim().split("\\s+")[1]) / 1024.0;
        }
        return -1;
    }
    private static String fingerprint(Path path) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[1024 * 1024];
        try (var input = Files.newInputStream(path)) {
            int count;
            while ((count = input.read(block)) >= 0) hash.update(block, 0, count);
        }
        return HexFormat.of().formatHex(hash.digest());
    }
    private static void require(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
    }
}
