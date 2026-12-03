package dev.tuink.workbench.platform;

import java.io.IOException;
import java.util.List;

/** A scoped external terminal request. Capture precedes worker execution and cancellation revokes late launches. */
public interface ExternalTerminal extends AutoCloseable {
    interface Launch { boolean open() throws IOException, InterruptedException; }
    Launch prepare(List<String> command);
    void cancel();
    @Override void close();
}
