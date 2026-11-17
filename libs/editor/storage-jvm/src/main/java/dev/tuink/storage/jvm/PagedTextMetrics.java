package dev.tuink.storage.jvm;

import dev.tuink.editor.storage.ResourceMode;

/**
 * Immutable diagnostics for one private paged snapshot. Memory values are conservative
 * retained-object estimates, not process RSS. Read bytes and UTF-16 units cover explicit
 * page, sequential cursor and line-prefix decoding; decodedPages counts cache pages only.
 * the initial copy/index scan and direct canonical streaming are separate operations.
 * Counters include initial first/last-page warming and may be sampled concurrently.
 */
public record PagedTextMetrics(
    ResourceMode resourceMode,
    long cacheTargetBytes,
    long cacheLimitBytes,
    long interactiveCacheBytes,
    long streamingCacheBytes,
    long indexBytes,
    long interactiveHits,
    long interactiveMisses,
    long workerHits,
    long workerMisses,
    long decodedPages,
    long decodedUtf16Units,
    long pageReadBytes,
    long interactiveEvictions,
    long streamingEvictions
) {}
