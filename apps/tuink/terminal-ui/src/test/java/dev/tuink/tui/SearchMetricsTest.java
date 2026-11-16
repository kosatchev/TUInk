package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SearchMetricsTest {
    @TempDir Path directory;

    @Test void lateOlderProgressCannotOverwriteANewerRequestsReceipt() throws Exception {
        Path output = directory.resolve("latest.json");
        String previous = System.getProperty("tuink.search.metrics");
        System.setProperty("tuink.search.metrics", output.toString());
        try {
            long old = SearchMetrics.nextRequestId(), current = SearchMetrics.nextRequestId();
            SearchMetrics.publish(old, "old", "fixed", 1, "utf16", 100, 100, 1, 1, false, false);
            SearchMetrics.publish(current, "current", "fixed", 1, "utf16", 100, 100, 50, 50, true, false);
            String receipt = Files.readString(output);
            SearchMetrics.publish(old, "old", "fixed", 1, "utf16", 100, 100, 100, 100, true, false);
            SearchMetrics.publish(old, "old", "fixed", 1, "utf16", 100, 100, 1, 1, false, true);
            assertEquals(receipt, Files.readString(output));
            assertTrue(receipt.contains("\"requestId\":" + current));
        } finally {
            if (previous == null) System.clearProperty("tuink.search.metrics");
            else System.setProperty("tuink.search.metrics", previous);
        }
    }

    @Test void completeAndCancelledReceiptsKeepRequestIdentityUnitsAndLongCounts() throws Exception {
        Path output = directory.resolve("metrics.json");
        String previous = System.getProperty("tuink.search.metrics");
        System.setProperty("tuink.search.metrics", output.toString());
        try {
            long id = SearchMetrics.nextRequestId();
            SearchMetrics.scope(id, 1000, 400);
            SearchMetrics.publish(id, "a\"\n", "fixed", 3, "utf16", 800, 300, 300,
                Integer.MAX_VALUE + 10L, true, false);
            String receipt = Files.readString(output);
            assertTrue(receipt.contains("\"requestId\":" + id));
            assertTrue(receipt.contains("\"query\":\"a\\\"\\n\""));
            assertTrue(receipt.contains("\"unit\":\"utf16\""));
            assertTrue(receipt.contains("\"availableBytes\":1000"));
            assertTrue(receipt.contains("\"scopeBytes\":400"));
            assertTrue(receipt.contains("\"count\":2147483657"));
            assertTrue(receipt.contains("\"complete\":true"));
            assertFalse(Files.exists(directory.resolve("metrics.json.tmp")));
            SearchMetrics.publish(id, "a", "fixed", 3, "utf16", 800, 300, 100, 100, false, true);
            assertTrue(Files.readString(output).contains("\"cancelled\":true"),
                "Cancellation must bypass publication throttling");
        } finally {
            if (previous == null) System.clearProperty("tuink.search.metrics");
            else System.setProperty("tuink.search.metrics", previous);
        }
    }

    @Test void anUnwritableDiagnosticTargetDoesNotFailTheSearch() throws Exception {
        Path file = Files.writeString(directory.resolve("not-a-directory"), "owned fixture");
        String previous = System.getProperty("tuink.search.metrics");
        System.setProperty("tuink.search.metrics", file.resolve("metrics.json").toString());
        try {
            assertDoesNotThrow(() -> SearchMetrics.publish(SearchMetrics.nextRequestId(), "a", "fixed", 1,
                "utf16", -1, -1, 1, 1, true, false));
            assertEquals("owned fixture", Files.readString(file));
        } finally {
            if (previous == null) System.clearProperty("tuink.search.metrics");
            else System.setProperty("tuink.search.metrics", previous);
        }
    }
}
