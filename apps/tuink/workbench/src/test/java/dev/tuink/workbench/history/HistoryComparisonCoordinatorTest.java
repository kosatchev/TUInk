package dev.tuink.workbench.history;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.DocumentFileMetadata;
import java.io.InterruptedIOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class HistoryComparisonCoordinatorTest {
    @Test void cancellingWithoutAReplacementReleasesAnAlreadyPublishedResult() throws Exception {
        var signal = new java.util.concurrent.Semaphore(0);
        try (var worker = new HistoryComparisonCoordinator(signal::release, HistoryTestProviders.comparison())) {
            worker.compare(text("before"), text("after"));
            assertTrue(signal.tryAcquire(5, TimeUnit.SECONDS)); assertTrue(worker.ready());
            worker.cancel(); assertFalse(worker.ready()); assertNull(worker.take());
            long next = worker.compare(text("before"), text("latest"));
            assertTrue(signal.tryAcquire(5, TimeUnit.SECONDS)); assertEquals(next, worker.take().id());
        }
    }
    private static FileVersion text(String value) {
        var content = new FileVersion.Content(ImmutableLineSources.fromStrings(List.of(value)), DocumentFileMetadata.newDocument(1), null);
        return FileVersion.captured(new FileVersion.Key(FileVersion.Origin.LOCAL, "test", value), value, null, content, null, null);
    }
    @Test void latestRequestWinsAndCancelledGitStyleInterruptDoesNotPoisonTheNextRequest() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var wakeup = new CountDownLatch(1);
        var base = text("base");
        var blocked = new FileVersion(new FileVersion.Key(FileVersion.Origin.LOCAL, "test", "blocked"), "blocked", null, token -> {
            entered.countDown();
            try { if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("worker was not released"); }
            catch (InterruptedException interrupted) { throw new InterruptedIOException(); }
            assertTrue(token.getAsBoolean()); Thread.currentThread().interrupt();
            throw new InterruptedIOException("cancelled external provider");
        }, null, null);
        try (var worker = new HistoryComparisonCoordinator(wakeup::countDown, HistoryTestProviders.comparison())) {
            worker.compare(blocked, base); assertTrue(entered.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 10; i++) worker.compare(base, text("discarded " + i));
            long last = worker.compare(base, text("last")); release.countDown();
            assertTrue(wakeup.await(5, TimeUnit.SECONDS)); var result = worker.take();
            assertNotNull(result); assertEquals(last, result.id()); assertNotNull(result.text(), result.failure());
            assertTrue(result.text().rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("last")));
        } finally { release.countDown(); }
    }
    @Test void failedProviderDoesNotRetireTheWorkerAndExternalAuthorityIsValidatedAfterComparison() throws Exception {
        var signal = new java.util.concurrent.Semaphore(0);
        var base = text("base");
        var revoked = new FileVersion(base.key(), base.label(), null, new FileVersion.ContentSource() {
            public FileVersion.Content read(java.util.function.BooleanSupplier cancelled) throws java.io.IOException { return base.content().read(cancelled); }
            public void validate(java.util.function.BooleanSupplier cancelled) throws java.io.IOException { throw new java.io.IOException("HEAD changed"); }
        }, null, null);
        try (var worker = new HistoryComparisonCoordinator(signal::release, HistoryTestProviders.comparison())) {
            worker.compare(revoked, base); assertTrue(signal.tryAcquire(5, TimeUnit.SECONDS));
            var failed = worker.take(); assertNull(failed.text()); assertEquals("HEAD changed", failed.failure());
            long next = worker.compare(base, text("next")); assertTrue(signal.tryAcquire(5, TimeUnit.SECONDS));
            var result = worker.take(); assertEquals(next, result.id()); assertNotNull(result.text(), result.failure());
        }
    }
}
