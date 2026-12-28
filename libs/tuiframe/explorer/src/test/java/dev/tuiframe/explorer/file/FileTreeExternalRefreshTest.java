package dev.tuiframe.explorer.file;

import static dev.tuiframe.explorer.file.FileTreeTestSupport.awaitLoaded;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileTreeExternalRefreshTest {
    @TempDir Path directory;

    @Test
    void externalCreatesRenamesAndDeletesRefreshOnlyTheExpandedBranch() throws Exception {
        Path first = Files.createDirectory(directory.resolve("first"));
        Path second = Files.createDirectory(directory.resolve("second"));
        Path old = Files.createFile(first.resolve("old.txt"));
        Path sibling = Files.createFile(second.resolve("sibling.txt"));
        Map<Path, AtomicInteger> scans = new ConcurrentHashMap<>();
        try (var model = new FileTreeModel(directory, false, false, (path, hidden, consumer) -> {
            scans.computeIfAbsent(path, ignored -> new AtomicInteger()).incrementAndGet();
            FileTreeModel.scanDirectory(path, hidden, consumer);
        })) {
            awaitLoaded(model);
            expand(model, first, true);
            expand(model, second, true);
            scans.clear();

            Path renamed = Files.move(old, first.resolve("renamed.txt"));
            Path created = Files.createFile(first.resolve("created.txt"));
            var updated = awaitChange(model, snapshot -> contains(snapshot, renamed) && contains(snapshot, created));
            assertFalse(contains(updated, old));
            assertTrue(contains(updated, sibling));
            assertTrue(entry(model, first).expanded());
            assertTrue(entry(model, second).expanded());
            assertEquals(0, scans.getOrDefault(directory, new AtomicInteger()).get());
            assertEquals(0, scans.getOrDefault(second, new AtomicInteger()).get());
            assertTrue(scans.get(first).get() > 0);

            Files.delete(created);
            awaitChange(model, snapshot -> !contains(snapshot, created));
        }
    }

    @Test
    void rootChangesAreDetectedAndCollapsedBranchesAreFreshWhenExpandedAgain() throws Exception {
        Path folder = Files.createDirectory(directory.resolve("folder"));
        try (var model = new FileTreeModel(directory, false, false, false, true)) {
            awaitLoaded(model);
            expand(model, folder, true);
            expand(model, folder, false);
            Path nested = Files.createFile(folder.resolve("nested.txt"));
            Path rootFile = Files.createFile(directory.resolve("root.txt"));
            var updated = awaitChange(model, snapshot -> contains(snapshot, rootFile));
            assertFalse(contains(updated, nested));
            assertFalse(entry(model, folder).expanded());

            expand(model, folder, true);
            assertTrue(contains(model.snapshot(), nested));
        }
    }

    @Test
    void changesDuringAScanAreNotLostAndDoNotCancelTheCurrentLoad() throws Exception {
        CountDownLatch scanned = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger scans = new AtomicInteger();
        AtomicInteger interrupted = new AtomicInteger();
        try (var model = new FileTreeModel(directory, false, false, (path, hidden, consumer) -> {
            FileTreeModel.scanDirectory(path, hidden, consumer);
            if (scans.incrementAndGet() == 1) {
                scanned.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("Scan was not released");
                } catch (InterruptedException cancelled) {
                    interrupted.incrementAndGet();
                    Thread.currentThread().interrupt();
                }
            }
        })) {
            assertTrue(scanned.await(5, TimeUnit.SECONDS));
            Path created = Files.createFile(directory.resolve("after-scan.txt"));
            model.consumeMetadataChanged();
            assertTrue(model.snapshot().loading());
            assertEquals(0, interrupted.get());
            release.countDown();

            awaitChange(model, snapshot -> contains(snapshot, created));
            assertEquals(0, interrupted.get());
            assertTrue(scans.get() >= 2);
        } finally {
            release.countDown();
        }
    }

    @Test
    void aReplacedRootIsReboundAndContinuesReceivingChanges() throws Exception {
        Path root = Files.createDirectory(directory.resolve("current"));
        Files.createFile(root.resolve("old.txt"));
        try (var model = new FileTreeModel(root, false, false)) {
            awaitLoaded(model);
            Files.move(root, directory.resolve("retired"));
            Files.createDirectory(root);
            Path created = Files.createFile(root.resolve("replacement.txt"));
            var updated = awaitChange(model, snapshot -> contains(snapshot, created));
            assertFalse(contains(updated, root.resolve("old.txt")));

            Path later = Files.createFile(root.resolve("later.txt"));
            awaitChange(model, snapshot -> contains(snapshot, later));
        }
    }

    @Test
    void switchingRootsAndClosingDiscardTheOldObservation() throws Exception {
        Path first = Files.createDirectory(directory.resolve("first"));
        Path second = Files.createDirectory(directory.resolve("second"));
        try (var model = new FileTreeModel(first, false, false)) {
            awaitLoaded(model);
            Files.createFile(first.resolve("before-switch.txt"));
            model.setRoot(second);
            awaitLoaded(model);
            Files.createFile(first.resolve("old-root.txt"));
            Path created = Files.createFile(second.resolve("current-root.txt"));
            var updated = awaitChange(model, snapshot -> contains(snapshot, created));
            assertEquals(second, updated.root());
            assertFalse(contains(updated, first.resolve("old-root.txt")));

            model.close();
            model.consumeMetadataChanged();
            Files.createFile(second.resolve("after-close.txt"));
            assertSame(updated, model.snapshot());
            assertFalse(model.consumeMetadataChanged());
        }
    }

    @Test
    void externalRefreshHonoursHiddenFilesAndLoadsPickerMetadata() throws Exception {
        try (var model = new FileTreeModel(directory, true, true)) {
            awaitLoaded(model);
            Path hidden = Files.writeString(directory.resolve(".hidden.txt"), "secret");
            Path visible = Files.writeString(directory.resolve("visible.txt"), "abc");
            var updated = awaitChange(model, snapshot -> contains(snapshot, visible));
            assertFalse(contains(updated, hidden));
            assertEquals("3B", entry(model, visible).sizeValue());

            model.setShowHiddenFiles(true);
            awaitLoaded(model);
            assertTrue(contains(model.snapshot(), hidden));
            Path nextHidden = Files.createFile(directory.resolve(".next.txt"));
            awaitChange(model, snapshot -> contains(snapshot, nextHidden));
        }
    }

    @Test
    void sharedWatchKeysRefreshEveryExpandedSymlinkAlias() throws Exception {
        Path actual = Files.createDirectory(directory.resolve("actual"));
        Path alias = Files.createSymbolicLink(directory.resolve("alias"), actual);
        try (var model = new FileTreeModel(directory, false, false)) {
            awaitLoaded(model);
            expand(model, actual, true);
            expand(model, alias, true);
            Path created = Files.createFile(actual.resolve("new.txt"));
            awaitChange(model, snapshot -> contains(snapshot, created) && contains(snapshot, alias.resolve("new.txt")));

            expand(model, alias, false);
            Path later = Files.createFile(actual.resolve("later.txt"));
            awaitChange(model, snapshot -> contains(snapshot, later));
        }
    }

    @Test
    void firstScanUsesTheRequestedVisibilityAndRefreshPolicy() throws Exception {
        var hidden = Files.createFile(directory.resolve(".hidden"));
        var scans = new AtomicInteger();
        FileTreeModel.DirectoryScanner scan = (path, showHidden, entries) -> {
            scans.incrementAndGet();
            FileTreeModel.scanDirectory(path, showHidden, entries);
        };
        try (var model = new FileTreeModel(directory, false, false, scan, FileTreeLoadBudget.DEFAULT_LIMITS,
                Thread::new, true, false, new FileTreeModel.ListingOptions(true, false))) {
            assertTrue(contains(awaitLoaded(model), hidden));
            assertFalse(model.autoRefresh());
            assertEquals(1, scans.get());
            var missed = Files.createFile(directory.resolve("while-disabled"));
            model.setAutoRefresh(true);
            assertTrue(contains(awaitLoaded(model), missed));
            assertEquals(2, scans.get());
        }
    }

    @Test
    void automaticPollingIsLimitedToOnceASecondAndCanBeDisabledWithoutBlockingManualRefresh() throws Exception {
        AtomicReference<Thread> worker = new AtomicReference<>();
        try (var model = new FileTreeModel(directory, false, false, FileTreeModel::scanDirectory,
            FileTreeLoadBudget.DEFAULT_LIMITS, operation -> {
                Thread thread = new Thread(operation);
                worker.set(thread);
                return thread;
            })) {
            awaitLoaded(model);
            worker.get().join(5_000L);
            assertFalse(worker.get().isAlive());
            // An explicit monotonic clock makes the rate limit independent of machine speed.
            model.consumeMetadataChanged(0L);
            var before = model.snapshot();
            Path created = Files.createFile(directory.resolve("new.txt"));
            for (long now : new long[] {1L, 100_000_000L, 999_999_999L}) {
                model.consumeMetadataChanged(now);
                assertSame(before, model.snapshot());
            }
            // Return to the real clock to wait for the provider's asynchronous notification.
            awaitChange(model, snapshot -> contains(snapshot, created));
            assertTrue(model.autoRefresh());

            model.setAutoRefresh(false);
            assertFalse(model.autoRefresh());
            Path missed = Files.createFile(directory.resolve("while-disabled.txt"));
            awaitLoaded(model);
            var disabled = model.snapshot();
            model.consumeMetadataChanged(System.nanoTime() + Duration.ofDays(1).toNanos());
            assertSame(disabled, model.snapshot());
            assertFalse(contains(disabled, missed));
            model.refresh();
            assertTrue(contains(awaitLoaded(model), missed));

            Path catchup = Files.createFile(directory.resolve("catchup.txt"));
            model.setAutoRefresh(true);
            assertTrue(contains(awaitLoaded(model), catchup));
            Path watched = Files.createFile(directory.resolve("watched-again.txt"));
            awaitChange(model, snapshot -> contains(snapshot, watched));
        }
    }

    @Test
    void aFilesystemWithoutWatchSupportStillLoadsAndCanBeRefreshedManually() throws Exception {
        var archive = java.net.URI.create("jar:" + directory.resolve("files.zip").toUri());
        try (var zip = FileSystems.newFileSystem(archive, Map.of("create", "true"));
             var model = new FileTreeModel(zip.getPath("/"), false, false)) {
            assertEquals(FileTreeModel.LoadStatus.READY, awaitLoaded(model).status());
            Path created = Files.createFile(zip.getPath("/new.txt"));
            model.consumeMetadataChanged();
            model.refresh();
            var refreshed = awaitLoaded(model);
            assertEquals(FileTreeModel.LoadStatus.READY, refreshed.status());
            assertTrue(contains(refreshed, created));
        }
    }

    private static void expand(FileTreeModel model, Path path, boolean expanded) {
        assertTrue(model.setDirectoryExpanded(entry(model, path).id(), expanded));
        awaitLoaded(model);
    }

    private static FileTreeModel.Entry entry(FileTreeModel model, Path path) {
        return model.snapshot().entries().stream().filter(entry -> entry.path().equals(path)).findFirst().orElseThrow();
    }

    private static boolean contains(FileTreeModel.Snapshot snapshot, Path path) {
        return snapshot.entries().stream().anyMatch(entry -> entry.path().equals(path));
    }

    private static FileTreeModel.Snapshot awaitChange(FileTreeModel model, Predicate<FileTreeModel.Snapshot> ready) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        do {
            model.consumeMetadataChanged();
            var snapshot = model.snapshot();
            if (!snapshot.loading() && snapshot.entries().stream().noneMatch(entry ->
                "...".equals(entry.sizeValue()) || "...".equals(entry.dateValue())) && ready.test(snapshot)) return snapshot;
            LockSupport.parkNanos(1_000_000L);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("External changes were not loaded: " + model.snapshot());
    }
}
