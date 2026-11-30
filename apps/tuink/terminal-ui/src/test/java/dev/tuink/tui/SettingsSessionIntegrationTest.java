package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.AppSettings;
import dev.tuink.tui.flow.WhitespaceMode;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.tui.style.UiStyles;
import dev.tuiframe.input.KeyStroke;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsSessionIntegrationTest {
    @TempDir
    Path directory;

    @Test
    void blockedPreferencesKeepTheirCauseAndWarnAfterSourceOrPreviewChanges() throws Exception {
        String reason = "Unsupported settings file profile: unsupported format marker";
        for (boolean preview : List.of(false, true)) {
            AppSettingsSession session = new AppSettingsSession(AppSettings.defaults(),
                TuiCliOptions.parse(new String[0]), reason);
            try (EditorWindowFixture window = new EditorWindowFixture(directory.resolve("blocked-" + preview),
                    "notes.md", List.of("keep"), session)) {
                assertFalse(session.canSavePreferences());
                assertTemporaryWarning(window, reason);
                window.notification.info("Unrelated operation completed");
                if (preview) window.event(KeyStroke.of(KeyStroke.Key.P, KeyStroke.Modifier.CTRL));
                boolean before = window.ui.whitespaceModeSetting != WhitespaceMode.OFF;

                window.command(TuinkCommand.VIEW_TOGGLE_WHITESPACE);

                assertEquals(!before, window.ui.whitespaceModeSetting != WhitespaceMode.OFF);
                assertTemporaryWarning(window, reason);
                window.notification.info("A newer operation completed");
                window.command(TuinkCommand.MENU_SETTINGS);
                assertEquals("A newer operation completed", window.notification.message,
                    "Opening a menu does not change preferences or republish the warning");
            }
        }
    }

    @Test
    void blockedSessionTracksExplicitChoicesRelativeToItsCliOverrides() throws Exception {
        String reason = "Settings file cannot be loaded";
        AppSettingsSession session = new AppSettingsSession(AppSettings.defaults(),
            TuiCliOptions.parse(new String[]{"--read", "--no-mouse", "--theme=monochrome"}), reason);
        try (EditorWindowFixture window = new EditorWindowFixture(directory, List.of("keep"), session)) {
            assertTrue(window.ui.readingModeSetting);
            assertFalse(window.ui.mouseModeSetting);
            assertEquals(UiStyles.Theme.MONOCHROME, window.host.theme);
            window.command(TuinkCommand.SETTINGS_TOGGLE_READING_MODE);
            assertFalse(window.ui.readingModeSetting);
            assertTemporaryWarning(window, reason);
            window.command(TuinkCommand.SETTINGS_TOGGLE_MOUSE);
            assertTrue(window.ui.mouseModeSetting);
            assertTemporaryWarning(window, reason);
            window.command(TuinkCommand.VIEW_CYCLE_THEME);
            assertFalse(window.host.theme == UiStyles.Theme.MONOCHROME);
            assertTemporaryWarning(window, reason);
        }
    }

    private static void assertTemporaryWarning(EditorWindowFixture window, String reason) {
        assertTrue(window.notification.message.startsWith("Settings changes apply only to this session."));
        assertTrue(window.notification.message.contains(reason));
        assertEquals(window.host.styles.windows().notifyWarning(), window.notification.style());
        assertEquals(-1L, window.notification.nanosUntilExpire(System.nanoTime()));
    }

    @Test
    void launchOverridesChangeTheSessionWithoutChangingSavedPreferences() throws Exception {
        try (EditorWindowFixture window = overriddenWindow()) {
            assertTrue(window.ui.readingModeSetting);
            assertFalse(window.ui.mouseModeSetting);
            assertEquals(UiStyles.Theme.MONOCHROME, window.host.theme);
            assertEquals(AppSettings.defaults(), preferences(window));
        }
    }

    @Test
    void anUnrelatedMenuChangeDoesNotPersistLaunchOverrides() throws Exception {
        try (EditorWindowFixture window = overriddenWindow()) {
            window.command(TuinkCommand.VIEW_TOGGLE_WHITESPACE);

            AppSettings saved = preferences(window);
            assertFalse(saved.visibleWhitespace());
            assertFalse(saved.readingMode());
            assertTrue(saved.mouseMode());
            assertEquals(UiStyles.Theme.CYAN, saved.theme());
            assertTrue(window.ui.readingModeSetting);
            assertFalse(window.ui.mouseModeSetting);
            assertEquals(UiStyles.Theme.MONOCHROME, window.host.theme);
        }
    }

    @Test
    void whitespaceChoicesChangeOnlyTheMarkersAndPersistTheSelectedMode() throws Exception {
        var lines = List.of("\talpha beta ", "    gamma");
        try (var window = new EditorWindowFixture(directory, false, lines)) {
            assertTrue(window.screenRow(window.rowStartingWith(" 1 ")).contains("→   alpha beta·"));
            var key = KeyStroke.of(KeyStroke.Key.F12);
            window.keymap.rebind(key, new CommandInvocation(TuinkCommand.VIEW_TOGGLE_WHITESPACE.id(),
                Map.of("value", "SIMPLIFIED")));
            window.event(key);
            assertTrue(window.screenRow(window.rowStartingWith(" 1 ")).contains("│   alpha beta "));
            assertTrue(window.screenRow(window.rowStartingWith(" 2 ")).contains("│   gamma"));
            assertEquals(WhitespaceMode.SIMPLIFIED, preferences(window).whitespaceMode());
            assertEquals(lines, window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());

            window.command(TuinkCommand.VIEW_TOGGLE_WHITESPACE);
            assertTrue(window.screenRow(window.rowStartingWith(" 1 ")).contains("    alpha beta "));
            assertEquals(WhitespaceMode.OFF, preferences(window).whitespaceMode());
        }
    }

    @Test
    void twoReadingModeChangesPersistAnExplicitChoiceMatchingTheLaunchOverride() throws Exception {
        try (EditorWindowFixture window = overriddenWindow()) {
            window.command(TuinkCommand.SETTINGS_TOGGLE_READING_MODE);
            window.command(TuinkCommand.SETTINGS_TOGGLE_READING_MODE);

            AppSettings saved = preferences(window);
            assertTrue(saved.readingMode());
            assertTrue(saved.mouseMode());
            assertEquals(UiStyles.Theme.CYAN, saved.theme());
        }
    }

    @Test
    void twoMouseChangesPersistAnExplicitChoiceMatchingTheLaunchOverride() throws Exception {
        try (EditorWindowFixture window = overriddenWindow()) {
            window.command(TuinkCommand.SETTINGS_TOGGLE_MOUSE);
            window.command(TuinkCommand.SETTINGS_TOGGLE_MOUSE);

            AppSettings saved = preferences(window);
            assertFalse(saved.mouseMode());
            assertFalse(saved.readingMode());
            assertEquals(UiStyles.Theme.CYAN, saved.theme());
        }
    }

    @Test
    void anUnavailableMouseActionDoesNotBecomeASavedChoice() throws Exception {
        try (EditorWindowFixture window = overriddenWindow()) {
            window.mouseAvailable = false;
            window.command(TuinkCommand.SETTINGS_TOGGLE_MOUSE);

            assertFalse(window.ui.mouseModeSetting);
            assertTrue(window.notification.message.contains("unavailable"));
            assertEquals(AppSettings.defaults(), preferences(window));
        }
    }

    @Test
    void aFullThemeCyclePersistsTheExplicitThemeEvenWhenItMatchesTheLaunchOverride() throws Exception {
        try (EditorWindowFixture window = overriddenWindow()) {
            for (int step = 0; step < 3; step++) {
                window.command(TuinkCommand.VIEW_CYCLE_THEME);
            }

            AppSettings saved = preferences(window);
            assertEquals(UiStyles.Theme.MONOCHROME, saved.theme());
            assertFalse(saved.readingMode());
            assertTrue(saved.mouseMode());
        }
    }

    @Test
    void ordinaryChangesWithoutOverridesRemainPersistent() throws Exception {
        try (EditorWindowFixture window = new EditorWindowFixture(directory, false, List.of("keep"))) {
            window.command(TuinkCommand.SETTINGS_TOGGLE_READING_MODE);
            window.command(TuinkCommand.SETTINGS_TOGGLE_MOUSE);
            window.command(TuinkCommand.VIEW_CYCLE_THEME);

            AppSettings saved = preferences(window);
            assertTrue(saved.readingMode());
            assertFalse(saved.mouseMode());
            assertEquals(UiStyles.Theme.BLUE, saved.theme());
        }
    }

    private EditorWindowFixture overriddenWindow() throws Exception {
        AppSettingsSession session = new AppSettingsSession(AppSettings.defaults(),
            TuiCliOptions.parse(new String[]{"--read", "--no-mouse", "--theme=monochrome"}));
        return new EditorWindowFixture(directory, List.of("keep"), session);
    }

    private static AppSettings preferences(EditorWindowFixture window) {
        return window.settingsSession.preferences(window.ui.settingsSnapshot(window.host.theme));
    }
}
