"""Reproduce the shared 500 ms stationary-hold gesture for Files, Notes and tabs."""

import hashlib
import json
import time


ESCAPE = b"\x1b[27u"
VIEW = b"\x1bOR"
PROJECT_SEARCH = b"\x1b[102;6u"
HOLD_SECONDS = 0.65  # Above the public 500 ms boundary, after positive press acknowledgement.
NAMES = ("alpha.txt", "bravo.txt")
SENTINELS = {"alpha.txt": "ALPHA_REORDER_SENTINEL", "bravo.txt": "BRAVO_REORDER_SENTINEL"}


def _sgr(code, row, column, release=False):
    return f'\x1b[<{code};{column + 1};{row + 1}{"m" if release else "M"}'.encode("ascii")


def _header(session, name):
    return next(row for row, line in enumerate(session.screen.lines)
                if line.startswith(("▾ " + name, "▸ " + name)))


def _search_name(overview):
    return "Note Search" if overview == "Notes" else "File Search"


def _palette_order(session, overview="Files"):
    positions = {name: next((row for row, line in enumerate(session.screen.lines)
                            if line.startswith(("▾ " + name, "▸ " + name))), None)
                 for name in (overview, _search_name(overview))}
    return None if None in positions.values() else tuple(sorted(positions, key=positions.get))


def _tab_order(session):
    # Body text and filenames in the overview cannot acknowledge the tab-strip order.
    line = session.screen.lines[1]
    return tuple(sorted(NAMES, key=line.index)) if all(name in line for name in NAMES) else None


def _barrier(session):
    # A new visible menu roundtrip acknowledges all preceding pointer events. Checking
    # an unchanged order immediately after sending a cancelled drag could pass too early.
    session.send(VIEW)
    session.expect(lambda: "MD Preview" in session.screen.text, "View menu acknowledges the completed gesture")
    session.send(ESCAPE)
    session.expect(lambda: "MD Preview" not in session.screen.text, "View menu dismissed without a settings change")


def _ready(session, project, notes):
    overview = "Notes" if notes else "Files"
    caption = "All notes (0)" if notes else "▼ " + project.name + "/"
    session.expect(lambda: caption in session.screen.text
                   and any(line.startswith(("▾ " + overview, "▸ " + overview)) for line in session.screen.lines),
                   "canonical CLI project admitted to " + overview, timeout=12)
    # The child installs an 80x24 startup ioctl. Resize only after actual CLI admission.
    session.resize(64, 120)
    session.expect(lambda: caption in session.screen.text and "Ln " in session.screen.lines[-1],
                   "project and Source footer after resize")
    for name in NAMES:
        session.send(b"\x0f")
        session.expect(lambda: "Path:" in session.screen.text, "ordinary file picker")
        session.send(b"\x0c" + str(project / name).encode("utf-8") + b"\r")
        session.expect(lambda: name in session.screen.lines[0] and SENTINELS[name] in session.screen.text,
                       "clean Source opened through public file picker: " + name, timeout=8)
    session.expect(lambda: _tab_order(session) is not None, "both visible Source tabs")
    if notes:
        from notes import _click
        _click(session, " Notes ", header=True); _click(session, "Find in notes...")
    else:
        session.send(PROJECT_SEARCH)
    session.expect(lambda: "Find: " in session.screen.text
                   and all(any(line.startswith("▾ " + name) for line in session.screen.lines)
                           for name in (overview, _search_name(overview))), "both expanded palettes with no running query")


def _stationary_hold(session):
    before = time.monotonic()
    session.send(b"", HOLD_SECONDS)  # No motion or repeated press; this is the user's stationary hold.
    elapsed = time.monotonic() - before
    assert elapsed >= 0.5, "The reproduction did not actually hold for the public 500 ms interval"
    return elapsed


def _early_tab_motion(session):
    before = _tab_order(session)
    source, target = before[-1], before[0]
    line = session.screen.lines[1]
    start, destination = line.index(source) + 2, line.index(target)
    old_markers = line.count("│")
    # All three events are one write: movement precedes the hold interval, including
    # the return to the original cell. No later waiting may rescue this same press.
    session.send(_sgr(0, 1, start) + _sgr(32, 1, start + 1) + _sgr(32, 1, start), wait=0)
    elapsed = _stationary_hold(session)
    session.send(_sgr(32, 1, destination))
    session.send(_sgr(0, 1, destination, True))
    _barrier(session)
    assert _tab_order(session) == before, session.screen.text
    assert session.screen.lines[1].count("│") == old_markers, session.screen.lines[1]
    assert SENTINELS[source] in session.screen.text, "Ordinary press activation must survive cancelled reordering"
    session.snapshot("tabs-early-move-return-hold-stays-cancelled")
    return {"before": list(before), "after": list(_tab_order(session)), "hold_after_early_return_seconds": elapsed,
            "early_move_and_return_same_write": True, "late_move_did_not_rearm": True}


