package dev.tuink.tui.flow;

import dev.tuink.core.Position;
import dev.tuink.core.RecoverySnapshot;
import dev.tuink.core.ViewportState;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.session.recovery.PreparedCheckpoint;
import dev.tuink.editor.session.recovery.RecoveryCoordinator;
import dev.tuink.editor.session.recovery.RecoveryParticipant;
import dev.tuink.editor.session.recovery.RecoveryPersistence;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Real recovery store diagnostic. Compile once against frozen before jars; run both revisions. */
public final class RecoveryCpuProbe {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("NEW_OUTPUT CORPUS");
        Path out = Path.of(args[0]), input = Path.of(args[1]);
        if (Files.exists(out)) throw new IllegalArgumentException("Output must be new");
        Files.createDirectories(out);
        var source = JvmDocumentStorage.loadCanonicalSnapshot(input, StorageOperation.untracked()).source();
        for (String scenario : List.of("queued-undo", "running-undo", "unchanged-finish", "view-changed-finish"))
            run(out, source, scenario);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void run(Path output, ImmutableLineSource source, String scenario) throws Exception {
        var reads = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        boolean blocked = scenario.equals("running-undo");
        var counted = new ImmutableLineSource() {
            @Override public int lineCount() { return source.lineCount(); }
            @Override public ImmutableText lineText(int line) { return source.lineText(line); }
            @Override public ImmutableText readLine(int line, TextReadOperation operation) throws IOException {
                reads.incrementAndGet();
                if (blocked && line == 1 && entered.getCount() != 0) {
                    entered.countDown();
                    try { if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("probe release timeout"); }
                    catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IOException(error); }
                }
                return source.readLine(line, operation);
            }
        };
        var snapshots = new AtomicInteger();
        var materializations = new AtomicInteger();
        var saves = new AtomicInteger();
        var deletes = new AtomicInteger();
        class Draft implements RecoveryParticipant<RecoverySnapshot> {
            boolean dirty = true;
            int revision = 1;
            int column;
            @Override public DocumentId documentId() { return new DocumentId("probe"); }
            @Override public Status status() { return new Status(dirty, revision); }
            // This optional method links to the after API while the probe also compiles on before.
            public Object checkpointIdentity() { return column; }
            @Override public PreparedCheckpoint<RecoverySnapshot> prepareCheckpoint() {
                snapshots.incrementAndGet();
                int capturedColumn = column;
                // Raw erasure makes the optional new overload dispatch on both old and new jars.
                return new PreparedCheckpoint() {
                    @Override public Object materialize() throws IOException { return materialize(StorageOperation.untracked()); }
                    public Object materialize(StorageOperation operation) throws IOException {
                        materializations.incrementAndGet();
                        return RecoverySnapshot.fromSourceForRead(counted, new Position(0, capturedColumn),
                            new ViewportState(0, 0, 0, 0), null, true, null, SaveDisposition.CREATE_NEW,
                            DocumentFileMetadata.newDocument(counted.lineCount()), null, null, operation);
                    }
                };
            }
        }
        var draft = new Draft();
        var queued = new ArrayDeque<Runnable>();
        var cpu = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        try (var store = new RecoveryStore(output.resolve(scenario)); var executor = Executors.newSingleThreadExecutor()) {
            RecoveryPersistence<RecoverySnapshot> port = new RecoveryPersistence() {
                @Override public void save(String id, Object checkpoint) throws IOException { saves.incrementAndGet(); store.save(id, (RecoverySnapshot) checkpoint); }
                public void save(String id, Object checkpoint, StorageOperation operation) throws IOException {
                    RecoverySnapshot snapshot = (RecoverySnapshot) checkpoint;
                    saves.incrementAndGet();
                    try { RecoveryStore.class.getMethod("save", String.class, RecoverySnapshot.class, StorageOperation.class)
                        .invoke(store, id, snapshot, operation); }
                    catch (NoSuchMethodException before) { store.save(id, snapshot); }
                    catch (InvocationTargetException error) {
                        if (error.getCause() instanceof IOException io) throw io;
                        throw new IOException(error.getCause());
                    } catch (ReflectiveOperationException error) { throw new IOException(error); }
                }
                @Override public void delete(String id) throws IOException { deletes.incrementAndGet(); store.delete(id); }
                @Override public void release(String id) throws IOException { store.release(id); }
            };
            var recovery = new RecoveryCoordinator<>(port, blocked ? executor : queued::addLast, System::nanoTime, () -> "draft");
            recovery.synchronize(List.of(draft), RecoveryCoordinator.RemovalDisposition.PRESERVE);
            long start = System.nanoTime(), cpuStart = cpu.getProcessCpuTime();
            recovery.tick(0);
            if (blocked && !entered.await(10, TimeUnit.SECONDS)) throw new AssertionError("capture did not start");
            if (scenario.endsWith("undo")) { draft.dirty = false; draft.revision++; recovery.tick(1); }
            release.countDown();
            if (!blocked) while (!queued.isEmpty()) queued.removeFirst().run();
            if (scenario.equals("view-changed-finish")) draft.column = 1;
            var finalParticipants = List.of(draft);
            long finishCpuStart = cpu.getProcessCpuTime(), finishStarted = System.nanoTime();
            String warning = recovery.finish(finalParticipants, false);
            long finishElapsed = System.nanoTime() - finishStarted, finishCpu = cpu.getProcessCpuTime() - finishCpuStart;
            if (warning != null) throw new AssertionError(warning);
            long elapsed = System.nanoTime() - start, usedCpu = cpu.getProcessCpuTime() - cpuStart;
            var restored = store.loadAll().entries();
            if (draft.dirty != !restored.isEmpty()) throw new AssertionError("recovery presence mismatch");
            if (draft.dirty && restored.getFirst().snapshot().cursor().col() != draft.column)
                throw new AssertionError("latest view was not preserved");
            String row = "{\"scenario\":\"" + scenario + "\",\"wall_nanos\":" + elapsed
                + ",\"cpu_nanos\":" + usedCpu + ",\"source_lines\":" + source.lineCount()
                + ",\"finish_wall_nanos\":" + finishElapsed + ",\"finish_cpu_nanos\":" + finishCpu
                + ",\"provider_reads\":" + reads + ",\"captures\":" + snapshots + ",\"materializations\":" + materializations
                + ",\"saves\":" + saves + ",\"deletes\":" + deletes + ",\"restored_drafts\":" + restored.size() + "}";
            Files.writeString(output.resolve(scenario + ".json"), row + "\n");
            System.out.println(row);
        } finally { release.countDown(); }
    }
}
