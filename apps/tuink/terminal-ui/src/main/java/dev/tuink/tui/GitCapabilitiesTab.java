package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.RepositoryCapabilities;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Local diagnostics use the same readable, searchable text surface as other Git reports. */
final class GitCapabilitiesTab extends GitFileTab {
    final RepositoryCapabilities.Result result;
    final dev.tuink.project.git.RepositorySnapshot.Location repositoryLocation;
    GitCapabilitiesTab(RepositoryCapabilities.Result result, long generation, Path directory,
            dev.tuink.project.git.RepositorySnapshot.Location location, Consumer<String> copy) {
        super(List.of("Git capabilities", UiSymbols.label("Local inspection · Settings → Git → Capabilities to refresh"), ""),
            lines(result).stream().map(line -> line + "\n").toList(), "", generation, copy);
        this.result = result; repositoryDirectory = directory; repositoryLocation = location;
    }
    private static List<String> lines(RepositoryCapabilities.Result result) {
        if (result instanceof RepositoryCapabilities.Failure failure) return List.of(failure.message());
        if (!(result instanceof RepositoryCapabilities.Ready ready)) return List.of("Inspection cancelled");
        var snapshot = ready.snapshot(); var rows = new ArrayList<String>();
        rows.add(snapshot.version()); rows.add(snapshot.supported() ? "Compatible Git detected" : "Unsupported Git version");
        rows.add(""); rows.add("Extensions"); rows.addAll(snapshot.extensions());
        rows.add(""); rows.add("Implemented operations"); rows.addAll(snapshot.operations());
        rows.add(""); rows.add("Current limits of support"); rows.addAll(snapshot.limitations());
        return List.copyOf(rows);
    }
    @Override public String qualifier() { return "Git capabilities"; }
    @Override public Path captionPath() { return repositoryDirectory; }
    @Override String status() { return UiSymbols.label("Git capabilities · ") + positionStatus() + UiSymbols.label(" · Ctrl+F Find · Ctrl+C Copy"); }
}
