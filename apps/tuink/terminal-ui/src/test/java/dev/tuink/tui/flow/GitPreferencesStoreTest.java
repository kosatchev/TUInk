package dev.tuink.tui.flow;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitPreferencesStoreTest {
    @TempDir Path directory;
    @Test void olderSettingsUseDefaultsAndAllGitPreferencesRoundTrip() throws Exception {
        Path path = directory.resolve("tuink.properties"); AppSettingsStore.save(path, AppSettings.defaults());
        String old = Files.readString(path).lines().filter(line -> !line.startsWith("git.")).collect(java.util.stream.Collectors.joining("\n"));
        Files.writeString(path, old); assertEquals(GitPreferences.defaults(), AppSettingsStore.load(path).git());
        Files.writeString(path, old + "\ngit.refreshSeconds=0\ngit.maximumEntries=1000\ngit.historyCommits=2000\ngit.diffKiB=256\ngit.logKiB=4\n");
        var loaded = AppSettingsStore.load(path); assertEquals(new GitPreferences(0, 1000, 2000, 256, 4), loaded.git());
        AppSettingsStore.save(path, loaded); assertEquals(loaded, AppSettingsStore.load(path));
    }
    @Test void invalidGitValuesUseTheExistingExplicitRepairAndDoNotDiscardValidSiblings() throws Exception {
        Path path = directory.resolve("tuink.properties"); AppSettingsStore.save(path, AppSettings.defaults());
        String original = Files.readString(path).replace("git.diffKiB=1024", "git.diffKiB=7").replace("git.refreshSeconds=30", "git.refreshSeconds=0");
        Files.writeString(path, original);
        var failure = assertThrows(AppSettingsStore.UnsupportedSettingsException.class, () -> AppSettingsStore.load(path));
        assertEquals(original, Files.readString(path)); assertEquals(0, failure.repairedSettings().git().refreshSeconds());
        assertEquals(1024, failure.repairedSettings().git().diffKiB());
        AppSettingsStore.repairIfUnchanged(failure); assertEquals(failure.repairedSettings(), AppSettingsStore.load(path));
    }
    @Test void unknownGitKeysAndUnsupportedChoicesAreRejected() throws Exception {
        Path path = directory.resolve("tuink.properties"); AppSettingsStore.save(path, AppSettings.defaults());
        Files.writeString(path, "\ngit.autoFetch=true\n", StandardOpenOption.APPEND);
        assertThrows(AppSettingsStore.UnsupportedSettingsException.class, () -> AppSettingsStore.load(path));
        assertThrows(IllegalArgumentException.class, () -> GitPreferences.defaults().with("history", 20000));
        assertThrows(IllegalArgumentException.class, () -> GitPreferences.defaults().with("log", 0));
    }

    @Test void autoStageRoundTripsRepositoryPathsAndKeepsOtherRepositoriesDisabled() throws Exception {
        Path path = directory.resolve("tuink.properties");
        String repository = directory.resolve("repo with spaces/.git").toUri().toString();
        AppSettingsStore.save(path, AppSettings.defaults());
        Files.writeString(path, "\ngit.autoStageRepositories=" + repository + "\n", StandardOpenOption.APPEND);
        var loaded = AppSettingsStore.load(path);
        assertTrue(loaded.git().autoStage(repository));
        assertFalse(loaded.git().autoStage(directory.resolve("other/.git").toUri().toString()));
        AppSettingsStore.save(path, loaded);
        assertEquals(loaded, AppSettingsStore.load(path));
        assertFalse(loaded.git().toggleAutoStage(repository).autoStage(repository));
    }
}
