package dev.tuink.tui;

import dev.tuink.project.git.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** A historical blob is an independent read-only subject, never a binding to the working file. */
final class GitRevisionTab extends GitTextTab {
    final RepositoryHistory.Version version;
    private final List<String> rows;
    private final int headerSize;
    GitRevisionTab(RepositoryHistory.Version version, long generation, Consumer<String> copy) {
        super(generation, copy); this.version = version;
        var labels = new ArrayList<>(List.of("Historical file · read only", "Commit: " + version.commitObject(), "Path: " + version.path().label(),
            "Blob: " + version.blobObject() + " [" + version.mode() + "]"));
        if (!version.notice().isEmpty()) labels.add(version.notice());
        headerSize = labels.size();
        for (int i = 0; i < version.lines().size(); i++) labels.add(String.format("%5d  %s", i + 1, safeText(line(version.lines().get(i)))));
        if (version.lines().isEmpty() && version.notice().isEmpty()) labels.add("(Empty file)");
        rows = List.copyOf(labels); resetRows(headerSize < rows.size() ? headerSize : 0);
    }
    private static String line(String raw) {
        if (raw.endsWith("\n")) raw = raw.substring(0, raw.length() - 1);
        if (raw.endsWith("\r")) raw = raw.substring(0, raw.length() - 1);
        return raw;
    }
    @Override public String qualifier() { return "Revision @" + version.commitObject().substring(0, 12); }
    @Override public Path captionPath() {
        var location = version.request().file().files().request().target().context().location();
        return version.path().utf8().map(Path.of(URI.create(location.workTree()))::resolve).orElse(null);
    }
    @Override int rowCount() { return rows.size(); }
    @Override String rowLabel(int index) { return rows.get(index); }
    @Override String copyRow(int index) {
        int source = index - headerSize;
        return source >= 0 && source < version.lines().size() ? line(version.lines().get(source)) : rowLabel(index);
    }
    @Override String copyAll() { return String.join("", version.lines()); }
    @Override String status() { return "Historical file @" + version.commitObject().substring(0, 12) + " · read only · "
        + version.path().label() + " · Ctrl+F Find · Ctrl+C Copy"; }
}
