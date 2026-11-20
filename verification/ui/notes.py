"""Notes workflows through the real, isolated JVM PTY and published file bytes."""

from datetime import datetime
import hashlib
import json
import re

from markdown_preview import preview_selected, source_selected
from terminal import SAVE_PROGRESS_LABELS


CTRL_SHIFT_F = b"\x1b[102;6u"
CTRL_SHIFT_TAB = b"\x1b[27;6;9~"
CREATED = "2019-11-03T19:34:20.783Z"
MODIFIED = "2020-01-26T11:00:40.328Z"
LIVE_TEXT = "LIVE_ONLY_9ac17"


def _hashes(root, paths):
    return {str(path.relative_to(root)): {"bytes": path.stat().st_size,
            "sha256": hashlib.sha256(path.read_bytes()).hexdigest()} for path in paths}


def _vault(root):
    (root / ".tuink").mkdir(parents=True)
    (root / "notes").mkdir()
    (root / "attachments").mkdir()
    config = root / ".tuink/vault.json"
    config.write_text(json.dumps({"format": 1, "notesDirectory": "notes",
                                 "attachmentsDirectory": "attachments", "automatic": True}) + "\n",
                      encoding="utf-8")
    return config


def _raw(title, body, newline="\n", bom=False):
    text = ('---\ntitle: "' + title + '"\ntags: [Work]\ncreated: "' + CREATED
            + '"\nmodified: "' + MODIFIED + '"\n'
            + 'opaque: {keep: "EXTRA_META_SENTINEL"} # preserve exactly\n---\n' + body)
    return (b"\xef\xbb\xbf" if bom else b"") + text.replace("\n", newline).encode("utf-8")


def _click(session, label, *, sidebar=False, header=False):
    def positions():
        rows = session.screen.lines[:1] if header else session.screen.lines
        return [(row, line.index(label)) for row, line in enumerate(rows)
                if label in (line[:54] if sidebar else line)]
    session.expect(lambda: bool(positions()), "visible " + label, timeout=5)
    row, column = positions()[0]
    session.mouse(0, row, column + min(2, len(label) - 1))
    session.mouse(0, row, column + min(2, len(label) - 1), release=True)


def _ready(session, count):
    # The generic Session directory barrier expects Files. Automatic Notes is
    # positively acknowledged here after actual CLI/config/catalog admission.
    session.expect(lambda: any(line.startswith("▾ Notes") for line in session.screen.lines)
                   and f"All notes ({count})" in session.screen.text
                   and "Notes: incomplete scan" not in session.screen.text,
                   "canonical CLI vault automatically admitted to Notes", timeout=12)
    # With wait_for_startup=False the child can still be installing its initial
    # 80x24 ioctl. Resize only after admission, then acknowledge the new footer
    # so the emulated Screen and the actual PTY have the same dimensions.
    session.resize(38, 120)
    session.expect(lambda: source_selected(session.screen.text),
                   "the actual Source footer after the startup resize", timeout=5)
    session.send(b"\x05")  # Ctrl+E is the Notes overview, not the ordinary file tree.
    session.expect(lambda: not session.screen.cursor_visible
                   and f"All notes ({count})" in session.screen.text,
                   "Ctrl+E focusing the Notes overview")
    session.snapshot("automatic-cli-notes")


def _wide_sidebar(session):
    # Exercise the actual splitter; no private settings or host configuration.
    session.mouse(0, 4, 30)
    session.mouse(32, 4, 54)
    session.mouse(0, 4, 54, release=True)


def _search(session, query, kind):
    session.send(CTRL_SHIFT_F)
    session.expect(lambda: any(re.match(r"^\s*Find:\s", line[:54]) for line in session.screen.lines),
                   "Ctrl+Shift+F opening Notes search")
    session.send(b"\x01" + query.encode("utf-8") + b"\r")
    session.expect(lambda: "1 match in 1 note" in session.screen.text
                   and any(("  " + kind + ": " + query) in line[:54]
                           for line in session.screen.lines),
                   "one complete " + kind.lower() + " Notes search result", timeout=8)
    other = "  Body: " if kind == "Title" else "  Title: "
    assert not any(other in line[:54] for line in session.screen.lines), session.screen.text


def _open_hit(session, kind):
    _click(session, "  " + kind + ": ", sidebar=True)
    session.send(b"\r")
    session.expect(lambda: source_selected(session.screen.text) and session.screen.cursor_visible
                   and session.screen.col >= 55, "Notes hit admitted to the body Source", timeout=8)


def _timestamp(raw, field):
    match = re.search(rb"(?m)^" + field.encode("ascii") + rb':\s*[\"\']?([^\"\'\r\n]+)', raw)
    if match is None:
        raise AssertionError("Missing " + field + " in published note")
    value = match[1].decode("ascii").strip()
    parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    assert parsed.utcoffset() is not None and value.endswith("Z"), value
    return value


