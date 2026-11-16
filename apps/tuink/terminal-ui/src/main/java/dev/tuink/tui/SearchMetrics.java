package dev.tuink.tui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ConcurrentHashMap;

/** Opt-in worker diagnostics; an absent property performs no filesystem work. */
final class SearchMetrics {
    private static final AtomicLong NEXT_REQUEST = new AtomicLong();
    private static final AtomicLong NEWEST_SCOPE = new AtomicLong();
    private static final ConcurrentHashMap<Long, Scope> SCOPES = new ConcurrentHashMap<>();
    private record Scope(long availableBytes, long scopeBytes) {}
    private static final long PUBLICATION_INTERVAL_NANOS = 200_000_000L;
    private static long sequence;
    private static long previousRequest = Long.MIN_VALUE;
    private static long previousPublication;
    private static String previousPath;

    private SearchMetrics() {}

    static long nextRequestId() { return NEXT_REQUEST.incrementAndGet(); }

    /** Owner-safe metadata capture; it neither writes nor waits for diagnostic I/O. */
    static void scope(long requestId, long availableBytes, long scopeBytes) {
        if (System.getProperty("tuink.search.metrics") == null) return;
        long newest = NEWEST_SCOPE.accumulateAndGet(requestId, Math::max);
        if (requestId + 16 < newest) return;
        SCOPES.put(requestId, new Scope(availableBytes, scopeBytes));
        SCOPES.keySet().removeIf(id -> id + 16 < newest);
    }

    /**
     * Invoke on a search worker. Unit is explicitly bytes or utf16; -1 denotes
     * unavailable scope metadata. Diagnostic failure cannot fail the search.
     */
    static synchronized void publish(long requestId, String query, String policy, long generation,
                                    String unit, long available, long scope, long scanned, long count,
                                    boolean complete, boolean cancelled) {
        String destination = System.getProperty("tuink.search.metrics");
        if (destination == null || destination.isBlank()) return;
        if (destination.equals(previousPath) && requestId < previousRequest) return;
        long now = System.nanoTime();
        if (requestId == previousRequest && destination.equals(previousPath) && !complete && !cancelled
            && now - previousPublication < PUBLICATION_INTERVAL_NANOS) return;
        try {
            Path path = Path.of(destination).toAbsolutePath();
            Path parent = path.getParent();
            if (parent != null) Files.createDirectories(parent);
            Scope raw = SCOPES.get(requestId);
            String json = "{\"seq\":" + (++sequence) + ",\"requestId\":" + requestId
                + ",\"query\":" + quoted(query) + ",\"policy\":" + quoted(policy)
                + ",\"generation\":" + generation + ",\"unit\":" + quoted(unit)
                + ",\"available\":" + available + ",\"scope\":" + scope
                + ",\"scanned\":" + scanned
                + ",\"availableBytes\":" + (raw == null ? -1 : raw.availableBytes())
                + ",\"scopeBytes\":" + (raw == null ? -1 : raw.scopeBytes())
                + ",\"count\":" + count
                + ",\"complete\":" + complete + ",\"cancelled\":" + cancelled + "}\n";
            Path staging = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(staging, json, StandardCharsets.UTF_8);
            try { Files.move(staging, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException fallback) {
                Files.move(staging, path, StandardCopyOption.REPLACE_EXISTING);
            }
            previousRequest = requestId;
            previousPublication = now;
            previousPath = destination;
        } catch (IOException | RuntimeException ignored) {
            // This optional observer must not change input, cancellation or search results.
        }
    }

    private static String quoted(String value) {
        StringBuilder out = new StringBuilder("\"");
        if (value != null) for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }
}
