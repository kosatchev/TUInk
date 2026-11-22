package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.widget.MenuBar;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.tui.flow.*;
import dev.tuink.tui.style.UiStyles;
import java.util.List;
import org.junit.jupiter.api.Test;

class TextViewMenuTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory;

    @Test void realMenuInvocationsCarryTheirArgumentsThroughTheRegistryAndKeepTheSubpageOpen() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("text"))) {
            var key = dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.F12);
            window.keymap.rebind(key, new CommandInvocation(dev.tuink.tui.command.TuinkCommand.VIEW_TEXT_OPTIONS.id(),
                java.util.Map.of("feature", "CURSOR_COLUMN")));
            window.event(key);
            assertEquals(TextViewPreferences.Feature.CURSOR_COLUMN, window.menu.textOptionsPage());
            window.event(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.ENTER));
            assertTrue(window.ui.textOptions(TextViewPreferences.View.EDITOR).cursorColumn());
            assertTrue(window.menu.isOpen());
            assertEquals(TextViewPreferences.Feature.CURSOR_COLUMN, window.menu.textOptionsPage());
            window.event(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.ESCAPE));
            assertTrue(window.menu.state().parents().isEmpty(), "Escape returns to View first");
            window.event(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.ESCAPE));
            assertFalse(window.menu.isOpen());
            window.keymap.rebind(key, new CommandInvocation(dev.tuink.tui.command.TuinkCommand.VIEW_TEXT_TOGGLE.id(),
                java.util.Map.of("feature", "LINE_NUMBERS", "view", "EDITOR")));
            window.event(key);
            assertTrue(window.ui.textOptions(TextViewPreferences.View.EDITOR).lineNumbers(),
                "A stale or programmatic command must respect the same dependency as a disabled menu item");
        }
    }

    @Test void malformedCustomBindingsCannotCrashOrMutateTextDisplayPreferences() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("text"))) {
            var before = window.ui.settingsSnapshot(UiStyles.Theme.CYAN).textViews();
            var key = dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.F12);
            for (var arguments : List.of(java.util.Map.of("feature", "invalid", "view", "EDITOR"),
                java.util.Map.of("feature", "CURSOR_COLUMN", "view", "invalid"))) {
                window.keymap.rebind(key, new CommandInvocation(dev.tuink.tui.command.TuinkCommand.VIEW_TEXT_TOGGLE.id(), arguments));
                assertDoesNotThrow(() -> window.event(key));
                assertEquals(before, window.ui.settingsSnapshot(UiStyles.Theme.CYAN).textViews());
                assertEquals(List.of("text"), window.tabs.getFirst().tabSession().model().snapshotLines());
            }
        }
    }

    @Test void everyFeatureHasThreeIndependentChoicesWithTheirActualAvailability() {
        var ui = UiSessionState.from(AppSettings.defaults());
        var controller = new TopMenuController();
        for (var feature : TextViewPreferences.Feature.values()) {
            controller.openTextOptions(feature);
            var menu = TopMenuView.buildForController(ui, List.of(), -1, "Cyan", new CommandRouter(),
                controller, TestSurfaces.source(ui));
            var entries = MenuTestSupport.activeEntries(menu, controller.state());
            assertEquals(3, entries.size());
            for (var view : TextViewPreferences.View.values()) {
                var item = (MenuBar.Item<CommandInvocation>) entries.get(view.ordinal());
                assertEquals(view.name(), item.value().argument("view").orElseThrow());
                assertEquals(feature.name(), item.value().argument("feature").orElseThrow());
                assertEquals(ui.textOptions(view).available(feature), item.enabled());
                assertEquals(view.label(), item.label());
                assertEquals(ui.textOptions(view).enabled(feature), item.indicator().selected());
                assertTrue(item.keepOpen());
            }
        }
    }

    @Test void snapshotsAndLaunchOverridesKeepAllThreeProfiles() {
        var ui = UiSessionState.from(AppSettings.defaults());
        ui.toggleTextOption(TextViewPreferences.View.EDITOR, TextViewPreferences.Feature.CURSOR_COLUMN);
        ui.toggleTextOption(TextViewPreferences.View.MARKDOWN, TextViewPreferences.Feature.BRACKET_PAIR);
        ui.toggleTextOption(TextViewPreferences.View.DIFF, TextViewPreferences.Feature.ACTIVE_LINE_NUMBER);
        ui.toggleTextOption(TextViewPreferences.View.DIFF, TextViewPreferences.Feature.LINE_NUMBERS);
        var settings = ui.settingsSnapshot(UiStyles.Theme.CYAN);
        var session = new AppSettingsSession(settings, TuiCliOptions.parse(new String[] {"--read", "--theme=blue"}));
        assertEquals(settings.textViews(), session.initialSettings().textViews());
        assertEquals(settings, session.preferences(session.initialSettings()));
    }
}