def _held_tab_drag(session):
    before = _tab_order(session)
    source, target = before[-1], before[0]
    # Activate the destination first so the later press on source has a positive
    # acknowledgement before the stationary timing interval begins.
    line = session.screen.lines[1]
    column = line.index(target) + 2
    session.send(_sgr(0, 1, column) + _sgr(0, 1, column, True))
    session.expect(lambda: SENTINELS[target] in session.screen.text, "ordinary target-tab click")
    line = session.screen.lines[1]
    start, destination = line.index(source) + 2, line.index(target)
    old_markers = line.count("│")
    session.send(_sgr(0, 1, start), wait=0.05)
    session.expect(lambda: SENTINELS[source] in session.screen.text, "tab press activates before dragging")
    elapsed = _stationary_hold(session)
    assert _tab_order(session) == before and session.screen.lines[1].count("│") == old_markers, "Stationary holding alone must not start a drag"
    session.send(_sgr(32, 1, destination))
    session.expect(lambda: session.screen.lines[1].count("│") > old_markers, "held tab's insertion marker after movement")
    session.snapshot("tabs-held-drag-insertion-marker")
    session.send(_sgr(0, 1, destination, True))
    session.expect(lambda: _tab_order(session) == tuple(reversed(before)) and SENTINELS[source] in session.screen.text,
                   "held tab drop reorders while retaining its active Source")
    assert "*" not in session.screen.lines[0]
    return {"before": list(before), "after": list(_tab_order(session)), "stationary_hold_seconds": elapsed}


def _early_palette_motion(session, overview):
    before = _palette_order(session, overview)
    source, target = _header(session, before[-1]), _header(session, before[0])
    session.send(_sgr(0, source, 5) + _sgr(32, source, 6) + _sgr(32, source, 5), wait=0)
    elapsed = _stationary_hold(session)
    session.send(_sgr(32, target, 5))
    session.send(_sgr(0, target, 5, True))
    _barrier(session)
    assert _palette_order(session, overview) == before, session.screen.text
    assert not any(line.startswith("━") for line in session.screen.lines), session.screen.text
    for name in (overview, _search_name(overview)):
        assert session.screen.lines[_header(session, name)].startswith("▾ " + name), "A cancelled drag must not collapse a palette"
    session.snapshot("palettes-early-move-return-hold-stays-cancelled")
    return {"before": list(before), "after": list(_palette_order(session, overview)), "hold_after_early_return_seconds": elapsed,
            "early_move_and_return_same_write": True, "late_move_did_not_rearm": True}


def _held_palette_drag(session, overview):
    before = _palette_order(session, overview)
    source, target = _header(session, before[-1]), _header(session, before[0])
    session.send(ESCAPE)
    session.expect(lambda: session.screen.cursor_visible and session.screen.col >= 31,
                   "document focus before acknowledging the header press")
    session.send(_sgr(0, source, 5), wait=0.05)
    session.expect(lambda: not session.screen.cursor_visible, "palette header owns the acknowledged press")
    elapsed = _stationary_hold(session)
    assert _palette_order(session, overview) == before and not any(line.startswith("━") for line in session.screen.lines), "Stationary holding alone must not start a drag"
    session.send(_sgr(32, target, 5))
    session.expect(lambda: any(line.startswith("━") for line in session.screen.lines), "held palette insertion marker after movement")
    session.snapshot("palettes-held-drag-insertion-marker")
    session.send(_sgr(0, target, 5, True))
    session.expect(lambda: _palette_order(session, overview) == tuple(reversed(before)), "held palette drop reorders")
    for name in (overview, _search_name(overview)):
        assert session.screen.lines[_header(session, name)].startswith("▾ " + name), "Reordering must preserve expansion"
    return {"before": list(before), "after": list(_palette_order(session, overview)), "stationary_hold_seconds": elapsed}


def reordering(regressions, distribution_manifest):
    """Two bounded default-capability processes; no global reorder preferences or Settings toggles."""
    manifest = {"scenario": "reordering", "distribution_sha256": distribution_manifest, "completed": False,
                "contract": "same-cell stationary 500ms; early movement cancels until release", "phases": []}
    output = regressions.root / "reordering-manifest.json"
    try:
        for notes in (False, True):
            mode = "notes" if notes else "files"
            project = regressions.root / ("reorder-n" if notes else "reorder-f")
            if notes:
                from notes import _vault
                _vault(project)
            else:
                project.mkdir()
                (project / ".git").mkdir()
            original = {project / "alpha.txt": b"\xef\xbb\xbfALPHA_REORDER_SENTINEL\r\nkeep alpha\r\n",
                        project / "bravo.txt": b"BRAVO_REORDER_SENTINEL\nkeep bravo\n"}
            for path, content in original.items():
                path.write_bytes(content)
            result = {"mode": mode, "source_sha256_before": {path.name: hashlib.sha256(content).hexdigest() for path, content in original.items()}}
            manifest["phases"].append(result)
            with regressions.session("reordering-" + mode, project, options=(), wait_for_startup=False, timeout=70) as session:
                result["pid"] = session.pid
                _ready(session, project, notes)
                overview = "Notes" if notes else "Files"
                result["early_tabs"] = _early_tab_motion(session)
                result["held_tabs"] = _held_tab_drag(session)
                result["early_palettes"] = _early_palette_motion(session, overview)
                result["held_palettes"] = _held_palette_drag(session, overview)
                for path, content in original.items():
                    assert path.read_bytes() == content, "UI reordering changed " + str(path)
                assert "*" not in session.screen.lines[0], "Reordering dirtied the active Source"
                session.snapshot("final-held-orders-and-clean-source")
                session.finish()
                result["exit"] = session.status
                assert b"Exception in thread" not in session.log and b"NoClassDefFoundError" not in session.log
            result["source_sha256_after"] = {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in original}
            assert result["source_sha256_before"] == result["source_sha256_after"]
        manifest["source_bytes_unchanged"] = True
        manifest["completed"] = True
    finally:
        output.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
