"""M1: native Git facts behind keyboard-only Stage/Unstage, drafts, identity and Commit."""
import json
import os
import subprocess
import menus

GIT = b"\x1b[19~"
TAB = b"\t"
BACKTAB = b"\x1b[Z"


def git_workflow(regressions):
    repo = regressions.root / "git-workflow-project"
    repo.mkdir()
    home = regressions.root / "git-workflow-home"
    home.mkdir()
    document, other = repo / "code.txt", repo / "other.txt"
    document.write_text("base\n", encoding="utf-8")
    other.write_text("other unchanged\n", encoding="utf-8")
    env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    env.update(HOME=str(home), XDG_CONFIG_HOME=str(home / ".config"), GIT_CONFIG_NOSYSTEM="1")

    def git(*args):
        return subprocess.run(["git", "--no-optional-locks", *args], cwd=repo, env=env,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=15).stdout

    git("init", "-b", "main")
    git("config", "core.autocrlf", "false")
    git("config", "commit.gpgsign", "false")
    initial_config = (repo / ".git/config").read_bytes()
    manifest = {}
    with regressions.session("git-workflow", document, home=home,
                             options=["--no-mouse", "--theme=cyan"], timeout=240) as s:
        s.resize(38, 110)
        menus.activate(s, menus.SETTINGS, "Documents", "Auto reload unmodified files")
        s.send(b"\x1bg")
        s.expect(lambda: "Untracked (2)" in s.screen.text, "unborn Git status", timeout=12)
        s.send(b"\x1b")
        menus.activate(s, menus.SETTINGS, "Git", "Identity...")
        s.expect(lambda: "Effective:" in s.screen.text and "Reading Git" not in s.screen.text, "loaded identity")
        s.snapshot("identity-cancel")
        s.send(b"\x1b")
        assert (repo / ".git/config").read_bytes() == initial_config
        menus.activate(s, menus.SETTINGS, "Git", "Identity...")
        s.expect(lambda: "Effective:" in s.screen.text and "Reading Git" not in s.screen.text, "identity is read before Apply")
        s.send(TAB + b"M1 Author" + TAB + b"m1@example.invalid" + TAB + b"\r")
        s.expect(lambda: "Git identity updated" in s.screen.text and "Email:" not in s.screen.text,
                 "explicit repository identity applied", timeout=12)
        assert git("config", "--local", "user.name").strip() == b"M1 Author"
        assert git("config", "--local", "user.email").strip() == b"m1@example.invalid"
        s.expect_document_focus("Source after Identity")
        s.send(b"\x1b[Hsaved ")
        s.save(document,b"saved base\n","saved document acknowledged before Git selection",timeout=12)
        menus.activate(s, GIT, "Refresh")
        menus.open_path(s,GIT,"Actions for selection","Open Diff")
        s.expect(lambda:"Reading saved inputs…" not in s.screen.text,"saved inputs prepared before selecting Diff",timeout=15)
        s.send(b"\x1b[H")
        def diff_focused():
            found=menus._find(s,"Open Diff")
            if found is None:return False
            row,column,_=found;line=s.screen.lines[row];return "›" in line[line.rfind("│",0,column)+1:column]
        s.expect(diff_focused,"prepared Diff receives keyboard focus",timeout=15)
        s.send(b"\r")
        s.expect(lambda: "Index → Working tree" in s.screen.text and "saved base" in s.screen.text,
                 "saved Diff before Stage", timeout=12)
        s.snapshot("saved-diff")
        menus.activate(s, GIT, "Actions for selection", "Stage file...")
        s.expect(lambda: "completed" in s.screen.text and "Stage" in s.screen.text, "Stage from Diff", timeout=12)
        assert git("show", ":code.txt") == b"saved base\n"
        s.send(b"\x17")
        s.expect_document_focus("Source after staging")
        s.send(b"\x1b[Hbuffer ")
        s.expect(lambda: "buffer saved base" in s.screen.text, "dirty Source before Commit")
        open_commit(s)
        s.send(b"M1 first commit" + TAB + b"First description\rSecond line")
        s.snapshot("commit-draft")
        s.send(b"\x1b")
        open_commit(s)
        s.expect(lambda: "M1 first commit" in s.screen.text and "First description" in s.screen.text,
                 "draft retained after closing Commit")
        s.send(BACKTAB + b"\r")
        s.expect(lambda: "HEAD → Index" in s.screen.text and "Summary:" not in s.screen.text,
                 "staged file opens its ordinary Diff", timeout=12)
        s.snapshot("commit-staged-diff")
        s.send(b"\x17")
        open_commit(s)
        s.expect(lambda: "M1 first commit" in s.screen.text and "Second line" in s.screen.text,
                 "same message after viewing staged Diff")
        s.send(TAB)
        s.resize(14, 38)
        s.expect(lambda: "Summary:" in s.screen.text and "Description" in s.screen.text, "usable narrow Commit")
        s.snapshot("compact-commit")
        s.resize(38, 110)
        s.send(TAB + b"\r")
        s.expect(lambda: (repo / ".git/refs/heads/main").exists() and "Summary:" not in s.screen.text,
                 "first native commit completed", timeout=15)
        manifest["first_oid"] = git("rev-parse", "HEAD").decode().strip()
        assert git("show", "HEAD:code.txt") == b"saved base\n"
        assert git("show", "-s", "--format=%an <%ae>").strip() == b"M1 Author <m1@example.invalid>"
        assert b"First description\nSecond line" in git("show", "-s", "--format=%B")
        assert git("diff", "--cached", "--name-only") == b""
        assert "buffer saved base" in s.screen.text
        s.snapshot("committed-dirty-source")
        menus.activate(s, GIT, "Refresh")
        menus.activate(s, GIT, "Actions for selection", "Stage file...")
        s.expect(lambda: "Save and stage" in s.screen.text, "dirty-only document still offers Save and stage")
        s.snapshot("dirty-only-stage-choice")
        s.send(b"\x1b")
        s.expect(lambda: "Save and stage" not in s.screen.text, "dirty choice cancelled")
        s.expect_document_focus("Source focus restored after cancelling dirty choice")
        s.send(b"\x1a")
        s.expect(lambda: "buffer saved base" not in s.screen.text and "saved base" in s.screen.text,
                 "Commit preserves Source Undo")
        # A partially staged file keeps its working version when Space unstages it.
        document.write_text("staged second\n", encoding="utf-8"); git("add", "code.txt")
        document.write_text("working second\n", encoding="utf-8")
        menus.activate(s, GIT, "Refresh")
        s.send(b"\x1bg",0.7)
        s.expect(lambda: "Staged (1)" in s.screen.text and "Unstaged (1)" in s.screen.text
                 and "Refreshing" not in s.screen.text,
                 "fresh rows for a partially staged file", timeout=12)
        s.send(b"\x1b[H")
        # Refresh after Home, before moving from Repository to the staged copy of code.txt.
        menus.activate(s, GIT, "Refresh")
        s.expect(lambda: "Refreshing" not in s.screen.text, "status settled after Home", timeout=12)
        repository = next(i for i, line in enumerate(s.screen.lines) if line.startswith("Repository:"))
        group = next(i for i, line in enumerate(s.screen.lines) if line.startswith("▾ Staged"))
        target = next(i for i, line in enumerate(s.screen.lines) if i > group and "code.txt" in line[:30])
        for _ in range(target - repository):
            s.send(b"\x1b[B")
        menus.open_path(s, GIT, "Actions for selection", "Open Diff")
        s.expect(lambda: "File: code.txt" in s.screen.text and menus._find(s, "Unstage file") is not None,
                 "staged code.txt selected before Space")
        menus.dismiss(s)
        s.send(b" ")
        s.expect(lambda: git("diff", "--cached", "--name-only") == b"", "Space unstages only Index", timeout=12)
        assert document.read_bytes() == b"working second\n"
        s.snapshot("unstaged-partial")
        s.send(b"\x1b")
        s.expect_document_focus("Source after Unstage")
        s.send(b"\x1b[Hdirty ")
        menus.activate(s, GIT, "Actions for selection", "Stage file...")
        s.expect(lambda: "Save and stage" in s.screen.text and "Stage saved version" in s.screen.text,
                 "dirty document offers both explicit versions")
        index = (repo / ".git/index").read_bytes()
        s.send(b"\x1b")
        assert (repo / ".git/index").read_bytes() == index
        menus.activate(s, GIT, "Actions for selection", "Stage file...")
        s.expect(lambda: "Save and stage" in s.screen.text, "reopened dirty choice")
        s.send(TAB + b"\r")
        s.expect(lambda: git("show", ":code.txt") == b"working second\n", "Stage saved choice", timeout=12)
        assert document.read_bytes() == b"working second\n"
        assert "dirty saved base" in s.screen.text
        # A failed native hook keeps the message, index and dirty Source.
        hook = repo / ".git/hooks/pre-commit"
        hook.write_text("#!/bin/sh\necho M1_HOOK_REJECTED >&2\nexit 7\n", encoding="utf-8"); hook.chmod(0o700)
        open_commit(s)
        s.send(b"M1 retry draft" + TAB + b"Keep description" + TAB + b"\r")
        s.expect(lambda: "Git commit failed" in s.screen.text and "M1 retry draft" in s.screen.text,
                 "hook failure retains message", timeout=15)
        s.snapshot("hook-rejected-draft")
        assert git("rev-parse", "HEAD").decode().strip() == manifest["first_oid"]
        s.send(b"\x1b")
        open_commit(s)
        s.expect(lambda: "M1 retry draft" in s.screen.text and "Keep description" in s.screen.text,
                 "session draft restored")
        # Index changed while the form is open: stale composition is never committed.
        document.write_text("external new index\n", encoding="utf-8"); git("add", "code.txt")
        s.expect(lambda: "Index or HEAD changed" in s.screen.text, "stale Commit composition", timeout=12)
        s.snapshot("stale-commit")
        assert git("rev-parse", "HEAD").decode().strip() == manifest["first_oid"]
        s.send(TAB + TAB + b"\r")  # Description -> disabled Commit skipped -> Refresh.
        s.expect(lambda: "Index or HEAD changed" not in s.screen.text and "M1 retry draft" in s.screen.text
                 and s.screen.cursor_visible and "Summary:" in s.screen.lines[s.screen.row],
                 "Refresh accepts a newly reviewed index", timeout=12)
        hook.unlink()
        s.send(TAB + TAB + b"\r")  # Refresh restores Summary; Description -> Commit.
        s.expect(lambda: "Summary:" not in s.screen.text and "Commit created" in s.screen.text,
                 "retry commits refreshed input with retained message", timeout=15)
        manifest["second_oid"] = git("rev-parse", "HEAD").decode().strip()
        assert manifest["second_oid"] != manifest["first_oid"]
        assert git("show", "HEAD:code.txt") == b"external new index\n"
        assert git("show", "-s", "--format=%s").strip() == b"M1 retry draft"
        assert "dirty saved base" in s.screen.text
        # Save and stage goes through the actual Save receipt, then stages those exact bytes.
        document.write_text("external new index\n", encoding="utf-8")
        menus.activate(s, GIT, "Refresh")
        menus.activate(s, GIT, "Prepare changes", "Stage all saved changes...")
        s.expect(lambda: "saved file(s)" in s.screen.text, "batch confirmation separates dirty documents", timeout=12)
        s.snapshot("batch-saved-confirmation")
        s.send(b"\x1b")
        # The tracked saved file is clean; only the editor buffer needs saving.
        menus.activate(s, GIT, "Refresh")
        menus.activate(s, GIT, "Actions for selection", "Stage file...")
        s.expect(lambda: "Save and stage" in s.screen.text, "Save and stage offered for dirty Source")
        s.send(b"\r")
        s.expect(lambda: "[Overwrite]" in s.screen.text or document.read_bytes() == b"dirty saved base\n",
                 "standard Save approval or completed Save", timeout=12)
        if "[Overwrite]" in s.screen.text:
            s.snapshot("save-and-stage-overwrite-approval")
            s.send(b"\x13")
        s.expect(lambda: document.read_bytes() == b"dirty saved base\n" and git("show", ":code.txt") == document.read_bytes(),
                 "Save and stage uses exactly the saved receipt", timeout=15)
        s.snapshot("save-and-stage")
        assert other.read_bytes() == b"other unchanged\n"
        assert git("ls-files", "--", "other.txt") == b""
        s.send(b"\x1a")
        s.expect(lambda: "dirty saved base" not in s.screen.text, "Save and stage preserves Undo")
        s.send(b"\x19")
        s.expect(lambda: "dirty saved base" in s.screen.text, "Save and stage preserves Redo")
        s.finish()
    manifest.update(head=git("rev-parse", "HEAD").decode().strip(),
                    committed_files=git("ls-tree", "-r", "--name-only", "HEAD").decode().splitlines(),
                    disk=document.read_text(), index=git("show", ":code.txt").decode(), other=other.read_text())
    (regressions.root / "git-workflow-manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")


def open_commit(session):
    menus.activate(session, GIT, "Commit...")
    session.expect(lambda: "Summary:" in session.screen.text and session.screen.cursor_visible
                   and "Summary:" in session.screen.lines[session.screen.row], "ready Commit Summary", timeout=12)
