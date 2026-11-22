package dev.tuink.tui;

import dev.tuiframe.widget.MenuBar;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.tui.command.TuinkCommand;
import java.util.ArrayList;
import java.util.List;

/** Descriptor lookup only; integration fixtures still navigate through real input. */
final class MenuTestSupport {
    private MenuTestSupport() {}

    static List<MenuBar.Item<CommandInvocation>> items(TopMenuView view, int menu) {
        return items(view.menus().get(menu).entries());
    }

    static List<MenuBar.Item<CommandInvocation>> items(List<MenuBar.Entry<CommandInvocation>> entries) {
        var result = new ArrayList<MenuBar.Item<CommandInvocation>>();
        for (var entry : entries) {
            if (entry instanceof MenuBar.Item<CommandInvocation> item) result.add(item);
            if (entry instanceof MenuBar.Submenu<CommandInvocation> submenu) result.addAll(items(submenu.entries()));
        }
        return List.copyOf(result);
    }

    static MenuBar.Item<CommandInvocation> item(TopMenuView view, int menu, TuinkCommand command) {
        return items(view, menu).stream().filter(item -> item.value().id().equals(command.id())).findFirst().orElseThrow();
    }

    static List<MenuBar.Entry<CommandInvocation>> children(TopMenuView view, int menu, String... keys) {
        var entries = view.menus().get(menu).entries();
        for (String key : keys) entries = entries.stream()
            .filter(entry -> entry instanceof MenuBar.Submenu<?> submenu && submenu.key().equals(key))
            .map(entry -> ((MenuBar.Submenu<CommandInvocation>) entry).entries()).findFirst().orElseThrow();
        return entries;
    }

    static List<MenuBar.Entry<CommandInvocation>> activeEntries(TopMenuView view, MenuBar.State state) {
        return children(view, state.openMenuIndex(), state.parents().stream().map(MenuBar.Parent::key).toArray(String[]::new));
    }

    static List<Integer> path(List<MenuBar.Entry<CommandInvocation>> entries, TuinkCommand command) {
        for (int index = 0; index < entries.size(); index++) {
            var entry = entries.get(index);
            if (entry instanceof MenuBar.Item<CommandInvocation> item && item.value().id().equals(command.id())) return List.of(index);
            if (entry instanceof MenuBar.Submenu<CommandInvocation> submenu) {
                var child = path(submenu.entries(), command);
                if (!child.isEmpty()) {
                    var result = new ArrayList<Integer>();
                    result.add(index); result.addAll(child);
                    return List.copyOf(result);
                }
            }
        }
        return List.of();
    }
}
