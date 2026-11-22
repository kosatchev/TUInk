"""Real Files/Notes result opening with public Preview preferences and exact paint evidence."""

import json
import re
import unicodedata

from markdown_preview import (paired_captions_present, preview_selected,
                              set_checked_setting, source_position, source_selected)
from monochrome_theme import _basic_color, _sgr_operations
from notes import _click, _hashes, _ready, _vault, _wide_sidebar, CTRL_SHIFT_F
from vt import Screen


ESCAPE = b"\x1b[27u"
CURRENT_BACKGROUND = ("ansi", 14)  # Cyan's current match and Source selection: BRIGHT_CYAN.
HIDDEN_URL = "https://hidden.invalid/SECRET_TARGET"
RAW = ('---\ntitle: "View fixture"\nopaque: "preserve exactly"\n---\n'
       '# Visible heading\nbefore needle after\n[visible link](' + HIDDEN_URL + ')\nEND\n')


def result_preview_selected(text):
    return preview_selected(text) or preview_selected(text, "snapshot")


class PaintScreen(Screen):
    """Only add SGR colors to the existing geometry oracle; never infer colors from text."""
    def __init__(self, rows, cols):
        self.foreground = self.background = None
        self.inverse = False
        super().__init__(rows, cols)

    def resize(self, rows, cols):
        super().resize(rows, cols)
        self.colors = [[None] * cols for _ in range(rows)]

    @staticmethod
    def _color(value):
        return ("ansi", value[1]) if value and value[0] == "indexed" and value[1] < 16 else value

    def _put(self, ch):
        if self.wrap_pending and self.autowrap and not unicodedata.combining(ch):
            self.col = 0
            self._linefeed()
        row, col = self.row, self.col
        super()._put(ch)
        if not unicodedata.combining(ch) and ch not in ("\ufe0e", "\ufe0f"):
            color = self._color(self.foreground if self.inverse else self.background)
            self.colors[row][col] = color
            if col + 1 < self.cols and self.cells[row][col + 1] == "":
                self.colors[row][col + 1] = color

    def _scroll(self, count):
        height = self.bottom - self.top + 1
        amount = min(abs(count), height)
        region = self.colors[self.top:self.bottom + 1]
        blank = [[None] * self.cols for _ in range(amount)]
        super()._scroll(count)
        self.colors[self.top:self.bottom + 1] = (region[amount:] + blank if count > 0
                                                else blank + region[:height - amount])

    def _csi(self, raw, intermediate, command):
        if command == "m":
            for code, extended in _sgr_operations(raw.encode("ascii")):
                if code == 0:
                    self.foreground = self.background = None
                    self.inverse = False
                elif code == 7:
                    self.inverse = True
                elif code == 27:
                    self.inverse = False
                elif code == 39:
                    self.foreground = None
                elif code == 49:
                    self.background = None
                elif code == 38:
                    self.foreground = extended
                elif code == 48:
                    self.background = extended
                elif 30 <= code <= 37 or 90 <= code <= 97:
                    self.foreground = _basic_color(code)
                elif 40 <= code <= 47 or 100 <= code <= 107:
                    self.background = _basic_color(code)
            return
        row, col = self.row, self.col
        super()._csi(raw, intermediate, command)
        if raw.startswith("?") or command not in "JKP@":
            return
        values = [int(value or 0) for value in raw.split(";")] if raw else [0]
        if command in "JK":
            mode = values[0]
            for y in range(self.rows):
                for x in range(self.cols):
                    if command == "J" and (mode in (2, 3) or mode == 0 and (y, x) >= (row, col)
                                           or mode == 1 and (y, x) <= (row, col)):
                        self.colors[y][x] = None
                    elif command == "K" and y == row and (mode == 2 or mode == 0 and x >= col or mode == 1 and x <= col):
                        self.colors[y][x] = None
        elif command in "P@":
            count = min(values[0] or 1, self.cols - col)
            if command == "P":
                self.colors[row][col:] = self.colors[row][col + count:] + [None] * count
            else:
                self.colors[row][col:] = ([None] * count + self.colors[row][col:])[:self.cols - col]


