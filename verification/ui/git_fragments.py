"""Exact partial index operations and explicit restore through real keyboard menus."""
import json
import os
import subprocess
import menus
from git_workflow import GIT


def git_fragments(regressions):
    repo = regressions.root / "git-fragments-project"; repo.mkdir()
    home = regressions.root / "git-fragments-home"; home.mkdir()
    env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    env.update(HOME=str(home), XDG_CONFIG_HOME=str(home / ".config"), GIT_CONFIG_NOSYSTEM="1")
    def git(*args):
        return subprocess.run(["git", "--no-optional-locks", *args], cwd=repo, env=env,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=15).stdout
    document = repo / "code.txt"
    original = "".join("line %d\n" % i for i in range(24))
    saved = original.replace("line 0\n", "FIRST\n").replace("line 23\n", "LAST\n")
    document.write_text(original)
    git("init", "-b", "main"); git("config", "user.name", "Fixture"); git("config", "user.email", "fixture@example.invalid")
    git("config", "commit.gpgsign", "false"); git("config", "core.autocrlf", "false")
    git("add", "."); git("commit", "-m", "FRAGMENTS_BASE")
    head = git("rev-parse", "HEAD"); document.write_text(saved)
    manifest = {}
    def find(s, text):
        s.send(b"\x06\x01" + text.encode() + b"\r")
        s.send(b"\x1b")
        s.expect(lambda: "Find:" not in s.screen.text, "search returns to Diff")
        s.send(b"\x1b[H\x1b[1;2F")
    def confirm(s, action, target):
        menus.activate(s, GIT, "Actions for selection", action + "...")
        s.expect(lambda: "Target: " + target in s.screen.text and "Changed lines:" in s.screen.text and "Reading Git…" not in s.screen.text,
                 action + " confirmation")
        s.snapshot(action.lower().replace(" ", "-"))
        s.send(b"\r")
        s.expect(lambda: "Changed lines:" not in s.screen.text, action + " completed", timeout=15)
    with regressions.session("git-fragments", document, home=home, options=["--no-mouse"], timeout=180) as s:
        s.resize(42, 120)
        s.expect_document_focus("initial Source")
        menus.activate(s, GIT, "Actions for selection", "Open Diff")
        s.expect(lambda: "Index → Working tree" in s.screen.text and "+ FIRST" in s.screen.text, "two saved hunks", timeout=12)
        find(s, "FIRST")
        confirm(s, "Stage current hunk", "Index only")
        expected = original.replace("line 0\n", "FIRST\n")
        assert git("show", ":code.txt") == expected.encode()
        assert document.read_text() == saved
        assert git("rev-parse", "HEAD") == head
        manifest["partial_index"] = git("show", ":code.txt").decode()
        s.send(b"\x17")
        s.expect_document_focus("Source preserved after partial Stage")
        s.send(b"\x1bg")
        s.expect(lambda: "Staged (1)" in s.screen.text, "staged status", timeout=12)
        s.send(b"\x1b[H\x1b[B\x1b[B\x1b[B\r")
        s.expect(lambda: "HEAD → Index" in s.screen.text, "staged Diff", timeout=12)
        find(s, "FIRST")
        confirm(s, "Unstage current hunk", "Index only")
        assert git("show", ":code.txt") == original.encode()
        assert document.read_text() == saved
        s.send(b"\x17")
        s.expect_document_focus("Source after partial Unstage")
        menus.activate(s, GIT, "Actions for selection", "Open Diff")
        s.expect(lambda: "Index → Working tree" in s.screen.text, "fresh working comparison", timeout=12)
        menus.activate(s, menus.VIEW, "Diff layout", "Parallel")
        find(s, "FIRST")
        confirm(s, "Stage selected lines", "Index only")
        assert git("show", ":code.txt").startswith(b"line 0\nFIRST\nline 1\n")
        assert document.read_text() == saved
        manifest["selected_addition"] = git("show", ":code.txt").decode()
        s.send(b"\x17")
        s.expect_document_focus("Source after selected Stage")
        menus.activate(s, GIT, "Actions for selection", "Open Diff")
        s.expect(lambda: "Index → Working tree" in s.screen.text, "fresh restore comparison", timeout=12)
        find(s, "LAST")
        index = (repo / ".git/index").read_bytes()
        confirm(s, "Restore current hunk", "Working file on disk")
        assert document.read_text() == original.replace("line 0\n", "FIRST\n")
        assert (repo / ".git/index").read_bytes() == index
        manifest["restored_working_file"] = document.read_text()
        s.send(b"\x17")
        s.expect_document_focus("Source reconciled after restore")
        s.snapshot("source-after-restore")
        s.finish()
    (regressions.root / "git-fragments-manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")


def git_versions(regressions):
    from session_history import _click, _history
    document = regressions.fixture("version-source", "original\n")
    with regressions.session("git-versions-local", document, timeout=120) as s:
        s.resize(42, 120)
        menus.activate(s, menus.SETTINGS, "Documents", "Local history (session)")
        s.expect_document_focus("Source after enabling checkpoints")
        s.send(b"\x1b[Hsaved \x13")
        s.expect(lambda: document.read_text() == "saved original\n", "saved checkpoint", timeout=12)
        s.send(b"\x1b[Hdraft ")
        s.expect(lambda: "draft saved original" in s.screen.text, "dirty Source")
        _history(s); _click(s, "[LOCAL] Opened", palette=True); s.send(b"\r")
        s.expect(lambda: "- original" in s.screen.text and "+ draft saved original" in s.screen.text,
                 "captured opening version compared with dirty Source", timeout=12)
        menus.activate(s, b"\x1bOP", "History version actions", "Use before version in editor")
        s.expect(lambda: "Version applied to editor" in s.screen.text and "draft saved original" not in s.screen.text,
                 "local version used without Save", timeout=12)
        assert document.read_text() == "saved original\n"
        s.snapshot("local-version-in-source")
        s.send(b"\x1a")
        s.expect(lambda: "draft saved original" in s.screen.text, "one Undo restores the dirty text")
        assert document.read_text() == "saved original\n"
        s.send(b"\x1a")
        s.expect(lambda: "draft saved original" not in s.screen.text and "*" not in s.screen.lines[0],
                 "second Undo reaches the original savepoint")
        s.snapshot("version-one-undo")
        s.finish()
