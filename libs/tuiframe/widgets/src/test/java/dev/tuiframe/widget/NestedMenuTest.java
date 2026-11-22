package dev.tuiframe.widget;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.style.CellStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class NestedMenuTest {
    private static final Rect WIDE = new Rect(0, 0, 100, 16);

    @Test void keyboardOpensChildrenAndRestoresTheParentsSelectionAndViewport() {
        List<MenuBar.Entry<String>> entries = longEntries(18);
        entries.set(12, submenu("appearance", "Appearance", List.of(item("first"), item("last"))));
        var menus = menus(entries);
        var parent = place(menus, new MenuBar.State(0, 12, 10), new Rect(0, 0, 100, 8));
        var child = place(menus, changed(parent, KeyStroke.Key.ARROW_RIGHT), parent.bounds());
        assertEquals(2, child.visiblePopupBounds().size());
        assertEquals(List.of(new MenuBar.Parent("appearance", 12, 10)), child.state().parents());
        child = place(menus, changed(child, KeyStroke.Key.ARROW_DOWN), parent.bounds());
        assertEquals("last", invoked(child, KeyStroke.Key.ENTER).value());
        assertEquals(parent.state(), changed(child, KeyStroke.Key.ESCAPE));
        assertEquals(parent.state(), changed(child, KeyStroke.Key.ARROW_LEFT));
    }

    @Test void narrowFramesShowOneLevelAndClickableBackWhileResizeRetainsThePath() {
        var menus = menus(List.of(submenu("settings", "Settings", List.of(item("Long choice one"), item("Long choice two")))));
        var parent = place(menus, MenuBar.State.open(0), WIDE);
        var childState = changed(parent, KeyStroke.Key.ENTER);
        var narrow = place(menus, childState, new Rect(0, 0, 24, 10));
        assertEquals(1, narrow.visiblePopupBounds().size());
        assertTrue(paint(narrow).contains("‹ Back"));
        Rect box = narrow.popupBounds().orElseThrow();
        var back = state(narrow, press(box.y() + 1, box.x() + 2));
        assertEquals(parent.state(), back);
        var wide = place(menus, narrow.state(), WIDE);
        assertEquals(2, wide.visiblePopupBounds().size());
        assertEquals(narrow.state().parents(), wide.state().parents());
        assertEquals(parent.state(), changed(wide, KeyStroke.Key.ARROW_LEFT));
    }

    @Test void submenusCanOpenLeftAndKeepEveryPopupInsideAnOffsetViewport() {
        var menus = List.of(new MenuBar.Menu<String>("Heading long enough to anchor", 0, List.of(item("unused"))),
            new MenuBar.Menu<String>("Other", 0, List.of(submenu("child", "Child", List.of(item("child value"))))));
        Rect layer = new Rect(7, 4, 50, 12);
        var child = place(menus, MenuBar.State.openPath(1, "child"), layer);
        assertEquals(2, child.visiblePopupBounds().size());
        Rect root = child.visiblePopupBounds().getFirst();
        Rect nested = child.visiblePopupBounds().getLast();
        assertTrue(nested.rightExclusive() <= root.x());
        for (Rect box : child.visiblePopupBounds()) {
            assertTrue(layer.contains(box.x(), box.y()));
            assertTrue(layer.contains(box.rightExclusive() - 1, box.bottomExclusive() - 1));
        }
    }

    @Test void disabledAndClippedSubmenusNeverOpenOrInvokeTheirContents() {
        var children = List.<MenuBar.Entry<String>>of(item("value"));
        var disabled = new MenuBar.Submenu<>("disabled", "Disabled", 0, false, children);
        var menus = menus(List.of(disabled, submenu("enabled", "Long enabled submenu", children)));
        var narrow = place(menus, MenuBar.State.open(0), new Rect(0, 0, 8, 8));
        assertEquals(1, narrow.state().selectedEntryIndex());
        assertTrue(narrow.handle(key(KeyStroke.Key.ENTER), focus(narrow)).output().isEmpty());
        assertTrue(narrow.handle(press(2, 2), focus(narrow)).output().isEmpty());
        var wide = place(menus, narrow.state(), WIDE);
        var child = place(menus, changed(wide, KeyStroke.Key.ARROW_RIGHT), WIDE);
        assertEquals("enabled", child.state().parents().getLast().key());
        assertEquals("value", invoked(child, KeyStroke.Key.ENTER).value());
    }

    @Test void semanticIndicatorsStayIndependentOfKeyboardHighlightAndKeepTheirLabelsPlain() {
        var checked = marked("saved", MenuBar.Indicator.CHECKED, false);
        var radio = marked("choice", MenuBar.Indicator.SELECTED, false);
        var menus = menus(List.of(checked, marked("other", MenuBar.Indicator.UNCHECKED, false), radio));
        var placement = place(menus, new MenuBar.State(0, 1, 0), WIDE);
        String screen = paint(placement);
        assertEquals("saved", checked.label());
        assertTrue(screen.contains(" [✓] saved"));
        assertTrue(screen.contains("›[ ] other"));
        assertTrue(screen.contains(" (●) choice"));
        assertEquals("other", invoked(placement, KeyStroke.Key.SPACE).value());
        assertTrue(checked.indicator().selected());
        assertTrue(radio.indicator().selected());
    }

    @Test void keepOpenInvocationRetainsTheWholePathAndTheExactSelection() {
        var menus = menus(List.of(submenu("options", "Options", List.of(
            marked("one", MenuBar.Indicator.UNCHECKED, true), marked("two", MenuBar.Indicator.CHECKED, true)))));
        var child = place(menus, MenuBar.State.openPath(0, "options").withSelection(1, 0), WIDE);
        var invocation = invoked(child, KeyStroke.Key.ENTER);
        assertEquals("two", invocation.value());
        assertEquals(child.state(), invocation.state());
        assertEquals(MenuBar.State.closed(), changed(child, KeyStroke.Key.TAB));
    }

    @Test void aChildScrollbarRetainsItsPathAndReleasesCaptureAfterDraggingOutside() {
        var menus = menus(List.of(submenu("list", "List", longEntries(20))));
        Rect bounds = new Rect(0, 0, 70, 8);
        var child = place(menus, MenuBar.State.openPath(0, "list"), bounds);
        var bar = child.scrollbar().orElseThrow();
        var captured = child.handle(press(bar.track().y(), bar.track().x()), focus(child));
        assertEquals(PointerCaptureRequest.ACQUIRE, captured.pointerCaptureRequest());
        var dragging = place(menus, state(captured), bounds);
        var down = dragging.handle(new PointerEvent(100, bar.track().x(), PointerEvent.Kind.DRAG,
            PointerEvent.Button.LEFT, Set.of()), focus(dragging));
        var bottom = place(menus, state(down), bounds);
        assertEquals(child.state().parents(), bottom.state().parents());
        assertEquals(15, bottom.state().firstVisibleEntryIndex());
        var released = bottom.handle(new PointerEvent(100, 100, PointerEvent.Kind.RELEASE,
            PointerEvent.Button.LEFT, Set.of()), focus(bottom));
        assertEquals(PointerCaptureRequest.RELEASE, released.pointerCaptureRequest());
        assertNull(state(released).drag());
        assertEquals(child.state().parents(), state(released).parents());
    }

    @Test void scrollingAChildDoesNotMoveItsSelectionAndScrollingItsParentClosesTheChild() {
        var entries = longEntries(20);
        entries.set(1, submenu("child", "Child", longEntries(20)));
        var menus = menus(entries);
        Rect bounds = new Rect(0, 0, 100, 8);
        var child = place(menus, MenuBar.State.openPath(0, "child"), bounds);
        Rect box = child.popupBounds().orElseThrow();
        var scrolled = place(menus, state(child, wheel(box.y() + 1, box.x() + 2)), bounds);
        assertEquals(3, scrolled.state().firstVisibleEntryIndex());
        assertEquals(0, scrolled.state().selectedEntryIndex());
        Rect parent = scrolled.visiblePopupBounds().getFirst();
        var root = state(scrolled, wheel(parent.y() + 1, parent.x() + 2));
        assertTrue(root.parents().isEmpty());
        assertEquals(3, root.firstVisibleEntryIndex());
        assertEquals(1, root.selectedEntryIndex());
    }

    @Test void mouseHoverOpensTheVisibleSubmenuAndPreservesItsAlreadyScrolledChild() {
        var menus = menus(List.of(submenu("first", "First", longEntries(20)), submenu("second", "Second", List.of(item("value")))));
        var root = place(menus, MenuBar.State.open(0), WIDE);
        Rect box = root.popupBounds().orElseThrow();
        var child = place(menus, state(root, hover(box.y() + 1, box.x() + 2)), WIDE);
        assertEquals("first", child.state().parents().getLast().key());
        child = place(menus, child.state().withSelection(5, 3), WIDE);
        assertTrue(child.handle(hover(box.y() + 1, box.x() + 2), focus(child)).output().isEmpty());
        var other = state(child, hover(box.y() + 2, box.x() + 2));
        assertEquals("second", other.parents().getLast().key());
    }

    @Test void childNavigationUsesItsOwnHomeEndPagesAndMnemonics() {
        var menus = menus(List.of(submenu("child", "Child", longEntries(20))));
        Rect bounds = new Rect(0, 0, 70, 8);
        var child = place(menus, MenuBar.State.openPath(0, "child"), bounds);
        var page = changed(child, KeyStroke.Key.PAGE_DOWN);
        assertEquals(5, page.selectedEntryIndex());
        var end = changed(child, KeyStroke.Key.END);
        assertEquals(19, end.selectedEntryIndex());
        child = place(menus, end, bounds);
        assertEquals("item19", invoked(child, KeyStroke.Key.ENTER).value());
        assertEquals(0, changed(child, KeyStroke.Key.HOME).selectedEntryIndex());
        assertEquals("item15", ((MenuBar.Invoked<?>) child.handle(new TextInput("i"), focus(child)).output().orElseThrow()).value());
    }

    @Test void stableSubmenuKeysSurviveReorderingAndMissingOwnersReturnToAUsableParent() {
        var submenu = submenu("saved", "Saved", List.of(item("value")));
        var original = menus(List.of(item("before"), submenu));
        var child = place(original, MenuBar.State.openPath(0, "saved"), WIDE);
        var reordered = place(menus(List.of(submenu, item("before"))), child.state(), WIDE);
        assertEquals(0, reordered.state().parents().getLast().selectedEntryIndex());
        assertEquals(0, changed(reordered, KeyStroke.Key.ESCAPE).selectedEntryIndex());
        var removed = place(menus(List.of(item("remaining"))), child.state(), WIDE);
        assertTrue(removed.state().parents().isEmpty());
        assertEquals("remaining", invoked(removed, KeyStroke.Key.ENTER).value());
    }

    @Test void submenuDescriptorsAndPathsAreImmutableAndRejectAmbiguousSiblingKeys() {
        var children = new ArrayList<MenuBar.Entry<String>>(List.of(item("old")));
        var submenu = submenu("stable", "Stable", children);
        children.set(0, item("new"));
        var child = place(menus(List.of(submenu)), MenuBar.State.openPath(0, "stable"), WIDE);
        assertEquals("old", invoked(child, KeyStroke.Key.ENTER).value());
        assertThrows(IllegalArgumentException.class, () -> menus(List.of(submenu, submenu)));
        assertThrows(IllegalArgumentException.class, () -> submenu("parent", "Parent", List.of(submenu, submenu)));
        assertThrows(IllegalArgumentException.class, () -> MenuBar.State.openPath(0, ""));
    }

    private static List<MenuBar.Menu<String>> menus(List<MenuBar.Entry<String>> entries) {
        return List.of(new MenuBar.Menu<>("Menu", 0, entries));
    }
    private static MenuBar.Item<String> item(String text) { return new MenuBar.Item<>(text, text, 0, true); }
    private static MenuBar.Item<String> marked(String text, MenuBar.Indicator indicator, boolean keepOpen) {
        return new MenuBar.Item<>(text, text, 0, true, LabelPolicy.DEFAULT, "", indicator, keepOpen);
    }
    private static MenuBar.Submenu<String> submenu(String key, String label, List<MenuBar.Entry<String>> entries) {
        return new MenuBar.Submenu<>(key, label, 0, true, entries);
    }
    private static List<MenuBar.Entry<String>> longEntries(int count) {
        List<MenuBar.Entry<String>> entries = new ArrayList<>();
        for (int index = 0; index < count; index++) entries.add(item("item" + index));
        return entries;
    }
    private static MenuBar.Placement<String> place(List<MenuBar.Menu<String>> menus, MenuBar.State state, Rect bounds) {
        return new MenuBar<>(menus, state).layout(bounds);
    }
    private static FocusContext focus(MenuBar.Placement<?> placement) {
        return new FocusContext(true, true, FocusSpace.root(placement.bounds()));
    }
    private static KeyStroke key(KeyStroke.Key key) { return KeyStroke.of(key); }
    private static MenuBar.State changed(MenuBar.Placement<String> placement, KeyStroke.Key key) {
        return state(placement, key(key));
    }
    private static MenuBar.State state(MenuBar.Placement<String> placement, TuiInputEvent event) {
        return state(placement.handle(event, focus(placement)));
    }
    private static MenuBar.State state(InteractionResult<MenuBar.Action<String>> result) {
        return assertInstanceOf(MenuBar.StateChanged.class, result.output().orElseThrow()).state();
    }
    private static MenuBar.Invoked<?> invoked(MenuBar.Placement<String> placement, KeyStroke.Key key) {
        return assertInstanceOf(MenuBar.Invoked.class, placement.handle(key(key), focus(placement)).output().orElseThrow());
    }
    private static PointerEvent press(int row, int col) {
        return new PointerEvent(row, col, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT, Set.of());
    }
    private static PointerEvent hover(int row, int col) {
        return new PointerEvent(row, col, PointerEvent.Kind.MOVE, PointerEvent.Button.NONE, Set.of());
    }
    private static PointerEvent wheel(int row, int col) {
        return new PointerEvent(row, col, PointerEvent.Kind.SCROLL_DOWN, PointerEvent.Button.NONE, Set.of());
    }
    private static String paint(MenuBar.Placement<String> placement) {
        var buffer = new CellBuffer(placement.bounds().bottomExclusive(), placement.bounds().rightExclusive());
        placement.paint(new Canvas(buffer), Theme.fixed(CellStyle.DEFAULT), WidgetState.FOCUSED);
        var text = new StringBuilder();
        for (int row = 0; row < placement.bounds().bottomExclusive(); row++) {
            for (int col = 0; col < placement.bounds().rightExclusive(); col++) text.append(buffer.get(row, col).grapheme());
            text.append('\n');
        }
        return text.toString();
    }
}