def _saved(session, document, expected, description):
    session.send(b"\x13")
    session.expect_saved(document, expected, description, timeout=8)


def _search_save(regressions, result):
    root = regressions.root / "notes-search-project"
    config = _vault(root)
    document = root / "notes/decoded.md"
    original = _raw("Decoded\\u0020Only", "# Visible body\nBODY_SENTINEL\n", "\r\n", bom=True)
    document.write_bytes(original)
    paths = [config, document]
    result.update(before=_hashes(root, paths), expected_title="Decoded Only", body_start_line=8)
    with regressions.session("notes-search-save", root, wait_for_startup=False,
                             max_heap_mb=192, timeout=75) as session:
        result["pid"] = session.pid
        _ready(session, 1)
        _wide_sidebar(session)
        _search(session, "Decoded Only", "Title")
        session.snapshot("decoded-title-only-result")
        _open_hit(session, "Title")
        session.expect(lambda: "Ln 8/10, Col 1/" in session.screen.text
                       and "BODY_SENTINEL" in session.screen.text,
                       "decoded title-only hit navigating to raw body start, not YAML")
        assert document.read_bytes() == original
        session.snapshot("title-hit-body-source")

        session.send(b"\x1b[1;5F" + LIVE_TEXT.encode("ascii"))  # Ctrl+End, append only in the live Source.
        session.expect(lambda: LIVE_TEXT in session.screen.text and "*" in session.screen.lines[0],
                       "unsaved live note body edit")
        _search(session, LIVE_TEXT, "Body")
        assert document.read_bytes() == original, "Live search must not save the Source"
        result["dirty_search_disk_sha256"] = hashlib.sha256(document.read_bytes()).hexdigest()
        session.snapshot("dirty-live-body-result")
        _open_hit(session, "Body")
        session.send(b"\x10")
        session.expect(lambda: preview_selected(session.screen.text) and "Visible body" in session.screen.text
                       and LIVE_TEXT in session.screen.text, "live Notes Preview of the unsaved body", timeout=10)
        preview_body = "\n".join(line[55:] for line in session.screen.lines[2:-1])
        assert not any(marker in preview_body for marker in
                       ("modified:", "created:", "opaque:", "EXTRA_META_SENTINEL", "Decoded\\u0020Only")), preview_body
        assert document.read_bytes() == original
        session.snapshot("preview-without-frontmatter")

        session.send(b"\x13")  # Save from live Preview through its authoritative Source.
        session.expect(lambda: document.read_bytes() != original and "Saved " in session.screen.text
                       and not any(label in session.screen.text for label in SAVE_PROGRESS_LABELS)
                       and "*" not in session.screen.lines[0], "published live Preview save", timeout=10)
        published = document.read_bytes()
        modified = _timestamp(published, "modified")
        assert modified != MODIFIED
        assert _timestamp(published, "created") == CREATED
        expected = original.replace(('modified: "' + MODIFIED + '"').encode("ascii"),
                                    ('modified: "' + modified + '"').encode("ascii")) + LIVE_TEXT.encode("ascii")
        assert published == expected, "Only the body and modified scalar may change; BOM, CRLF and unknown YAML remain exact"
        session.expect_saved(document, expected, "completed Source receipt while Preview remains selected", timeout=8)
        session.expect(lambda: preview_selected(session.screen.text),
                       "live Preview refreshed after the accepted Save receipt", timeout=10)
        result["saved_modified"] = modified
        result["saved_sha256"] = hashlib.sha256(published).hexdigest()
        session.snapshot("live-preview-save")

        session.send(b"\x10\x1a")  # Source, then Undo the separate date edit only.
        session.expect(lambda: source_selected(session.screen.text) and MODIFIED in session.screen.text
                       and LIVE_TEXT in session.screen.text and "*" in session.screen.lines[0],
                       "Undo modified retaining the live body edit")
        assert document.read_bytes() == published, "Undo must leave the saved file alone"
        session.snapshot("date-only-undo")
        session.send(b"\x19")
        session.expect(lambda: "*" not in session.screen.lines[0] and modified in session.screen.text,
                       "Redo date returning to the saved Source")
        session.finish()
        result["exit"] = session.status
    assert config.read_bytes() == (json.dumps({"format": 1, "notesDirectory": "notes",
        "attachmentsDirectory": "attachments", "automatic": True}) + "\n").encode("utf-8")
    assert document.read_bytes() == expected
    result.update(after=_hashes(root, paths), oracles={"automatic_cli": True, "physical_shortcuts": True,
        "decoded_title_body_start": True, "dirty_live_search_disk_unchanged": True,
        "preview_hides_metadata": True, "live_preview_save": True,
        "exact_bom_crlf_unknown_yaml": True, "date_undo_separate": True})


