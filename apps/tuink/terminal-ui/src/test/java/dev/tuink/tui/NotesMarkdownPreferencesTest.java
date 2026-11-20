package dev.tuink.tui;

import static dev.tuink.tui.command.TuinkCommand.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.widget.MenuBar;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.AppSettings;
import dev.tuink.tui.flow.AppSettingsStoreFixtures;
import dev.tuink.tui.style.UiStyles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NotesMarkdownPreferencesTest {
    @TempDir Path directory;

    @Test void thePreviousFullConstructorInheritsTheOrdinaryPolicyForEveryCombination() {
        for (boolean both : List.of(false, true)) for (boolean preview : List.of(false, true)) {
            var d = AppSettings.defaults();
            var previous = new AppSettings(d.showTabBar(), d.wrapLines(), d.wrapWords(), d.readingMode(), d.confirmOnClose(), d.mouseMode(),
                d.highlightActiveGutter(), d.smartHomeEnd(), d.autoIndent(), d.autoPairs(), d.autoList(), d.visibleWhitespace(),
                d.syntaxHighlighting(), d.rainbowBrackets(), d.autoSelectionHighlight(), both, preview, d.markdownCodeHighlighting(),
                d.gutterDiffMode(), d.tabWidth(), d.tabInsertMode(), d.theme(), d.rightClickClipboard(), d.markdownVisualCopy(),
                d.showFileHistoryNotifications(), d.showDocumentPath(), d.projectSearch(), d.palettes(), d.autoReloadUnmodifiedFiles(),
                d.dragSelectedText(), d.resourceMode(), d.logAutoThresholdMiB(), d.logRefreshIntervalMs(), d.autoRefreshExplorer(),
                d.showHiddenExplorer());
            assertEquals(both, previous.notesMarkdownOpenBothTabs());
            assertEquals(preview, previous.notesMarkdownOpenInPreview());
            assertFalse(previous.markdownReplaceTabOnToggle());
            assertFalse(previous.notesMarkdownReplaceTabOnToggle(), "Existing constructor signatures retain the former Ctrl+P tab pair behavior");
        }
    }

    @Test void snapshotsAndCliOverridesRetainIndependentOrdinaryAndNotesPolicies() {
        var ui = UiSessionState.from(AppSettings.defaults());
        ui.markdownOpenBothTabsSetting = false; ui.markdownOpenInPreviewSetting = true;
        ui.notesMarkdownOpenBothTabsSetting = true; ui.notesMarkdownOpenInPreviewSetting = false;
        ui.markdownReplaceTabOnToggleSetting = true; ui.notesMarkdownReplaceTabOnToggleSetting = false;
        var saved = ui.settingsSnapshot(UiStyles.Theme.CYAN);
        var session = new AppSettingsSession(saved, TuiCliOptions.parse(new String[] {"--read", "--no-mouse", "--theme=monochrome"}));
        var runtime = UiSessionState.from(session.initialSettings());
        assertFalse(runtime.markdownOpenBothTabsSetting); assertTrue(runtime.markdownOpenInPreviewSetting);
        assertTrue(runtime.notesMarkdownOpenBothTabsSetting); assertFalse(runtime.notesMarkdownOpenInPreviewSetting);
        assertTrue(runtime.markdownReplaceTabOnToggleSetting); assertFalse(runtime.notesMarkdownReplaceTabOnToggleSetting);
        assertEquals(saved, session.preferences(runtime.settingsSnapshot(UiStyles.Theme.MONOCHROME)));
    }

    @Test void notesOpeningItemsStayAvailableWithoutAVaultWhileOrdinaryItemsAreDisabledOnlyInNotesMode() {
        var ui = UiSessionState.from(AppSettings.defaults());
        ui.markdownOpenBothTabsSetting = false; ui.markdownOpenInPreviewSetting = true;
        ui.notesMarkdownOpenBothTabsSetting = true; ui.notesMarkdownOpenInPreviewSetting = false;
        ui.markdownReplaceTabOnToggleSetting = false; ui.notesMarkdownReplaceTabOnToggleSetting = true;
        for (boolean notes : List.of(false, true)) for (var kind : ActiveSurface.Kind.values()) {
            ui.sidebar.notesMode(notes);
            var surface = TestSurfaces.source(ui).withKind(kind).withRuntime(false, false);
            var noteMenu = menu(ui, surface, TopMenuController.NOTES_INDEX);
            assertTrue(item(noteMenu, NOTES_TOGGLE_MARKDOWN_OPEN_BOTH_TABS).enabled());
            assertTrue(item(noteMenu, NOTES_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW).enabled());
            assertTrue(item(noteMenu, NOTES_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE).enabled());
            assertEquals("[x] Open both Markdown tabs", item(noteMenu, NOTES_TOGGLE_MARKDOWN_OPEN_BOTH_TABS).label());
            assertEquals("[ ] Open Markdown in Preview", item(noteMenu, NOTES_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW).label());
            assertEquals("[x] Replace Markdown tab on Ctrl+P", item(noteMenu, NOTES_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE).label());
            var ordinary = menu(ui, surface, TopMenuController.SETTINGS_INDEX);
            assertEquals(!notes, item(ordinary, SETTINGS_TOGGLE_MARKDOWN_OPEN_BOTH_TABS).enabled());
            assertEquals(!notes, item(ordinary, SETTINGS_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW).enabled());
            assertEquals(!notes, item(ordinary, SETTINGS_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE).enabled());
            assertEquals("[ ] Open both Markdown tabs", item(ordinary, SETTINGS_TOGGLE_MARKDOWN_OPEN_BOTH_TABS).label());
            assertEquals("[x] Open Markdown in Preview", item(ordinary, SETTINGS_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW).label());
            assertEquals("[ ] Replace Markdown tab on Ctrl+P", item(ordinary, SETTINGS_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE).label());
        }
        assertNull(ui.project.root()); assertFalse(ui.notesAvailable);
    }

    @Test void explicitNotesMenuChoicesPersistWithoutChangingOrdinaryDefaultsOrCreatingAVault() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("keep source"))) {
            for (var command : List.of(NOTES_TOGGLE_MARKDOWN_OPEN_BOTH_TABS, NOTES_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW,
                NOTES_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE)) {
                window.command(MENU_NOTES); window.selectMenuCommand(command); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            }
            assertTrue(window.ui.notesMarkdownOpenBothTabsSetting); assertTrue(window.ui.notesMarkdownOpenInPreviewSetting);
            assertFalse(window.ui.markdownOpenBothTabsSetting); assertFalse(window.ui.markdownOpenInPreviewSetting);
            assertTrue(window.ui.notesMarkdownReplaceTabOnToggleSetting); assertFalse(window.ui.markdownReplaceTabOnToggleSetting);
            assertFalse(window.ui.notesAvailable); assertNull(window.ui.project.root());
            assertFalse(Files.exists(directory.resolve(".tuink")));
            assertEquals("keep source", Files.readString(window.document));
            assertFalse(window.active().state().isDirty());
            var preferences = window.settingsSession.preferences(window.ui.settingsSnapshot(window.host.theme));
            Path path = directory.resolve("opening-preferences.properties");
            AppSettingsStoreFixtures.save(path, preferences);
            assertEquals(preferences, AppSettingsStoreFixtures.loadSnapshot(path).settings());
        }
    }

    private static TopMenuView menu(UiSessionState ui, ActiveSurface surface, int index) {
        return TopMenuView.build(ui, List.of(), -1, "Cyan", new CommandRouter(), MenuBar.State.open(index), surface);
    }
    private static MenuBar.Item<?> item(TopMenuView view, TuinkCommand command) {
        return view.menus().stream().flatMap(menu -> menu.entries().stream())
            .filter(entry -> entry instanceof MenuBar.Item<?> item && ((CommandInvocation) item.value()).id().equals(command.id()))
            .map(entry -> (MenuBar.Item<?>) entry).findFirst().orElseThrow();
    }
}
