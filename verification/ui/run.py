#!/usr/bin/env python3
"""Run observable editor regressions against an installed JVM distribution."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import termios
import time
import traceback

import menus

from terminal import Session
from markdown_preview import preview_selected


def activate_menu_item(session, menu_key, label, mnemonic):
    """Navigate by visible labels; mnemonics can change when commands are regrouped."""
    menus.activate(session, menu_key, *menus.menu_path(label))


def diff_layout(session, name):
    menus.activate(session, menus.VIEW, "Diff layout", name)


def has_order_control(text, name):
    """Assert the selected order without coupling behavior to the caret's icon size."""
    return re.search(r"Order:\s*\[" + re.escape(name) + r"\s+[▼▾]\]", text) is not None


def git_tree_source(session, group, name):
    """Open one source using the visible narrow palette's disclosure arrows."""
    def group_row():
        return next((i for i, row in enumerate(session.screen.lines)
                     if row[:30].strip() in ("▸ " + group, "▾ " + group)), None)
    session.expect(lambda: group_row() is not None, group + " category")
    row = group_row()
    if session.screen.lines[row].startswith("▸"):
        session.mouse(0, row, 0); session.mouse(0, row, 0, release=True)
        session.expect(lambda: any(text[:30].strip() == "▾ " + group for text in session.screen.lines),
                       "expanded " + group)
    def source_row():
        current = None
        for i, text in enumerate(session.screen.lines):
            text = text[:30].rstrip()
            if text.startswith(("▸ ", "▾ ")) and text[2:] in ("Local", "Remote", "Tags"):
                current = text[2:]
            if current == group and text.startswith(("  ▸ ", "  ▾ ")) and text[4:].removesuffix(" ★") == name:
                return i
        return None
    session.expect(lambda: source_row() is not None, group + "/" + name)
    row = source_row()
    column = 2 if session.screen.lines[row].startswith("  ▸ ") else 4
    session.mouse(0, row, column); session.mouse(0, row, column, release=True)


def maximize_palette(session, title):
    """Explicitly request full dock height for graph-focused scenarios."""
    session.expect(lambda: any(row.startswith("▼ " + title) for row in session.screen.lines),
                   "expanded " + title)
    row = next(i for i, text in enumerate(session.screen.lines) if text.startswith("▼ " + title))
    column = session.screen.lines[row].index("⋮")
    session.mouse(0, row, column); session.mouse(0, row, column, release=True)
    session.expect(lambda: "Maximize" in session.screen.text, "palette Maximize command")
    row = next(i for i, text in enumerate(session.screen.lines) if "Maximize" in text)
    column = session.screen.lines[row].index("Maximize") + 2
    session.mouse(0, row, column); session.mouse(0, row, column, release=True)
    session.expect(lambda: "Maximize" not in session.screen.text, "closed palette menu")
    session.send(b"\t")  # Header actions retain header focus; enter the body explicitly.
    if title in ("Git Branches & Tags", "History"):
        session.send(b"\t\t")  # Pass the two shared controls to reach the tree/list.


def status(session):
    match = re.search(r"Ln \d+/\d+, Col \d+/\d+", session.screen.text)
    if not match:
        raise AssertionError(session.screen.text)
    return match[0]


def document_rows(session):
    rows = [line for line in session.screen.lines if re.search(r"(?:ROW|\b)\d{4}\|", line)]
    if not rows:
        raise AssertionError(session.screen.text)
    return rows


def field_line(session):
    for row, line in enumerate(session.screen.lines):
        if line.startswith("Find: "):
            return row, line
    raise AssertionError(session.screen.text)


def expect_field_line(session, prefix, description, *, contains=None, timeout=3):
    """Wait for a labelled field and its visible content before using its coordinates."""
    matched = None

    def ready():
        nonlocal matched
        matched = next(((row, line) for row, line in enumerate(session.screen.lines)
                        if line.startswith(prefix)
                        and (contains is None or contains in line[len(prefix):])), None)
        return matched is not None

    session.expect(ready, description, timeout=timeout)
    return matched


def recovery_snapshot_present(directory, expected):
    for meta in directory.glob("*.meta.properties"):
        try:
            generation = re.search(r"(?m)^textGeneration=([0-9a-f]{32})$", meta.read_text(encoding="utf-8"))
            if not generation:
                raise AssertionError("missing recovery text generation: " + str(meta))
            text = meta.with_name(meta.name.removesuffix(".meta.properties") + "." + generation[1] + ".txt")
            if text.read_text(encoding="utf-8") == expected:
                return True
        except FileNotFoundError:
            # Autosave can commit a new generation between reading metadata
            # and its old text. The next bounded poll reads the new generation.
            continue
    return False


def recovery_prompt(session, count=None):
    text = session.screen.text
    marker = "Unsaved drafts:" if count is None else f"Unsaved drafts: {count}."
    return marker in text and all(label in text for label in ("[Restore]", "[Delete]", "[Later]"))


def format5_snapshot(home, document, original, text):
    """The actual v0.13.0 schema: display paths, CSV separators, no platform/byte size."""
    directory = home / ".config/tuink/recovery"
    directory.mkdir(parents=True, mode=0o700)
    identity, generation = "release-format5", "a" * 32
    fields = {
        "format": "5", "createdAtEpochMillis": "0", "textGeneration": generation,
        "dirty": "true", "currentFile.present": "true", "currentFile": str(document),
        "saveDisposition": "REPLACE_EXISTING", "fileEncoding": "UTF-8", "bomKind": "UTF_8",
        "defaultLineSeparator": "CRLF", "lineSeparators": "CRLF",
        "fileBaseline.present": "true", "fileBaseline.target": str(document),
        "fileBaseline.sha256": hashlib.sha256(original).hexdigest(),
        "cursor.line": "0", "cursor.col": "0", "viewport.topLine": "0",
        "viewport.topWrapSegment": "0", "viewport.leftColumn": "0", "viewport.leftVisualColumn": "0",
        "selection.present": "false", "selection.line": "0", "selection.col": "0",
    }

    def escape(value):
        # java.util.Properties.store(OutputStream) escapes UTF-16 code units.
        units = value.encode("utf-16-be")
        result = []
        for index in range(0, len(units), 2):
            unit = int.from_bytes(units[index:index + 2], "big")
            if unit < 0x20 or unit > 0x7e:
                result.append("\\u%04x" % unit)
            else:
                character = chr(unit)
                result.append(("\\" if character in "\\=:#! " else "") + character)
        return "".join(result)

    meta = directory / (identity + ".meta.properties")
    payload = directory / (identity + "." + generation + ".txt")
    meta.write_text("".join(key + "=" + escape(value) + "\n" for key, value in fields.items()), encoding="ascii")
    payload.write_text(text, encoding="utf-8")
    meta.chmod(0o600)
    payload.chmod(0o600)
    return meta, payload


