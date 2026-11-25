package dev.tuink.tui;

import static dev.tuink.tui.command.TuinkCommand.APP_QUIT;
import static dev.tuink.tui.command.TuinkCommand.CURSOR_HOME;
import static dev.tuink.tui.command.TuinkCommand.DOCUMENT_SAVE;
import static dev.tuink.tui.command.TuinkCommand.DOCUMENT_SAVE_AS;
import static dev.tuink.tui.command.TuinkCommand.EDIT_INSERT_NEWLINE;
import static dev.tuink.tui.command.TuinkCommand.EDIT_SELECT_ALL;
import static dev.tuink.tui.command.TuinkCommand.EDIT_TOGGLE_LINE_COMMENT;
import static dev.tuink.tui.command.TuinkCommand.SEARCH_NEXT;
import static dev.tuink.tui.command.TuinkCommand.SEARCH_PREVIOUS;
import static dev.tuink.tui.command.TuinkCommand.TAB_ACTIVATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuink.editor.command.CommandId;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.SearchFocus;
import dev.tuink.tui.keymap.Keymap;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.widget.MenuBar;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CommandRouterTest {
    private final CommandRouter router = new CommandRouter();

    @Test
    void keyboardAndMenuActionsProduceTheSameSemanticInvocation() {
        CommandInvocation keyboard = router.invocationFor(
            KeyStroke.of(KeyStroke.Key.SLASH, KeyStroke.Modifier.CTRL)
        ).orElseThrow();
        CommandInvocation menu = CommandInvocation.of(EDIT_TOGGLE_LINE_COMMENT.id());

        assertEquals(EDIT_TOGGLE_LINE_COMMENT.id(), keyboard.id());
        assertEquals(keyboard, menu);
        assertEquals(EDIT_TOGGLE_LINE_COMMENT, router.invoke(keyboard).orElseThrow());
        assertEquals(EDIT_TOGGLE_LINE_COMMENT, router.invoke(menu).orElseThrow());
    }

    @Test
    void actualMenuSelectionJoinsTheSameCommandPath() {
        TopMenuController controller = new TopMenuController();
        controller.adopt(MenuBar.State.open(TopMenuController.EDIT_INDEX));
        var entries = menuView(controller).menus().get(TopMenuController.EDIT_INDEX).entries();
        int target = java.util.stream.IntStream.range(0, entries.size())
            .filter(index -> entries.get(index) instanceof MenuBar.Item<?> item
                && ((CommandInvocation) item.value()).id().equals(EDIT_TOGGLE_LINE_COMMENT.id()))
            .findFirst().orElseThrow();
        for (int attempt = 0; controller.state().selectedEntryIndex() != target && attempt < entries.size(); attempt++) {
            TopMenuInputRouter.route(controller, menuPlacement(controller), router, KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
        }
        assertEquals(target, controller.state().selectedEntryIndex());

        TopMenuInputRouter.Result selected = TopMenuInputRouter.route(
            controller,
            menuPlacement(controller),
            router,
            KeyStroke.of(KeyStroke.Key.ENTER)
        );
        CommandInvocation keyboard = router.invocationFor(
            KeyStroke.of(KeyStroke.Key.SLASH, KeyStroke.Modifier.CTRL)
        ).orElseThrow();

        assertTrue(selected.consumed());
        assertEquals(keyboard, selected.command());
        assertEquals(EDIT_TOGGLE_LINE_COMMENT, router.invoke(selected.command()).orElseThrow());
        assertEquals(MenuBar.State.closed(), controller.state());
    }

    @Test
    void multipleShortcutsAndMenuUseOneSaveAsCommand() {
        CommandInvocation ctrlK = router.invocationFor(
            KeyStroke.of(KeyStroke.Key.K, KeyStroke.Modifier.CTRL)
        ).orElseThrow();
        CommandInvocation ctrlShiftS = router.invocationFor(
            KeyStroke.of(KeyStroke.Key.S, KeyStroke.Modifier.CTRL, KeyStroke.Modifier.SHIFT)
        ).orElseThrow();
        CommandInvocation menu = CommandInvocation.of(DOCUMENT_SAVE_AS.id());

        assertEquals(DOCUMENT_SAVE_AS.id(), ctrlK.id());
        assertEquals(ctrlK, ctrlShiftS);
        assertEquals(ctrlK, menu);
        assertEquals(DOCUMENT_SAVE_AS, router.invoke(ctrlShiftS).orElseThrow());
    }

    @Test
    void unassignedPhysicalInputStaysOutsideTheRegistry() {
        assertFalse(router.invocationFor(KeyStroke.of(KeyStroke.Key.F12)).isPresent());
    }

    @Test
    void builtinsHaveUniqueIdsAndDispatchTheirCanonicalSemanticCommands() {
        assertEquals(
            TuinkCommand.values().length,
            Arrays.stream(TuinkCommand.values()).map(TuinkCommand::id).distinct().count()
        );
        for (TuinkCommand command : TuinkCommand.values()) {
            assertFalse(command.title().isBlank(), command.name());
            assertEquals(command, TuinkCommand.fromId(command.id()).orElseThrow());
            if (command == TAB_ACTIVATE) {
                assertEquals(new CommandRouter.ActivateTab(0), router.dispatch(
                    router.tabActivationInvocation(0)
                ).orElseThrow());
            } else if (command == TuinkCommand.GIT_SELECTION_OPEN || command == TuinkCommand.GIT_SELECTION_MERGE_BASE
                    || command == TuinkCommand.GIT_STAGE_SAVED || command == TuinkCommand.GIT_STAGE_FILE || command == TuinkCommand.GIT_UNSTAGE) {
                assertFalse(router.accepts(CommandInvocation.of(command.id())));
                assertEquals(command, router.invoke(new CommandInvocation(command.id(), java.util.Map.of("selection", "1"))).orElseThrow());
            } else if(command==TuinkCommand.GIT_REF_ACTION || command==TuinkCommand.GIT_CONTENT_ACTION) {
                assertFalse(router.accepts(CommandInvocation.of(command.id())));
                assertEquals(command,router.invoke(new CommandInvocation(command.id(),java.util.Map.of("selection","1","action",
                    command==TuinkCommand.GIT_CONTENT_ACTION?"stage-hunk":"SWITCH"))).orElseThrow());
            } else if (command == TuinkCommand.GIT_OPERATION_DETAILS || command == TuinkCommand.GIT_OPERATION_STOP
                    || command == TuinkCommand.GIT_OPERATION_CHECK) {
                assertFalse(router.accepts(CommandInvocation.of(command.id())));
                assertEquals(command, router.invoke(new CommandInvocation(command.id(), java.util.Map.of("operation", "id"))).orElseThrow());
            } else if (command == TuinkCommand.VIEW_TEXT_OPTIONS || command == TuinkCommand.VIEW_TEXT_TOGGLE) {
                var arguments = command == TuinkCommand.VIEW_TEXT_OPTIONS ? java.util.Map.of("feature", "BRACKET_PAIR")
                    : java.util.Map.of("feature", "BRACKET_PAIR", "view", "EDITOR");
                assertEquals(command, router.invoke(new CommandInvocation(command.id(), arguments)).orElseThrow());
            } else {
                assertEquals(command, router.invoke(CommandInvocation.of(command.id())).orElseThrow());
            }
        }
        assertTrue(TuinkCommand.fromId(CommandId.of("example.plugin.run")).isEmpty());
    }

    @Test
    void semanticSaveIdDoesNotEncodeItsKeyboardShortcut() {
        assertEquals(
            DOCUMENT_SAVE.id(),
            router.invocationFor(KeyStroke.of(KeyStroke.Key.S, KeyStroke.Modifier.CTRL))
                .orElseThrow()
                .id()
        );
    }

    @Test
    void preflightRejectsMalformedBindingsWithoutExecutingRoutesOrDroppingArguments() {
        var valid = CommandInvocation.of(EDIT_SELECT_ALL.id());
        var invalid = new CommandInvocation(EDIT_SELECT_ALL.id(), java.util.Map.of("unexpected", "value"));
        assertTrue(router.accepts(valid));
        assertFalse(router.accepts(invalid));
        assertTrue(router.dispatch(invalid).isEmpty());
        assertEquals("value", invalid.argument("unexpected").orElseThrow());
    }

    @Test
    void unknownSemanticBindingNeverFallsBackToAnotherAction() {
        Keymap<KeyStroke> custom = new Keymap<>();
        KeyStroke ctrlQ = KeyStroke.of(KeyStroke.Key.Q, KeyStroke.Modifier.CTRL);
        CommandInvocation pluginCommand = CommandInvocation.of("example.plugin.run");
        custom.bind(ctrlQ, pluginCommand);
        CommandRouter customRouter = new CommandRouter(custom);
        CommandInvocation resolved = customRouter.invocationFor(ctrlQ).orElseThrow();

        assertEquals(pluginCommand, resolved);
        assertTrue(customRouter.invoke(resolved).isEmpty());
        assertTrue(customRouter.dispatch(resolved).isEmpty());
        assertFalse(customRouter.accepts(resolved));
    }

    @Test
    void customPhysicalBindingDispatchesItsDeclaredSemanticCommand() {
        Keymap<KeyStroke> custom = new Keymap<>();
        KeyStroke ctrlQ = KeyStroke.of(KeyStroke.Key.Q, KeyStroke.Modifier.CTRL);
        custom.bind(ctrlQ, CommandInvocation.of(DOCUMENT_SAVE.id()));
        CommandRouter customRouter = new CommandRouter(custom);

        assertEquals(DOCUMENT_SAVE, customRouter.invoke(
            customRouter.invocationFor(ctrlQ).orElseThrow()
        ).orElseThrow());
    }

    @Test
    void dynamicTabActivationCarriesItsIndexThroughTheRegistry() {
        CommandInvocation invocation = router.tabActivationInvocation(3);

        assertEquals("tuink.tab.activate", invocation.id().value());
        assertEquals("3", invocation.argument("index").orElseThrow());
        assertEquals(3, router.invokeTabActivation(invocation).orElseThrow());
        assertEquals(3, assertInstanceOf(
            CommandRouter.ActivateTab.class,
            router.dispatch(invocation).orElseThrow()
        ).tabIndex());
        assertFalse(router.invoke(invocation).isPresent());
        assertThrows(IllegalArgumentException.class, () -> router.tabActivationInvocation(-1));
    }

    @Test
    void malformedTabArgumentsAreRejectedBeforeDispatch() {
        List<Map<String, String>> invalidArguments = List.of(
            Map.of(),
            Map.of("index", "-1"),
            Map.of("index", "not-an-index"),
            Map.of("index", "2147483648"),
            Map.of("index", "3", "unexpected", "value")
        );
        for (Map<String, String> arguments : invalidArguments) {
            CommandInvocation invalid = new CommandInvocation(TAB_ACTIVATE.id(), arguments);

            assertTrue(router.dispatch(invalid).isEmpty(), arguments.toString());
            assertTrue(router.invokeTabActivation(invalid).isEmpty(), arguments.toString());
        }
    }

    private TopMenuView.Placement menuPlacement(TopMenuController controller) {
        return menuView(controller).place(new Rect(0, 0, 80, 20));
    }

    private TopMenuView menuView(TopMenuController controller) {
        return TopMenuView.build(
            new UiSessionState(),
            List.of(),
            -1,
            "Cyan",
            router,
            controller.state(),
            TestSurfaces.source(new UiSessionState())
        );
    }
}