def painted_token_cells(screen, token, *, min_column=55, background=CURRENT_BACKGROUND):
    """Return only current document-cell occurrences; sidebar matches cannot satisfy the oracle."""
    result = []
    for row in range(2, screen.rows - 1):
        for column in range(min_column, screen.cols - len(token) + 1):
            if ("".join(screen.cells[row][column:column + len(token)]) == token
                    and all(color == background for color in screen.colors[row][column:column + len(token)])):
                result.append((row, column))
    return result


def _repaint(session, name, predicate):
    before = len(session.log)
    session.resize(39 if session.screen.rows == 38 else 38, 120)
    session.expect(predicate, "fresh full repaint: " + name, timeout=10)
    payload = bytes(session.log[before:])
    painted = PaintScreen(session.screen.rows, session.screen.cols)
    painted.feed(payload)
    assert not painted.unknown, painted.unknown
    assert painted.lines == session.screen.lines, "SGR evidence must describe the actual current complete frame"
    (session.root / (name + ".repaint.ansi")).write_bytes(payload)
    session.snapshot(name)
    return painted


def _notes_setting(session, label, enabled):
    def item():
        _click(session, " Notes ", header=True)
        session.expect(lambda: any(label in line for line in session.screen.lines), "Notes preference " + label)
        return next((row, line) for row, line in enumerate(session.screen.lines) if label in line)
    row, line = item()
    if ("[x]" in line) != enabled:
        column = line.index(label) + 2
        session.mouse(0, row, column)
        session.mouse(0, row, column, release=True)
        session.expect(lambda: not any(label in line for line in session.screen.lines), "Notes preference accepted")
        _, line = item()
        assert ("[x]" in line) == enabled, line
    session.send(ESCAPE)
    session.expect(lambda: not any("[x] " + label in line or "[ ] " + label in line
                                   for line in session.screen.lines), "Notes menu dismissed")


def _search_and_open(session, mode, query):
    if mode == "notes":
        from notes import _click
        _click(session, " Notes ", header=True); _click(session, "Find in notes...")
    else:
        session.send(CTRL_SHIFT_F)
    session.expect(lambda: any(re.match(r"^\s*Find:\s", line[:54]) for line in session.screen.lines), "shared search field")
    session.send(b"\x01" + query.encode("utf-8") + b"\r")
    count = "1 match in 1 " + ("note" if mode == "notes" else "file")
    session.expect(lambda: count in session.screen.text and any("target.md (1)" in line[:54]
                   or mode == "notes" and "View fixture (1)" in line[:54] for line in session.screen.lines),
                   "one canonical complete " + mode + " result", timeout=10)
    # Query Down enters Results at its group, then Down selects the actual typed match.
    session.send(b"\x1b[B\x1b[B\r")
    session.expect(lambda: result_preview_selected(session.screen.text) and "Visible heading" in session.screen.text,
                   mode + " result respects Preview priority", timeout=10)