class Regressions:
    def __init__(self, root, java, classpath, native_executable=None):
        self.root, self.java, self.classpath = root, java, classpath
        self.native_executable = native_executable
        self.sessions = []

    def session(self, name, document=None, **kwargs):
        if self.native_executable is not None:
            kwargs["native_executable"] = self.native_executable
        session = Session(self.root / name, self.java, self.classpath, document, **kwargs)
        self.sessions.append(session)
        return session

    def fixture(self, name, text):
        path = self.root / (name + ".txt")
        path.write_text(text, encoding="utf-8")
        return path

    def folder_explorer(self):
        directory = self.root / "explorer-project"
        source = directory / "src"
        source.mkdir(parents=True)
        document = source / "note.txt"
        original = "EXPLORER_DOCUMENT_TEXT"
        document.write_text(original, encoding="utf-8")
        with self.session("folder-explorer", directory, max_heap_mb=128) as session:
            def sidebar_visible():
                return ("▼ Files" in session.screen.lines[1][:30]
                        and session.screen.lines[2].startswith("▾ " + directory.name + "/"))

            session.expect(lambda: sidebar_visible() and any("src" in line[:30]
                           for line in session.screen.lines[2:]), "CLI directory explorer with its first folder")
            session.send(b"\x05\x1b[C\x1b[C")  # Ctrl+E, Right enters src, Right expands it.
            session.expect(lambda: any("note.txt" in line[:30] for line in session.screen.lines[2:]),
                           "the asynchronously loaded child file")
            session.send(b"\x1b[C\r")  # Right enters the expanded folder's first child; Enter opens it.
            session.expect(lambda: original in session.screen.text and sidebar_visible(),
                           "the selected file beside the explorer")
            session.expect_document_focus("the selected file has document focus")
            assert document.read_text(encoding="utf-8") == original
            session.snapshot("opened-from-tree")

            session.send(b"\x02")
            session.expect(lambda: not sidebar_visible() and original in session.screen.text,
                           "Ctrl+B hiding the explorer while retaining the document")
            session.send(b"\x02")
            session.expect(lambda: sidebar_visible() and any("note.txt" in line[:30]
                           for line in session.screen.lines[2:]), "Ctrl+B restoring the expanded explorer")
            session.resize(24, 40)
            session.expect(lambda: not sidebar_visible() and original in session.screen.text,
                           "a narrow terminal temporarily hiding the explorer")
            session.resize(24, 80)
            session.expect(lambda: sidebar_visible() and original in session.screen.text,
                           "the explorer returning after widening the terminal")

            session.send(b"\x05")
            session.expect(lambda: not session.screen.cursor_visible, "Ctrl+E focusing the tree without a caret")
            session.send(b"\x1b", 0.7)  # Allow the standalone Escape/key-sequence distinction.
            session.expect_document_focus("Escape returning focus to the document")
            session.send(b"edited ")
            session.save(document, "edited " + original, "editing and saving only the selected file after Escape")
            session.finish()
        assert document.read_text(encoding="utf-8") == "edited " + original

    def external_file_changes(self):
        document = self.fixture("external-change", "original")
        with self.session("external-change", document, timeout=60) as session:
            document.write_text("external clean", encoding="utf-8")
            session.expect(lambda: "external clean" in session.screen.text, "default automatic clean reload")
            session.send(b"draft ")
            document.write_text("external dirty", encoding="utf-8")
            session.expect(lambda: "File changed on disk." in session.screen.text, "persistent dirty-file warning")
            assert "F1 → U" in session.screen.text and "Ctrl+S" in session.screen.text
            assert "[Keep]" not in session.screen.text and "[Update]" not in session.screen.text
            session.send(b"\x13")
            session.expect(lambda: "External changes will be destroyed" in session.screen.text,
                           "explicit external overwrite confirmation")
            assert document.read_text(encoding="utf-8") == "external dirty"
            session.send(b"\x1b", 0.7)
            session.expect(lambda: "File changed on disk." in session.screen.text and "[Overwrite]" not in session.screen.text,
                           "cancelling preserves the warning")
            session.send(b"\x13")
            session.expect(lambda: "[Overwrite]" in session.screen.text, "fresh overwrite approval")
            session.send(b"\x13")
            session.expect(lambda: document.read_text(encoding="utf-8") == "draft external clean"
                           and "File changed on disk." not in session.screen.text, "confirmed save clears the warning")
            row, column, _ = menus.open_item(session, menus.SETTINGS, "Auto reload unmodified files")
            session.mouse(0, row, column); session.mouse(0, row, column, release=True)
            document.write_text("manual disk version", encoding="utf-8")
            session.expect(lambda: "File changed on disk." in session.screen.text, "clean file with auto-reload disabled")
            assert "draft external clean" in session.screen.text
            session.send(b"\x1bOPu")
            session.expect(lambda: "manual disk version" in session.screen.text and "File changed on disk." not in session.screen.text,
                           "F1 then U reloads without moving focus into the warning")
            session.snapshot("manual-update")
            session.finish()
            home = session.home
        settings = home / ".config/tuink/tuink.properties"
        assert "ui.autoReloadUnmodifiedFiles=false" in settings.read_text(encoding="ascii")
        with self.session("external-change-restarted", document, home=home) as session:
            document.write_text("after restart", encoding="utf-8")
            session.expect(lambda: "File changed on disk." in session.screen.text, "persisted manual reload preference")
            assert "manual disk version" in session.screen.text
            session.send(b"\x1bOPu")
            session.expect(lambda: "after restart" in session.screen.text and "File changed on disk." not in session.screen.text,
                           "manual update in a new process")
            session.finish()

    def selected_text_move(self):
        original = "before ONE\nTWO after\ntail"
        document = self.fixture("selected-text-move", original)
        with self.session("selected-text-move", document, timeout=60) as session:
            row, column, _ = menus.open_item(session, menus.SETTINGS, "Drag selected text")
            session.mouse(0, row, column); session.mouse(0, row, column, release=True)

            def location(text):
                return next((row, line.index(text)) for row, line in enumerate(session.screen.lines) if text in line)

            first, left = location("before ONE"); second, middle = location("TWO after"); last, tail = location("tail")
            session.mouse(0, first, left + 7); session.mouse(32, second, middle + 3)
            session.mouse(0, second, middle + 3, release=True)
            session.mouse(0, first, left + 8); session.send(b"", 0.55)
            session.mouse(32, last, tail + 4)
            session.expect(lambda: session.screen.row == last and session.screen.col == tail + 4,
                           "visible independent insertion cursor")
            session.snapshot("insertion-cursor")
            session.mouse(0, last, tail + 4, release=True)
            session.save(document, "before  after\ntailONE\nTWO", "one multiline mouse move")
            session.send(b"\x1a"); session.save(document, original, "one Undo restores the whole move")
            first, left = location("before ONE"); last, tail = location("tail")
            session.mouse(0, first, left + 8); session.mouse(32, last, tail + 4)
            session.mouse(0, last, tail + 4, release=True)
            session.save(document, original, "a quick drag selects immediately without editing")
            session.finish()
            assert "ui.dragSelectedText=true" in (session.home / ".config/tuink/tuink.properties").read_text(encoding="ascii")

    def project_search(self):
        directory = self.root / "search-project"
        directory.mkdir()
        (directory / ".git").mkdir()  # Isolate ignore rules from the harness's enclosing repository.
        document = directory / "note.txt"
        original = "before\n🙂 needle after\n"
        document.write_text(original, encoding="utf-8")
        hidden = directory / ".env"
        hidden.write_text("needle", encoding="utf-8")
        ignored = directory / "ignored.txt"
        ignored.write_text("needle", encoding="utf-8")
        (directory / ".gitignore").write_text("ignored.txt\n", encoding="utf-8")
        with self.session("project-search", directory, max_heap_mb=128) as session:
            def click_label(label, *, sidebar=False):
                def positions():
                    return [(row, line.index(label)) for row, line in enumerate(session.screen.lines)
                            if label in (line[:30] if sidebar else line)]
                session.expect(lambda: bool(positions()), "visible " + label)
                row, column = positions()[0]
                session.mouse(0, row, column)
                session.mouse(0, row, column, release=True)

            # A visible menu command works even without enhanced terminal keys.
            menus.activate(session, b"\x1bv", "Palettes", "Search")
            session.expect(lambda: any("Find:" in line[:30] for line in session.screen.lines), "project query field")
            session.send(b"needle\r")
            session.expect(lambda: "2 matches in 2 files" in session.screen.text, "disk and hidden-file matches")
            search_header = next(row for row, line in enumerate(session.screen.lines) if line.startswith("▼ File Search"))
            assert "ignored.txt" not in "\n".join(line[:30] for line in session.screen.lines[search_header + 1:])
            session.snapshot("closed-file-results")
            session.expect(lambda: any("note.txt (1)" in line[:30] for line in session.screen.lines), "note result group")
            row = next(row for row, line in enumerate(session.screen.lines) if "note.txt (1)" in line[:30]) + 1
            session.mouse(0, row, 8)
            session.mouse(0, row, 8, release=True)
            session.send(b"\r")
            session.expect(lambda: "Ln 2/3" in session.screen.lines[-1] and session.screen.col >= 31,
                           "closed file opened at its second-line match with document focus")
            assert document.read_text(encoding="utf-8") == original

            session.send(b"DRAFT")  # Replace the selected match only in the live Source.
            session.send(b"\x1b[102;6u")  # Distinct Ctrl+Shift+F.
            session.send(b"\x01DRAFT\r")
            session.expect(lambda: "1 match in 1 file" in session.screen.text
                           and any("note.txt (1) *" in line[:30] for line in session.screen.lines),
                           "unsaved Source overriding its on-disk text")
            assert document.read_text(encoding="utf-8") == original
            session.send(b"\x05")
            session.expect(lambda: session.screen.lines[2].startswith("▾ " + directory.name), "Files palette")
            click_label("Search", sidebar=True)
            session.expect(lambda: "▶ File Search" in session.screen.text and "Find: DRAFT" not in session.screen.text,
                           "single title click collapsing Search")
            click_label("Search", sidebar=True)
            session.expect(lambda: "Find: DRAFT" in session.screen.text and "1 match in 1 file" in session.screen.text,
                           "Search palette retaining query and results")
            session.send(b"\x02")
            session.expect(lambda: "Find: DRAFT" not in session.screen.text, "hidden Search sidebar")
            session.send(b"\x02")
            session.expect(lambda: "Find: DRAFT" in session.screen.text, "restored Search sidebar")
            session.snapshot("buffer-results-restored")
            session.send(b"\x1b", 0.7)
            session.save(document, original.replace("needle", "DRAFT"), "saving only the chosen document")
            session.send(b"\x1b[102;6u")
            click_label("[Strict ▼]", sidebar=True)
            click_label("Wildcard", sidebar=True)
            session.send(b"\x1b[102;6u\x01D?AFT\r")
            session.expect(lambda: "1 match in 1 file" in session.screen.text and "[Wildcard ▼]" in session.screen.text,
                           "wildcard project search")
            click_label("[Wildcard ▼]", sidebar=True)
            click_label("Regex", sidebar=True)
            session.send(b"\x1b[102;6u\x01D[A-Z]{3}T\r")
            session.expect(lambda: "1 match in 1 file" in session.screen.text and "[Regex ▼]" in session.screen.text,
                           "regex project search")
            session.send(b"\x01[\r")
            session.expect(lambda: "Invalid regular expression" in session.screen.text, "visible invalid project regex")
            session.send(b"\x01D[A-Z]{3}T\r")
            session.expect(lambda: "1 match in 1 file" in session.screen.text, "project regex recovering after correction")
            session.send(b"\x1b", 0.7)
            session.finish()
        assert hidden.read_text(encoding="utf-8") == "needle"
        assert ignored.read_text(encoding="utf-8") == "needle"

    def notes(self):
        from notes import notes
        notes(self, classpath_manifest(self.classpath))

    def search_views(self):
        from search_unification import search_views
        search_views(self, classpath_manifest(self.classpath))

    def reordering(self):
        from reordering import reordering
        reordering(self, classpath_manifest(self.classpath))

    def tool_palettes(self):
        directory = self.root / "palette-project"
        directory.mkdir()
        (directory / ".git").mkdir()
        document = directory / "note.txt"
        original = "palette needle\n"
        document.write_text(original, encoding="utf-8")
        with self.session("tool-palettes", directory, timeout=60) as session:
            session.resize(32, 100)

            def header(name):
                return next(row for row, line in enumerate(session.screen.lines)
                            if line.startswith(("▼ " + name, "▶ " + name)))

            def click_arrow(name):
                row = header(name)
                session.mouse(0, row, 0)
                session.mouse(0, row, 0, release=True)

            session.send(b"\x1b[102;6uneedle\r")
            session.expect(lambda: "1 match in 1 file" in session.screen.text, "palette search result")
            session.expect(lambda: session.screen.cursor_visible, "search query caret")
            session.send(b"\x1b[B")
            session.expect(lambda: not session.screen.cursor_visible, "search results focus without a caret")
            session.send(b"\x1b[D\x1b[C")
            session.expect(lambda: not session.screen.cursor_visible, "search disclosure keeps the caret hidden")
            menus.open_item(session, menus.SETTINGS, "Auto reload unmodified files")
            menus.dismiss(session)
            session.expect(lambda: "Auto reload unmodified files" not in session.screen.text
                           and not session.screen.cursor_visible,
                           "closing the menu restores results focus instead of moving it to the query")
            session.send(b"\x1b[102;6u")
            session.expect(lambda: session.screen.cursor_visible, "returning to the query restores its caret")
            assert header("Files") < header("File Search")
            session.snapshot("both-palettes")

            def toggle_hints(name, operation):
                row = header(name)
                dots = session.screen.lines[row].index("⋮")
                session.mouse(0, row, dots); session.mouse(0, row, dots, release=True)
                session.expect(lambda: operation in session.screen.text, "palette hint menu: " + operation)
                menu_row, line = next((i, line) for i, line in enumerate(session.screen.lines) if operation in line)
                column = line.index(operation)
                session.mouse(0, menu_row, column); session.mouse(0, menu_row, column, release=True)
                session.expect(lambda: operation not in session.screen.text, "closed palette hint menu")

            assert "↑↓ Move" in session.screen.text, session.screen.text
            assert "Strict: literal text" in session.screen.text, session.screen.text
            toggle_hints("Files", "Hide hints")
            session.expect(lambda: "↑↓ Move" not in session.screen.text and "Strict: literal text" in session.screen.text,
                           "independently hidden Files help")
            toggle_hints("File Search", "Hide hints")
            session.expect(lambda: "Strict: literal text" not in session.screen.text and "1 match in 1 file" in session.screen.text,
                           "hidden Search help with results retained")
            toggle_hints("File Search", "Show hints")
            session.expect(lambda: "Strict: literal text" in session.screen.text, "restored Search help")
            toggle_hints("File Search", "Hide hints")
            session.snapshot("hidden-palette-hints")
            row = header("File Search")
            session.mouse(0, row, 5); session.mouse(0, row, 5, release=True)
            session.expect(lambda: "Find: needle" not in session.screen.text
                           and "▶ File Search" in session.screen.text, "collapsed search with retained results")
            row = header("File Search")
            session.mouse(0, row, 5); session.mouse(0, row, 5, release=True)
            session.expect(lambda: "Find: needle" in session.screen.text
                           and "1 match in 1 file" in session.screen.text, "restored search results")

            target, source = header("Files"), header("File Search")
            session.mouse(0, source, 5)
            session.send(b"", 0.65)
            session.mouse(32, target, 5)
            session.expect(lambda: any(line.startswith("━") for line in session.screen.lines), "palette drop marker after the stationary hold")
            session.mouse(0, target, 5, release=True)
            session.expect(lambda: header("File Search") < header("Files"), "drag reordered palettes")

            divider = header("Files") - 1
            assert session.screen.lines[divider].startswith("─" * 30)
            session.mouse(0, divider, 5)
            session.mouse(32, divider - 2, 5)
            session.mouse(0, divider - 2, 5, release=True)
            session.expect(lambda: header("Files") == divider - 1, "palette height divider tracking the pointer")
            row = header("File Search") + 2
            session.mouse(0, row, 30)
            session.mouse(32, row, 34)
            session.mouse(0, row, 34, release=True)
            session.expect(lambda: session.screen.lines[header("File Search")][34] == "│", "resized palette dock")

            row = header("File Search")
            dots = session.screen.lines[row].index("⋮")
            session.mouse(0, row, dots); session.mouse(0, row, dots, release=True)
            session.expect(lambda: "Collapse" in session.screen.text and "Maximize" in session.screen.text,
                           "palette menu at its dots control")
            menu_row, menu_line = next((i, line) for i, line in enumerate(session.screen.lines) if "Maximize" in line)
            column = menu_line.index("Maximize")
            assert 0 <= column <= dots
            assert session.screen.lines[row][dots] == "⋮", "the open menu covers its header"
            session.mouse(0, menu_row, column); session.mouse(0, menu_row, column, release=True)
            session.expect(lambda: "File Search [full]" in session.screen.text
                           and not any(line.startswith(("▼ Files", "▶ Files")) for line in session.screen.lines),
                           "keyboard palette menu maximizing Search")
            session.snapshot("maximized-search")
            session.send(b" \x1b[B\r")
            session.expect(lambda: "[full]" not in session.screen.text and header("File Search") < header("Files"),
                           "restored palette layout")
            click_arrow("Files")
            session.expect(lambda: "▶ Files" in session.screen.text, "collapsed Files palette")
            session.snapshot("saved-layout")
            home = session.home
            config = session.config_home / "tuink" / "tuink.properties"
            session.finish()
            settings = config.read_text(encoding="ascii")
            for value in ("palettes.width=34", "palettes.searchFirst=true", "palettes.filesExpanded=false",
                          "palettes.searchExpanded=true", "palettes.maximized=none", "palettes.visible=true",
                          "palettes.filesHints=false", "palettes.searchHints=false"):
                assert value in settings, (value, settings)
            assert b"Exception in thread" not in session.log
        assert document.read_text(encoding="utf-8") == original
        with self.session("tool-palettes-reopened", directory, home=home, wait_for_startup=False) as session:
            session.expect(lambda: "▶ Files" in session.screen.text and "▼ File Search" in session.screen.text,
                           "saved expansion restored with an applicable working folder", timeout=10)
            search = next(row for row, line in enumerate(session.screen.lines) if line.startswith("▼ File Search"))
            files = next(row for row, line in enumerate(session.screen.lines) if line.startswith("▶ Files"))
            assert search < files
            assert session.screen.lines[search][34] == "│"
            session.send(b"\x02")
            session.expect(lambda: not any(line.startswith(("▼ File Search", "▶ Files")) for line in session.screen.lines),
                           "hiding the restored dock")
            session.finish()
        assert "palettes.visible=false" in config.read_text(encoding="ascii")
        with self.session("tool-palettes-hidden-reopened", document, home=home) as session:
            assert not any(line.startswith(("▼ File Search", "▶ Files")) for line in session.screen.lines)
            session.finish()
        assert document.read_text(encoding="utf-8") == original

    def search_interface(self):
        directory = self.root / "search-interface-project"
        directory.mkdir()
        (directory / ".git").mkdir()
        document = directory / "note.txt"
        original = "prefix needle suffix\n\nNEEDLE n42"
        document.write_text(original, encoding="utf-8")
        with self.session("search-interface", directory, timeout=60) as session:
            session.resize(36, 220)

            def click(label):
                def positions():
                    return [(row, line.index(label)) for row, line in enumerate(session.screen.lines) if label in line[:60]]
                session.expect(lambda: bool(positions()), "visible " + label)
                row, col = positions()[0]
                session.mouse(0, row, col); session.mouse(0, row, col, release=True)

            def query(value):
                session.send(b"\x1b[102;6u\x01" + value.encode("utf-8") + b"\r")

            def field(label, value):
                row, line = next((row, line) for row, line in enumerate(session.screen.lines) if label in line[:60])
                column = line.index(label) + len(label)
                session.mouse(0, row, column); session.mouse(0, row, column, release=True)
                session.send(b"\x01" + value.encode("utf-8") + b"\r")

            query("needle")
            session.expect(lambda: "2 matches in 1 file" in session.screen.text, "initial global matches")
            click("[Strict ▼]")
            session.expect(lambda: all(label in session.screen.text for label in ("literal text", "* and ?", "expressions")),
                           "explicit search-mode choices and descriptions")
            session.send(b"\x1b", 0.7)
            session.expect(lambda: "[Strict ▼]" in session.screen.text and "expressions" not in session.screen.text,
                           "Escape cancelling the mode picker")
            search_row = next(row for row, line in enumerate(session.screen.lines) if line.startswith("▼ File Search"))
            session.mouse(0, search_row + 2, 30); session.mouse(32, search_row + 2, 60)
            session.mouse(0, search_row + 2, 60, release=True)
            session.expect(lambda: "[✓ Strict]" in session.screen.text and "[  Regex]" in session.screen.text,
                           "three direct mode buttons in a wide palette")
            click("[  Regex]")
            query("^$")
            session.expect(lambda: "1 match in 1 file" in session.screen.text and "▏" in session.screen.text,
                           "visible zero-width global match")
            query("[")
            session.expect(lambda: "Invalid regular expression" in session.screen.text, "distinct regex error")
            session.snapshot("invalid-regex")
            query("needle")
            session.expect(lambda: "2 matches in 1 file" in session.screen.text, "regex recovering after correction")
            group = next(row for row, line in enumerate(session.screen.lines) if "note.txt (2)" in line[:60])
            session.mouse(0, group + 1, 10); session.mouse(0, group + 1, 10, release=True)
            session.expect(lambda: "Col 8" in session.screen.lines[-1] and str(document) in session.screen.lines[-1],
                           "full path and exact column in the window status")
            click("Filters")
            session.expect(lambda: "Include:" in session.screen.text and "Exclude:" in session.screen.text,
                           "clear file filter labels")
            field("Include: ", "*.txt")
            field("Exclude: ", "*.log")
            query("needle")
            session.expect(lambda: "2 matches in 1 file" in session.screen.text and "Filters · 3 active" in session.screen.text,
                           "active filter count with regex mode")
            session.snapshot("wide-search-and-filters")
            query("missing-text")
            session.expect(lambda: "No matches" in session.screen.text, "distinct empty search state")
            session.snapshot("no-matches")
            search_row = next(row for row, line in enumerate(session.screen.lines) if line.startswith("▼ File Search"))
            session.mouse(0, search_row + 2, 60); session.mouse(32, search_row + 2, 30)
            session.mouse(0, search_row + 2, 30, release=True)
            session.expect(lambda: "[Regex ▼]" in session.screen.text, "compact mode selector after narrowing")
            session.snapshot("compact-search")
            assert b"Exception in thread" not in session.log
            session.finish()
        assert document.read_text(encoding="utf-8") == original

    def regex_search(self):
        original = "abc123\n\nABC45"
        document = self.fixture("regex-search", original)
        with self.session("regex-search", document, max_heap_mb=128) as session:
            session.send(b"\x06")

            def click(label):
                session.expect(lambda: label in session.screen.text, "visible " + label)
                row, column = next((row, line.index(label)) for row, line in enumerate(session.screen.lines) if label in line)
                session.mouse(0, row, column)
                session.mouse(0, row, column, release=True)

            def query(value):
                row, _ = expect_field_line(session, "Find: ", "Source query field")
                session.mouse(0, row, 7)
                session.mouse(0, row, 7, release=True)
                session.send(b"\x01" + value.encode("utf-8"))

            query(r"\d+")
            session.expect(lambda: "Find 0" in session.screen.text, "literal interpretation in Strict mode")
            click("[Strict ▼]"); session.send(b"\x1b[F\r")
            session.expect(lambda: "Find 2" in session.screen.text and "[Regex ▼]" in session.screen.text,
                           "regex character class and quantifier")
            query("[")
            session.expect(lambda: "Invalid regular expression" in session.screen.text, "visible Source regex error")
            query("^$")
            session.send(b"\r")
            session.expect(lambda: "Ln 2/3" in status(session), "navigation to an empty line")
            session.snapshot("zero-width-regex-result")
            session.send(b"\x1b", 0.7)
            session.finish()
        assert document.read_text(encoding="utf-8") == original

    def picker_navigation(self):
        project = self.root / "picker-navigation" / "project"
        inner = project / "inner"
        inner.mkdir(parents=True)
        document = inner / "note.txt"
        original = "PICKER_ORIGINAL\n"
        document.write_text(original, encoding="utf-8")
        sibling = project / "sibling.txt"
        sibling.write_text("PICKER_SIBLING\n", encoding="utf-8")
        with self.session("picker-navigation-session", document) as session:
            session.resize(32, 160)
            session.send(b"\x0f")
            session.expect(lambda: "Open File" in session.screen.text and "note.txt" in session.screen.text,
                           "file picker starting in the document directory")

            def at_root(suffix):
                return any("Path:" in line and suffix in line for line in session.screen.lines)

            def tree_has_file(name):
                return any(re.search(r"│\s+" + re.escape(name) + r"\s", line)
                           for line in session.screen.lines)

            def folder_position():
                marker = re.compile(r"[▸▾] inner/")
                session.expect(lambda: any(marker.search(line) for line in session.screen.lines),
                               "visible inner directory in the parent tree")
                return next((row, marker.search(line).start())
                            for row, line in enumerate(session.screen.lines)
                            if marker.search(line))

            def click(row, column, count=1):
                press = f"\x1b[<0;{column + 1};{row + 1}M".encode()
                release = f"\x1b[<0;{column + 1};{row + 1}m".encode()
                session.send((press + release) * count)

            session.send(b"\x1b[H\r")  # Activate the leading '..' entry.
            session.expect(lambda: at_root("project") and "sibling.txt" in session.screen.text,
                           "moving the picker root to the parent")
            row, arrow = folder_position()
            click(row, arrow + 2)
            session.expect(lambda: tree_has_file("sibling.txt") and not tree_has_file("note.txt"),
                           "one label click selecting without navigation or expansion")
            click(row, arrow)
            session.expect(lambda: tree_has_file("note.txt") and tree_has_file("sibling.txt"),
                           "the disclosure arrow expanding in the parent tree")
            session.send(b"\x1b[D")
            session.expect(lambda: not tree_has_file("note.txt") and tree_has_file("sibling.txt"),
                           "Left collapsing the directory without changing the root")
            session.send(b"\x1b[C")
            session.expect(lambda: tree_has_file("note.txt") and tree_has_file("sibling.txt"),
                           "Right expanding the directory without changing the root")
            session.snapshot("parent-expanded")
            row, arrow = folder_position()
            click(row, arrow + 2, count=2)
            session.expect(lambda: at_root("project/inner") and "note.txt" in session.screen.text
                           and "sibling.txt" not in session.screen.text,
                           "a label double-click entering the expanded directory")
            session.snapshot("entered-by-double-click")
            session.send(b"\x1b[H\r")
            session.expect(lambda: "sibling.txt" in session.screen.text,
                           "returning to the parent after the double-click")
            row, arrow = folder_position()
            click(row, arrow + 2)
            session.send(b"\r")
            session.expect(lambda: at_root("project/inner") and "sibling.txt" not in session.screen.text,
                           "Enter entering the selected directory")
            session.snapshot("entered-by-enter")
            session.send(b"\x1b", 0.7)
            session.expect(lambda: "Open File" not in session.screen.text and "PICKER_ORIGINAL" in session.screen.text,
                           "closing the picker without editing its document")
            session.finish()
        assert document.read_text(encoding="utf-8") == original
        assert sibling.read_text(encoding="utf-8") == "PICKER_SIBLING\n"

    def path_dialogs(self):
        workspace = self.root / "path-project"
        folder = workspace / "docs"
        destination = folder / "copies"
        destination.mkdir(parents=True)
        document = folder / "note.md"
        document.write_text("# PATH_DOCUMENT\n", encoding="utf-8")
        outside = self.root / "outside-path-project"
        outside.mkdir()
        with self.session("path-dialogs", workspace, timeout=100) as session:
            session.resize(32, 120)

            def click(label, rightmost=False):
                session.expect(lambda: label in session.screen.text, "visible " + label)
                positions = [(row, line.rfind(label) if rightmost else line.find(label))
                             for row, line in enumerate(session.screen.lines) if label in line]
                row, column = max(positions, key=lambda point: point[1]) if rightmost else positions[0]
                session.mouse(0, row, column + 1)
                session.mouse(0, row, column + 1, release=True)

            def explorer_menu(label):
                session.send(b"\x1b[18~")
                click(label)

            explorer_menu("Open folder...")
            session.expect(lambda: "[Open folder]" in session.screen.text, "folder chooser")
            click("docs", rightmost=True)
            session.expect(lambda: any("Path:" in line and "docs" in line for line in session.screen.lines),
                           "mouse selection updating the folder Path field")
            click("[Open folder]")
            session.expect(lambda: session.screen.lines[2].startswith("▾ docs/"), "selected folder as workspace root")
            session.send(b"\x05\x1b[F\r")  # Last entry is note.md; open it from Explorer.
            session.expect(lambda: "PATH_DOCUMENT" in session.screen.text
                           and session.screen.lines[1][31:].strip() == "note.md", "relative document path")
            session.send(b"\x02")
            session.expect(lambda: session.screen.lines[1].strip() == "note.md", "relative path with hidden sidebar")
            session.send(b"\x02\x10")
            session.expect(lambda: preview_selected(session.screen.text) and "note.md" in session.screen.lines[1],
                           "Live Preview retaining the relative path")
            session.send(b"\x10\x17")
            session.expect(lambda: preview_selected(session.screen.text, "live")
                           and "note.md" in session.screen.lines[1], "Live Preview retaining the path after Source closes")

            session.send(b"\x05\x1b[F")
            explorer_menu("Copy...")
            session.expect(lambda: "[Copy here]" in session.screen.text and "[ ] Use full path" in session.screen.text,
                           "relative Copy tree by default")
            click("copies", rightmost=True)
            session.expect(lambda: any("Path:" in line and "copies" in line for line in session.screen.lines),
                           "relative destination selection")
            click("[ ] Use full path")
            session.expect(lambda: "[x] Use full path" in session.screen.text
                           and any("Path:" in line and "copies" in line and "/" in line for line in session.screen.lines),
                           "full destination view preserving the selected folder")
            click("[x] Use full path")
            session.expect(lambda: "[ ] Use full path" in session.screen.text
                           and any("Path:" in line and "copies" in line and str(folder) not in line
                                   for line in session.screen.lines), "return to the relative destination")
            click("[Copy here]")
            copied = destination / document.name
            session.expect(lambda: copied.exists() and "[Copy here]" not in session.screen.text, "copied document")
            assert copied.read_bytes() == document.read_bytes()

            session.send(b"\x05\x1b[F")
            explorer_menu("Move...")
            session.expect(lambda: "[Move here]" in session.screen.text and "[ ] Use full path" in session.screen.text,
                           "fresh Move dialog starting in relative mode")
            session.send(b"\x0c\x01\x1b[200~" + str(outside).encode() + b"\x1b[201~\r")
            session.expect(lambda: "[x] Use full path" in session.screen.text
                           and any("Path:" in line and outside.name in line for line in session.screen.lines),
                           "outside path automatically enabling full navigation")
            click("[Move here]")
            moved = outside / document.name
            session.expect(lambda: moved.exists() and not document.exists() and "[Move here]" not in session.screen.text,
                           "moved document")
            session.send(b"\x02")
            session.expect(lambda: session.screen.lines[1].strip() == str(moved), "Live Preview path after outside Move")
            row, column, _ = menus.open_item(session, menus.VIEW, "Document Path")
            menus.click(session, row, column)
            session.expect(lambda: str(moved) not in session.screen.lines[1], "View hiding the path row")
            session.snapshot("paths-and-dialogs")
            session.finish()
            saved = dict(line.split("=", 1) for line in (session.home / ".config/tuink/tuink.properties").read_text().splitlines()
                         if "=" in line and not line.startswith("#"))
            assert saved["ui.showDocumentPath"] == "false", saved
        assert moved.read_bytes() == copied.read_bytes()

    def cli_path_identity(self):
        directory = self.root / "cli-path-files"
        directory.mkdir()
        raw = Path(os.fsdecode(os.fsencode(directory) + b"/legacy-\xff.txt"))
        neighbour = directory / "legacy-�.txt"
        raw.write_text("raw original", encoding="utf-8")
        neighbour.write_text("unicode original", encoding="utf-8")
        for arguments in ((str(raw),), ("--", str(raw)), (str(neighbour),),
                          ("--profile-file", str(raw))):
            result = subprocess.run([self.java, "--enable-native-access=ALL-UNNAMED", "-Xmx64m",
                                     "-cp", self.classpath, "dev.tuink.app.App", *arguments],
                                    cwd=directory, capture_output=True, timeout=10)
            assert result.returncode == 2, result.stderr.decode("utf-8", "replace")
            assert b"U+FFFD" in result.stderr, result.stderr
            assert raw.read_text(encoding="utf-8") == "raw original"
            assert neighbour.read_text(encoding="utf-8") == "unicode original"
        for name, path, options, expected in (
            ("cli-path-raw", raw, ["--file-uri=" + raw.as_uri()], "raw original"),
            ("cli-path-unicode", neighbour, ["--file-uri", neighbour.as_uri()], "unicode original"),
        ):
            with self.session(name, options=options) as session:
                session.expect(lambda: expected in session.screen.text, "the exact file URI target")
                session.send(b"X\x13")
                session.expect(lambda: path.read_text(encoding="utf-8") == "X" + expected,
                               "saving the exact file URI target")
                session.finish()
        assert raw.read_text(encoding="utf-8") == "Xraw original"
        assert neighbour.read_text(encoding="utf-8") == "Xunicode original"

    def save_as_retarget(self):
        directory = self.root / "save-as-retarget-files"
        directory.mkdir()
        first, second, alias = (directory / name for name in ("first.txt", "second.txt", "alias.txt"))
        first.write_text("first original", encoding="utf-8")
        second.write_text("second original", encoding="utf-8")
        alias.symlink_to(first.name)
        with self.session("save-as-retarget", alias) as session:
            session.send(b"draft ")
            alias.unlink()
            alias.symlink_to(second.name)
            session.send(b"\x13")
            session.expect(lambda: "External changes will be destroyed" in session.screen.text
                           and "[Overwrite]" in session.screen.text, "explicit external overwrite confirmation")
            assert first.read_text(encoding="utf-8") == "first original"
            assert second.read_text(encoding="utf-8") == "second original"
            session.send(b"\x1b[27u")
            session.expect(lambda: "External changes will be destroyed" not in session.screen.text,
                           "cancelling the external overwrite")
            session.send(b"\x0b\x01\x1b[200~" + str(second).encode() + b"\x1b[201~\r")
            session.expect(lambda: "Overwrite" in session.screen.text, "confirmation for the newly chosen target")
            session.send(b"y")
            session.expect(lambda: second.read_text(encoding="utf-8") == "draft first original",
                           "explicitly replacing the other physical file")
            session.finish()
        assert first.read_text(encoding="utf-8") == "first original"
        assert alias.is_symlink() and alias.resolve() == second

    def legacy_encoding(self):
        original = "Привет\r\n".encode("cp1251")
        document = self.root / "legacy-encoding.txt"
        document.write_bytes(original)
        converted = "😀Привет\r\n".encode("utf-8")
        with self.session("legacy-encoding", document) as session:
            target = session.root / "utf8-copy.txt"
            session.expect(lambda: "Привет" in session.screen.text, "the decoded CP1251 document")
            session.send("😀".encode("utf-8"))
            session.expect(lambda: "😀Привет" in session.screen.text and "*" in session.screen.lines[0],
                           "an edited character outside CP1251")
            session.send(b"\x13")
            session.expect(lambda: "Save as UTF-8 without BOM?" in session.screen.text
                           and "windows-1251" in session.screen.text and "U+1F600" in session.screen.text,
                           "the encoding error and explicit UTF-8 question")
            assert document.read_bytes() == original, "an encoding failure changed the original bytes"
            session.send(b"\r")  # The safe default declines conversion.
            session.expect(lambda: "Save as UTF-8 without BOM?" not in session.screen.text
                           and "Save UTF-8: " not in session.screen.text,
                           "declining UTF-8 conversion")
            assert session.poll() is None, "declining conversion closed the dirty document"
            assert document.read_bytes() == original
            assert not target.exists()

            session.send(b"\x13")
            session.expect(lambda: "Save as UTF-8 without BOM?" in session.screen.text,
                           "a fresh explicit conversion decision")
            session.send(b"y")
            expect_field_line(session, "Save UTF-8: ", "the confirmed UTF-8 filename field")
            session.send(b"\x01\x1b[200~utf8-copy.txt\x1b[201~")
            expect_field_line(session, "Save UTF-8: ", "the UTF-8 copy filename", contains=target.name)
            session.send(b"\r")
            session.expect_saved(target, converted, "the owner-admitted UTF-8 copy with CRLF")
            assert document.read_bytes() == original

            session.send(b"\x1a")
            session.expect(lambda: "encoding restored to windows-1251" in session.screen.text
                           and "*" in session.screen.lines[0] and "😀Привет" in session.screen.text,
                           "format Undo retains the emoji and marks the legacy format dirty")
            assert document.read_bytes() == original
            assert target.read_bytes() == converted, "format Undo must not rewrite the saved copy"
            session.send(b"\x19")
            session.expect(lambda: "encoding restored to UTF-8" in session.screen.text
                           and "*" not in session.screen.lines[0] and "😀Привет" in session.screen.text,
                           "format Redo returns to the saved UTF-8 state")
            assert document.read_bytes() == original
            assert target.read_bytes() == converted
            session.finish()
        assert document.read_bytes() == original
        assert target.read_bytes() == converted
        assert not list((session.home / ".config/tuink/recovery").glob("*.meta.properties")), \
            "the clean UTF-8 document left recovery entries"

    def autoformat_indentation(self):
        original = ("f() {\n    local x=one\n    case \"$x\" in\n"
                    "         one) echo one ;;\n         two) echo two ;;\n  three) echo three ;;\n        *) echo other ;;\n    esac\n"
                    "       echo misplaced\n    cat <<'EOF'\n       literal Привет\nEOF\n}\n")
        formatted = original.replace("       echo misplaced", "    echo misplaced").replace("\n  three)", "\n        three)")
        document = self.root / "autoformat.sh"
        before = b"\xef\xbb\xbf" + original.encode("utf-8")
        after = b"\xef\xbb\xbf" + formatted.encode("utf-8")
        document.write_bytes(before)
        with self.session("autoformat-indentation", document) as session:
            menus.activate(session, b"\x1bOQ", "Autoformat indentation")
            session.expect(lambda: "Indentation formatted:" in session.screen.text and "4/level" in session.screen.text,
                           "autoformat with the predominant four-column step")
            assert document.read_bytes() == before, "autoformat saved without an explicit Save"
            session.send(b"\x1a")
            session.expect(lambda: "*" not in session.screen.lines[0], "one Undo restores the clean source")
            session.send(b"\x19")
            session.expect(lambda: "*" in session.screen.lines[0], "Redo restores formatting")
            session.send(b"\x13")
            session.expect_saved(document, after, "formatted Shell source with BOM, LF and literal bytes retained")
            menus.activate(session, b"\x1bOQ", "Autoformat indentation")
            session.expect(lambda: "Indentation already matches" in session.screen.text, "idempotent autoformat")
            assert "*" not in session.screen.lines[0]
            session.send(b"\x1a")
            session.expect(lambda: "*" in session.screen.lines[0], "no-op formatting did not add an Undo entry")
            assert document.read_bytes() == after
            session.send(b"\x19")
            session.expect(lambda: "*" not in session.screen.lines[0], "Redo returns to the saved formatted state")
            session.snapshot("predominant-indent-and-literal-data")
            session.finish()

        crlf_shell = self.root / "autoformat-crlf.sh"
        crlf_bytes = before.replace(b"\n", b"\r\n")
        crlf_shell.write_bytes(crlf_bytes)
        with self.session("autoformat-shell-physical-lines", crlf_shell) as session:
            menus.activate(session, b"\x1bOQ", "Autoformat indentation")
            session.expect(lambda: "physical line" in session.screen.text,
                           "safe refusal when Shell CR may be literal data")
            assert "*" not in session.screen.lines[0]
            assert crlf_shell.read_bytes() == crlf_bytes
            session.finish()

        mixed = self.root / "autoformat-mixed.c"
        mixed_text = "// Привет\r\nvoid f() {\n    if (ready) {\r       consume();\r\n    }\n}"
        mixed_before = b"\xef\xbb\xbf" + mixed_text.encode("utf-8")
        mixed_after = b"\xef\xbb\xbf" + mixed_text.replace("       consume();", "        consume();").encode("utf-8")
        mixed.write_bytes(mixed_before)
        with self.session("autoformat-physical-lines", mixed) as session:
            menus.activate(session, b"\x1bOQ", "Autoformat indentation")
            session.expect(lambda: "Indentation formatted:" in session.screen.text,
                           "format C with mixed physical line endings")
            assert mixed.read_bytes() == mixed_before
            session.send(b"\x13")
            session.expect_saved(mixed, mixed_after, "BOM, each line ending and the missing final newline retained")
            session.snapshot("mixed-endings-and-bom")
            session.finish()

        data = self.root / "autoformat.tsv"
        data.write_bytes(b"\tfirst\tsecond\n")
        with self.session("autoformat-protected-data", data) as session:
            menus.activate(session, b"\x1bOQ", "Autoformat indentation")
            session.expect(lambda: "unavailable" in session.screen.text, "explicit refusal for data prefixes")
            assert "*" not in session.screen.lines[0]
            assert data.read_bytes() == b"\tfirst\tsecond\n"
            session.finish()

        controls = self.root / "indentation-controls.c"
        original_controls = "void f() {\n    before();\n    after();\n}\n"
        controls.write_text(original_controls, encoding="utf-8")
        with self.session("indentation-format-controls", controls) as session:
            session.expect(lambda: "TAB:4Sp" in session.screen.text, "compact four-space indentation status")
            footer = next((row, line) for row, line in enumerate(session.screen.lines) if "TAB:4Sp" in line)
            session.mouse(0, footer[0], footer[1].index("TAB:") + 1)
            session.mouse(0, footer[0], footer[1].index("TAB:") + 1, release=True)
            session.expect(lambda: "Source step" in session.screen.text and "4 (auto)" in session.screen.text,
                           "source step field below the short indentation list")
            assert "Spaces..." not in session.screen.text and "Target step" not in session.screen.text
            source_row = next(row for row, line in enumerate(session.screen.lines) if "Source step" in line)
            space_row, space_line = next((row, line) for row, line in enumerate(session.screen.lines) if "8 spaces" in line)
            assert source_row == space_row + 2, "a blank row separates the list from Source step"
            session.mouse(0, space_row, space_line.index("8 spaces") + 1)
            session.mouse(0, space_row, space_line.index("8 spaces") + 1, release=True)
            session.expect(lambda: "Source step" in session.screen.lines[source_row], "space selection keeps Source step in place")
            session.send(b"\t4\r\r")
            session.expect(lambda: "Source step" not in session.screen.text and "TAB:8Sp" in session.screen.text,
                           "eight-space preset and typed source step applied in memory")
            assert controls.read_text(encoding="utf-8") == original_controls
            session.send(b"\x1a")
            session.expect(lambda: "TAB:4Sp" in session.screen.text and "*" not in session.screen.lines[0],
                           "one Undo restores the original indentation")
            session.send(b"\x19\x13")
            session.expect_saved(controls, original_controls.replace("\n    ", "\n        ").encode("utf-8"),
                                 "eight-space indentation saved without inserting field text into Source")
            session.snapshot("source-step-and-space-preset")
            session.finish()

    def language_navigation(self):
        document = self.root / "language.py"
        document.write_text("def first():\n    pass\n\ndef second():\n    pass\n\nsecond()\n", encoding="utf-8")
        with self.session("language-navigation", document) as session:
            menus.activate(session, b"\x1bOQ", "Navigate", "Document symbols...")
            session.expect(lambda: "Document symbols" in session.screen.text and "def  second" in session.screen.text,
                           "document-local Python symbols")
            session.send(b"\x1b[B\r")
            session.expect(lambda: "Ln 4/" in session.screen.text, "selected Python declaration")
            menus.activate(session, b"\x1bOQ", "Navigate", "Previous symbol")
            session.expect(lambda: "Ln 1/" in session.screen.text, "previous Python declaration")
            session.send(b"\x1b[1;5F\x1b[A\x1b[H")
            menus.activate(session, b"\x1bOQ", "Navigate", "Go to local definition")
            session.expect(lambda: "Ln 4/" in session.screen.text, "local definition under cursor")
            session.snapshot("local-navigation")
            session.finish()
        target = self.root / "target.sh"
        target.write_text("target() { :; }\n", encoding="utf-8")
        reference = self.root / "reference.sh"
        reference.write_text("source '" + str(target) + "'\n", encoding="utf-8")
        with self.session("language-reference", reference) as session:
            menus.activate(session, b"\x1bOQ", "Navigate", "Open referenced file")
            session.expect(lambda: "target.sh" in session.screen.lines[0] and "target()" in session.screen.text,
                           "literal Shell file reference")
            session.snapshot("literal-reference")
            session.finish()

    def document_format(self):
        original = "Привет\r\nмир\nконец\r"
        normalized = "Привет\nмир\nконец\n"
        document = self.fixture("document-format", original)
        # The bytes and decoder are independent of the application's preset table.
        formats = (
            ("UTF-8", "utf-8", b"", "utf-8"),
            ("UTF-8 BOM", "utf-8", b"\xef\xbb\xbf", "utf-8"),
            ("UTF-16LE BOM", "utf-16-le", b"\xff\xfe", "utf-16le"),
            ("UTF-16BE BOM", "utf-16-be", b"\xfe\xff", "utf-16be"),
            ("Windows-1251", "cp1251", b"", "windows-1251"),
            ("CP866", "cp866", b"", "cp866"),
            ("KOI8-R", "koi8-r", b"", "koi8-r"),
        )
        saved = original.encode("utf-8")
        copies = []
        with self.session("document-format", document, timeout=90) as session:
            session.expect(lambda: "Mixed" in session.screen.text, "the mixed line-ending indicator")
            for index, (label, charset, bom, open_as) in enumerate(formats):
                footer = next((row, line) for row, line in enumerate(session.screen.lines) if "ENC:" in line)
                session.mouse(0, footer[0], footer[1].index("ENC:") + 1)
                session.mouse(0, footer[0], footer[1].index("ENC:") + 1, release=True)
                session.expect(lambda: "Document format" in session.screen.text and "Line endings" in session.screen.text,
                               "the encoding and EOL panel")
                # Encoding and EOL start at Keep existing. Enter from a list focuses Apply.
                session.send(b"\x1b[H" + b"\x1b[B" * (index + 1) + b"\t\x1b[H\x1b[B\r\r")
                session.expect(lambda: "Line endings" not in session.screen.text and "*" in session.screen.lines[0],
                               label + " applied in memory")
                assert document.read_bytes() == saved, "Apply wrote the file before Save"
                expected = bom + normalized.encode(charset)
                session.save(document, expected, label + " exact saved bytes")

                session.send(b"\x1a")
                session.expect(lambda: "*" in session.screen.lines[0], "format Undo after Save")
                assert document.read_bytes() == expected, "Undo rewrote the saved file"
                if index == 0:
                    session.expect(lambda: "Mixed" in session.screen.text, "Undo restores mixed endings")
                session.send(b"\x19")
                session.expect(lambda: "*" not in session.screen.lines[0], "format Redo returns to savepoint")
                assert document.read_bytes() == expected
                assert "Привет" in session.screen.text
                copy = self.root / ("format-" + str(index) + ".txt")
                copy.write_bytes(expected)
                copies.append((copy, expected, open_as))
                saved = expected
            session.snapshot("all-formats-saved")
            session.finish()
        for index, (copy, expected, open_as) in enumerate(copies):
            with self.session("document-format-open-" + str(index), copy,
                              options=["--open-as", open_as]) as session:
                session.expect(lambda: "Привет" in session.screen.text and "конец" in session.screen.text,
                               "explicit " + open_as + " decoding in a new process")
                assert copy.read_bytes() == expected
                session.finish()

    def format_errors(self):
        document = self.fixture("format-errors", "😀Привет\r\n")
        original = document.read_bytes()
        with self.session("format-errors", document) as session:
            def open_format():
                footer = next((row, line) for row, line in enumerate(session.screen.lines) if "ENC:" in line)
                session.mouse(0, footer[0], footer[1].index("ENC:") + 1)
                session.mouse(0, footer[0], footer[1].index("ENC:") + 1, release=True)
                session.expect(lambda: "Document format" in session.screen.text and "Line endings" in session.screen.text,
                               "the format panel")

            open_format()
            session.send(b"\x1b[H" + b"\x1b[B" * 5 + b"\r\r")
            session.expect(lambda: "U+1F600" in session.screen.text and "Line endings" in session.screen.text,
                           "the unmappable character without closing the panel")
            assert sum("U+1F600" in line for line in session.screen.lines) == 1, "the dialog error must have one visible destination"
            assert document.read_bytes() == original
            assert "*" not in session.screen.lines[0], "failed validation made the document dirty"
            session.send(b"\x1b[27u")
            session.expect(lambda: "Line endings" not in session.screen.text, "Cancel after a format error")
            session.expect(lambda: any("😀" in line and "Привет" in line
                                       for line in session.screen.lines),
                           "the unchanged text after cancelling the format panel")
            assert "U+1F600" not in session.screen.text, "Cancel must not republish the previous error"

            open_format()
            session.send(b"\x1b[H\x1b[B")  # A changed draft must remain unapplied after resize/cancel.
            session.resize(10, 40)
            session.expect(lambda: "Enlarge terminal" in session.screen.text, "the compact format panel")
            session.send(b"\x1b[27u")
            session.resize(24, 80)
            session.expect(lambda: "Document format" not in session.screen.text and "Ln " in session.screen.text,
                           "safe cancellation from the compact panel")
            assert "*" not in session.screen.lines[0]
            assert document.read_bytes() == original
            session.finish()

    def format_reopen(self):
        document = self.root / "format-reopen.txt"
        original = "Привет\r\n".encode("cp866")
        document.write_bytes(original)
        with self.session("format-reopen", document, timeout=60) as session:
            def choose_reopen(index):
                session.send(b"\x1bi")
                session.expect(lambda: "Reopen with encoding..." in session.screen.text, "the File menu reopen command")
                row, line = next((row, line) for row, line in enumerate(session.screen.lines)
                                 if "Reopen with encoding..." in line)
                col = line.index("Reopen with encoding...") + 1
                session.mouse(0, row, col)
                session.mouse(0, row, col, release=True)
                session.expect(lambda: "Reopen with encoding" in session.screen.text and "Encoding" in session.screen.text,
                               "the explicit decoder panel")
                session.send(b"\x1b[H" + b"\x1b[B" * index + b"\r\r")

            # Auto retains its existing Windows-1251 fallback; an explicit re-read fixes it.
            choose_reopen(5)  # Auto/UTF-8/UTF-16LE/UTF-16BE/Windows-1251/CP866/KOI8-R.
            session.expect(lambda: "Привет" in session.screen.text and "Reopen with encoding" not in session.screen.text,
                           "CP866 decoded into the existing tab")
            assert "*" not in session.screen.lines[0]
            assert document.read_bytes() == original

            session.send(b"X")
            session.expect(lambda: "XПривет" in session.screen.text, "the unsaved draft before Reopen")
            choose_reopen(6)
            session.expect(lambda: "Discard and reopen" in session.screen.text, "explicit discard confirmation")
            session.send(b"\x1b[27u")
            session.expect(lambda: "Reopen with encoding" not in session.screen.text and "XПривет" in session.screen.text,
                           "Cancel retains the unsaved draft")
            assert "*" in session.screen.lines[0]
            assert document.read_bytes() == original

            choose_reopen(5)
            session.expect(lambda: "Discard and reopen" in session.screen.text, "a fresh discard confirmation")
            row, line = next((row, line) for row, line in enumerate(session.screen.lines) if "Discard and reopen" in line)
            col = line.index("Discard and reopen") + 1
            session.mouse(0, row, col)
            session.mouse(0, row, col, release=True)
            session.expect(lambda: "Reopen with encoding" not in session.screen.text
                           and "Привет" in session.screen.text and "XПривет" not in session.screen.text,
                           "confirmed Reopen installs the file baseline")
            assert "*" not in session.screen.lines[0]
            session.send(b"\x1a")
            session.expect(lambda: "Nothing to undo" in session.screen.text, "Reopen clears discarded edit history")
            assert "XПривет" not in session.screen.text, "Reopen retained history for discarded text"
            assert "*" not in session.screen.lines[0]

            choose_reopen(1)  # Strict UTF-8 must fail on these CP866 bytes.
            session.expect(lambda: "Reopen with encoding" in session.screen.text and "Invalid UTF-8" in session.screen.text,
                           "a failed strict decoder reports the selected encoding")
            session.send(b"\x1b[27u")
            session.expect(lambda: "Reopen with encoding" not in session.screen.text and "Привет" in session.screen.text,
                           "a read failure retains the prior document")
            assert "*" not in session.screen.lines[0]
            assert document.read_bytes() == original
            session.finish()

    def field_edit_caret(self):
        original = "original"
        document = self.fixture("field-edit-caret", original)
        initial, expected = "👩‍x💻TAIL", "👩‍💻BTAIL"
        with self.session("field-edit-caret", document) as session:
            session.send(b"\x06" + initial.encode())
            session.send(b"\x1b[H\x1b[C\x1b[3~B")
            expect_field_line(session, "Find: ", "field caret after a newly joined emoji", contains=expected)
            session.send(b"\x1b[27u\x0b\x01" + initial.encode())
            session.send(b"\x1b[H\x1b[C\x1b[3~B\r")
            target = session.root / expected
            session.expect(lambda: target.is_file() and target.read_text(encoding="utf-8") == original,
                           "the same caret policy in Save As")
            assert not (session.root / ("B👩‍💻TAIL")).exists()
            session.finish()
        assert document.read_text(encoding="utf-8") == original

    def field_memory_growth(self):
        document = self.fixture("field-memory-growth", "original")
        payload = b"\x1b[200~" + ("界" * 1_048_576).encode() + b"\x1b[201~"
        # Leave time for repeated 3 MiB PTY input as well as field admission.
        with self.session("field-memory-growth", document, max_heap_mb=128, timeout=90) as session:
            session.send(b"draft \x06" + b"\t" * 5)
            session.expect(lambda: any(line.startswith("Replace:") for line in session.screen.lines),
                           "replacement field after keyboard focus traversal")
            accepted = 0
            for _ in range(8):
                before = next(line for line in session.screen.lines if line.startswith("Replace:"))
                session.send(payload, 0.3)
                if "Text is too large; nothing changed" in session.screen.text:
                    after = next(line for line in session.screen.lines if line.startswith("Replace:"))
                    assert after == before, session.screen.text
                    assert accepted > 0, "a 1 Mi-character field must fit before growth reaches the limit"
                    break
                accepted += 1
            else:
                raise AssertionError("dense field growth never reached its memory admission limit")
            session.send(b"\x01\x7fOK")
            session.expect(lambda: "Replace: OK" in session.screen.text, "editing after a refused field paste")
            session.send(b"\x1b[27u\x13")
            session.expect(lambda: document.read_text(encoding="utf-8") == "draft original",
                           "saving the draft after a refused field paste")
            session.finish()
        assert b"OutOfMemoryError" not in session.log

    def identical_replace_budget(self):
        # Completed navigation hints can make this identical replacement fit
        # the action budget. Both a confirmed no-op and a bounded refusal
        # must preserve the text, clean state and Undo history.
        original = "z" * 2_700_000 + "a" * 66 + "\n" + "z" * 2_700_000
        document = self.fixture("identical-replace-budget", original)
        with self.session("identical-replace-budget", document, wait_for_startup=False) as session:
            from terminal import startup_ready
            session.expect(lambda: startup_ready(session.screen, document, False), "long document ready", timeout=30)
            session.send(b"\x06\x1b[200~" + b"a" * 64 + b"?a\x1b[201~")
            session.send(b"\t" * 3 + b" \x1b[B\r")
            session.expect(lambda: "[Wildcard ▼]" in session.screen.text, "wildcard search enabled")
            session.send(b"\t" * 2 + b"\x1b[200~" + b"a" * 66 + b"\x1b[201~")
            session.expect(lambda: "Replace: aaaaa" in session.screen.text, "identical replacement text", timeout=10)
            session.expect(lambda: "Find 1" in session.screen.text, "the wildcard count")
            before = status(session)
            session.send(b"\x12")
            session.expect(lambda: "Search is too complex" in session.screen.text
                           or "Match found; text unchanged" in session.screen.text,
                           "bounded identical replacement outcome", timeout=15)
            if "Search is too complex" in session.screen.text:
                assert status(session) == before, session.screen.text
            assert "*" not in session.screen.lines[0], "an identical replacement made the document dirty"
            session.send(b"\x1b[27u\x1a\x13")
            session.finish()
        assert document.read_text(encoding="utf-8") == original

    def terminal_diagnostics(self):
        payload = "\x1b]0;TUINK_AUDIT_TITLE\x07\r\nforged\u202e"
        term = "tuink-unknown-" + payload
        visible = b"tuink-unknown-\\u001B]0;TUINK_AUDIT_TITLE\\u0007\\r\\nforged\\u202E"
        with self.session("terminal-diagnostics", term=term, options=["--no-mouse"]) as session:
            session.expect(lambda: b"Unable to retrieve infocmp for type " in session.log,
                           "JLine warning for an unknown terminal type")
            session.finish()
            assert visible in session.log, "the JLine warning lost its escaped terminal type"
            assert payload.encode("utf-8") not in session.log, "raw terminal data reached output"
            assert b"\x1b]0;TUINK_AUDIT_TITLE" not in session.log, "OSC reached the terminal"

    def terminal_attributes(self):
        failures = []
        for speed, baud in ((9600, termios.B9600), (38400, termios.B38400)):
            for mode, options in (("default", None), ("primary", ["--no-alt-screen", "--no-mouse"])):
                provider = "jni" if speed == 9600 and mode == "default" else None
                name = f"terminal-attributes-{speed}-{mode}"
                if provider is not None:
                    name += "-requested-jni"
                document = self.fixture(name, "original\n")
                with self.session(name, document, options=options, terminal_baud=baud,
                                  jline_provider=provider) as session:
                    session.send(b"edited ")
                    session.save(document, "edited original\n", "saving before terminal restoration")
                    session.finish()
                    try:
                        session.expect_terminal_restored()
                    except AssertionError as failure:
                        failures.append(f"{name}: {failure}")
        name = "terminal-attributes-sigint"
        document = self.fixture(name, "original\n")
        draft = "interrupted original\n"
        with self.session(name, document, terminal_baud=termios.B9600) as session:
            session.send(b"interrupted ")
            session.expect(lambda: "*" in session.screen.lines[0] and "interrupted original" in session.screen.text,
                           "a dirty draft before the external signal")
            # A process signal must still stop the editor even though Ctrl+C is clipboard input.
            os.kill(session.pid, signal.SIGINT)
            session.expect(lambda: session.poll() is not None, "normal external SIGINT exit", timeout=5)
            assert session.status == 0, f"external SIGINT exited {session.status}"
            assert document.read_text(encoding="utf-8") == "original\n"
            assert recovery_snapshot_present(session.home / ".config/tuink/recovery", draft), \
                "external SIGINT lost the dirty draft's recovery snapshot"
            try:
                session.expect_terminal_restored()
            except AssertionError as failure:
                failures.append(f"{name}: {failure}")
        assert not failures, "\n".join(failures)

    def startup_dependencies(self):
        failures = []
        for missing in ("tty", "stty"):
            for color in ("true", "false"):
                name = f"startup-without-{missing}-dumb-color-{color}"
                tools = self.root / (name + "-bin")
                tools.mkdir()
                for command in ("sh", "tty", "stty", "infocmp"):
                    if command == missing:
                        continue
                    source = shutil.which(command)
                    if source is None and command == "infocmp":
                        continue
                    assert source is not None, f"startup dependency test requires {command}"
                    (tools / command).symlink_to(source)
                with self.session(name, wait_for_startup=False, terminal_baud=termios.B19200,
                                  env_overrides={"PATH": str(tools), "COLORTERM": "truecolor"},
                                  jvm_properties={"org.jline.terminal.dumb.color": color}) as session:
                    try:
                        session.expect(lambda: session.poll() is not None,
                                       f"startup rejection without {missing}", timeout=5)
                        session.drain(0.05)
                        assert session.status != 0, "startup without a required command succeeded"
                        assert b"Interactive terminal is not available" in session.log, session.log
                        assert b"\x1b" not in session.log, "startup failure emitted terminal control sequences"
                        session.expect_terminal_restored()
                    except AssertionError as failure:
                        failures.append(f"{name}: {failure}")
        assert not failures, "\n".join(failures)

    def reading(self):
        original = "\n".join(f"ROW{i:04d}|" + " ".join(f"C{j:03d}|" for j in range(50)) for i in range(120))
        document = self.fixture("reading", original)
        with self.session("reading", document) as session:
            activate_menu_item(session, b"\x1bv", "Reading mode", b"r")
            session.expect(lambda: "READ" in session.screen.text, "reading mode")
            session.mouse(65, 10, 15)
            session.mouse(65, 10, 15)
            session.mouse(67, 10, 15)
            before, caret = document_rows(session), status(session)
            assert "0006|" in before[0], session.screen.text
            for name, key in (
                ("cut", b"\x18"), ("paste", b"\x16"), ("undo", b"\x1a"),
                ("redo", b"\x19"), ("backspace", b"\x7f"), ("delete", b"\x1b[3~"),
                ("newline", b"\r"), ("tab", b"\t"), ("text", b"q"),
                ("bracketed-paste", b"\x1b[200~paste\x1b[201~"),
            ):
                session.send(key)
                assert document_rows(session) == before, (name, session.screen.text)
                assert status(session) == caret, (name, session.screen.text)
                assert "Reading mode: editing is disabled" in session.screen.text, (name, session.screen.text)
            session.send(b"\x1b[C")
            assert "0000|" in document_rows(session)[0], session.screen.text
            session.finish()
        assert document.read_text(encoding="utf-8") == original

    def focus(self):
        original = "\n".join(f"ROW{i:04d}|abcdefghijklmnopqrstuvwxyz ABCDEFGHIJKLMNOPQRSTUVWXYZ" for i in range(80))
        document = self.fixture("focus", original)
        with self.session("focus", document) as session:
            session.mouse(0, 3, 15)
            session.send(b"\x06")
            session.send(b"needle")
            expect_field_line(session, "Find: ", "complete query before focus checks", contains="needle")
            caret, field = status(session), field_line(session)
            session.mouse(32, 10, 40)
            assert status(session) == caret, session.screen.text
            assert field_line(session) == field, session.screen.text
            session.mouse(0, 10, 40, True)
            session.send(b"X")
            session.expect(lambda: "Find: needleX" in session.screen.text, "query input after ignored document drag")
            assert "Find: needleX" in session.screen.text, session.screen.text
            assert status(session) == caret, session.screen.text
            session.mouse(0, 4, 15)
            session.mouse(32, 6, 30)
            assert status(session) != caret, session.screen.text
            session.mouse(0, 6, 30, True)
            session.send(b"\x1b", 0.7)
            session.finish()
        assert document.read_text(encoding="utf-8") == original

    def field(self):
        for mono in (False, True):
            with self.session("field-mono" if mono else "field-color", mono=mono) as session:
                session.send(b"\x06")
                payload = "0123456789" * 15 + "|FIELD-END|"
                session.send(b"\x1b[200~" + payload.encode("utf-8") + b"\x1b[201~")
                row, _ = expect_field_line(session, "Find: ", "the complete, scrolled long field",
                                           contains="|FIELD-END|")
                # Keep this selection inside the visible field. An outside drag
                # starts autoscroll, which is tested separately and has no stable
                # viewport to capture while input is still being consumed.
                session.mouse(0, row, 8)
                session.mouse(32, row, 30)
                session.mouse(0, row, 30, True)
                before = field_line(session)
                session.send(b"\x03")
                assert field_line(session) == before, session.screen.text
                session.send(b"\x1be")
                session.expect(lambda: "Undo" in session.screen.text and "Redo" in session.screen.text,
                               "the Edit menu after Copy")
                session.send(b"\x1b", 0.7)
                session.expect(lambda: "Undo" not in session.screen.text and "Redo" not in session.screen.text,
                               "the Edit menu closed")
                assert field_line(session) == before, session.screen.text
                session.send(b"\x1b", 0.7)
                session.finish()

    def resize(self):
        original = " ".join(f"T{i:04d}" for i in range(1200)) + "\n" + "\n".join("last line " + str(i) for i in range(40))
        document = self.fixture("resize", original)
        with self.session("resize", document) as session:
            activate_menu_item(session, b"\x1bOR", "Wrap Lines", b"w")
            assert "Wrap lines enabled" in session.screen.text, session.screen.text
            for _ in range(4):
                session.mouse(65, 10, 20)

            def top_tokens():
                line = next(line for line in session.screen.lines[1:] if re.search(r"T\d{4}", line))
                return re.findall(r"T\d{4}", line)

            anchor = top_tokens()[0]
            for rows, cols in ((24, 120), (24, 48), (30, 100), (12, 80)):
                session.resize(rows, cols)
                assert anchor in top_tokens(), (anchor, session.screen.text)
                assert "Ln 1/" in session.screen.text and "Col 1/" in session.screen.text, session.screen.text
            session.finish()
        assert document.read_text(encoding="utf-8") == original

    def large_wrap(self):
        # Session caps the JVM heap at 192 MiB. Resizing must retain compact
        # row-count indices instead of every offscreen line's wrap-start list.
        original = "word\n" * 400_000
        document = self.fixture("large-wrap", original)
        with self.session("large-wrap", document, wait_for_startup=False) as session:
            from terminal import startup_ready
            session.expect(lambda: startup_ready(session.screen, document, False), "large document ready", timeout=30)
            activate_menu_item(session, b"\x1bOR", "Wrap Lines", b"w")
            session.expect(lambda: "Wrap lines enabled" in session.screen.text, "enabled wrapping")
            for columns in (81, 82, 83, 84):
                session.resize(24, columns)
                session.expect(lambda: "Ln 1/400001" in session.screen.text, "large wrapped document after resize")
            session.finish()
        assert document.read_text(encoding="utf-8") == original

    def tabs(self):
        original = "\n".join(f"ROW{i:04d}|" + "abcdef " * 30 for i in range(100))
        document = self.fixture("tabs", original)
        with self.session("tabs", document) as session:
            for _ in range(3):
                top = re.search(r"ROW\d{4}\|", document_rows(session)[0])[0]
                session.mouse(65, 10, 15)
                session.expect(lambda: re.search(r"ROW\d{4}\|", document_rows(session)[0])[0] != top,
                               "wheel scroll rendered before capturing the viewport")
            before = document_rows(session)
            session.save(document, original)
            # Notifications reserve their own row. Once it expires, the full
            # manually scrolled viewport must return with the same text/offset.
            session.expect(lambda: document_rows(session) == before,
                           "Save preserving the complete viewport after its notification", timeout=5)
            session.send(b"\x03")  # Copy
            session.expect(lambda: document_rows(session) == before,
                           "Copy preserving the complete viewport after its notification", timeout=5)
            session.send(b"\x0e")  # New tab
            assert "Tab 2/2" in session.screen.text, session.screen.text
            session.send(b"\x1b[27;5;9~")  # Ctrl+Tab (xterm modifyOtherKeys)
            session.expect(lambda: bool(re.search(r"ROW\d{4}\|", session.screen.text)), "return to document tab")
            assert document_rows(session)[0] == before[0], session.screen.text
            session.finish()
        assert document.read_text(encoding="utf-8") == original

    def tab_scoped_ui(self):
        document = self.fixture("a", "needle original")
        with self.session("tab-scoped-ui", document) as session:
            target = session.root / "b.txt"
            session.send(b"\x06needle")
            session.expect(lambda: "Find: needle" in session.screen.text, "the first tab's search")
            session.send(b"\x0e")
            session.expect(lambda: "Tab 2/2" in session.screen.text, "a separate draft tab")
            session.send(b"draft\x0b")
            session.expect(lambda: "Save As: " in session.screen.text, "the draft's Save As prompt")
            session.send(b"\x01\x1b[200~b.txt\x1b[201~")
            session.expect(lambda: "Save As: b.txt" in session.screen.text
                           and re.search(r"/#?a\.txt", session.screen.lines[1])
                           and "?--no name--*" in session.screen.lines[1],
                           "the inactive search badge and the draft's question badge")

            session.send(b"\x1b[27;5;9~")  # Ctrl+Tab (xterm modifyOtherKeys)
            session.expect(lambda: "Find: needle" in session.screen.text
                           and "Save As: " not in session.screen.text
                           and "?--no name--*" in session.screen.lines[1],
                           "restoring the first tab's search while the draft awaits its answer")
            session.send(b"\x1b", 0.7)
            session.expect(lambda: "Find: " not in session.screen.text
                           and not re.search(r"/#?a\.txt", session.screen.lines[1]),
                           "closing only the first tab's search")
            session.send(b"X")
            session.save(document, "Xneedle original")
            assert "?--no name--*" in session.screen.lines[1], session.screen.text

            session.send(b"\x1b[27;5;9~")
            session.expect(lambda: "Save As: b.txt" in session.screen.text
                           and "?--no name--*" in session.screen.lines[1],
                           "restoring the draft's unsubmitted filename")
            session.send(b"\r")
            session.expect_saved(target, "draft", "saving the draft after editing the other tab")
            session.expect(lambda: "a.txt" in session.screen.lines[1] and "b.txt" in session.screen.lines[1]
                           and "?" not in session.screen.lines[1] and "*" not in session.screen.lines[1],
                           "both clean tabs with the answered question badge cleared")
            session.finish()
        assert document.read_text(encoding="utf-8") == "Xneedle original"
        assert target.read_text(encoding="utf-8") == "draft"

    def history(self):
        document = self.fixture("history", "base\n")
        with self.session("history", document) as session:
            session.send("draft 中e\u0301".encode("utf-8"))
            session.send(b"\x1a")
            session.save(document, "base\n")
            session.send(b"\x19")
            session.save(document, "draft 中e\u0301base\n")
            session.finish()

    def grapheme_edit_caret(self):
        document = self.fixture("grapheme-search-edit", "e\u0301x")
        with self.session("grapheme-search-edit", document) as session:
            session.send(b"\x06e\r\x1b[27u")
            session.send(b"AB\x13")
            session.expect(lambda: document.read_text(encoding="utf-8") == "A\u0301Bx",
                           "typing after a partial grapheme search match")
            session.finish()
        document = self.fixture("grapheme-join-edit", "e\n\u0301x")
        with self.session("grapheme-join-edit", document) as session:
            session.send(b"\x1b[F\x1b[3~B\x13")
            session.expect(lambda: document.read_text(encoding="utf-8") == "e\u0301Bx",
                           "typing after joining a combining mark onto the previous line")
            session.finish()

    def selection_autoscroll(self):
        original = "\n".join(f"ROW{i:04d}|" + "abcdefgh " * 60 for i in range(200))
        document = self.fixture("selection-autoscroll", original)
        with self.session("selection-autoscroll", document) as session:
            session.mouse(0, 5, 15)
            session.mouse(32, 22, 15)
            first = document_rows(session)[0]
            session.expect(lambda: document_rows(session)[0] != first, "stationary vertical selection scroll")
            session.mouse(0, 22, 15, True)
            stopped = document_rows(session)
            session.drain(0.2)
            assert document_rows(session) == stopped, session.screen.text

            session.send(b"\x1b[1;5H")  # Ctrl+Home
            session.mouse(0, 5, 15)
            session.mouse(32, 5, 78)
            first = session.screen.lines[5]
            session.expect(lambda: session.screen.lines[5] != first, "stationary horizontal selection scroll")
            session.mouse(0, 5, 78, True)
            stopped = session.screen.lines[5]
            session.drain(0.2)
            assert session.screen.lines[5] == stopped, session.screen.text

            session.send(b"\x1b[1;5H")
            session.mouse(0, 5, 15)
            session.mouse(32, 22, 15)
            session.send(b"\x06")
            stopped = document_rows(session)
            session.drain(0.2)
            assert document_rows(session) == stopped, session.screen.text
            session.send(b"\x1b[27u")
            session.send(b"\x1b[1;5H")
            session.mouse(0, 5, 15)
            session.mouse(32, 22, 15)
            session.resize(25, 81)
            stopped = document_rows(session)
            session.drain(0.2)
            assert document_rows(session) == stopped, session.screen.text
            session.finish()
        assert document.read_text(encoding="utf-8") == original

    def long_copy_name(self):
        directory = self.root / "long-copy-name-files"
        directory.mkdir()
        document = directory / ("n" * 251 + ".txt")
        document.write_text("original", encoding="utf-8")
        document.chmod(0o444)
        occupied = directory / ("n" * 246 + "-copy.txt")
        occupied.write_text("occupied", encoding="utf-8")
        expected = directory / ("n" * 244 + "-copy-1.txt")
        with self.session("long-copy-name", document) as session:
            session.send(b"edited \x13")
            session.expect(lambda: "Save As:" in session.screen.text, "read-only file copy prompt")
            session.send(b"\r")
            session.expect(lambda: expected.is_file() and expected.read_text(encoding="utf-8") == "edited original",
                           "saving a copy of a maximum-length filename")
            assert len(os.fsencode(expected.name)) == 255
            session.finish()
        assert document.read_text(encoding="utf-8") == "original"
        assert occupied.read_text(encoding="utf-8") == "occupied"

    def fragmented_keys(self):
        local = {"SSH_TTY": None, "SSH_CONNECTION": None, "SSH_CLIENT": None, "TMUX": None}
        for name, environment, prefix, suffix, gap, expected in (
            ("escape", {}, b"\x1b", b"[CX", 0.3, "AXB"),
            ("local-escape", local, b"\x1b", b"[CX", 0.3, "AXB"),
            ("local-paste", local, b"\x1b", b"[200~PASTE\x1b[201~", 0.09, "PASTEAB"),
            ("csi", {}, b"\x1b[", b"CX", 1.0, "AXB"),
            ("ss3", {}, b"\x1bO", b"CX", 1.0, "AXB"),
        ):
            document = self.fixture("fragmented-" + name, "AB")
            with self.session("fragmented-" + name, document, env_overrides=environment) as session:
                # Complete an observable edit/undo before splitting input, so the
                # initial JVM startup cannot buffer both chunks before decoding.
                session.send(b"Z\x1a")
                session.save(document, "AB", "ready input loop")
                session.send(prefix, gap)
                session.send(suffix + b"\x13")
                session.expect(lambda: document.read_bytes() == expected.encode("utf-8"),
                               f"{name} must not insert terminal control bytes")
                session.finish()

        document = self.fixture("fragmented-search", "AB")
        with self.session("fragmented-search", document) as session:
            session.send(b"\x06needle\x1b[H")
            session.expect(lambda: "Find: needle" in session.screen.text, "search field before split key")
            for prefix, suffix, gap in ((b"\x1b", b"[C", 0.3), (b"\x1b[", b"C", 1.0)):
                session.send(prefix, gap)
                session.send(suffix)
                assert "Find: needle" in session.screen.text, "fragmented arrow closed search"
            session.send(b"X")
            session.expect(lambda: "Find: neXedle" in session.screen.text, "arrow stays inside search")
            assert document.read_text(encoding="utf-8") == "AB"
            session.send(b"\x1b", 0.7)
            session.expect(lambda: "Find: " not in session.screen.text, "standalone Escape closes search")
            session.finish()
        assert document.read_text(encoding="utf-8") == "AB"

        for name, opening in (
            ("document", b""), ("search", b"\x06needle"),
            ("save-as", b"\x0b"), ("menu", b"\x1bOP"),
        ):
            document = self.fixture("escape-before-arrow-" + name, "AB")
            with self.session("escape-before-arrow-" + name, document) as session:
                session.send(b"Z\x1a")
                session.save(document, "AB", "ready input loop")
                if opening:
                    session.send(opening)
                session.send(b"\x1b", 0.1)
                session.send(b"\x1b[CX\x13")
                session.expect(lambda: document.read_text(encoding="utf-8") == "AXB",
                               "Escape dismisses the overlay before the complete arrow moves the document cursor")
                assert "Find: " not in session.screen.text, session.screen.text
                assert "Save As: " not in session.screen.text, session.screen.text
                session.finish()

        document = self.fixture("double-escape", "AB")
        with self.session("double-escape", document) as session:
            session.send(b"Z\x1a")
            session.save(document, "AB", "ready input loop")
            session.send(b"\x06needle\x1bi")
            session.expect(lambda: "Replace all" in session.screen.text and menus.menu_open(session)
                           and any("New" in row for row in session.screen.lines[1:]),
                           "File menu above the search panel")
            session.send(b"\x1b", 0.1)
            session.expect(lambda: not menus.menu_open(session) and "Find: needle" in session.screen.text,
                           "the first Escape reveals the retained search query")
            session.send(b"\x1b", 0.7)
            session.expect(lambda: "Find: " not in session.screen.text,
                           "two Escape presses close the menu and then search")
            assert document.read_text(encoding="utf-8") == "AB"
            session.finish()

        for name, prefix in (("csi", b"\x1b["), ("ss3", b"\x1bO"),
                             ("overlong-csi", b"\x1b[" + b"1" * 70)):
            document = self.fixture("control-cancels-" + name, "AB")
            with self.session("control-cancels-" + name, document) as session:
                session.send(b"X")
                session.save(document, "XAB", "ready input loop")
                session.send(b"Y")
                session.send(prefix, 1.0)
                session.save(document, "XYAB", "Ctrl+S cancels an incomplete terminal sequence and saves")
                session.send(prefix, 1.0)
                session.finish()

    def navigation(self):
        original = "Ae\u0301😀\nsecond\nlast"
        document = self.fixture("navigation", original)
        with self.session("navigation", document) as session:
            session.send(b"\x1b[1;5F")  # Ctrl+End
            assert status(session).startswith("Ln 3/3, Col 5/"), session.screen.text
            session.send(b"\x1b[1;5H")  # Ctrl+Home
            assert status(session).startswith("Ln 1/3, Col 1/"), session.screen.text
            session.send(b"\x1b[1;6FX")  # Ctrl+Shift+End
            session.save(document, "X", "saving replacement of the whole document")
            session.send(b"\x1a")
            session.save(document, original, "saving undo of the navigation edit")

            session.send(b"\x1b[1;5F\x1b[1;2HZ")  # End, Shift+Home
            session.save(document, "Ae\u0301😀\nsecond\nZ", "saving replacement of the last line")
            session.send(b"\x1a")
            session.save(document, original, "saving undo of the last-line replacement")
            session.send(b"\x1b[1;5H\x1b[1;2FY")  # Home, Shift+End
            session.save(document, "Y\nsecond\nlast", "saving replacement of the first line")
            session.send(b"\x1a")
            session.save(document, original, "saving undo of the first-line replacement")
            session.send(b"\x1b[1;5F\x1b[1;6HW")  # Ctrl+Shift+Home
            session.save(document, "W", "saving backward selection replacement")
            session.send(b"\x1a")
            session.save(document, original, "saving undo of the navigation edit")
            session.finish()

    def quit_confirmation(self):
        original = "base\n"
        document = self.fixture("quit-confirmation", original)
        with self.session("quit-confirmation", document) as session:
            session.send(b"draft ")
            recovery = session.home / ".config/tuink/recovery"
            session.expect(lambda: recovery_snapshot_present(recovery, "draft " + original), "autosaved draft")
            session.send(b"\x11")
            session.expect(lambda: "Unsaved (1)" in session.screen.text, "quit confirmation")
            session.expect(lambda: "Y/Ctrl+S=Save  N/Ctrl+Q=Discard  Esc=Cancel" in session.screen.text,
                           "the explicit quit shortcut hint")
            session.send(b"\x1b")
            session.expect(lambda: "Unsaved (1)" not in session.screen.text, "Esc cancels quitting")
            assert session.poll() is None, "Esc discarded the draft"
            assert document.read_text(encoding="utf-8") == original
            assert recovery_snapshot_present(recovery, "draft " + original)
            session.send(b"\x11")
            session.expect(lambda: "Unsaved (1)" in session.screen.text, "quit confirmation before saving")
            session.send(b"y")
            session.expect(lambda: session.poll() is not None, "Y saves before quitting", timeout=5)
            assert session.status == 0, session.screen.text
        assert document.read_text(encoding="utf-8") == "draft " + original
        assert not list(recovery.glob("*.meta.properties")), "saved quit left a recovery entry"
        document.write_text(original, encoding="utf-8")
        with self.session("quit-discard-shortcut", document) as session:
            session.send(b"unsaved ")
            session.send(b"\x11")
            session.expect(lambda: "Unsaved (1)" in session.screen.text, "first Ctrl+Q only asks")
            assert session.poll() is None
            session.send(b"\x11")
            session.expect(lambda: session.poll() is not None, "second Ctrl+Q discards and quits", timeout=5)
            assert session.status == 0, session.screen.text
        assert document.read_text(encoding="utf-8") == original

        for preview in (False, True):
            mode = "preview" if preview else "source"
            markdown = self.root / ("quit-discard-no-" + mode + ".md")
            markdown.write_text(original, encoding="utf-8")
            with self.session("quit-discard-no-" + mode, markdown) as session:
                session.send(b"unsaved ")
                if preview:
                    session.send(b"\x10")
                    session.expect(lambda: preview_selected(session.screen.text), "live Preview before quitting")
                session.send(b"\x11")
                session.expect(lambda: "Unsaved (1)" in session.screen.text, "quit confirmation before N")
                assert session.poll() is None
                session.send(b"n")
                session.expect(lambda: session.poll() is not None, "N discards and quits from " + mode, timeout=5)
                assert session.status == 0, session.screen.text
            assert markdown.read_text(encoding="utf-8") == original

    def gutter_idle(self):
        # A large fixture gives the gutter's coalescing window enough room
        # between observing one completed diff and delivering the next edit.
        original = "\n".join(f"LINE{i:05d}| unchanged" for i in range(20_000))
        document = self.fixture("gutter-idle", original)
        with self.session("gutter-idle", document, mono=True) as session:
            def document_row(text):
                return next((line for line in session.screen.lines if text in line), "")

            # Start outside the initial diff window, then observe the exact
            # frame that first paints a modification marker. A short drain
            # avoids adding the ordinary expect/send polling delay here.
            session.drain(0.4)
            session.send(b"X", 0)
            deadline = time.monotonic() + 3
            while not document_row("XLINE00000|").startswith("~") and time.monotonic() < deadline:
                session.drain(0.001)
            assert document_row("XLINE00000|").startswith("~"), session.screen.text

            session.send(b"\x1b[BY", 0)
            session.expect(lambda: bool(document_row("LYINE00001|")), "the second rapid edit")
            # No input follows this edit: deferred diff work must schedule
            # its own frame instead of waiting for another key or mouse event.
            session.expect(lambda: document_row("LYINE00001|").startswith("~"),
                           "the deferred gutter marker while idle")
            session.snapshot("idle-modification-marker")

            session.send(b"\x1a", 0)
            session.expect(lambda: bool(document_row("LINE00001|")), "undo of the second edit")
            session.expect(lambda: not document_row("LINE00001|").startswith("~"),
                           "the undone gutter marker clearing while idle")
            assert document_row("XLINE00000|").startswith("~"), session.screen.text
            session.snapshot("idle-undo-marker-cleared")
            session.save(document, "X" + original, "saving the remaining gutter edit")
            session.finish()
        assert document.read_text(encoding="utf-8") == "X" + original

    def paste(self):
        for name, original, inserted in (("open", "", "("), ("close", ")", ")")):
            document = self.fixture("paste-" + name, original)
            with self.session("paste-" + name, document) as session:
                session.send(b"\x1b[200~" + inserted.encode("utf-8") + b"\x1b[201~")
                session.send(b"\x13")
                session.expect(lambda: document.read_text(encoding="utf-8") == inserted + original,
                               "saving the bracketed paste")
                session.finish()
        document = self.fixture("paste-history", "")
        with self.session("paste-history", document) as session:
            session.send(b"a\x1b[200~PASTED\x1b[201~b")
            for expected in ("aPASTED", "a", ""):
                session.send(b"\x1a")
                session.save(document, expected, "saving each paste history undo")
            session.finish()

    def settings(self):
        document = self.fixture("settings", "abcdefghijklmnopqrstuvwxyz\nsecond line\n")
        original = document.read_bytes()
        home = self.root / "settings-home"
        path = home / ".config/tuink/tuink.properties"
        overrides = ("--read", "--no-mouse", "--theme=monochrome")
        with self.session("settings-cli-only", document, home=home, options=overrides) as session:
            assert "READ" in session.screen.text
            session.send(b"X")
            session.expect(lambda: "Reading mode: editing is disabled" in session.screen.text,
                           "read-only input acknowledgement before checking temporary preferences")
            assert "Reading mode: editing is disabled" in session.screen.text
            session.finish()
        assert not path.exists(), "temporary CLI options created saved preferences"

        def preferences():
            return dict(line.split("=", 1) for line in path.read_text().splitlines()
                        if line and not line.startswith("#"))

        with self.session("settings-unrelated", document, home=home, options=overrides) as session:
            activate_menu_item(session, b"\x1bOR", "Show Tab Bar", b"s")
            session.expect(lambda: "Tab bar hidden" in session.screen.text, "completed tab bar settings change")
            assert "Tab bar hidden" in session.screen.text, session.screen.text
            session.finish()
        saved = preferences()
        assert saved["ui.showTabBar"] == "false", saved
        assert saved["ui.readingMode"] == "false", saved
        assert saved["ui.mouseMode"] == "true", saved
        assert saved["ui.theme"] == "cyan", saved

        with self.session("settings-explicit", document, home=home, options=overrides) as session:
            # Two explicit changes return to the CLI value, which is now a preference.
            for acknowledgement in ("Reading mode disabled", "Reading mode enabled"):
                activate_menu_item(session, b"\x1bv", "Reading mode", b"r")
                session.expect(lambda: acknowledgement in session.screen.text, "completed explicit reading mode change")
            assert "Reading mode enabled" in session.screen.text, session.screen.text
            session.finish()
        saved = preferences()
        assert saved["ui.readingMode"] == "true", saved
        assert saved["ui.mouseMode"] == "true", saved
        assert saved["ui.theme"] == "cyan", saved
        unchanged = path.read_bytes()
        with self.session("settings-next-launch", document, home=home, options=()) as session:
            assert "READ" in session.screen.text, session.screen.text
            session.mouse(0, 2, 15)
            session.expect(lambda: "Col 1/" not in status(session), "pointer navigation with persisted mouse preference")
            assert "Col 1/" not in status(session), session.screen.text
            session.finish()
        assert path.read_bytes() == unchanged, "unchanged preferences were rewritten"
        assert document.read_bytes() == original

        # Dotfile managers commonly symlink the final settings file. Menu
        # changes must update the target while retaining that link.
        linked_home = self.root / "settings-linked-home"
        linked_path = linked_home / ".config/tuink/tuink.properties"
        linked_path.parent.mkdir(parents=True)
        dotfile = self.root / "dotfiles/tuink.properties"
        dotfile.parent.mkdir()
        dotfile.write_bytes(path.read_bytes())
        linked_path.symlink_to(os.path.relpath(dotfile, linked_path.parent))
        with self.session("settings-linked", document, home=linked_home, options=()) as session:
            activate_menu_item(session, b"\x1bOR", "Show Tab Bar", b"s")
            session.expect(lambda: "Tab bar shown" in session.screen.text, "changed linked settings")
            session.finish()
        assert linked_path.is_symlink(), "saving preferences replaced the dotfile symlink"
        saved_linked = dict(line.split("=", 1) for line in dotfile.read_text().splitlines()
                            if line and not line.startswith("#"))
        assert saved_linked["ui.showTabBar"] == "true", saved_linked
        assert saved_linked["ui.readingMode"] == "true", saved_linked
        assert document.read_bytes() == original

    def settings_conflict(self):
        document = self.fixture("settings-conflict", "original\n")
        original = document.read_bytes()
        home = self.root / "settings-conflict-home"
        path = home / ".config/tuink/tuink.properties"

        # Generate the current complete schema through an ordinary menu change.
        # This also verifies that saving unchanged-on-disk preferences still works.
        with self.session("settings-conflict-seed", document, home=home, options=()) as session:
            activate_menu_item(session, b"\x1bOR", "Wrap Lines", b"w")
            session.expect(lambda: "Wrap lines enabled" in session.screen.text, "changed initial preferences")
            session.finish()
        seeded = path.read_bytes()
        assert b"ui.wrapLines=true\n" in seeded, seeded
        assert b"ui.tabWidth=4\n" in seeded, seeded

        invalid_home = self.root / "settings-incompatible-home"
        invalid_path = invalid_home / ".config/tuink/tuink.properties"
        invalid_path.parent.mkdir(parents=True)
        incompatible = seeded.replace(b"format=2", b"format=1")
        invalid_path.write_bytes(incompatible)
        temporary = "Settings changes apply only to this session."
        with self.session("settings-incompatible", document, home=invalid_home, options=()) as session:
            session.expect(lambda: "Unsupported settings." in session.screen.text, "unsupported settings confirmation")
            session.send(b"n", 0.7)
            session.expect(lambda: temporary in session.screen.text, "visible settings-load failure")
            activate_menu_item(session, b"\x1bOR", "Wrap Lines", b"w")
            session.expect(lambda: temporary in session.screen.text and "Wrap lines enabled" not in session.screen.text,
                           "a preference change explains its temporary lifetime")
            session.snapshot("temporary-preferences")
            session.finish()
        assert invalid_path.read_bytes() == incompatible, "an incompatible profile was overwritten"
        not_a_document = self.root / "settings-not-a-document"
        # Directories intentionally open Explorer; a FIFO is an unsupported document type.
        os.mkfifo(not_a_document)
        try:
            with self.session("settings-incompatible-open-error", not_a_document,
                              home=invalid_home, options=()) as session:
                session.expect(lambda: "Open failed:" in session.screen.text,
                               "the initial file error has priority over the settings warning")
                session.finish()
        finally:
            not_a_document.unlink()
        assert invalid_path.read_bytes() == incompatible

        recovery_home = self.root / "settings-incompatible-recovery-home"
        recovery_profile = recovery_home / ".config/tuink/tuink.properties"
        recovery_profile.parent.mkdir(parents=True)
        recovery_profile.write_bytes(incompatible)
        meta, payload = format5_snapshot(recovery_home, document, original, "recovered draft\n")
        metadata_before, text_before = meta.read_bytes(), payload.read_bytes()
        with self.session("settings-incompatible-recovery", home=recovery_home, options=()) as session:
            session.expect(lambda: "Unsupported settings." in session.screen.text
                           and not recovery_prompt(session), "settings confirmation precedes recovery")
            session.send(b"n", 0.7)
            session.expect(lambda: recovery_prompt(session, 1)
                           and temporary in session.screen.text,
                           "the recovery prompt also shows the settings-load warning")
            session.send(b"\x1b", 0.7)
            session.expect(lambda: "Unsaved drafts:" not in session.screen.text, "recovery postponed")
            session.finish()
        assert recovery_profile.read_bytes() == incompatible
        assert meta.read_bytes() == metadata_before and payload.read_bytes() == text_before

        retained = invalid_path.with_name("tuink.properties.incompatible")
        invalid_path.rename(retained)  # Explicit user repair, not a production migration.
        with self.session("settings-repaired-save", document, home=invalid_home, options=()) as session:
            activate_menu_item(session, b"\x1bOR", "Wrap Lines", b"w")
            session.expect(lambda: "Wrap lines enabled" in session.screen.text, "preferences work after profile repair")
            session.finish()
        repaired = invalid_path.read_bytes()
        assert b"format=2\n" in repaired and b"ui.wrapLines=true\n" in repaired
        with self.session("settings-repaired-restart", document, home=invalid_home, options=()) as session:
            _, _, checked = menus.open_item(session, menus.VIEW, "Wrap Lines")
            assert checked, "saved preferences survive restart"
            menus.dismiss(session)
            session.finish()
        assert invalid_path.read_bytes() == repaired
        assert retained.read_bytes() == incompatible

        for route in ("regular", "symlink"):
            target = path
            session_home = home
            if route == "symlink":
                session_home = self.root / "settings-conflict-linked-home"
                target = session_home / ".config/tuink/tuink.properties"
                target.parent.mkdir(parents=True)
                dotfile = self.root / "settings-conflict-dotfiles/tuink.properties"
                dotfile.parent.mkdir()
                dotfile.write_bytes(seeded)
                target.symlink_to(os.path.relpath(dotfile, target.parent))
                link_contents = target.readlink()

            with self.session("settings-conflict-" + route, target, home=session_home, options=()) as session:
                baseline = target.read_bytes()
                assert baseline == seeded
                manual = baseline.replace(b"ui.tabWidth=4\n", b"ui.tabWidth=2\n", 1)
                assert manual != baseline, "manual edit did not change a semantic setting"
                manual += b"# manually edited in TUInk\n"
                session.send(b"\x01\x1b[200~" + manual + b"\x1b[201~")
                assert target.read_bytes() == baseline, "editing settings saved the document before Ctrl+S"

                activate_menu_item(session, b"\x1bOR", "Wrap Lines", b"w")
                session.expect(lambda: "Wrap lines disabled" in session.screen.text, "changed in-memory preferences")
                session.send(b"\x13")
                session.expect(lambda: "Saved " in session.screen.text, "saved document during settings conflict")
                assert target.read_bytes() == manual, "Ctrl+S did not preserve the manual settings edit: " + route
                assert document.read_bytes() == original
                if route == "symlink":
                    assert target.is_symlink() and target.readlink() == link_contents

                session.finish()
                assert target.read_bytes() == manual, "normal quit overwrote manually saved settings: " + route
                session.drain(0.1)
                transcript = session.log.decode("utf-8", errors="replace").lower()
                assert "settings file changed" in transcript, session.screen.text
                assert "preferences" in transcript and "not saved" in transcript, session.screen.text

            assert target.read_bytes() == manual, "normal quit overwrote manually saved settings: " + route
            if route == "symlink":
                assert target.is_symlink() and target.readlink() == link_contents
                assert dotfile.read_bytes() == manual
        assert document.read_bytes() == original

    def recovery(self):
        original = "original\n"
        document = self.fixture("recovery", original)
        home = self.root / "recovery-home"
        text = "unsaved 中e\u0301 "
        with self.session("recovery-crash", document, home=home) as session:
            session.send(text.encode("utf-8"))
            directory = home / ".config/tuink/recovery"
            session.expect(lambda: recovery_snapshot_present(directory, text + original),
                           "autosaved draft before crash", timeout=5)
            session.crash()
        assert document.read_text(encoding="utf-8") == original
        for name, key in (("escape", b"\x1b"), ("no", b"n"), ("default", b"\r")):
            with self.session("recovery-later-" + name, document, home=home) as session:
                session.expect(lambda: recovery_prompt(session), "recovery confirmation")
                session.send(key, 0.7)
                session.expect(lambda: "Unsaved drafts:" not in session.screen.text, "postponed recovery")
                assert session.poll() is None, "postponing recovery exited the editor"
                assert recovery_snapshot_present(directory, text + original), "postponing recovery lost the draft"
                assert document.read_text(encoding="utf-8") == original
                session.finish()
            assert recovery_snapshot_present(directory, text + original), "normal exit deleted a postponed draft"

        with self.session("recovery-quit-startup", document, home=home) as session:
            session.expect(lambda: recovery_prompt(session, 1)
                           and "N/Esc=Later  Ctrl+Q=Quit" in session.screen.text, "recovery Quit shortcut")
            session.send(b"\x11")
            session.expect(lambda: session.poll() is not None, "Ctrl+Q quits from startup recovery", timeout=5)
            assert session.status == 0, "recovery quit exited with an error"
        assert recovery_snapshot_present(directory, text + original), "quitting startup recovery deleted the draft"
        assert document.read_text(encoding="utf-8") == original, "quitting recovery changed the original file"

        with self.session("recovery-quit-file", document, home=home) as session:
            session.expect(lambda: recovery_prompt(session, 1), "draft survives recovery Quit and the next launch")
            session.send(b"n", 0.7)
            session.expect(lambda: "Unsaved drafts:" not in session.screen.text, "postponed recovery before reopening File")
            session.expect_document_focus("document admission completed before reopening recovery",timeout=12)
            menus.activate(session,b"\x1bOP","Recover drafts...")
            session.expect(lambda: recovery_prompt(session, 1), "postponed draft reopened from File",timeout=12)
            session.send(b"\x11")
            session.expect(lambda: session.poll() is not None, "Ctrl+Q quits from reopened recovery", timeout=5)
            assert session.status == 0, "reopened recovery quit exited with an error"
        assert recovery_snapshot_present(directory, text + original), "quitting reopened recovery deleted the draft"
        assert document.read_text(encoding="utf-8") == original, "quitting reopened recovery changed the original file"

        with self.session("recovery-later-owner", document, home=home) as owner:
            owner.expect(lambda: recovery_prompt(owner), "recovery confirmation")
            owner.send(b"\x1b", 0.7)
            owner.expect(lambda: "Unsaved drafts:" not in owner.screen.text, "postponed recovery")
            with self.session("recovery-restore", document, home=home) as session:
                session.expect(lambda: recovery_prompt(session), "recovery in a concurrent instance")
                session.send(b"y")
                session.send(b"\x13")
                session.expect(lambda: document.read_text(encoding="utf-8") == text + original,
                               "saving the restored draft")
                session.finish()
            owner.finish()
        assert not list((home / ".config/tuink/recovery").glob("*.meta.properties")), "normal saved exit left recovery entries"

        for suffix, key in (("lower", b"d"), ("upper", b"D")):
            deleted_document = self.fixture("recovery-delete-" + suffix, original)
            deleted_home = self.root / ("recovery-delete-" + suffix + "-home")
            deleted_directory = deleted_home / ".config/tuink/recovery"
            with self.session("recovery-delete-seed-" + suffix, deleted_document, home=deleted_home) as session:
                session.send(text.encode("utf-8"))
                session.expect(lambda: recovery_snapshot_present(deleted_directory, text + original),
                               "draft committed before testing Delete", timeout=5)
                session.crash()
            with self.session("recovery-delete-" + suffix, deleted_document, home=deleted_home) as session:
                session.expect(lambda: recovery_prompt(session, 1)
                               and "D=Delete" in session.screen.text, "visible Delete shortcut")
                session.send(key, 0.7)
                session.expect(lambda: "Unsaved drafts:" not in session.screen.text
                               and not list(deleted_directory.glob("*.meta.properties")), "Delete removes the offered recovery copy")
                assert session.poll() is None, "Delete exited the editor"
                assert deleted_document.read_text(encoding="utf-8") == original, "Delete changed the original file"
                session.send(b"\x13")
                assert deleted_document.read_text(encoding="utf-8") == original, "the shortcut leaked into the document"
                session.finish()
            assert not list(deleted_directory.glob("*.meta.properties"))
            assert deleted_document.read_text(encoding="utf-8") == original, "Delete or the following save changed the original file"

    def recovery_format5(self):
        original = b"\xef\xbb\xbforiginal\r\nlast"
        recovered = "draft 中e\u0301 original\nlast"
        document = self.root / "format5 #100% 中.txt"
        document.write_bytes(original)
        home = self.root / "format5-home"
        meta, payload = format5_snapshot(home, document, original, recovered)
        metadata_before, text_before = meta.read_bytes(), payload.read_bytes()
        with self.session("format5-later", home=home) as session:
            session.expect(lambda: recovery_prompt(session, 1), "release draft offered")
            session.send(b"\x1b", 0.7)
            session.expect(lambda: "Unsaved drafts:" not in session.screen.text, "release draft postponed")
            session.finish()
        assert meta.read_bytes() == metadata_before and payload.read_bytes() == text_before
        with self.session("format5-restore", home=home) as session:
            session.expect(lambda: recovery_prompt(session, 1), "release draft offered again")
            session.send(b"y")
            session.expect(lambda: "draft 中" in session.screen.text, "release draft restored")
            assert meta.read_bytes() == metadata_before and payload.read_bytes() == text_before
            assert document.read_bytes() == original
            session.send(b"X")
            session.expect(lambda: "format=8" in meta.read_text(encoding="ascii")
                           and recovery_snapshot_present(meta.parent, "X" + recovered),
                           "ordinary autosave upgrades the restored draft", timeout=5)
            session.send(b"\x13")
            expected = b"\xef\xbb\xbf" + ("X" + recovered).replace("\n", "\r\n").encode("utf-8")
            session.expect(lambda: document.read_bytes() == expected, "saved release draft preserves BOM and CRLF")
            session.finish()

        # The old display string cannot distinguish an invalid Unix byte from a
        # real U+FFFD filename. Recovery must never overwrite either neighbour.
        ambiguous = self.root / "format5-ambiguous-\ufffd.txt"
        raw = self.root / os.fsdecode(b"format5-ambiguous-\xff.txt")
        ambiguous.write_bytes(original)
        raw.write_bytes(original)
        detached_home = self.root / "format5-ambiguous-home"
        format5_snapshot(detached_home, ambiguous, original, recovered)
        copy = self.root / "format5-recovered-copy.txt"
        with self.session("format5-ambiguous", home=detached_home) as session:
            session.expect(lambda: recovery_prompt(session, 1), "ambiguous release draft offered")
            session.send(b"y")
            session.expect(lambda: "draft 中" in session.screen.text
                           and "Unsaved drafts:" not in session.screen.text
                           and "Recovering drafts:" not in session.screen.text,
                           "ambiguous release draft restored before saving")
            session.send(b"\x13")
            session.expect(lambda: "Save As:" in session.screen.text, "ambiguous draft requires a new filename")
            assert ambiguous.read_bytes() == original and raw.read_bytes() == original
            session.send(b"\x01\x1b[200~" + str(copy).encode("utf-8") + b"\x1b[201~\r")
            expected = b"\xef\xbb\xbf" + recovered.replace("\n", "\r\n").encode("utf-8")
            session.expect(lambda: copy.is_file() and copy.read_bytes() == expected, "safe recovered copy saved")
            session.finish()
        assert ambiguous.read_bytes() == original and raw.read_bytes() == original

    def recovery_memory(self):
        document = self.fixture("recovery-memory", "explicitly opened document")
        home = self.root / "recovery-memory-home"
        directory = home / ".config/tuink/recovery"
        with self.session("recovery-memory-seed", document, home=home) as session:
            session.send(b"draft ")
            session.expect(lambda: recovery_snapshot_present(directory, "draft explicitly opened document"),
                           "committed recovery seed", timeout=5)
            session.crash()
        meta = next(directory.glob("*.meta.properties"))
        template = meta.read_text(encoding="iso-8859-1")
        generation = re.search(r"(?m)^textGeneration=([0-9a-f]{32})$", template)[1]
        old_text = meta.with_name(meta.name.removesuffix(".meta.properties") + "." + generation + ".txt")
        for index in range(4):
            # Keep the actual writer's schema and coordinates. Each enlarged text
            # is valid UTF-8 with the same single logical line as the seed.
            identity = f"large-draft-{index}"
            (directory / (identity + ".meta.properties")).write_text(template, encoding="iso-8859-1")
            with (directory / (identity + "." + generation + ".txt")).open("wb") as output:
                block = b"a" * 8192
                for _ in range(1280):
                    output.write(block)
        meta.unlink()
        old_text.unlink()

        def fingerprints():
            result = {}
            for path in sorted(directory.iterdir()):
                if path.suffix == ".txt" or path.name.endswith(".meta.properties"):
                    with path.open("rb") as source:
                        digest = hashlib.sha256()
                        while block := source.read(64 * 1024):
                            digest.update(block)
                        result[path.name] = digest.hexdigest()
            return result

        before = fingerprints()
        for restore in (False, True):
            with self.session("recovery-memory-restore" if restore else "recovery-memory-later",
                              document, home=home, max_heap_mb=64) as session:
                session.expect(lambda: recovery_prompt(session, 4), "all large drafts offered")
                if restore:
                    session.send(b"y")
                    session.expect(lambda: "Could not restore 4" in session.screen.text, "bounded restore error")
                    assert recovery_prompt(session), session.screen.text
                session.send(b"\x1b", 0.7)
                session.expect(lambda: "Unsaved drafts:" not in session.screen.text, "postponed large drafts")
                assert "explicitly opened document" in session.screen.text, session.screen.text
                session.finish()
            assert fingerprints() == before, "failed or postponed recovery changed persisted drafts"
        assert document.read_text(encoding="utf-8") == "explicitly opened document"

    def linux_keys(self):
        original = "linux console input must preserve this document\n"
        document = self.fixture("linux-keys", original)
        with self.session("linux-keys", document, term="linux") as session:
            for suffix, menu_text in ((b"A", "Save As..."), (b"B", "Toggle Line Comment"),
                                      (b"C", "Line wrapping"), (b"D", "Previous tab"),
                                      (b"E", "Documents")):
                session.send(b"\x1b[[" + suffix)
                session.expect(lambda: menu_text in session.screen.text, "Linux function-key menu " + str(suffix))
                session.send(b"\x1b", 0.7)
            session.send(b"\x06")
            session.send(b"needle")
            expect_field_line(session, "Find: ", "complete Linux console query before focus traversal", contains="needle")
            before = field_line(session)
            caret = status(session)
            session.send(b"\x1b\t")  # kcbt from the Linux console's terminfo.
            session.send(b"\x1b[C")
            session.expect(lambda: status(session) != caret, "document caret after backwards Find traversal")
            assert field_line(session) == before, "Shift+Tab did not move focus out of the query field"
            assert status(session) != caret, "backwards traversal from Find must focus the document"
            session.send(b"\x1b", 0.7)
            session.send(b"\x13")
            session.finish()
        assert document.read_text(encoding="utf-8") == original, "function-key bytes leaked into document text"

    def enhanced_text(self):
        document = self.fixture("enhanced-text", "")
        expected = "A!Ж😀B?Ё𐐀"
        payload = b"".join(f"\x1b[{ord(ch)};2u".encode("ascii") for ch in expected[:4])
        payload += b"".join(f"\x1b[27;2;{ord(ch)}~".encode("ascii") for ch in expected[4:])
        with self.session("enhanced-text", document) as session:
            session.send(payload)
            session.expect(lambda: expected in session.screen.text, "Shift-only enhanced document input")
            session.save(document, expected)
            session.send(b"\x06")
            session.send(payload)
            session.expect(lambda: "Find: " + expected in session.screen.text,
                           "Shift-only enhanced text-field input")
            # Command modifiers must not insert the printable character.
            before = field_line(session)
            session.send(b"\x1b[1046;6u\x1b[27;10;128512~")
            assert field_line(session) == before, session.screen.text
            session.send(b"\x1b", 0.7)
            session.finish()
        assert document.read_text(encoding="utf-8") == expected

    def long_unicode_edit(self):
        document = self.root / "long-unicode.txt"
        with document.open("wb") as output:
            for _ in range(11 * 128):
                output.write(b"a" * 8192)
            output.write("Ā".encode("utf-8"))
        before = hashlib.sha256(document.read_bytes()).hexdigest()
        with self.session("long-unicode-edit", document) as session:
            session.send(b"\x1b[C")
            session.send(b"b")
            session.send(b"\x1b[C")
            session.expect(lambda: "Col 4/" in status(session), "navigation after a Unicode-line edit")
            session.send(b"\x06")
            session.send(b"?")
            session.send(b"\t\t\t")
            session.send(b" ")
            session.send(b"\x1b[B\r")
            session.expect(lambda: "[Wildcard ▼]" in session.screen.text, "wildcard search enabled")
            session.send(b"\x06")
            session.expect(lambda: "Col 5/" in status(session), "wildcard match in a long Unicode line")
            session.send(b"\x1b", 0.7)
            session.send(b"\x1a")
            session.finish()
        assert hashlib.sha256(document.read_bytes()).hexdigest() == before

    def save_as_workspace(self):
        document = self.fixture("save-as-workspace", "original")
        target = self.root / "separate-draft.txt"
        with self.session("save-as-workspace", document) as session:
            session.send(b"\x0e")
            session.send(b"source draft")
            session.send(b"\x0b")
            session.send(b"\x01")
            session.send(str(document).encode("utf-8"))
            session.send(b"\r")
            session.expect(lambda: "already open in tab 1" in session.screen.text, "open-document conflict")
            assert "Save As: " in session.screen.text, session.screen.text
            assert document.read_text(encoding="utf-8") == "original"
            session.send(b"\x01")
            session.send(str(target).encode("utf-8"))
            session.send(b"\r")
            session.expect_saved(target, "source draft", "saving the draft under a different name")
            session.send(b"\x1b[5;5~")
            session.save(document, "original", "saving the original tab")
            assert document.read_text(encoding="utf-8") == "original"
            session.finish()

    def settings_memory(self):
        document = self.fixture("settings-memory", "original")
        home = self.root / "settings-memory-home"
        settings = home / ".config/tuink/tuink.properties"

        def toggle_reading(session):
            activate_menu_item(session, b"\x1bv", "Reading mode", b"r")

        with self.session("settings-memory-seed", document, home=home) as session:
            toggle_reading(session)
            session.finish()
        original_settings = settings.read_bytes()
        huge_size = 2 ** 31
        with self.session("settings-memory-growth", document, home=home, max_heap_mb=64) as session:
            toggle_reading(session)
            with settings.open("r+b") as output:
                output.truncate(huge_size)
            session.finish()
            assert "menu preferences from this session were not saved" in session.log.decode("utf-8", "replace")
        assert settings.stat().st_size == huge_size

        with self.session("settings-memory-startup", document, home=home, max_heap_mb=64) as session:
            assert "Maximum size is 64 KiB" in session.log.decode("utf-8", "replace")
            toggle_reading(session)
            session.finish()
        assert settings.stat().st_size == huge_size
        with settings.open("rb") as source:
            assert source.read(len(original_settings)) == original_settings
        assert document.read_text(encoding="utf-8") == "original"

    def syntax_memory(self):
        # Preserve supported resident lines on small heaps and exercise a
        # refusal beyond the resident admission budget. A refused open must
        # preserve disk bytes and leave editing and Undo usable.
        for size_mb, heap_mb, rejected in ((1, 64, False), (3, 64, False),
                                           (10, 192, False), (5, 64, True)):
            name = f"syntax-memory-{size_mb}-{heap_mb}"
            document = self.root / f"{name}.csv"
            with document.open("wb") as output:
                for _ in range(size_mb * 128):
                    output.write(b"1," * 4096)
            before = hashlib.sha256(document.read_bytes()).hexdigest()
            with self.session(name, document, max_heap_mb=heap_mb) as session:
                if rejected:
                    session.expect(lambda: "Open failed: File too large" in session.screen.text,
                                   "the bounded single-line reader refuses an oversized working set")
                    session.send(b"x")
                    session.expect(lambda: "Col 2/1" in status(session), "the editor remains usable after refusal")
                    session.send(b"\x1a")
                    session.expect(lambda: "Col 1/0" in status(session), "Undo remains usable after refusal")
                    session.finish()
                    assert hashlib.sha256(document.read_bytes()).hexdigest() == before
                    continue
                session.expect(lambda: f"Col 1/{document.stat().st_size}" in status(session),
                               "the dense CSV line is accepted before editing")
                session.send(b"x")
                session.send(b"\x1a")
                session.send(b"\x1b[F")
                session.expect(lambda: f"Col {document.stat().st_size + 1}/" in status(session),
                               "end of a densely highlighted CSV line")
                session.resize(24, 120)
                activate_menu_item(session, b"\x1bOR", "Wrap Lines", b"w")
                session.expect(lambda: "Wrap lines enabled" in session.screen.text,
                               "wrapping a densely highlighted CSV line")
                session.send(b"\x1b[H")
                session.resize(30, 60)
                session.finish()
            assert hashlib.sha256(document.read_bytes()).hexdigest() == before

    def unix_path_recovery(self):
        case = self.root / "unix-path-picker"
        case.mkdir()
        document = case / os.fsdecode(b"z-legacy-\xff.txt")
        neighbour = case / "z-legacy-\ufffd.txt"
        home = self.root / "unix-path-home"
        recovery = home / ".config/tuink/recovery"
        document.write_bytes(b"original")
        with Session(case, self.java, self.classpath, home=home) as session:
            session.send(b"\x0f")
            session.expect(lambda: "z-legacy-" in session.screen.text, "raw Unix filename in picker")
            session.send(b"\x1b[F")
            session.send(b"\r")
            session.expect(lambda: "original" in session.screen.text, "opening raw Unix filename")
            session.send(b"first ")
            session.save(document, b"first original", "saving raw Unix filename")
            assert not neighbour.exists(), "save created a different filename"
            session.send(b"\x0b")
            session.expect(lambda: "%FF" in session.screen.text, "lossless Save As filename")
            session.send(b"\r")
            session.expect_saved(document, b"first original", "Save As keeps the original path")
            assert not neighbour.exists(), "Save As created a different filename"
            neighbour.write_bytes(b"first original")
            session.send(b"second ")
            session.expect(lambda: recovery_snapshot_present(recovery, "first second original"),
                           "recovery snapshot with raw Unix filename", timeout=5)
            session.crash()
        with self.session("unix-path-restore", home=home) as session:
            session.expect(lambda: recovery_prompt(session), "raw-path recovery offered")
            session.send(b"y")
            session.expect(lambda: "first second original" in session.screen.text, "raw-path draft restored")
            session.send(b"\x13")
            session.expect(lambda: document.read_bytes() == b"first second original",
                           "recovered save uses the original path")
            assert neighbour.read_bytes() == b"first original", "recovered save overwrote a different file"
            session.finish()

    def literal_indentation(self):
        for name, original, expected in (
            ("payload.py", 'payload = """\nif ready:\ndone\n"""\n',
             'payload = """\nif ready:\n\ndone\n"""\n'),
            ("Main.java", "/*\n    prose {\n*/\n", "/*\n    prose {\n    \n*/\n"),
            ("values.yaml", "description: |\n  - literal text\n  next line",
             "description: |\n  - literal text\n  \n  next line"),
            ("folded.yml", "description: >\n  - literal text\n  next line",
             "description: >\n  - literal text\n  \n  next line"),
            ("quoted.yaml", 'description: "\n  - literal text\n  next line"',
             'description: "\n  - literal text\n  \n  next line"'),
        ):
            document = self.root / name
            document.write_text(original, encoding="utf-8")
            with self.session("literal-indentation-" + name, document) as session:
                session.send(b"\x1b[B\x1b[F\r")
                session.save(document, expected,
                             "newline copies whitespace without syntax or list continuation inside a literal")
                session.send(b"\x1a")
                session.save(document, original, "undo restores the original multiline content")
                session.finish()

    def field_memory(self):
        original = "a" * (2 * 1024 * 1024)
        document = self.fixture("field-memory", original)
        with self.session("field-memory", document, max_heap_mb=128) as session:
            for key in (b"\x01", b"\x03", b"\x06", b"\x16"):
                session.send(key)  # Copy the document, then paste into Find.
            expect_field_line(session, "Find: ", "large clipboard in Find", contains="aaaaaaaa")
            for key in (b"\x1b[H", b"\x1b[F"):
                session.send(key)
                assert "aaaaaaaa" in field_line(session)[1], session.screen.text
            session.send(b"\x01\x7f")
            row, _ = expect_field_line(session, "Replace:", "replacement field before clipboard paste")
            session.mouse(0, row, 10)
            session.mouse(0, row, 10, True)
            session.send(b"\x16")
            expect_field_line(session, "Replace:", "large clipboard in Replace", contains="aaaaaaaa")
            session.send(b"\x01\x7f\x1b", 0.7)
            session.send(b"\x0b\x01\x16")  # The same clipboard can enter Save As.
            expect_field_line(session, "Save As: ", "large clipboard in Save As", contains="aaaaaaaa")
            session.send(b"\x1b", 0.7)
            session.send(b"\x13")
            session.expect(lambda: "Saved " in session.screen.text, "saving after large field pastes")
            session.finish()
        assert document.read_text(encoding="utf-8") == original

    def document_caption(self):
        directory = self.root / ("long-project-" + "p" * 70) / ("nested-" + "n" * 40)
        directory.mkdir(parents=True)
        document = directory / ("very-long-document-" + "b" * 100 + ".txt")
        document.write_text("original", encoding="utf-8")
        with self.session("document-caption", document) as session:
            assert ".txt" in session.screen.lines[0], session.screen.text
            assert "*" not in session.screen.lines[0], session.screen.text
            session.send(b"draft ")
            for columns in (80, 60, 120):
                session.resize(24, columns)
                assert ".txt" in session.screen.lines[1], session.screen.text
                assert session.screen.lines[1].startswith("/"), session.screen.text
                if columns >= 80:
                    assert ".txt" in session.screen.lines[0], session.screen.text
                assert "*" in session.screen.lines[0], session.screen.text
            session.send(b"\x0e")
            session.send(b"\x1b[5;5~")
            session.expect(lambda: "Tab 1/2" in session.screen.text, "return to the dirty document")
            for columns in (80, 60, 120):
                session.resize(24, columns)
                assert ".txt" in session.screen.lines[1], session.screen.text
                assert "*" in session.screen.lines[1], session.screen.text
                assert ".txt" in session.screen.lines[2], session.screen.text
            session.send(b"\x13")
            session.expect(lambda: "*" not in session.screen.lines[0] + session.screen.lines[1],
                           "saving clears both document status markers")
            close_column = session.screen.lines[1].index(" x]") + 1
            session.mouse(0, 1, close_column)
            session.mouse(0, 1, close_column, True)
            session.expect(lambda: "--no name--" in session.screen.lines[0]
                           and "Tab " not in session.screen.lines[-1]
                           and status(session) == "Ln 1/1, Col 1/0",
                           "closing the shortened document tab")
            session.finish()
        assert document.read_text(encoding="utf-8") == "draft original"

    def save_name_suggestion(self):
        case = self.root / "save-name-suggestion"
        case.mkdir()
        reserved = case / "untitled.txt"
        existing = case / "untitled-1.txt"
        dangling = case / "untitled-2.txt"
        suggested = case / "untitled-3.txt"
        existing.write_text("existing", encoding="utf-8")
        dangling.symlink_to("missing-target")
        with Session(case, self.java, self.classpath, document=reserved) as session:
            session.send(b"\x0e")
            session.send(b"new draft")
            session.send(b"\x13")
            session.expect(lambda: "untitled-3.txt" in session.screen.text,
                           "suggestion skips a tab reservation, a file and a dangling symlink")
            session.send(b"\r")
            session.expect(lambda: suggested.is_file() and suggested.read_text(encoding="utf-8") == "new draft",
                           "accepting the automatically suggested filename")
            assert not reserved.exists(), "saving consumed another tab's reserved filename"
            assert existing.read_text(encoding="utf-8") == "existing"
            assert dangling.is_symlink()
            session.finish()

    def clipboard_memory(self):
        with self.session("clipboard-memory", max_heap_mb=64, timeout=180) as session:
            session.send(b"seed\x01\x03\x01")
            for _ in range(30):
                session.send(b"\x1b[200~" + b"a" * 1_048_575 + b"\n\x1b[201~", wait=0.12)
            session.send(b"\x01")
            before = status(session)
            for command in (b"\x03", b"\x18"):
                session.send(command)
                session.expect(lambda: "Not enough memory to copy this text; clipboard unchanged" in session.screen.text,
                               "clipboard admission error without leaving the editor")
                assert status(session) == before, session.screen.text
            session.snapshot("clipboard-refused")
            session.send(b"\x0e\x16")
            session.expect(lambda: status(session) == "Ln 1/1, Col 5/4"
                           and any(re.search(r"\b1 seed\s*$", line) for line in session.screen.lines),
                           "the previous clipboard is still usable after refused Copy and Cut")
            session.send(b"\x11")
            session.expect(lambda: "Unsaved (2)" in session.screen.text, "both drafts remain dirty")
            row = next(index for index, text in enumerate(session.screen.lines) if "[Discard" in text)
            column = session.screen.lines[row].index("[Discard") + 2
            session.mouse(0, row, column)
            session.expect(lambda: session.poll() is not None, "explicit discard and normal quit", timeout=5)
            assert session.status == 0

    def cpp_raw_indentation(self):
        for prefix in ("R", "u8R"):
            document = self.root / (prefix + ".cpp")
            document.write_text('auto text = ' + prefix + '\"tag(\n{\n)tag\";\n', encoding="utf-8")
            with self.session("cpp-raw-" + prefix, document) as session:
                session.send(b"\x1b[B\x1b[F\r\x13")
                expected = 'auto text = ' + prefix + '\"tag(\n{\n\n)tag\";\n'
                session.expect(lambda: document.read_text(encoding="utf-8") == expected,
                               "Enter inside a C++ raw string preserves its literal content")
                session.finish()

    def paste_memory(self):
        original = "saved original"
        draft = "UNSAVED IMPORTANT TEXT"
        document = self.fixture("paste-memory", original)
        with self.session("paste-memory", document, max_heap_mb=32) as session:
            # A literal paste is one undo step, independent of typing coalescing.
            session.send(b"\x01\x1b[200~" + draft.encode("ascii") + b"\x1b[201~\x01")
            session.send(b"\x1b[200~" + b"x\n" * 524288 + b"\x1b[201~")
            session.expect(lambda: "Replacement result is too large" in session.screen.text,
                           "rejecting an oversized paste without leaving the editor")
            session.save(document, draft, "the selected draft survives the rejected paste")
            session.send(b"\x1a")
            session.save(document, original, "undo history survives the rejected paste")
            session.finish()

    def recovery_lock_cleanup(self):
        home = self.root / "lock-home"
        directory = home / ".config/tuink/recovery"
        directory.mkdir(parents=True)
        for index in range(2):
            with self.session("lock-clean-" + str(index), home=home) as session:
                session.finish()
            assert not [path for path in directory.glob("*.lock") if path.name != ".namespace.lock"], list(directory.iterdir())
        document = self.fixture("lock-dirty", "original")
        with self.session("lock-dirty", document, home=home) as session:
            session.send(b"draft ")
            session.expect(lambda: recovery_snapshot_present(directory, "draft original"),
                           "an actual background snapshot is committed", timeout=5)
            session.save(document, "draft original", "saving the draft")
            session.finish()
        assert not [path for path in directory.glob("*.lock") if path.name != ".namespace.lock"], list(directory.iterdir())

    def xdg_profile(self):
        home = self.root / "xdg-home"
        config = self.root / "separate config"
        document = self.fixture("xdg-profile", "original")
        recovery = config / "tuink/recovery"
        with self.session("xdg-profile", document, home=home, config_home=config) as session:
            session.send(b"draft ")
            session.expect(lambda: recovery_snapshot_present(recovery, "draft original"),
                           "recovery uses the selected XDG profile", timeout=5)
            session.save(document, "draft original", "saving the draft")
            activate_menu_item(session, b"\x1bOR", "Show Tab Bar", b"s")
            session.finish()
        assert (config / "tuink/tuink.properties").is_file()
        assert not (home / ".config").exists(), "the default profile was touched"

    def replacement_memory(self):
        original = "a" * 500_000
        document = self.fixture("replacement-memory", original)
        with self.session("replacement-memory", document, max_heap_mb=64) as session:
            session.send(b"\x06a")
            row, _ = expect_field_line(session, "Replace:", "replacement field before expanding paste")
            session.mouse(0, row, 10)
            session.mouse(0, row, 10, True)
            session.send(b"\x1b[200~" + b"b" * 64 + b"\x1b[201~")
            row, _ = expect_field_line(session, "Replace:", "expanding replacement text", contains="bbbbbbbb")
            session.expect(lambda: "Replace all" in session.screen.lines[row], "Replace all action after paste")
            column = session.screen.lines[row].index("Replace all") + 2
            session.mouse(0, row, column)
            session.mouse(0, row, column, True)
            session.expect(lambda: "Replacement result is too large" in session.screen.text,
                           "bounded rejection of an expanding replacement")
            session.snapshot("replacement-rejected")
            session.send(b"\x1b", 0.7)
            session.send(b"\x1a")
            session.save(document, original, "saving after a rejected replacement")
            session.send(b"z\x1a")
            session.save(document, original)
            session.finish()
        assert document.read_text(encoding="utf-8") == original


    def palette_layouts(self):
        from palette_layouts import palette_layouts
        palette_layouts(self)

    def palette_scrollbars(self):
        from git_palette_controls import palette_scrollbars
        palette_scrollbars(self)

    def history_views(self):
        from git_palette_controls import history_views
        history_views(self)

    def session_history(self):
        from session_history import session_history
        session_history(self)

    def git_workspace(self):
        from git_workspace import git_workspace
        git_workspace(self)

    def git_menu(self):
        # A directory under the diagnostic output root could belong to TUInk's
        # enclosing repository even before it has its own .git directory.
        with tempfile.TemporaryDirectory(prefix="tuink-git-menu-project-") as directory:
            repository = Path(directory) / "project"
            repository.mkdir()
            self._git_menu(repository)

    def git_actions(self):
        from git_actions import git_actions
        git_actions(self)

    def git_batch(self):
        from git_batch import git_batch
        git_batch(self)

    def git_versions(self):
        from git_fragments import git_versions
        git_versions(self)

    def git_rewrite(self):
        from git_rewrite import git_rewrite
        git_rewrite(self)

    def git_interactive_rebase(self):
        from git_rewrite import git_interactive_rebase
        git_interactive_rebase(self)

    def git_replay_resume(self):
        from git_rewrite import git_replay_resume
        git_replay_resume(self)

    def git_rebase_pull(self):
        from git_rewrite import git_rebase_pull
        git_rebase_pull(self)

    def git_submodules(self):
        from git_advanced_tools import git_submodules
        git_submodules(self)

    def git_lfs(self):
        from git_advanced_tools import git_lfs
        git_lfs(self)

    def git_signing(self):
        from git_advanced_tools import git_signing
        git_signing(self)

    def git_rebase_merges(self):
        from git_advanced_tools import git_rebase_merges
        git_rebase_merges(self)

    def git_bisect_run(self):
        from git_advanced_tools import git_bisect_run
        git_bisect_run(self)

    def git_changed_text(self):
        from git_advanced_tools import git_changed_text
        git_changed_text(self)

    def git_worktrees(self):
        from git_local_tools import git_worktrees
        git_worktrees(self)

    def git_patches(self):
        from git_local_tools import git_patches
        git_patches(self)

    def git_commit_series(self):
        from git_local_tools import git_commit_series
        git_commit_series(self)

    def git_ignore(self):
        from git_local_tools import git_ignore
        git_ignore(self)

    def git_bisect(self):
        from git_local_tools import git_bisect
        git_bisect(self)

    def git_reset(self):
        from git_recovery import git_reset
        git_reset(self)

    def git_reflog(self):
        from git_recovery import git_reflog
        git_reflog(self)

    def git_push_lease(self):
        from git_recovery import git_push_lease
        git_push_lease(self)

    def git_milestone_m5(self):
        from git_recovery import git_milestone_m5
        git_milestone_m5(self)

    def git_stash(self):
        from git_stash import git_stash
        git_stash(self)

    def git_stash_branch(self):
        from git_stash import git_stash_branch
        git_stash_branch(self)

    def git_milestone_m4(self):
        from git_stash import git_milestone_m4
        git_milestone_m4(self)

    def git_merge(self):
        from git_merge import git_merge
        git_merge(self)

    def git_merge_external(self):
        from git_merge import git_merge_external
        git_merge_external(self)

    def git_network(self):
        from git_network import git_network
        git_network(self)

    def git_network_auth(self):
        from git_network import git_network_auth
        git_network_auth(self)

    def git_network_ssh(self):
        from git_network import git_network_ssh
        git_network_ssh(self)

    def git_history_actions(self):
        from git_history_actions import git_history_actions
        git_history_actions(self)

    def git_milestone_m2(self):
        from git_history_actions import git_milestone_m2
        git_milestone_m2(self)

    def git_fragments(self):
        from git_fragments import git_fragments
        git_fragments(self)

    def git_refs(self):
        from git_refs import git_refs
        git_refs(self)

    def git_switch(self):
        from git_refs import git_switch
        git_switch(self)

    def git_workflow_compact(self):
        from git_workflow_compact import git_workflow_compact
        git_workflow_compact(self)

    def git_workflow(self):
        from git_workflow import git_workflow
        git_workflow(self)

    def git_stage(self):
        from git_stage import git_stage
        git_stage(self)

    def git_foundation(self):
        from git_foundation import git_foundation
        git_foundation(self)

    def git_operation(self):
        from git_operation import git_operation
        git_operation(self)

    def _git_menu(self, repository):
        home = self.root / "git-menu-home"
        home.mkdir()
        environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        environment.update(HOME=str(home), XDG_CONFIG_HOME=str(home / ".config"),
                           GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(home / "no-config"))

        def git(*args):
            return subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                                   "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(home / "no-hooks"), *args],
                                  cwd=repository, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                  check=True, timeout=15).stdout

        document = repository / "document.txt"
        saved = "GIT_MENU_SOURCE\n"
        document.write_text(saved, encoding="utf-8")
        with self.session("git-menu", repository, timeout=100) as session:
            session.resize(64, 120)
            session.send(b"\x05\x1b[C\r")
            session.expect(lambda: "GIT_MENU_SOURCE" in session.screen.text, "Source in an ordinary folder")
            session.expect_document_focus("Source in an ordinary folder retains text focus")
            session.send(b"\x1b[19~")
            session.expect(lambda: "Refresh" not in session.screen.text, "F8 cannot open Git outside a repository")
            session.expect_document_focus("Disabled Git shortcut preserves Source focus")
            git("init", "-b", "main"); git("add", "."); git("commit", "-m", "initial")
            index = (repository / ".git/index").read_bytes()
            head = git("rev-parse", "HEAD")
            session.send(b"\x1br")
            session.expect(lambda: "Branch: main" in session.screen.text and "Working tree clean" in session.screen.text,
                           "explicit refresh discovers the new repository")
            session.send(b"\x1b[19~")
            session.expect(lambda: "Branches" in session.screen.text and "History" in session.screen.text
                           and "Refresh" in session.screen.text, "dedicated Git menu while status owns focus")
            session.snapshot("git-menu-status-overlay")
            session.send(b"b")
            session.expect(lambda: "Topological ▼" in session.screen.text and "main ★" in session.screen.text, "Git menu opens the repository tree")
            session.send(b"\x06main")
            session.expect(lambda: "Find:main" in session.screen.text.replace(" ", ""), "focused repository search")
            session.send(b"\x1b[19~")
            session.expect(lambda: "Branches" in session.screen.text and "Refresh" in session.screen.text,
                           "Git menu safely borrows the branch filter's focus")
            session.send(b"\x1b[27u")
            session.expect(lambda: "Find:main" in session.screen.text.replace(" ", "") and "Open repository in Files" not in session.screen.text,
                           "closing Git menu preserves the branch query")
            session.send(b"\x0f")
            session.expect(lambda: "Open File" in session.screen.text, "file picker over focused Git branches")
            session.snapshot("git-menu-file-dialog")
            session.send(b"\x1b[27u\x1bk")
            session.expect(lambda: "Topological ▼" in session.screen.text
                           and "Find:main" in session.screen.text.replace(" ", ""), "repository search survives the file picker")
            session.send(b"\x1b[18~")
            session.expect(lambda: "Close folder" in session.screen.text, "Explorer menu before closing the root")
            row = next(row for row, text in enumerate(session.screen.lines) if "Close folder" in text)
            column = session.screen.lines[row].index("Close folder") + 1
            session.mouse(0, row, column); session.mouse(0, row, column, release=True)
            session.send(b"\x1b[19~")
            session.expect(lambda: "Refresh" in session.screen.text and "Branches" in session.screen.text,
                           "the saved document keeps Git available after closing the folder")
            session.send(b"\x1b[27u")
            assert document.read_text(encoding="utf-8") == saved
            assert (repository / ".git/index").read_bytes() == index and git("rev-parse", "HEAD") == head
            session.finish()

    def git_tree(self):
        repository = self.root / "git-tree-project"
        repository.mkdir()
        git_home = self.root / "git-tree-home"
        git_home.mkdir()
        environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        environment.update(HOME=str(git_home), XDG_CONFIG_HOME=str(git_home / ".config"),
                           GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(git_home / "no-config"))

        def git(*args, check=True):
            return subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                                   "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(git_home / "no-hooks"), *args],
                                  cwd=repository, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                  check=check, timeout=15)

        document = repository / "a-clean.txt"
        saved = "CLEAN_VALUE\n"
        document.write_text(saved, encoding="utf-8")
        (repository / "both.txt").write_text("BASE_VALUE\n", encoding="utf-8")
        (repository / "conflict.txt").write_text("base\n", encoding="utf-8")
        (repository / "deleted").mkdir(); (repository / "deleted/file.txt").write_text("gone\n", encoding="utf-8")
        (repository / "from").mkdir(); (repository / "from/original.txt").write_text("rename\n", encoding="utf-8")
        git("init", "-b", "main"); git("add", "."); git("commit", "-m", "base")
        git("checkout", "-b", "topic"); (repository / "conflict.txt").write_text("topic\n", encoding="utf-8"); git("commit", "-am", "topic")
        git("checkout", "main"); (repository / "conflict.txt").write_text("main\n", encoding="utf-8"); git("commit", "-am", "main")
        assert git("merge", "topic", check=False).returncode == 1
        (repository / "both.txt").write_text("INDEX_VALUE\n", encoding="utf-8"); git("add", "both.txt")
        (repository / "both.txt").write_text("DISK_VALUE\n", encoding="utf-8")
        (repository / "to").mkdir(); git("mv", "from/original.txt", "to/renamed.txt")
        (repository / "deleted/file.txt").unlink(); (repository / "u-new.txt").write_text("new\n", encoding="utf-8")
        index = (repository / ".git/index").read_bytes(); head = git("rev-parse", "HEAD").stdout
        buffer = "draft " + saved
        with self.session("git-tree", repository, timeout=90) as session:
            session.resize(40, 120)
            session.send(b"\x05")
            session.expect(lambda: any(text.startswith("▼ Files") for text in session.screen.lines), "Files palette focus rendered")
            row = next(i for i, text in enumerate(session.screen.lines) if text.startswith("▼ Files"))
            dots = session.screen.lines[row].index("⋮")
            session.mouse(0, row, dots); session.mouse(0, row, dots, release=True)
            session.expect(lambda: "Maximize" in session.screen.text, "Files operations menu")
            row = next(i for i, text in enumerate(session.screen.lines) if "Maximize" in text)
            column = session.screen.lines[row].index("Maximize") + 2
            session.mouse(0, row, column); session.mouse(0, row, column, release=True)
            session.expect(lambda: any("a-clean.txt" in row[:30] for row in session.screen.lines[2:]), "the clean file in Files")
            row = next(i for i, text in enumerate(session.screen.lines[2:], 2) if "a-clean.txt" in text[:30])
            col = session.screen.lines[row].index("a-clean.txt") + 1
            session.mouse(0, row, col); session.mouse(0, row, col, release=True); session.send(b"\r")
            session.expect(lambda: "CLEAN_VALUE" in session.screen.text, "clean Source before Git tree marks")
            session.expect_document_focus("clean Source owns text navigation")
            session.send(b"\x01\x1b[200~" + buffer.encode() + b"\x1b[201~\x1bg")
            session.expect(lambda: "Conflicts (1)" in session.screen.text and "Staged (" in session.screen.text, "saved status with separate dirty Source")
            session.send(b"\x05")
            session.expect(lambda: any(text.startswith("▼ Files") for text in session.screen.lines), "return to Files palette rendered")
            files_row = next(i for i, row in enumerate(session.screen.lines) if row.startswith("▼ Files"))
            dots = session.screen.lines[files_row].index("⋮")
            session.mouse(0, files_row, dots); session.mouse(0, files_row, dots, release=True)
            session.expect(lambda: "Maximize" in session.screen.text, "Files palette controls")
            row = next(i for i, text in enumerate(session.screen.lines) if "Maximize" in text)
            col = session.screen.lines[row].index("Maximize")
            session.mouse(0, row, col); session.mouse(0, row, col, release=True)
            session.expect(lambda: "Files [full]" in session.screen.text and "[MM] both.txt" in session.screen.text
                           and "[!!] conflict.txt" in session.screen.text and "[D] deleted/" in session.screen.text
                           and "[R] from/" in session.screen.text and "[??] u-new.txt" in session.screen.text,
                           "two saved columns, conflict and deleted/renamed ancestors")
            assert "[.M] a-clean.txt" not in session.screen.text
            session.snapshot("git-tree-badges")
            row = next(i for i, text in enumerate(session.screen.lines) if "[MM] both.txt" in text)
            col = session.screen.lines[row].index("[MM]") + 1
            session.mouse(0, row, col); session.mouse(0, row, col, release=True)
            session.expect(lambda: "index: modified" in session.screen.lines[-1] and "disk: modified" in session.screen.lines[-1], "selected row status explains both columns")
            session.send(b"\r")
            session.expect(lambda: "DISK_VALUE" in session.screen.text, "badge activation retains the original file path")
            session.expect_document_focus("badge activation focuses Source")
            session.send(b"\x17\x05")
            assert (repository / ".git/index").read_bytes() == index
            assert document.read_text(encoding="utf-8") == saved
            assert git("rev-parse", "HEAD").stdout == head
            git("add", "both.txt"); index = (repository / ".git/index").read_bytes()
            session.send(b"\x1br")
            session.expect(lambda: "[M.] both.txt" in session.screen.text and "disk: unchanged" in session.screen.lines[-1], "Refresh preserves selection and updates the index/disk pair")
            session.send(b"\x1b", 0.7)
            session.save(document, buffer, "the exact dirty Source survives tree decoration input")
            session.expect(lambda: "[.M] a-clean.txt" in session.screen.text, "Save refreshes the saved-disk mark")
            session.send(b"\x1a")
            session.expect(lambda: "*" in session.screen.lines[0], "Source Undo remains available")
            assert document.read_text(encoding="utf-8") == buffer
            assert "[.M] a-clean.txt" in session.screen.text
            session.send(b"\x19")
            session.expect(lambda: "*" not in session.screen.lines[0], "Redo returns to the saved buffer")
            assert (repository / ".git/index").read_bytes() == index
            assert git("rev-parse", "HEAD").stdout == head
            session.snapshot("git-tree-after-save")
            session.send(b"\x1b[18~")
            session.expect(lambda: "Close folder" in session.screen.text, "Explorer close-folder command")
            row = next(i for i, text in enumerate(session.screen.lines) if "Close folder" in text)
            col = session.screen.lines[row].index("Close folder") + 1
            session.mouse(0, row, col); session.mouse(0, row, col, release=True)
            session.expect(lambda: "[M.] both.txt" not in session.screen.text and "[.M] a-clean.txt" not in session.screen.text,
                           "closing the root revokes its decoration snapshot")
            session.finish()

    def git_history(self):
        repository = self.root / "git-history-project"
        repository.mkdir()
        git_home = self.root / "git-history-home"
        git_home.mkdir()
        environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        environment.update(HOME=str(git_home), XDG_CONFIG_HOME=str(git_home / ".config"),
                           GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(git_home / "no-config"))

        def git(*args):
            return subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                                   "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(git_home / "no-hooks"), *args],
                                  cwd=repository, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                  check=True, timeout=15).stdout.decode().strip()

        document = repository / "file.txt"
        document.write_text("one\nold\nend\n", encoding="utf-8")
        git("init", "-b", "main"); git("add", "."); git("commit", "-m", "base subject")
        base = git("rev-parse", "HEAD")
        saved = "one\ncommitted\nend\n"
        document.write_text(saved, encoding="utf-8"); git("add", "."); git("commit", "-m", "changed subject")
        changed = git("rev-parse", "HEAD"); parent = changed; tree = git("rev-parse", "HEAD^{tree}")
        for number in range(102):
            parent = git("commit-tree", tree, "-p", parent, "-m", "page commit " + str(number))
        git("update-ref", "refs/heads/main", parent); git("branch", "topic", changed)
        index = (repository / ".git/index").read_bytes()
        buffer = "unsaved prefix\n" + saved
        with self.session("git-history", repository, timeout=100) as session:
            session.resize(64, 120)
            session.send(b"\x05\x1b[C\r")
            session.expect(lambda: "committed" in session.screen.text, "Source before history")
            session.expect_document_focus("Source before history owns text navigation")
            session.send(b"\x01\x1b[200~" + buffer.encode() + b"\x1b[201~")
            session.send(b"\x1bl")
            maximize_palette(session, "Git Branches & Tags")
            session.expect(lambda: has_order_control(session.screen.text, "Topological")
                           and any("●" in row[:30] and "page commit" in row[:30] for row in session.screen.lines),
                           "current history in the narrow palette")
            session.send(b"\x1b[C\r")
            session.expect(lambda: "Commit: " + parent in session.screen.text, "commit files outside the palette")
            session.send(b"\x1b[27u")
            session.expect(lambda: "History: main" in session.screen.text and "Loaded commits: 100" in session.screen.text,
                           "first bounded history page")
            session.snapshot("history-first-page")
            session.send(b"\x1b[1;5F")
            session.expect(lambda: "[Load more commits]" in session.screen.text, "Ctrl+End selects the next page action")
            session.send(b"\r")
            session.expect(lambda: "changed subject" in session.screen.text and "[More]" not in session.screen.text, "second history page")
            session.send(b"\x1b[1;5H")
            session.expect(lambda: "Loaded commits: 104" in session.screen.text, "all locally available commits loaded once")
            session.send(b"\x06changed subject\r\x1b[27u", 0.7)
            session.send(b"\r")
            session.expect(lambda: "Commit: " + changed in session.screen.text and "M file.txt" in session.screen.text,
                           "selected commit's files in the document area")
            session.snapshot("commit-files")
            session.send(b"\r")
            session.expect(lambda: "▾ M file.txt" in session.screen.text and "+ committed" in session.screen.text,
                           "commit file expands its Diff in the same tab")
            session.send(b"v")
            session.expect(lambda: "Historical file · read only" in session.screen.text and "Commit: " + changed in session.screen.text
                           and "Path: file.txt" in session.screen.text, "a distinct historical file tab")
            session.send(b"\x1aQQQ\x1b[200~IGNORED\x1b[201~")
            assert "IGNORED" not in session.screen.text
            session.send(b"\x06committed\r\x1b", 0.7)
            session.resize(24, 80); session.resize(40, 120)
            session.snapshot("historical-file")
            assert document.read_text(encoding="utf-8") == saved
            assert (repository / ".git/index").read_bytes() == index
            assert git("rev-parse", "HEAD") == parent
            session.send(b"\x17\x1b[27u\x1b[27u", 0.7)
            session.expect(lambda: "History: main" in session.screen.text,
                           "Back retains the loaded history and selected commit")
            git("update-ref", "refs/heads/main", changed)
            session.send(b"\r")
            session.expect(lambda: "HEAD changed" in session.screen.text, "a moved HEAD refuses stale history actions")
            session.send(b"\x1br")
            session.expect(lambda: "Loaded commits: 2" in session.screen.text and "page commit" not in session.screen.text, "Refresh pins the new history tip")
            session.send(b"\r")
            session.expect(lambda: "Commit: " + changed in session.screen.text and "M file.txt" in session.screen.text,
                           "files of the refreshed commit")
            session.send(b"b")
            session.expect(lambda: "Historical file · read only" in session.screen.text and "Commit: " + base in session.screen.text,
                           "Before opens the parent's file revision")
            session.send(b"\x17\x17")
            session.expect(lambda: "unsaved prefix" in session.screen.text and "*" in session.screen.lines[0], "Source and its unsaved text survive history")
            session.save(document, buffer, "the exact dirty Source survives all history views")
            session.send(b"\x1bk")
            session.expect(lambda: has_order_control(session.screen.text, "Topological") and "topic" in session.screen.text, "branches before selected history")
            session.send(b"topic\x1bl")
            session.expect(lambda: any("changed subject" in row[:30] for row in session.screen.lines)
                           and "▾ topic" in session.screen.text, "history of the selected branch in the palette")
            session.finish()

    def git_files_diff(self):
        repository = self.root / "git-files-diff-project"
        repository.mkdir()
        home = self.root / "git-files-diff-home"
        home.mkdir()
        environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        environment.update(HOME=str(home), XDG_CONFIG_HOME=str(home / ".config"),
                           GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(home / "no-config"))

        def git(*args):
            return subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                                   "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(home / "no-hooks"), *args],
                                  cwd=repository, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                  check=True, timeout=15).stdout.decode().strip()

        document = repository / "a.txt"
        document.write_text("a old\n", encoding="utf-8")
        (repository / "b.txt").write_text("b old\n", encoding="utf-8")
        git("init", "-b", "main"); git("add", "."); git("commit", "-m", "BASE_FILES")
        document.write_text("a new\n", encoding="utf-8")
        (repository / "b.txt").write_text("b new\n", encoding="utf-8")
        (repository / "new.txt").write_text("added\n", encoding="utf-8")
        git("add", "."); git("commit", "-m", "INLINE_FILES")
        head = git("rev-parse", "HEAD")
        index = (repository / ".git/index").read_bytes()

        def body(session):
            return "\n".join(row[31:] for row in session.screen.lines[1:-1])

        with self.session("git-files-diff", repository, timeout=90) as session:
            session.resize(38, 120)
            session.send(b"\x05\x1b[C\r")
            session.expect(lambda: "a new" in session.screen.text, "Source before inline Diffs")
            session.expect_document_focus("Source before inline Diffs has focus")
            session.send(b"\x1b[200~draft \x1b[201~")
            session.send(b"\x1bl")
            session.expect(lambda: any("INLINE_FILES" in row[:30] for row in session.screen.lines), "commit in the Git palette")
            session.send(b"\x1b[C\r")
            session.expect(lambda: "Commit: " + head in body(session) and "▸ M a.txt" in body(session)
                           and "▸ M b.txt" in body(session), "one comparison contains the commit's files")
            session.send(b"\r")
            session.expect(lambda: "▾ M a.txt" in body(session) and "+ a new" in body(session), "first file expands inline")
            session.send(b"\x06b.txt\r\x1b[27u")
            session.expect(lambda: "Find:" not in body(session), "Diff Find closed before expanding another file")
            session.send(b"\r")
            session.expect(lambda: "▾ M a.txt" in body(session) and "▾ M b.txt" in body(session)
                           and "+ a new" in body(session) and "+ b new" in body(session), "two independent expanded files")
            session.snapshot("two-expanded-files")
            row = next(row for row, line in enumerate(session.screen.lines) if "▾ M a.txt" in line[31:])
            column = session.screen.lines[row].index("▾ M a.txt", 31)
            session.mouse(0, row, column); session.mouse(0, row, column, release=True)
            session.expect(lambda: "▸ M a.txt" in body(session) and "+ a new" not in body(session)
                           and "▾ M b.txt" in body(session) and "+ b new" in body(session), "disclosure collapses only its file")
            session.send(b"\x1b[C")
            session.expect(lambda: "▾ M a.txt" in body(session) and "+ a new" in body(session)
                           and "+ b new" in body(session), "Right reopens the cached file")
            session.resize(12, 46); session.resize(38, 120)
            session.send(b"\x1b[1;5H")
            session.expect(lambda: "▾ M a.txt" in body(session) and "▾ M b.txt" in body(session), "resize retains both expanded files")
            diff_layout(session, "Parallel")
            session.expect(lambda: "Before" in body(session) and "After" in body(session)
                           and any("a old" in row[31:] and "a new" in row[31:] for row in session.screen.lines)
                           and any("b old" in row[31:] and "b new" in row[31:] for row in session.screen.lines),
                           "parallel mode aligns both expanded files in one view")
            session.snapshot("parallel-expanded-files")
            session.resize(12, 46); session.resize(38, 120)
            session.send(b"\x1b[1;5H")
            session.expect(lambda: "Before" in body(session)
                           and "▾ M a.txt" in body(session) and "▾ M b.txt" in body(session),
                           "the selected mode and expanded files survive narrow resize")
            session.send(b"\x06b new\r\x1b[27u", 0.7)
            session.expect(lambda: "Find:" not in body(session), "Diff Find closed before Version")
            session.send(b"v")
            session.expect(lambda: "Historical file · read only" in session.screen.text and "Path: b.txt" in session.screen.text
                           and "b new" in body(session), "Version uses the file owning an inline row")
            assert document.read_text(encoding="utf-8") == "a new\n"
            assert (repository / ".git/index").read_bytes() == index and git("rev-parse", "HEAD") == head
            session.send(b"\x17\x17")
            session.expect(lambda: "draft a new" in session.screen.text and "*" in session.screen.lines[0],
                           "one close returns from the comparison to dirty Source")
            session.expect_document_focus("the original dirty Source has focus")
            session.send(b"\x1a")
            session.save(document, "a new\n", "the exact original Source Undo survives all expanded Diffs")
            session.finish()

    def file_history(self):
        repository = self.root / "file-history-project"
        repository.mkdir()
        home = self.root / "file-history-fixture-home"
        home.mkdir()
        environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        environment.update(HOME=str(home), XDG_CONFIG_HOME=str(home / ".config"),
                           GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(home / "no-config"))

        def git(*args):
            return subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                                   "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(home / "no-hooks"), *args],
                                  cwd=repository, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                  check=True, timeout=15).stdout.decode().strip()

        old = repository / "old.txt"
        old.write_text("base\n", encoding="utf-8")
        git("init", "-b", "main"); git("add", "."); git("commit", "-m", "FILE_BASE")
        old.write_text("current\n", encoding="utf-8"); git("add", "."); git("commit", "-m", "FILE_CHANGED")
        git("mv", "old.txt", "active.txt"); git("commit", "-m", "FILE_RENAMED")
        (repository / "other").write_text("unrelated\n", encoding="utf-8")
        git("add", "."); git("commit", "-m", "EXCLUDED_OTHER")
        document = repository / "active.txt"
        index = (repository / ".git/index").read_bytes()
        head = git("rev-parse", "HEAD")

        def palette(session):
            return "\n".join(row[:30] for row in session.screen.lines[1:-1])

        def open_history(session):
            activate_menu_item(session, b"\x1bv", "History", b"h")
            session.expect(lambda: "Compare:" in palette(session) and "FILE_RENAMED" in palette(session),
                           "active file History without an open working folder")

        with self.session("file-history", document, max_heap_mb=128) as session:
            session.resize(36, 120)
            session.send(b"\x1b[200~draft \x1b[201~")
            session.expect(lambda: "draft current" in session.screen.text, "unsaved buffer before History")
            open_history(session)
            assert "EXCLUDED_OTHER" not in palette(session)
            session.snapshot("file-history-current")
            session.send(b"\r")
            session.expect(lambda: "Diff to current" in session.screen.text and "+ draft current" in session.screen.text
                           and "- current" in session.screen.text, "selected file version compared with the unsaved buffer")
            session.snapshot("file-history-diff-current")
            open_history(session)
            row = next(row for row, line in enumerate(session.screen.lines) if "FILE_CHANGED" in line[:30])
            session.mouse(0, row, 8); session.mouse(0, row, 8, release=True)
            session.send(b"m")
            session.expect(lambda: "Diff to previous" in palette(session), "the only History setting changes mode")
            session.send(b"\r")
            session.expect(lambda: "Diff to previous" in session.screen.text and "- base" in session.screen.text
                           and "+ current" in session.screen.text, "selected commit compared with its actual previous file version")
            session.snapshot("file-history-diff-previous")
            assert document.read_text(encoding="utf-8") == "current\n"
            assert (repository / ".git/index").read_bytes() == index
            assert git("rev-parse", "HEAD") == head
            git("commit", "--allow-empty", "-m", "NEW_UNRELATED_HEAD")
            open_history(session); session.send(b"\r")
            session.expect(lambda: "HEAD changed" in session.screen.text, "stale file history refuses a moved HEAD")
            session.send(b"r")
            session.expect(lambda: "FILE_RENAMED" in palette(session) and "HEAD changed" not in session.screen.text,
                           "file History refresh pins the new HEAD")
            session.send(b"\x17\x17")
            session.expect(lambda: "draft current" in session.screen.text and "*" in session.screen.lines[0],
                           "Source survives both file comparisons")
            session.send(b"\x1b", 0.7)
            session.expect(lambda: re.search(r"Ln \d+/\d+, Col \d+/\d+", session.screen.lines[-1]) is not None,
                           "Escape returns keyboard focus from History to Source")
            session.send(b"\x1a")
            session.save(document, "current\n", "one Undo retains the original buffer edit history")
            session.finish()

    def git_graph(self):
        repository = self.root / "git-graph-project"
        repository.mkdir()
        home = self.root / "git-graph-fixture-home"
        home.mkdir()
        environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        environment.update(HOME=str(home), XDG_CONFIG_HOME=str(home / ".config"),
                           GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(home / "no-config"))

        def git(*args):
            return subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                                   "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(home / "no-hooks"), *args],
                                  cwd=repository, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                  check=True, timeout=15).stdout.decode().strip()

        document = repository / "00-source.txt"
        saved = "GRAPH_SOURCE\n"
        document.write_text(saved, encoding="utf-8")
        git("init", "-b", "main"); git("add", "."); git("commit", "-m", "GRAPH_BASE")
        base = git("rev-parse", "HEAD")
        git("checkout", "-b", "feature")
        (repository / "feature-only").write_text("feature\n", encoding="utf-8")
        git("add", "."); git("commit", "-m", "GRAPH_FEATURE")
        git("checkout", "main")
        (repository / "main-only").write_text("main\n", encoding="utf-8")
        git("add", "."); git("commit", "-m", "GRAPH_MAIN")
        git("merge", "--no-ff", "feature", "-m", "GRAPH_MERGE")
        git("checkout", "-b", "work/unmerged")
        (repository / "unmerged-only").write_text("unmerged\n", encoding="utf-8")
        git("add", "."); git("commit", "-m", "GRAPH_UNMERGED")
        unmerged = git("rev-parse", "HEAD")
        git("checkout", "main"); git("update-ref", "refs/remotes/origin/main", base)
        head = git("rev-parse", "HEAD")
        remote = git("commit-tree", git("rev-parse", "HEAD^{tree}"), "-p", base, "-m", "GRAPH_REMOTE")
        git("update-ref", "refs/remotes/origin/main", remote); git("tag", "-a", "v0.20", "-m", "graph version", head)
        index = (repository / ".git/index").read_bytes()
        buffer = "unsaved " + saved
        def palette(session):
            return "\n".join(row[:30] for row in session.screen.lines[1:-1])
        with self.session("git-graph", repository, timeout=110) as session:
            session.resize(64, 120)
            session.send(b"\x05\x1b[C\r")
            session.expect(lambda: "GRAPH_SOURCE" in session.screen.text, "Source before the graph")
            session.expect_document_focus("Source before the graph has focus")
            session.send(b"\x01\x1b[200~" + buffer.encode() + b"\x1b[201~")
            session.expect(lambda: "unsaved GRAPH_SOURCE" in session.screen.text, "dirty Source before History")
            session.send(b"\x1bl")
            maximize_palette(session, "Git Branches & Tags")
            session.expect(lambda: has_order_control(palette(session), "Topological") and "GRAPH_MERGE" in palette(session)
                           and "●" in palette(session) and "─" in palette(session) and "main ★" in palette(session),
                           "current branch graph in the narrow palette")
            assert "GRAPH_UNMERGED" not in palette(session)
            session.snapshot("graph-selected-branch")
            git_tree_source(session, "Local", "All")
            session.expect(lambda: "GRAPH_UNMERGED" in palette(session) and "GRAPH_MERGE" in palette(session)
                           and "GRAPH_REMOTE" not in palette(session), "local All uses only local branch roots")
            session.snapshot("graph-all-local")
            git_tree_source(session, "Remote", "All")
            session.expect(lambda: "GRAPH_REMOTE" in palette(session) and "GRAPH_MERGE" not in palette(session)
                           and "GRAPH_UNMERGED" not in palette(session), "remote All uses only remote-tracking roots")
            session.snapshot("graph-all-remote")
            git_tree_source(session, "Tags", "v0.20")
            session.expect(lambda: "GRAPH_MERGE" in palette(session) and "[v0.20]" in palette(session)
                           and "GRAPH_REMOTE" not in palette(session), "annotated tag opens its marked commit")
            session.send(b"s")
            session.expect(lambda: has_order_control(palette(session), "Chronological") and "GRAPH_MERGE" in palette(session), "global chronological order")
            session.snapshot("graph-tag-date")
            git_tree_source(session, "Local", "work/unmerged")
            session.expect(lambda: "GRAPH_UNMERGED" in palette(session), "one graph after changing the source")
            session.send(b"\x1b[C\r")
            session.expect(lambda: "Commit: " + unmerged in session.screen.text
                           and "A unmerged-only" in session.screen.text, "Enter opens an unmerged graph commit")
            session.send(b"\x17\x1bk")
            session.expect(lambda: "GRAPH_UNMERGED" in palette(session) and unmerged in session.screen.lines[-1],
                           "returning to the palette restores the selected commit")
            git("update-ref", "refs/heads/work/unmerged", base)
            session.send(b"\r")
            session.expect(lambda: "Selected branch changed" in session.screen.text,
                           "an externally moved ref refuses stale graph actions")
            session.send(b"\x1br")
            session.expect(lambda: "GRAPH_UNMERGED" not in palette(session) and "GRAPH_BASE" in palette(session)
                           and "Selected branch changed" not in session.screen.text, "Refresh rebuilds the captured graph")
            session.resize(12, 46); session.resize(40, 120)
            session.expect(lambda: "GRAPH_BASE" in palette(session), "graph remains available after narrow resize")
            git_tree_source(session, "Local", "main")
            session.expect(lambda: "GRAPH_MERGE" in palette(session), "return to the current branch")
            assert document.read_text(encoding="utf-8") == saved
            assert (repository / ".git/index").read_bytes() == index and git("rev-parse", "HEAD") == head
            session.send(b"\x1b[27u\x1b[27u")
            session.expect(lambda: "unsaved GRAPH_SOURCE" in session.screen.text,
                           "Source survives graph navigation and ref refresh")
            session.expect_document_focus("Source retains focus after graph navigation")
            session.save(document, buffer, "the exact Source buffer survives the graph")
            session.finish()
        with self.session("git-graph-mono", repository, mono=True, timeout=40) as session:
            session.resize(30, 100); session.send(b"\x1bl")
            maximize_palette(session, "Git Branches & Tags")
            session.expect(lambda: "GRAPH_MERGE" in palette(session) and "●" in palette(session)
                           and "─" in palette(session), "graph without color")
            session.snapshot("graph-monochrome")
            session.finish()
        assert document.read_text(encoding="utf-8") == buffer
        assert (repository / ".git/index").read_bytes() == index and git("rev-parse", "HEAD") == head

    def git_branches(self):
        repository = self.root / "git-branches-project"
        repository.mkdir()
        git_home = self.root / "git-branches-home"
        git_home.mkdir()
        environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        environment.update(HOME=str(git_home), XDG_CONFIG_HOME=str(git_home / ".config"),
                           GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(git_home / "no-config"))

        def git(*args):
            return subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                                   "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(git_home / "no-hooks"), *args],
                                  cwd=repository, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                  check=True, timeout=15).stdout.decode().strip()

        document = repository / "common.txt"
        saved = "common\nbase value\nend\n"
        document.write_text(saved, encoding="utf-8")
        git("init", "-b", "main"); git("add", "."); git("commit", "-m", "base"); git("branch", "topic")
        (repository / "main-only").write_text("main\n", encoding="utf-8")
        git("add", "."); git("commit", "-m", "main commit"); git("checkout", "topic")
        document.write_text("common\ntopic value\nend\n", encoding="utf-8")
        (repository / "topic-only").write_text("topic\n", encoding="utf-8")
        git("add", "."); git("commit", "-m", "topic commit"); git("checkout", "main")
        index = (repository / ".git/index").read_bytes()
        head = git("rev-parse", "HEAD")
        buffer = "unsaved prefix\n" + saved
        with self.session("git-branches", repository, timeout=100) as session:
            session.resize(64, 120)
            session.send(b"\x05\x1b[C\r")
            session.expect(lambda: "base value" in session.screen.text, "Source before branch comparison")
            session.expect_document_focus("Source before branch comparison owns text navigation")
            session.send(b"\x01\x1b[200~" + buffer.encode() + b"\x1b[201~")
            session.send(b"\x1bk")
            maximize_palette(session, "Git Branches & Tags")
            session.expect(lambda: has_order_control(session.screen.text, "Topological") and "main commit" in session.screen.text
                           and "topic" in session.screen.text,
                           "local branches with commit metadata")
            session.send(b"topic\rc")
            session.expect(lambda: "Between tips" in session.screen.text and "main-only" in session.screen.text
                           and "topic-only" in session.screen.text, "tip comparison includes both branches' changes")
            session.snapshot("branch-tips-files")
            session.send(b"\x1b", 0.7)
            session.expect(lambda: "Find:topic" in session.screen.text.replace(" ", ""), "branch search survives Back")
            session.send(b"b")
            session.expect(lambda: "From merge base" in session.screen.text and "topic-only" in session.screen.text
                           and "main-only" not in session.screen.text, "merge-base comparison excludes current-only changes")
            session.snapshot("branch-merge-base-files")
            session.send(b"\r")
            session.expect(lambda: "▾ M common.txt" in session.screen.text and "+ topic value" in session.screen.text,
                           "branch file uses the shared unified Diff")
            session.send(b"\x06topic value\r\x1b", 0.7)
            session.send(b"\x1aQQQ\x1b[200~IGNORED\x1b[201~\r")
            assert "IGNORED" not in session.screen.text
            assert document.read_text(encoding="utf-8") == saved
            assert git("rev-parse", "HEAD") == head and git("symbolic-ref", "HEAD") == "refs/heads/main"
            assert (repository / ".git/index").read_bytes() == index
            session.snapshot("branch-file-diff")
            session.send(b"\x17")
            session.expect(lambda: "unsaved prefix" in session.screen.text and "*" in session.screen.lines[0], "dirty Source survives branch Diff")
            session.save(document, buffer, "the exact unsaved Source survives branch comparisons")
            session.send(b"\x1bk")
            session.expect(lambda: has_order_control(session.screen.text, "Topological") and "topic commit" in session.screen.text, "reopened branch catalog")
            session.send(b"\x06\x01topic\r")
            session.expect(lambda: not session.screen.cursor_visible or "Find:" not in session.screen.lines[session.screen.row], "branch filter accepted before comparison")
            session.send(b"c")
            session.expect(lambda: "Base:" in session.screen.text and "common.txt" in session.screen.text and "Enter Diff · Esc tree" in session.screen.text, "selected topic comparison is ready before changing its ref")
            git("update-ref", "refs/heads/topic", head)
            session.send(b"\r")
            session.expect(lambda: "Selected branch changed" in session.screen.text, "moved branch refuses stale file Diff")
            session.send(b"\x1br")
            session.expect(lambda: has_order_control(session.screen.text, "Topological") and "topic commit" not in session.screen.text
                           and head[:12] in session.screen.lines[-1], "Refresh rereads moved refs")
            session.send(b"\x06\x01topic\r")
            session.expect(lambda: not session.screen.cursor_visible or "Find:" not in session.screen.lines[session.screen.row], "refreshed branch selected")
            session.send(b"c")
            session.expect(lambda: "No changed files" in session.screen.text, "equal pinned trees are explicitly empty")
            session.send(b"\x1bg")
            session.expect(lambda: "Unstaged (1)" in session.screen.text, "Alt+G restores status independently")
            session.finish()

    def git_diff(self):
        repository = self.root / "git-diff-project"
        repository.mkdir()
        git_home = self.root / "git-diff-home"
        git_home.mkdir()
        environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        environment.update(HOME=str(git_home), XDG_CONFIG_HOME=str(git_home / ".config"),
                           GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(git_home / "no-config"))

        def git(*args):
            subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(git_home / "no-hooks"), *args],
                           cwd=repository, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                           check=True, timeout=15)

        document = repository / "tracked.txt"
        document.write_text("one\nold\nend\n", encoding="utf-8")
        git("init", "-b", "main"); git("add", "tracked.txt"); git("commit", "-m", "base")
        document.write_text("one\nstaged\nend\n", encoding="utf-8"); git("add", "tracked.txt")
        saved = "prefix\none\nstaged\nend\n"
        document.write_text(saved, encoding="utf-8")
        buffer = "unsaved prefix\n" + saved
        with self.session("git-diff", repository, timeout=90) as session:
            session.resize(64, 120)
            session.send(b"\x05\x1b[C\r")
            session.expect(lambda: "tracked.txt" in session.screen.lines[0] and any("staged" in row[31:] for row in session.screen.lines[2:-1]),
                           "the working file opened before Diff")
            session.expect_document_focus("the working file has focus before Diff")
            session.send(b"\x01\x1b[200~" + buffer.encode() + b"\x1b[201~")
            session.expect(lambda: "unsaved prefix" in session.screen.text and "*" in session.screen.lines[0], "dirty Source before Diff")
            session.send(b"\x1bg")
            session.expect(lambda: "Staged (1)" in session.screen.text and "Unstaged (1)" in session.screen.text, "both saved comparisons")
            session.send(b"\r")
            session.expect(lambda: "HEAD → Index" in session.screen.lines[-1] and "▾ M tracked.txt" in session.screen.text
                           and "old" in session.screen.text and "staged" in session.screen.text, "staged unified Diff")
            session.snapshot("staged-diff")
            diff_layout(session, "Parallel")
            session.expect(lambda: "Before" in session.screen.text
                           and any("old" in row[31:] and "staged" in row[31:] for row in session.screen.lines),
                           "staged comparison supports parallel columns")
            session.send(b"\x1aQQQ\x1b[200~IGNORED\x1b[201~")
            assert "IGNORED" not in session.screen.text, session.screen.text
            session.send(b"\x06staged\r\x1b[27u", 0.7)
            session.expect(lambda: not any("Find: " in row[31:] for row in session.screen.lines), "closing Diff Find with its selected match")
            session.send(b"\r")
            session.expect(lambda: "Ln 4/" in session.screen.lines[-1] and "unsaved prefix" in session.screen.text,
                           "versioned Diff reveal into the shifted unsaved Source")
            assert document.read_text(encoding="utf-8") == saved
            session.save(document, buffer, "the exact Source buffer survives Diff input and navigation")
            session.send(b"\x1bg")
            session.expect(lambda: "Staged (1)" in session.screen.text and "Unstaged (1)" in session.screen.text, "refreshed Git groups")
            session.expect(lambda: "Refreshing" not in session.screen.text, "completed status refresh")
            session.send(b"\x1b[F\r")
            session.expect(lambda: "Index → Working tree" in session.screen.lines[-1] and "+ unsaved prefix" in session.screen.text,
                           "the independent unstaged comparison")
            session.snapshot("unstaged-diff")
            session.send(b"\x06unsaved prefix\r\x1b[27u", 0.7)
            document.write_text("external changed\n", encoding="utf-8")
            session.send(b"\r")
            session.expect(lambda: "Diff inputs changed" in session.screen.text and "Index → Working tree" in session.screen.lines[-1],
                           "stale saved inputs refuse navigation and retain Diff")
            assert document.read_text(encoding="utf-8") == "external changed\n"
            session.send(b"\x17")
            session.expect(lambda: "Index → Working tree" not in session.screen.lines[-1], "closing the independent Diff tab")
            session.finish()

    def git_status(self):
        repository = self.root / "git-project"
        repository.mkdir()
        git_home = self.root / "git-fixture-home"
        git_home.mkdir()
        environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        environment.update(HOME=str(git_home), XDG_CONFIG_HOME=str(git_home / ".config"),
                           GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(git_home / "no-config"))

        def git(*args):
            subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(git_home / "no-hooks"), *args],
                           cwd=repository, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                           check=True, timeout=15)

        document = repository / "tracked.txt"
        document.write_text("BASE_VALUE", encoding="utf-8")
        git("init", "-b", "main")
        git("add", "tracked.txt")
        git("commit", "-m", "initial")
        document.write_text("STAGED_VALUE", encoding="utf-8")
        git("add", "tracked.txt")
        document.write_text("DISK_VALUE", encoding="utf-8")
        with self.session("git-status", repository, timeout=90) as session:
            session.resize(64, 120)
            session.send(b"\x05\x1b[C\r")
            session.expect(lambda: "DISK_VALUE" in session.screen.text, "the tracked file opened from Files")
            session.expect_document_focus("the opened tracked Source owns text navigation")
            session.send(b"\x01\x1b[200~STAGED_VALUE\x1b[201~")
            session.expect(lambda: "STAGED_VALUE" in session.screen.text and "*" in session.screen.lines[0],
                           "an unsaved buffer distinct from the saved working tree")
            untracked = repository / "new\tline\n.txt"
            untracked.write_text("new", encoding="utf-8")
            session.send(b"\x1bg")
            session.expect(lambda: "Branch: main" in session.screen.text and "Staged (1)" in session.screen.text
                           and "Unstaged (1)" in session.screen.text and "Untracked (1)" in session.screen.text,
                           "the independent Git palette with staged, unstaged and untracked groups")
            session.expect(lambda: "Unsaved buffers: 1" in session.screen.text and "new\\tline\\n.txt" in session.screen.text,
                           "separate dirty-buffer state and escaped Git filename")
            session.snapshot("git-status-groups")
            assert document.read_text(encoding="utf-8") == "DISK_VALUE"
            session.send(b"\x1aIGNORED\x1b[27u")
            session.expect_document_focus("Escape returns focus from Git Changes to Source")
            session.save(document, "STAGED_VALUE", "Git input isolation and saving the unchanged buffer")
            session.expect(lambda: "Unstaged (1)" not in session.screen.text and "Staged (1)" in session.screen.text
                           and "Unsaved buffers: 1" not in session.screen.text,
                           "automatic Git refresh after the owned save receipt")
            git("add", "--", str(untracked))
            session.send(b"\x1br")
            session.expect(lambda: "Staged (2)" in session.screen.text and "Untracked (1)" not in session.screen.text,
                           "manual Git refresh after external index changes")
            session.send(b"\x1b[18~")
            session.expect(lambda: "Close folder" in session.screen.text, "Explorer menu")
            row = next(row for row, text in enumerate(session.screen.lines) if "Close folder" in text)
            column = session.screen.lines[row].index("Close folder") + 1
            session.mouse(0, row, column)
            session.mouse(0, row, column, release=True)
            session.send(b"\x1bg")
            session.expect(lambda: "Branch: main" in session.screen.text and "Git Changes" in session.screen.text,
                           "the active repository file retains Git after closing the folder")
            session.finish()
        assert document.read_text(encoding="utf-8") == "STAGED_VALUE"
        empty_path = self.root / "no-git-tools"
        empty_path.mkdir()
        for command in ("sh", "tty", "stty", "infocmp"):
            source = shutil.which(command)
            if source is not None:
                (empty_path / command).symlink_to(source)
        with self.session("git-missing", repository, env_overrides={"PATH": str(empty_path)}, wait_for_startup=False) as session:
            from terminal import startup_ready
            session.expect(lambda: startup_ready(session.screen, repository, True), "directory ready with Git intentionally missing", timeout=30)
            session.send(b"\x1bg")
            session.expect(lambda: "Cannot start Git" in session.screen.text and "Git Changes" not in session.screen.text,
                           "missing Git reports the error without adding a repository palette")
            session.finish()


