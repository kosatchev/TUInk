package dev.tuink.storage.jvm;

import dev.tuink.editor.storage.DocumentLoadLimitException;
import dev.tuink.editor.storage.ResourceMode;
import java.util.Objects;

/** Per-open choices; all modes retain the same decoder, snapshot and working-set admission rules. */
final class LoadResourcePolicy {
    private static final long MIB = 1024 * 1024L;
    private final ResourceMode mode;
    private final long residentThreshold;
    private final long cacheTarget;
    private final int cacheHeapDivisor;

    private LoadResourcePolicy(ResourceMode mode, long residentThreshold, long cacheTarget, int cacheHeapDivisor) {
        this.mode = mode;
        this.residentThreshold = residentThreshold;
        this.cacheTarget = cacheTarget;
        this.cacheHeapDivisor = cacheHeapDivisor;
    }

    static LoadResourcePolicy forMode(ResourceMode mode) {
        return switch (Objects.requireNonNull(mode, "mode")) {
            case MEMORY -> new LoadResourcePolicy(mode, 4 * MIB, 32 * MIB, 16);
            case AUTO -> new LoadResourcePolicy(mode, 8 * MIB, 64 * MIB, 8);
            case TIME -> new LoadResourcePolicy(mode, 8 * MIB, 128 * MIB, 4);
        };
    }

    ResourceMode mode() { return mode; }
    long residentThreshold() { return residentThreshold; }
    long cacheTarget() { return cacheTarget; }

    long pageCacheBytes(long available, long largestPage, long indexBytes) throws DocumentLoadLimitException {
        long minimum = Math.multiplyExact(largestPage, 4);
        long preferred = Math.min(cacheTarget, Math.max(MIB, Math.max(0, available) / cacheHeapDivisor));
        long cache = Math.max(preferred, minimum);
        // Two separate detached-reader pages remain available in every mode.
        if (cache + 2 * largestPage + indexBytes > Math.max(0, available / 2)) {
            throw new DocumentLoadLimitException(
                "File too large to open with available memory: the longest lines need more working memory");
        }
        return cache;
    }
}
