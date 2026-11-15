package dev.tuiframe.explorer.file;

import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Watches only loaded branches; registration runs on the tree loader and polling never waits for an event. */
final class FileTreeWatcher implements AutoCloseable {
    private static final int MAX_KEYS_PER_POLL = 256;
    private final Path root;
    private final Map<Path, Registration> registrations = new HashMap<>();
    private final Map<WatchKey, Set<Path>> pathsByKey = new HashMap<>();
    private WatchService service;
    private long generation;
    private boolean unavailable;
    private boolean closed;

    FileTreeWatcher(Path root) {
        this.root = root;
    }

    synchronized void beginLoad(long generation) {
        this.generation = generation;
    }

    synchronized void watch(Path directory, long generation) {
        if (directory == null || closed || unavailable || this.generation != generation) return;
        try {
            if (service == null) service = root.getFileSystem().newWatchService();
            // Register before scanning, including cached branches. Re-registering also binds a
            // replaced directory to its new identity rather than watching the moved old inode.
            WatchKey key = directory.register(service,
                StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_DELETE);
            Registration previous = registrations.put(directory, new Registration(key, generation));
            if (previous != null && previous.key() != key) unregister(directory, previous.key());
            pathsByKey.computeIfAbsent(key, ignored -> new HashSet<>()).add(directory);
        } catch (UnsupportedOperationException unsupported) {
            unavailable = true;
        } catch (IOException | SecurityException | ClosedWatchServiceException ignored) {
            // Unreadable/unwatchable paths must still be listed; manual refresh remains available.
        }
    }

    synchronized void finishLoad(long generation) {
        if (closed || this.generation != generation) return;
        registrations.entrySet().removeIf(entry -> {
            if (entry.getValue().generation() == generation) return false;
            unregister(entry.getKey(), entry.getValue().key());
            return true;
        });
    }

    synchronized Set<Path> pollChanges() {
        if (closed || service == null) return Set.of();
        Set<Path> changed = new HashSet<>();
        try {
            for (int count = 0; count < MAX_KEYS_PER_POLL; count++) {
                WatchKey key = service.poll();
                if (key == null) break;
                Set<Path> directories = pathsByKey.get(key);
                if (directories == null) {
                    key.pollEvents();
                    continue;
                }
                var events = key.pollEvents();
                boolean valid = key.reset();
                // Providers can share one key between a directory and its symlink aliases.
                for (Path directory : directories) {
                    boolean parent = directory.equals(root.getParent());
                    if (!events.isEmpty() && (!parent || events.stream().anyMatch(event ->
                        event.kind() == StandardWatchEventKinds.OVERFLOW || root.getFileName().equals(event.context())))) {
                        changed.add(parent ? root : directory);
                    }
                    if (!valid) {
                        changed.add(parent ? root : directory);
                        if (!parent && !directory.equals(root)) changed.add(directory.getParent());
                    }
                }
            }
        } catch (ClosedWatchServiceException ignored) {
            // Closing a tree cancels its observation along with its pending loads.
        }
        return changed;
    }

    private void unregister(Path directory, WatchKey key) {
        Set<Path> paths = pathsByKey.get(key);
        if (paths == null) return;
        paths.remove(directory);
        if (paths.isEmpty()) {
            pathsByKey.remove(key);
            key.cancel();
        }
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        registrations.clear();
        pathsByKey.clear();
        if (service == null) return;
        try {
            service.close();
        } catch (IOException ignored) {
            // No tree state is published after close, even if the provider fails to close.
        }
        service = null;
    }

    private record Registration(WatchKey key, long generation) {}
}