SCENARIOS = ("autoformat-indentation", "language-navigation", "reading", "focus", "external-file-changes", "selected-text-move", "field", "resize", "large-wrap", "tabs", "folder-explorer", "project-search", "notes", "search-views", "reordering", "regex-search", "tool-palettes", "palette-layouts", "search-interface", "picker-navigation", "path-dialogs", "tab-scoped-ui", "history", "grapheme-edit-caret", "selection-autoscroll", "long-copy-name", "navigation", "fragmented-keys", "quit-confirmation", "gutter-idle", "paste", "settings", "settings-conflict", "recovery", "recovery-format5", "recovery-memory", "linux-keys", "enhanced-text", "long-unicode-edit", "save-as-workspace", "settings-memory", "syntax-memory", "unix-path-recovery", "cli-path-identity", "save-as-retarget", "legacy-encoding", "document-format", "format-errors", "format-reopen", "field-edit-caret", "field-memory-growth", "identical-replace-budget", "clipboard-memory", "cpp-raw-indentation", "terminal-diagnostics", "terminal-attributes", "startup-dependencies", "git-workspace", "git-status", "git-diff", "git-branches", "git-history", "git-tree", "git-menu", "git-actions", "git-stage", "git-workflow", "git-workflow-compact", "git-batch", "git-fragments", "git-history-actions", "git-milestone-m2", "git-network", "git-network-auth", "git-merge", "git-merge-external", "git-stash", "git-stash-branch", "git-milestone-m4", "git-versions", "git-refs", "git-switch", "git-operation", "git-foundation", "git-graph", "file-history", "git-files-diff", "session-history", "palette-scrollbars", "history-views", "git-rewrite", "git-interactive-rebase", "git-replay-resume", "git-rebase-pull", "git-reset", "git-reflog", "git-push-lease", "git-milestone-m5", "git-worktrees", "git-patches", "git-commit-series", "git-ignore", "git-bisect", "git-submodules", "git-lfs", "git-signing", "git-rebase-merges", "git-bisect-run", "git-changed-text")


