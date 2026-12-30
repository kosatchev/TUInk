"""Navigate native command menus by their visible labels, including nested levels."""

import re

VIEW = b"\x1bOR"
SETTINGS = b"\x1b[15~"

# Existing scenario names describe the same preferences after regrouping.
_PATHS = {
    "Wrap Lines": ("Line wrapping", "Wrap lines"),
    "Wrap lines": ("Line wrapping", "Wrap lines"),
    "Wrap by words": ("Line wrapping", "Wrap by words"),
    "Show Tab Bar": ("Interface", "Show tab bar"),
    "Show tab bar": ("Interface", "Show tab bar"),
    "Document Path": ("Interface", "Document path"),
    "History": ("Palettes", "History"),
    "Visible tabs/spaces": ("Text appearance", "Visible tabs/spaces"),
    "Syntax highlighting": ("Text appearance", "Syntax highlighting"),
    "Rainbow brackets": ("Text appearance", "Rainbow brackets"),
    "MD code syntax": ("Markdown", "Code syntax highlighting"),
    "Code syntax highlighting": ("Markdown", "Code syntax highlighting"),
    "MD copy as displayed": ("Markdown", "Copy as displayed"),
    "Copy as displayed": ("Markdown", "Copy as displayed"),
    "Open both Markdown tabs": ("Markdown", "Open both tabs"),
    "Open Markdown in Preview": ("Markdown", "Open in Preview"),
    "Replace Markdown tab on Ctrl+P": ("Markdown", "Replace tab on Ctrl+P"),
    "Right-click: copy/paste": ("Mouse", "Right-click: copy/paste"),
    "Confirm on close": ("Documents", "Confirm on close"),
    "Local history (session)": ("Documents", "Local history (session)"),
    "Auto reload unmodified files": ("Documents", "Auto reload unmodified files"),
    "Drag selected text": ("Mouse", "Drag selected text"),
}


def menu_path(label, *, notes=False):
    path = _PATHS.get(label, (label,))
    if notes and path[0] == "Markdown":
        path = ("Markdown opening",) + path[1:]
    return path


def menu_open(session):
    if len(session.screen.lines) <= 1:
        return False
    top = session.screen.lines[1]
    return ("┌" in top and "┐" in top) or bool(re.search(r"\+-{2,}\+", top))


def _glyphs(session):
    return ("│", "›") if "┌" in session.screen.lines[1] else ("|", ">")


def _find(session, label):
    edge, caret = _glyphs(session)
    for row, line in enumerate(session.screen.lines[1:], 1):
        start = 0
        while (column := line.find(label, start)) >= 0:
            start = column + len(label)
            left, right = line.rfind(edge, 0, column), line.find(edge, start)
            if left < 0 or right < 0:
                continue
            if line[left + 1:column].strip(" []()✓●x*" + caret):
                continue
            tail = line[start:right]
            if tail and not tail[0].isspace():
                continue
            prefix = line[left + 1:column]
            return row, column, any(mark in prefix for mark in ("[✓]", "(●)", "[x]", "(*)"))
    return None


def item(session, label):
    session.expect(lambda: menu_open(session), "open command menu")
    for _ in range(48):
        found = _find(session, label)
        if found is not None:
            return found
        _down(session)
    raise AssertionError("Missing native menu item: " + label + "\n" + session.screen.text)


def click(session, row, column):
    session.mouse(0, row, column + 1)
    session.mouse(0, row, column + 1, release=True)


def focus(session, label):
    """Navigate through the real menu even when mouse reporting is disabled."""
    session.expect(lambda: menu_open(session) and bool(_selection(session)), "visible command menu selection")
    for _ in range(48):
        found = _find(session, label)
        if found is not None:
            row, column, _ = found
            line = session.screen.lines[row]
            edge, caret = _glyphs(session)
            left = line.rfind(edge, 0, column)
            if caret in line[left + 1:column]:
                return found
        _down(session)
    raise AssertionError("Menu item cannot receive keyboard focus: " + label + "\n" + session.screen.text)


def _selection(session):
    edge, caret = _glyphs(session)
    selected = []
    for line in session.screen.lines[1:]:
        start = 0
        while (left := line.find(edge + caret, start)) >= 0:
            right = line.find(edge, left + 2)
            if right >= 0:
                selected.append((left, line[left + 2:right].strip()))
            start = left + 2
    return tuple(selected)


def _down(session):
    before = _selection(session)
    session.send(b"\x1b[B", 0.04)
    session.expect(lambda: _selection(session) != before, "next menu selection rendered")


def open_path(session, menu_key, *labels):
    if menu_key is not None:
        session.send(menu_key)
    for label, child in zip(labels, labels[1:]):
        focus(session, label)
        before = _selection(session)
        previous_child = _find(session, child)
        session.send(b"\x1b[C")
        # A submenu with no enabled commands keeps the caret on its parent.
        session.expect(lambda: _selection(session) != before
                       or (previous_child is None and _find(session, child) is not None),
                       "opened submenu " + label)
    return item(session, labels[-1])


def open_item(session, menu_key, label, *, notes=False):
    return open_path(session, menu_key, *menu_path(label, notes=notes))


def activate(session, menu_key, *labels):
    open_path(session, menu_key, *labels)
    focus(session, labels[-1])
    session.send(b"\r")
    session.expect(lambda: not menu_open(session), "menu action completed")


def dismiss(session):
    session.send(b"\t")  # Tab dismisses the entire path, independently of nesting depth.
    session.expect(lambda: not menu_open(session), "command menu dismissed")
