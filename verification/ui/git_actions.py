"""Pinned Git selection actions through F8 without mouse input."""

import os
import subprocess
import menus

GIT = b"\x1b[19~"


def git_actions(regressions):
    repository = regressions.root / "git-actions-project"
    repository.mkdir()
    document = repository / "code.txt"
    environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    environment.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(repository / "no-global-config"))

    def git(*args):
        return subprocess.run(
            ["git", "--no-optional-locks", "-c", "user.name=Fixture", "-c",
             "user.email=fixture@example.invalid", "-c", "commit.gpgsign=false",
             "-c", "core.hooksPath=" + str(repository / "no-hooks"), *args],
            cwd=repository, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            check=True, timeout=15).stdout

    document.write_text("base\n", encoding="utf-8")
    git("init", "-b", "main")
    git("add", "code.txt")
    git("commit", "-m", "ACTIONS_BASE_COMMIT")
    git("branch", "topic")
    document.write_text("staged\n", encoding="utf-8")
    git("add", "code.txt")
    document.write_text("working\n", encoding="utf-8")
    index = (repository / ".git/index").read_bytes()
    head = git("rev-parse", "HEAD")

    with regressions.session("git-actions", document, options=["--no-mouse"], timeout=120) as session:
        session.resize(42, 120)
        session.expect(lambda: "working" in session.screen.text, "opened Source")
        session.expect_document_focus("Source keeps focus during Git discovery")
        session.send(b"\x1b[Hdraft ")
        session.expect(lambda: "draft working" in session.screen.text, "unsaved Source change")
        session.send(b"\x1bg")
        session.expect(lambda: "Staged (1)" in session.screen.text and "Unstaged (1)" in session.screen.text,
                       "one path in both saved-change groups", timeout=12)
        menus.open_path(session, GIT, "Actions for selection", "Open Diff")
        menus.focus(session, "Open Diff")
        session.expect(lambda: "File: code.txt" in session.screen.text and "Repository:" in session.screen.text,
                       "captured file and repository")
        session.snapshot("captured-file-actions")
        session.resize(12, 38)
        session.expect(lambda: "‹ Back" in session.screen.text and "Open Diff" in session.screen.text,
                       "compact nested actions")
        session.snapshot("compact-file-actions")
        menus.focus(session, "Open Diff")
        session.send(b"\r")
        session.expect(lambda: not menus.menu_open(session), "Diff command closes its menu")
        session.resize(42, 120)
        session.expect(lambda: "▾ M code.txt" in session.screen.text and "+ staged" in session.screen.text,
                       "captured staged Diff")
        session.snapshot("staged-diff")
        session.send(b"\x17")
        session.expect(lambda: "draft working" in session.screen.text, "original dirty Source retained")
        session.send(b"\x1a")
        session.expect(lambda: "working" in session.screen.text and "draft working" not in session.screen.text,
                       "Source Undo survives menu and Diff")
        session.send(b"\x1b[Hpending ")
        session.expect(lambda: "pending working" in session.screen.text, "second unsaved Source change")
        session.send(b"\x1bg")
        session.expect(lambda: "Staged (1)" in session.screen.text, "same saved-change selection")
        menus.open_path(session, GIT, "Actions for selection", "Open Diff")
        menus.focus(session, "Open Diff")
        document.write_text("external replacement\n", encoding="utf-8")
        session.send(b"\r")
        session.expect(lambda: "selection changed" in session.screen.text and "pending working" in session.screen.text,
                       "same-status external change revokes captured saved inputs")
        session.snapshot("stale-file-refused")
        session.send(b"\x1bk")
        session.expect(lambda: "main ★" in session.screen.text, "selected current branch", timeout=12)
        # Visibility can precede catalog admission; choose the actual ref before capturing F8 authority.
        session.send(b"\x06\x01main\r")
        session.expect(lambda: "main" in session.screen.lines[-1] and "C compare" in session.screen.lines[-1],
                       "current branch selected after catalog admission", timeout=12)
        menus.open_path(session, GIT, "Actions for selection", "Compare with current")
        session.expect(lambda: "Branch: main" in session.screen.text, "captured branch")
        session.snapshot("branch-actions")
        menus.dismiss(session)
        session.send(b"\x1bl")
        session.expect(lambda: "ACTIONS_BASE_COMMIT" in session.screen.text, "loaded current-branch graph", timeout=12)
        for _ in range(12):
            session.send(GIT)
            menus.focus(session, "Actions for selection")
            session.send(b"\x1b[C")
            if menus._find(session, "Open commit changes") is not None:
                break
            menus.dismiss(session)
            session.send(b"\x1b[B")
        else:
            raise AssertionError("Cannot reach a commit through the repository tree\n" + session.screen.text)
        session.expect(lambda: "Commit: " in session.screen.text, "captured commit")
        session.snapshot("commit-actions")
        menus.focus(session, "Open commit changes")
        session.send(b"\r")
        session.expect(lambda: "▸ A code.txt" in session.screen.text, "chosen commit file list")
        session.snapshot("commit-file-list")
        session.send(b"\x17\x1a")
        session.expect(lambda: "working" in session.screen.text and "pending working" not in session.screen.text,
                       "the original Source Undo still works after commit viewing")
        session.finish()

    assert document.read_text(encoding="utf-8") == "external replacement\n"
    assert (repository / ".git/index").read_bytes() == index
    assert git("rev-parse", "HEAD") == head