def classpath_manifest(classpath):
    """Catch a concurrently rebuilt install layout rather than testing mixed jars."""
    paths = []
    for entry in classpath.split(os.pathsep):
        if entry.endswith("*"):
            paths.extend(sorted(Path(entry[:-1]).glob("*.jar")))
        else:
            paths.append(Path(entry))
    if not paths or any(not path.is_file() for path in paths):
        raise ValueError("classpath must contain built JARs; run :app:installDist first")
    return {str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in paths}


def parse_arguments(repository_root, argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=os.environ.get("JAVA_HOME", "") + "/bin/java" if os.environ.get("JAVA_HOME") else "java")
    parser.add_argument("--classpath", default=str(repository_root / "apps/tuink/launcher/build/install/tuink/lib/*"))
    parser.add_argument("--binary", type=Path, help="Use a built native executable instead of Java")
    parser.add_argument("--output-root", type=Path, default=repository_root / "build/ui-regression")
    parser.add_argument("scenarios", nargs="*", metavar="SCENARIO",
                        help="Scenarios to run; omit to run the default suite")
    args = parser.parse_args(argv)
    unknown = [name for name in args.scenarios if name not in SCENARIOS + ("git-network-ssh",)]
    if unknown:
        parser.error("Unknown scenario: " + ", ".join(unknown))
    return parser, args


