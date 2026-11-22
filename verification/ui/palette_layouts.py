"""Palette layouts, saved proportions and selection through the real terminal."""

import json


def _click(session, label, *, header=False):
    session.expect(lambda: any(label in row for row in (session.screen.lines[:1] if header else session.screen.lines)),
                   "visible " + label)
    row = next(i for i, text in enumerate(session.screen.lines[:1] if header else session.screen.lines) if label in text)
    column = session.screen.lines[row].index(label) + 2
    session.mouse(0, row, column); session.mouse(0, row, column, release=True)


def _mode(session, name):
    _click(session, " View ", header=True)
    _click(session, "Palette layout: " + name)
    session.expect(lambda: sum("Palette layout: " in row for row in session.screen.lines) <= 1, "closed layout menu")


def _bodies(session):
    names = ("Files", "File Search", "Notes", "Note Search")
    positions = [(i, name, row.startswith("▾")) for i, row in enumerate(session.screen.lines)
                 for name in names if row.startswith(("▾ " + name + " ", "▸ " + name + " "))]
    if {name for _, name, _ in positions} != set(names):
        return {}  # Startup discovery can paint Files before the Notes headers arrive.
    result = {}
    for index, (row, name, expanded) in enumerate(positions):
        if not expanded:
            result[name] = 0
        else:
            assert index + 1 < len(positions), session.screen.text
            next_row, _, next_expanded = positions[index + 1]
            result[name] = next_row - row - 1 - int(next_expanded)
    return result


def palette_layouts(regressions):
    root = regressions.root / "palette-layout-project"
    root.mkdir(); (root / ".tuink").mkdir(); (root / "notes").mkdir(); (root / "attachments").mkdir()
    (root / ".tuink/vault.json").write_text(json.dumps(dict(format=1, notesDirectory="notes",
        attachmentsDirectory="attachments", automatic=True)) + "\n", encoding="utf-8")
    (root / "notes/note.md").write_text("# Notes example\n", encoding="utf-8")
    document = root / "source.txt"
    original = "SOURCE_SENTINEL\nneedle source\n"
    document.write_text(original, encoding="utf-8")
    with regressions.session("palette-layouts", root, timeout=80) as session:
        session.resize(72, 120)
        session.expect(lambda: "▾ Notes" in session.screen.text, "workspace Notes available")
        session.send(b"\x0f\x0c" + str(document).encode() + b"\r")
        session.expect(lambda: "SOURCE_SENTINEL" in session.screen.text and session.screen.cursor_visible,
                       "Source opened beside contextual palettes")
        session.send(b"\x1b[102;6u")
        session.expect(lambda: any("Find:" in row[:30] for row in session.screen.lines), "File Search expanded")
        session.send(b"needle\r")
        session.expect(lambda: "1 match in 1 file" in session.screen.text, "retained search result")
        _mode(session, "Single")
        session.expect(lambda: _bodies(session).get("Files") == 0 and _bodies(session).get("Notes") == 0
                       and _bodies(session).get("File Search", 0) > 0, "single Search body")
        _click(session, "▸ Notes")
        session.expect(lambda: _bodies(session).get("File Search") == 0 and _bodies(session).get("Notes", 0) > 0,
                       "opening Notes collapses Search")
        session.snapshot("single-notes")
        _mode(session, "Equal")
        session.expect(lambda: len([h for h in _bodies(session).values() if h]) == 3, "three retained expanded bodies")
        heights = [h for h in _bodies(session).values() if h]
        assert max(heights) - min(heights) <= 1, session.screen.text
        assert "needle" in session.screen.text and "1 match in 1 file" in session.screen.text
        session.snapshot("equal-bodies")
        _mode(session, "Custom")
        before = _bodies(session)
        search_row = next(i for i, row in enumerate(session.screen.lines) if row.startswith("▾ File Search"))
        session.mouse(0, search_row - 1, 5); session.mouse(32, search_row + 4, 5)
        session.mouse(0, search_row + 4, 5, release=True)
        session.expect(lambda: _bodies(session).get("Files") == before["Files"] + 5, "custom divider changes one pair")
        custom = _bodies(session)
        assert custom["File Search"] == before["File Search"] - 5 and custom["Notes"] == before["Notes"], session.screen.text
        _mode(session, "Equal"); _mode(session, "Custom")
        session.expect(lambda: _bodies(session) == custom, "custom proportions survive Equal")
        session.resize(42, 100); session.resize(72, 120)
        session.expect(lambda: _bodies(session) == custom, "custom proportions survive resize")
        session.snapshot("custom-proportions")
        session.send(b"\x1b[102;6u")
        _mode(session, "Single"); _click(session, "▸ Notes")
        session.expect(lambda: _bodies(session).get("Notes", 0) > 0 and _bodies(session).get("Files") == 0,
                       "last Single selection before normal exit")
        home = session.home; settings = session.config_home / "tuink/tuink.properties"
        session.finish()
        text = settings.read_text(encoding="iso-8859-1")
        assert "palettes.layout=single" in text and "palettes.singlePalette=notes" in text
    with regressions.session("palette-layouts-restored", root, home=home, wait_for_startup=False, timeout=35) as session:
        session.expect(lambda: _bodies(session).get("Notes", 0) > 0 and _bodies(session).get("Files") == 0,
                       "restored Single layout and chosen palette", timeout=10)
        session.resize(72, 120)
        session.snapshot("restored-single")
        _mode(session, "Custom")
        session.expect(lambda: _bodies(session) == custom, "custom proportions also survive process restart")
        session.finish()
    assert document.read_text(encoding="utf-8") == original
