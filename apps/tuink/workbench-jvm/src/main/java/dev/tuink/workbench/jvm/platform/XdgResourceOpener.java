package dev.tuink.workbench.jvm.platform;

import dev.tuink.workbench.platform.ResourceOpener;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Linux external-file provider. Command arguments preserve native path spelling without shell expansion. */
public final class XdgResourceOpener implements ResourceOpener {
    @FunctionalInterface public interface Starter { void start(List<String> command) throws IOException; }
    private final Starter starter;
    public XdgResourceOpener() {
        this(command -> new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start());
    }
    public XdgResourceOpener(Starter starter) { this.starter = Objects.requireNonNull(starter); }
    @Override public void open(URI resource) throws IOException {
        if (!"file".equalsIgnoreCase(resource.getScheme())) throw new IOException("External opening requires a local file resource");
        Path path;
        try { path = Path.of(resource); }
        catch (IllegalArgumentException invalid) { throw new IOException("External opening requires a local file resource", invalid); }
        starter.start(List.of("xdg-open", path.toString()));
    }
}