def _case(regressions, mode, both, result):
    name = "search-views-" + mode + ("-both" if both else "-preview-only")
    # Startup positively acknowledges the CLI root in the initial 30-column
    # sidebar. Keep its basename visible before this scenario widens the pane.
    root = regressions.root / ("sv-" + mode[0] + ("-both" if both else "-one"))
    if mode == "notes":
        config = _vault(root)
        target = root / "notes/target.md"
    else:
        root.mkdir()
        (root / ".git").mkdir()  # Do not inherit this repository's ignore rules.
        config = None
        target = root / "target.md"
    keep = root / "keep.txt"
    keep.write_text("KEEP_SOURCE_SENTINEL\n", encoding="utf-8")
    target.write_text(RAW, encoding="utf-8")
    paths = [keep, target] + ([config] if config else [])
    result.update(case=name, mode=mode, open_both=both, before=_hashes(root, paths), completed=False)
    with regressions.session(name, root, wait_for_startup=mode != "notes", max_heap_mb=192, timeout=85,
                             env_overrides={"COLORTERM": ""}) as session:
        result["pid"] = session.pid
        if mode == "notes":
            _ready(session, 1)
        else:
            session.resize(38, 120)
        # Begin with a different, explicitly named Source; the searched MD has never been opened.
        session.send(b"\x0f")
        session.expect(lambda: "Path:" in session.screen.text, "ordinary file picker for keep.txt")
        session.send(b"\x0c" + str(keep).encode("utf-8") + b"\r")
        session.expect(lambda: source_selected(session.screen.text) and "KEEP_SOURCE_SENTINEL" in session.screen.text
                       and "keep.txt" in session.screen.lines[0], "separate initial keep.txt Source", timeout=8)
        assert "target.md" not in session.screen.lines[1], "target must remain closed before searching"
        _wide_sidebar(session)
        setter = _notes_setting if mode == "notes" else set_checked_setting
        setter(session, "Open both Markdown tabs", both)
        setter(session, "Open Markdown in Preview", True)
        setter(session, "Replace Markdown tab on Ctrl+P", not both)
        session.snapshot("public-opening-preferences-target-closed")

        _search_and_open(session, mode, "needle")
        if both:
            assert paired_captions_present(session.screen.text), session.screen.lines[1]
        else:
            assert preview_selected(session.screen.text, "snapshot"), session.screen.lines[-1]
            assert "· Source" not in session.screen.lines[1], session.screen.lines[1]
        first = _repaint(session, "result-preview-current-highlight", lambda: result_preview_selected(session.screen.text)
                         and "before needle after" in session.screen.text)
        positions = painted_token_cells(first, "needle")
        assert positions, "The Preview document must paint the exact current match, not only its sidebar snippet"
        result["preview_current_cells"] = positions

        session.send(b"\x10")
        session.expect(lambda: source_selected(session.screen.text) and source_position(session) == (6, 14),
                       "Ctrl+P restores the same raw needle range", timeout=10)
        source = _repaint(session, "same-hit-source-selection", lambda: source_selected(session.screen.text)
                          and source_position(session) == (6, 14))
        result["source_selected_cells"] = painted_token_cells(source, "needle")
        assert result["source_selected_cells"], "Source must retain the exact selected match"
        session.send(b"\x10")
        back = _repaint(session, "same-hit-preview-restored", lambda: result_preview_selected(session.screen.text)
                        and "before needle after" in session.screen.text)
        assert painted_token_cells(back, "needle"), "Ctrl+P back must preserve current-result paint"

        _search_and_open(session, mode, HIDDEN_URL)
        session.expect(lambda: "This result is hidden in Preview" in session.screen.text,
                       "hidden raw link destination reports its actual representation limit", timeout=10)
        hidden = _repaint(session, "hidden-source-range-honest-preview", lambda: result_preview_selected(session.screen.text)
                          and "visible link" in session.screen.text)
        body = "\n".join(line[55:] for line in session.screen.lines[2:-2])
        assert HIDDEN_URL not in body, body
        assert not painted_token_cells(hidden, "visible link"), "A hidden URL must not fabricate a selected visible label"
        assert not painted_token_cells(hidden, "needle"), "The former visible match must not survive a new hidden result"
        session.send(b"\x10")
        expected = (7, RAW.splitlines()[6].index(HIDDEN_URL) + len(HIDDEN_URL) + 1)
        session.expect(lambda: source_selected(session.screen.text) and source_position(session) == expected,
                       "hidden Preview target still resolves the exact Source range", timeout=10)
        session.snapshot("hidden-result-exact-source")
        assert target.read_text(encoding="utf-8") == RAW
        assert keep.read_bytes() == b"KEEP_SOURCE_SENTINEL\n"
        session.finish()
        result.update(exit=session.status, completed=True)
    result.update(after=_hashes(root, paths), oracles={"target_initially_closed": True,
        "public_preferences": True, "preview_priority": True, "both_tabs_when_requested": both,
        "preview_document_current_highlight": True, "ctrl_p_same_raw_selection": True,
        "ctrl_p_back_same_preview_highlight": True, "hidden_url_notice_without_fake_selection": True,
        "hidden_url_exact_source_range": True, "source_bytes_unchanged": True})
    assert result["before"] == result["after"]


def search_views(regressions, distribution_manifest):
    manifest = {"scenario": "search-views", "distribution_sha256": distribution_manifest,
                "cases": [], "completed": False}
    try:
        # These two close-file Preview-only cases are the mandatory regressions; Both follows.
        for both in (False, True):
            for mode in ("files", "notes"):
                result = {}
                manifest["cases"].append(result)
                _case(regressions, mode, both, result)
        manifest["completed"] = True
    finally:
        (regressions.root / "search-views-manifest.json").write_text(
            json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