def _create_exit(regressions, result):
    root = regressions.root / "notes-create-project"
    config = _vault(root)
    occupied = root / "notes/Created PTY.md"
    original = _raw("Occupied original", "# Original body\nNO_CLOBBER_SENTINEL\n")
    occupied.write_bytes(original)
    ordinary = root / "ordinary.txt"
    ordinary.write_text("ORDINARY_ROOT_SENTINEL\n", encoding="utf-8")
    original_paths = [config, occupied, ordinary]
    result["before"] = _hashes(root, original_paths)
    created = root / "notes/Created PTY (2).md"
    draft = b"UNSAVED_ORIGINAL_survives_mode_exit"
    with regressions.session("notes-create-exit", root, wait_for_startup=False,
                             max_heap_mb=192, timeout=60) as session:
        result["pid"] = session.pid
        _ready(session, 1)
        _click(session, "Occupied original", sidebar=True)
        session.send(b"\r")
        session.expect(lambda: source_selected(session.screen.text) and "NO_CLOBBER_SENTINEL" in session.screen.text,
                       "existing Source opened from Notes overview", timeout=8)
        session.send(b"\x1b[1;5F" + draft)
        session.expect(lambda: draft.decode() in session.screen.text and "*" in session.screen.lines[0],
                       "original live Source dirty before creating a sibling")
        session.send(b"\x0e")  # Ctrl+N creates a Note in this vault.
        session.expect(lambda: "New note" in session.screen.text and "Title: " in session.screen.text,
                       "Ctrl+N opening the Notes Create dialog")
        session.send(b"Created PTY")
        _click(session, "[Create]")
        session.expect(lambda: created.is_file() and "New note" not in session.screen.text
                       and "Created PTY (2).md" in session.screen.lines[0]
                       and "*" not in session.screen.lines[0], "exclusive Create receipt and clean new Source", timeout=10)
        assert occupied.read_bytes() == original, "Create must not clobber the occupied candidate or save another draft"
        new_bytes = created.read_bytes()
        created_at, modified_at = _timestamp(new_bytes, "created"), _timestamp(new_bytes, "modified")
        assert created_at == modified_at
        assert b'title: "Created PTY"' in new_bytes and new_bytes.endswith(b"# Created PTY\n")
        assert sorted(path.name for path in (root / "notes").glob("*.md")) == ["Created PTY (2).md", "Created PTY.md"]
        result.update(initial_created=created_at, initial_modified=modified_at,
                      occupied_after_create_sha256=hashlib.sha256(occupied.read_bytes()).hexdigest())
        session.snapshot("created-exclusive-equal-dates")

        session.send(CTRL_SHIFT_TAB)
        session.expect(lambda: draft.decode() in session.screen.text and "*" in session.screen.lines[0]
                       and "Created PTY.md" in session.screen.lines[0], "creation retaining the original dirty Source")
        _click(session, " Notes ", header=True)
        _click(session, "Exit notes mode")
        session.expect(lambda: any(line.startswith("▾ Files") for line in session.screen.lines)
                       and any(line.startswith("▼ " + root.name + "/") for line in session.screen.lines)
                       and draft.decode() in session.screen.text and "*" in session.screen.lines[0],
                       "Notes exit restoring ordinary Files at the same root with the live edit intact", timeout=8)
        assert occupied.read_bytes() == original
        session.snapshot("ordinary-files-retained-draft")
        _saved(session, occupied, original + draft, "ordinary Save preserving the draft after exiting Notes")
        assert _timestamp(occupied.read_bytes(), "modified") == MODIFIED
        assert created.read_bytes() == new_bytes
        session.finish()
        result["exit"] = session.status
    assert ordinary.read_bytes() == b"ORDINARY_ROOT_SENTINEL\n"
    assert created.read_bytes() == new_bytes
    assert occupied.read_bytes() == original + draft
    result.update(after=_hashes(root, original_paths + [created]), oracles={"physical_ctrl_n": True,
        "exclusive_create_no_clobber": True, "created_equals_modified": True, "new_source_clean": True,
        "dirty_source_retained": True, "ordinary_files_same_root": True,
        "mode_exit_does_not_save": True, "explicit_ordinary_save_exact": True})


def notes(regressions, distribution_manifest):
    """One registered scenario, two bounded processes, complete corpus/capture receipts."""
    manifest = {"scenario": "notes", "distribution_sha256": distribution_manifest,
                "search_save": {}, "create_exit": {}, "completed": False}
    path = regressions.root / "notes-manifest.json"
    try:
        _search_save(regressions, manifest["search_save"])
        _create_exit(regressions, manifest["create_exit"])
        manifest["completed"] = True
    finally:
        path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
