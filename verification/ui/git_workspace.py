"""Contextual palettes and source-only Diff copying through the real terminal."""

import menus

import json
import os
from pathlib import Path
import subprocess


def _click(session, label, *, header=False):
    session.expect(lambda: any(label in line for line in (session.screen.lines[:1] if header else session.screen.lines)),
                   "visible " + label, timeout=8)
    row = next(i for i, line in enumerate(session.screen.lines[:1] if header else session.screen.lines) if label in line)
    column = session.screen.lines[row].index(label) + 2
    session.mouse(0, row, column); session.mouse(0, row, column, release=True)


def _layout(session, name):
    menus.activate(session, menus.VIEW, "Diff layout", name)


def _find(session, query):
    session.send(b"\x06" + query.encode("utf-8"))
    session.expect(lambda: "Find:" + query.replace(" ", "") in session.screen.text.replace(" ", ""), "Diff query")
    session.send(b"\r\x1b[27u")
    session.expect(lambda: not any("Find:" in row[31:] for row in session.screen.lines), "closed Diff Find")


def _paste_and_save(session, target, expected):
    session.send(b"\x0e\x16\x0b")
    session.expect(lambda: "Save As:" in session.screen.text, "copied text in a separate Source")
    session.send(b"\x01\x1b[200~" + str(target).encode() + b"\x1b[201~\r")
    session.expect_saved(target, expected, "exact copied source bytes", timeout=8)
    session.send(b"\x17\x1b[27u")
    session.expect(lambda: "▾ M code.txt" in session.screen.text, "return to the same Diff")


def git_workspace(regressions):
    root = regressions.root / "git-workspace-project"
    root.mkdir()
    (root / ".tuink").mkdir(); (root / "notes").mkdir(); (root / "attachments").mkdir()
    (root / ".tuink/vault.json").write_text(json.dumps({"format": 1, "notesDirectory": "notes",
        "attachmentsDirectory": "attachments", "automatic": True}) + "\n", encoding="utf-8")
    (root / "notes/example.md").write_text("# Example note\n", encoding="utf-8")
    document = root / "code.txt"
    before = "context\n\told + │ e\u0301界\ntail"
    after = "context\n\tnew + │ e\u0301界\ntail"
    document.write_text(before, encoding="utf-8")
    environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}

    def git(*args):
        return subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(root / "no-hooks"), *args],
            cwd=root, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            check=True, timeout=15).stdout

    git("init", "-b", "main"); git("add", "."); git("commit", "-m", "copy base")
    document.write_text(after, encoding="utf-8"); git("add", "code.txt")
    index = (root / ".git/index").read_bytes(); head = git("rev-parse", "HEAD")
    palettes = ("Notes", "Note Search", "Git Changes", "Git Branches & Tags", "History")
    with regressions.session("git-workspace", document, timeout=100) as session:
        session.resize(72, 140)
        session.expect(lambda: "new + │" in session.screen.text, "Source admitted before background discovery")
        session.expect_document_focus("background discovery retains Source focus")
        assert not any(line.startswith(("▾ Files", "▸ Files", "▾ Git Changes")) for line in session.screen.lines)
        session.send(b"\x1bg")
        session.expect(lambda: "Staged (1)" in session.screen.text
                       and all(any(name in line[:30] for line in session.screen.lines) for name in palettes),
                       "five contextual palettes without empty file tools", timeout=12)
        assert not any(line.startswith(("▾ Files", "▸ Files", "▾ File Search", "▸ File Search"))
                       for line in session.screen.lines)
        session.snapshot("all-contextual-palettes")
        session.send(b"\r")
        session.expect(lambda: "▾ M code.txt" in session.screen.text and "new + │" in session.screen.text,
                       "staged code comparison")
        _layout(session, "Parallel")
        session.expect(lambda: any("old + │" in line[31:] and "new + │" in line[31:] for line in session.screen.lines),
                       "parallel sides selected from View")
        _find(session, "new + │")
        session.send(b"\x01\x03")
        _paste_and_save(session, regressions.root / "copied-parallel.txt", after)
        # Mouse selection stays on the before side, including real tabs and literal separators.
        session.expect(lambda: any("old + │" in line for line in session.screen.lines), "before side visible after returning to Diff")
        row = next(i for i, line in enumerate(session.screen.lines) if "old + │" in line)
        x = session.screen.lines[row].index("old + │") - 2  # escaped source tab occupies two cells
        session.mouse(0, row, x)
        session.mouse(32, row, x + len("\\told + │ e") + 1)
        session.mouse(0, row, x + len("\\told + │ e") + 1, release=True)
        session.send(b"\x03")
        _paste_and_save(session, regressions.root / "copied-mouse.txt", "\told + │ e\u0301")
        _layout(session, "Unified")
        session.expect(lambda: not any("Before" in row[31:] and "After" in row[31:] for row in session.screen.lines),
                       "Unified layout removes parallel column headings")
        _find(session, "new + │")
        session.snapshot("unified-before-keyboard-selection")
        # Shared Smart Home first reaches indentation; a second Home reaches column zero.
        session.send(b"\x1b[H\x1b[H\x1b[1;2F")
        session.snapshot("unified-keyboard-selection")
        session.send(b"\x03")  # Copy the complete source line, including its leading tab.
        _paste_and_save(session, regressions.root / "copied-unified.txt", "\tnew + │ e\u0301界")
        session.snapshot("source-text-copy")
        session.finish()
        properties = session.config_home / "tuink/tuink.properties"
        assert "ui.diffLayout=unified" in properties.read_text(encoding="iso-8859-1")
    assert document.read_text(encoding="utf-8") == after
    assert (root / ".git/index").read_bytes() == index and git("rev-parse", "HEAD") == head
