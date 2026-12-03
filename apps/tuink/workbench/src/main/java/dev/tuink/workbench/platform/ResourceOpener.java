package dev.tuink.workbench.platform;

import java.io.IOException;
import java.net.URI;

/** Opens an admitted resource in an external application; the host supplies the platform implementation. */
@FunctionalInterface
public interface ResourceOpener {
    void open(URI resource) throws IOException;
}
