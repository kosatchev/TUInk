package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import static dev.tuink.tui.command.TuinkCommand.*;

import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.widget.MenuBar;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.tui.flow.AppSettings;
import java.util.List;
import org.junit.jupiter.api.Test;

class GitMenuTest {
    @Test void gitCommandsHaveOneDedicatedRepositoryGatedMenu() {
        var ui = UiSessionState.from(AppSettings.defaults());
        for (boolean available : List.of(false, true)) {
            ui.gitAvailable = available;
            var view = view(ui, MenuBar.State.open(TopMenuController.GIT_INDEX));
            var git = view.menus().get(TopMenuController.GIT_INDEX);
            assertEquals(" Git", git.label());
            assertEquals(available, git.enabled());
            assertEquals(List.of(GIT_OPEN.id(), GIT_BRANCHES.id(), GIT_HISTORY.id(), FILE_HISTORY.id(), GIT_COMMIT.id(), GIT_AMEND.id(), GIT_IGNORE.id(), GIT_OPEN_ROOT.id(), GIT_REFRESH.id()),
                git.entries().stream().filter(e -> e instanceof MenuBar.Item<?>)
                    .map(e -> ((CommandInvocation) ((MenuBar.Item<?>) e).value()).id()).toList());
        }
        for (int index : List.of(TopMenuController.VIEW_INDEX, TopMenuController.EXPLORER_INDEX)) {
            var entries = view(ui, MenuBar.State.open(index)).menus().get(index).entries();
            assertFalse(entries.stream().filter(e -> e instanceof MenuBar.Item<?>)
                .map(e -> ((CommandInvocation) ((MenuBar.Item<?>) e).value()).id())
                .anyMatch(id -> List.of(GIT_OPEN.id(), GIT_BRANCHES.id(), GIT_HISTORY.id(), GIT_OPEN_ROOT.id(), GIT_REFRESH.id()).contains(id)));
        }
    }

    @Test void disabledGitShortcutDoesNotCreateAnInvisibleMenuOwner() {
        var ui = UiSessionState.from(AppSettings.defaults());
        var router = new CommandRouter();
        var controller = new TopMenuController();
        var placement = view(ui, MenuBar.State.closed()).place(new dev.tuiframe.geometry.Rect(0, 0, 120, 30));
        assertTrue(TopMenuInputRouter.route(controller, placement, router, KeyStroke.of(KeyStroke.Key.F8)).consumed());
        assertFalse(controller.isOpen());
        InputActionDispatcher.dispatchUi(MENU_GIT, ui, TestSurfaces.source(ui), controller, ignored -> {}, () -> {});
        assertFalse(controller.isOpen());
        ui.gitAvailable = true;
        InputActionDispatcher.dispatchUi(MENU_GIT, ui, TestSurfaces.source(ui), controller, ignored -> {}, () -> {});
        assertEquals(TopMenuController.GIT_INDEX, controller.state().openMenuIndex());
    }

    private static TopMenuView view(UiSessionState ui, MenuBar.State state) {
        return TopMenuView.build(ui, List.of(), -1, "Cyan", new CommandRouter(), state, TestSurfaces.source(ui));
    }
}
