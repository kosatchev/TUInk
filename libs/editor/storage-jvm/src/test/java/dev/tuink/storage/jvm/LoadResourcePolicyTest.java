package dev.tuink.storage.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.tuink.editor.storage.DocumentLoadLimitException;
import dev.tuink.editor.storage.ResourceMode;
import org.junit.jupiter.api.Test;

class LoadResourcePolicyTest {
    private static final long MIB = 1024 * 1024L;

    @Test
    void modesBoundEagerDocumentsAndUseDistinctCacheBudgetsWhenHeapAllows() throws Exception {
        long[] thresholds = {4, 8, 8}, budgets = {32, 64, 128};
        ResourceMode[] modes = {ResourceMode.MEMORY, ResourceMode.AUTO, ResourceMode.TIME};
        for (int index = 0; index < modes.length; index++) {
            var policy = LoadResourcePolicy.forMode(modes[index]);
            assertEquals(thresholds[index] * MIB, policy.residentThreshold());
            assertEquals(budgets[index] * MIB, policy.cacheTarget());
            assertEquals(budgets[index] * MIB, policy.pageCacheBytes(2L * 1024 * MIB, MIB, 1024));
        }
    }

    @Test
    void heapClampsNeverTakeAwayTheFourPageWorkingSetOrTheDetachedReaderReserve() throws Exception {
        assertEquals(8 * MIB, LoadResourcePolicy.forMode(ResourceMode.MEMORY)
            .pageCacheBytes(128 * MIB, MIB, 1024));
        assertEquals(16 * MIB, LoadResourcePolicy.forMode(ResourceMode.AUTO)
            .pageCacheBytes(128 * MIB, MIB, 1024));
        assertEquals(32 * MIB, LoadResourcePolicy.forMode(ResourceMode.TIME)
            .pageCacheBytes(128 * MIB, MIB, 1024));
        for (ResourceMode mode : ResourceMode.values()) {
            assertEquals(16 * MIB, LoadResourcePolicy.forMode(mode).pageCacheBytes(64 * MIB, 4 * MIB, 1024));
            assertThrows(DocumentLoadLimitException.class,
                () -> LoadResourcePolicy.forMode(mode).pageCacheBytes(32 * MIB, 4 * MIB, 1024));
        }
    }
}