def main():
    repository_root = next(parent for parent in Path(__file__).resolve().parents
                           if (parent / 'settings.gradle').is_file() and (parent / 'gradlew').is_file())
    parser, args = parse_arguments(repository_root)
    if "git-lfs" in (args.scenarios or SCENARIOS) and shutil.which("git-lfs") is None:
        parser.error("The git-lfs scenario requires Git LFS on PATH; check prerequisites before the full PTY run")
    java = shutil.which(args.java)
    if not java:
        parser.error(f"Java executable not found: {args.java}")
    args.classpath = os.pathsep.join(str(Path(entry).resolve()) for entry in args.classpath.split(os.pathsep))
    if args.binary and not args.binary.is_file():
        parser.error("Native executable does not exist: " + str(args.binary))
    before = {str(args.binary.resolve()): hashlib.sha256(args.binary.read_bytes()).hexdigest()} if args.binary else classpath_manifest(args.classpath)
    args.output_root.mkdir(parents=True, exist_ok=True)
    report = Path(tempfile.mkdtemp(prefix="run-", dir=args.output_root.resolve()))
    # Real discovery must not mistake ordinary fixtures for TUInk's parent Git
    # repository. Keep fixtures outside the checkout and copy diagnostics back.
    root = Path(tempfile.mkdtemp(prefix="tuink-ui-", dir="/tmp"))
    regression = Regressions(root, str(Path(java).resolve()), args.classpath, args.binary)
    failed = []
    for name in args.scenarios or SCENARIOS:
        try:
            getattr(regression, name.replace("-", "_"))()
            print("PASS " + name, flush=True)
        except Exception:
            failed.append(name)
            traceback.print_exc()
    after = {str(args.binary.resolve()): hashlib.sha256(args.binary.read_bytes()).hexdigest()} if args.binary else classpath_manifest(args.classpath)
    if before != after:
        failed.append("classpath-changed-during-run")
    for session in regression.sessions:
        for source in [*session.snapshots, session.root / "terminal.log", session.root / "terminal-attributes.json"]:
            if source.is_file():
                destination = report / source.relative_to(root)
                destination.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source, destination)
    for source in [*root.glob("*-manifest.json"), *root.glob("*-facts.json")]:
        shutil.copyfile(source, report / source.name)
    (report / "result.json").write_text(json.dumps({"failed": failed, "scenarios": args.scenarios or SCENARIOS,
        "fixtures": str(root), "binary": str(args.binary.resolve()) if args.binary else None, "artifacts": before}, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"failed": failed, "logs": str(report), "fixtures": str(root)}), flush=True)
    return bool(failed)


if __name__ == "__main__":
    sys.exit(main())
