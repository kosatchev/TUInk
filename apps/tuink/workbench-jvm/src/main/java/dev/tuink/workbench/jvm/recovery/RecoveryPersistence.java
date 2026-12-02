package dev.tuink.workbench.jvm.recovery;

import dev.tuink.core.RecoverySnapshot;
import java.io.IOException;
import java.util.List;

/** JVM checkpoint storage plus owner-independent discovery of retained drafts. */
public interface RecoveryPersistence extends dev.tuink.editor.session.recovery.RecoveryPersistence<RecoverySnapshot> {
    default RecoveryStore.DiscoveryResult discoverAvailable() throws IOException {
        return new RecoveryStore.DiscoveryResult(List.of(), List.of());
    }
}
