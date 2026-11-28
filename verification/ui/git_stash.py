"""G2.7/M4: native stash layers, branch recovery and Merge → Stash → conflict resolution."""
import json
import subprocess
import termios

import menus
from git_history_actions import _fixture
from git_workflow import GIT


def _action(s, label):
    menus.activate(s, GIT, "Stash", label)


def _ready(s, title):
    s.expect(lambda: "┌─" + title in s.screen.text and "Reading Git…" not in s.screen.text and "Reading Stash…" not in s.screen.text,
             title + " ready", timeout=25)


def _reviewed(s):
    s.expect(lambda: "HEAD:" in s.screen.text and "Affected paths:" in s.screen.text and "Reading Git…" not in s.screen.text,
             "exact Stash review", timeout=25)


def _open(s):
    _action(s, "Stashes...")
    s.expect(lambda: "Enter opens saved Index" in s.screen.text, "captured Stash list", timeout=25)
    s.send(b"\r")
    s.expect(lambda: "Index:" in s.screen.text and "Working tree:" in s.screen.text and "OID:" in s.screen.text,
             "shared Stash file accordion", timeout=25)


def _apply(s, condition, title):
    s.send(b"\r")
    s.expect(lambda: "┌─" + title not in s.screen.text and condition(), title + " completed", timeout=30)


def _create(s, message, *, untracked=False):
    _action(s, "Create..."); _ready(s, "Create stash")
    s.send(b"\x01" + message.encode() + b"\t\t" + (b" " if untracked else b"") + b"\t\t\t\r")
    _reviewed(s); s.snapshot("create-review")


def git_stash(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-stash")
    document.write_text("index text\n"); git("add", "code.txt"); document.write_text("working text\n")
    extra = repo / "extra.txt"; extra.write_text("untracked text\n")
    ignored = repo / "ignored.txt"; ignored.write_text("kept ignored\n")
    (repo / ".git/info/exclude").write_text("ignored.txt\n")
    head = git("rev-parse", "HEAD").strip()
    with regressions.session("git-stash", document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=300, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("saved Source before Stash")
        _create(s, "KEYBOARD LAYERS", untracked=True)
        _apply(s, lambda: bool(git("stash", "list")) and document.read_text() == original and not extra.exists(), "Create stash")
        oid = git("rev-parse", "stash@{0}").strip()
        assert git("show", oid.decode() + "^2:code.txt") == b"index text\n"
        assert git("show", oid.decode() + ":code.txt") == b"working text\n"
        assert ignored.read_text() == "kept ignored\n" and git("rev-parse", "HEAD").strip() == head
        _open(s); s.snapshot("stash-layers")
        s.send(b"\r"); s.expect(lambda: "index text" in s.screen.text, "Index expands in the common Diff", timeout=20)
        menus.activate(s, menus.VIEW, "Diff layout", "Parallel")
        s.expect(lambda: "index text" in s.screen.text, "Parallel Stash Diff", timeout=20)
        s.send(b"\x06index text\r"); s.expect(lambda: "Find:" in s.screen.text, "shared Diff Find")
        s.snapshot("parallel-stash-find"); s.send(b"\x1b")
        s.resize(12, 38); s.snapshot("compact-stash-diff"); s.resize(42, 120)
        _action(s, "Apply..."); _ready(s, "Apply stash")
        s.send(b" \t\t\r"); _reviewed(s); s.snapshot("restore-index-review")
        _apply(s, lambda: document.read_text() == "working text\n" and extra.exists(), "Apply stash")
        assert git("show", ":code.txt") == b"index text\n" and extra.read_text() == "untracked text\n"
        assert git("rev-parse", "stash@{0}").strip() == oid
        _action(s, "Drop..."); _ready(s, "Drop stash"); s.send(b"\r"); _reviewed(s)
        s.send(b"\x1b"); s.expect(lambda: "┌─Drop stash" not in s.screen.text, "Drop cancelled")
        assert git("rev-parse", "stash@{0}").strip() == oid
        _action(s, "Drop..."); _ready(s, "Drop stash"); s.send(b"\r"); _reviewed(s)
        _apply(s, lambda: not git("stash", "list"), "Drop stash")
        assert document.read_text() == "working text\n" and git("show", ":code.txt") == b"index text\n"
        s.finish(); s.expect_terminal_restored()
    (regressions.root / "git-stash-facts.json").write_text(json.dumps({"head": head.decode(), "stash": oid.decode(), "separate_saved_layers": True, "restore_index": True, "drop_cancel_and_exact_drop": True, "ignored_kept": True}, indent=2))


def git_stash_branch(regressions):
    repo, home, document, _, git = _fixture(regressions, "git-stash-branch")
    base = git("rev-parse", "HEAD").strip()
    document.write_text("branch index\n"); git("add", "code.txt"); document.write_text("branch working\n")
    git("stash", "push", "-m", "BRANCH RECOVERY")
    (repo / "later.txt").write_text("later commit\n"); git("add", "later.txt"); git("commit", "-m", "LATER")
    main = git("rev-parse", "HEAD").strip()
    with regressions.session("git-stash-branch", document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=180, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("Source before branch recovery"); _open(s)
        _action(s, "Create branch from stash..."); _ready(s, "Create branch from stash")
        s.send(b"restored-stash\t\t\r"); _reviewed(s)
        assert base.decode() in s.screen.text; s.snapshot("branch-base-review")
        _apply(s, lambda: git("branch", "--show-current").strip() == b"restored-stash" and not git("stash", "list"), "Create branch from stash")
        assert git("rev-parse", "HEAD").strip() == base and git("rev-parse", "main").strip() == main
        assert git("show", ":code.txt") == b"branch index\n" and document.read_text() == "branch working\n"
        assert not (repo / "later.txt").exists(); s.finish(after_git=True); s.expect_terminal_restored()
    (regressions.root / "git-stash-branch-facts.json").write_text(json.dumps({"base": base.decode(), "original_branch_head": main.decode(), "new_branch": "restored-stash", "index_and_working_restored": True}, indent=2))


def _conflict(s):
    menus.activate(s, GIT, "Merge & conflicts", "Conflicts...")
    s.expect(lambda: "unresolved paths" in s.screen.text, "actual conflicts", timeout=25); s.send(b"\r")
    s.expect(lambda: "Result · 1 block(s)" in s.screen.text, "shared editable conflict Result", timeout=25)


def _resolve(s, document, expected, choice):
    menus.activate(s, GIT, "Merge & conflicts", choice)
    s.expect(lambda: "Result · 0 block(s)" in s.screen.text, "block decision through Source")
    s.send(b"\x13"); s.expect(lambda: document.read_text() == expected and "Merge result*" not in s.screen.text, "exact saved Result", timeout=25)
    menus.activate(s, GIT, "Merge & conflicts", "Mark saved Result resolved...")
    s.expect(lambda: "┌─Mark resolved" in s.screen.text, "explicit saved Result review", timeout=25); s.send(b"\r")
    s.expect(lambda: "┌─Mark resolved" not in s.screen.text, "Result staged", timeout=25)


def _commit(s, git, title, *, merge=False):
    if merge:
        menus.activate(s, GIT, "Current operation", "Inspect repository operation...")
        s.expect(lambda: "Continue: true" in s.screen.text, "Merge ready for ordinary Commit", timeout=25)
        menus.activate(s, GIT, "Current operation", "Commit merge...")
    else:
        menus.activate(s, GIT, "Commit...")
    s.expect(lambda: "Summary:" in s.screen.text and "Reading Git…" not in s.screen.text, "ordinary Commit", timeout=25)
    s.send(b"\x01" + title.encode() + b"\t\t\r")
    s.expect(lambda: "Summary:" not in s.screen.text and git("show", "-s", "--format=%s").strip().decode() == title, "Commit finished", timeout=30)


def git_milestone_m4(regressions):
    repo, home, document, _, git = _fixture(regressions, "git-milestone-m4")
    git("branch", "topic"); document.write_text("current\n"); git("commit", "-am", "CURRENT")
    before = git("rev-parse", "HEAD").strip()
    git("switch", "topic"); document.write_text("incoming\n"); git("commit", "-am", "INCOMING")
    incoming = git("rev-parse", "HEAD").strip(); git("switch", "main")
    try:
        git("merge", "--no-commit", "topic")
        raise AssertionError("Fixture must start a real Merge conflict")
    except subprocess.CalledProcessError as error:
        assert error.returncode == 1
    with regressions.session("git-milestone-m4", document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=360, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("Source opened during Merge"); _conflict(s)
        _resolve(s, document, "current\nincoming\n", "Use both · current then incoming")
        assert not git("ls-files", "--unmerged")
        _commit(s, git, "M4 MERGE", merge=True)
        assert git("show", "-s", "--format=%P").strip() == before + b" " + incoming
        merge_commit = git("rev-parse", "HEAD").strip()
        # Return from operation details to the existing Source owner.
        s.send(b"\x17")
        s.expect(lambda: "Result · 0 block(s)" in s.screen.text or "unresolved paths" in s.screen.text, "closed operation details", timeout=20)
        if "Result · 0 block(s)" not in s.screen.text:
            s.send(b"\x17")
        s.expect(lambda: "Result · 0 block(s)" in s.screen.text, "original Result after merge Commit", timeout=20)
        menus.activate(s, GIT, "Merge & conflicts", "Close Merge inputs")
        s.send(b"\x1b[1;5Hsaved \x13")
        s.expect(lambda: document.read_text() == "saved current\nincoming\n", "saved change after Merge", timeout=25)
        _create(s, "M4 STASH")
        _apply(s, lambda: document.read_text() == "current\nincoming\n" and bool(git("stash", "list")), "Create stash")
        stash = git("rev-parse", "stash@{0}").strip(); _open(s)
        document.write_text("new current\nincoming\n"); git("commit", "-am", "ADVANCE AFTER STASH")
        advanced = git("rev-parse", "HEAD").strip()
        _action(s, "Apply and drop..."); _ready(s, "Apply and drop stash"); s.send(b"\t\t\r"); _reviewed(s); s.send(b"\r")
        s.expect(lambda: bool(git("ls-files", "--unmerged")) and "[Review]" in s.screen.text and "Working…" not in s.screen.text,
                 "conflicting application keeps its entry", timeout=30)
        assert git("rev-parse", "stash@{0}").strip() == stash and git("rev-parse", "HEAD").strip() == advanced
        s.snapshot("stash-conflict-retained"); s.send(b"\x1b"); _conflict(s)
        _resolve(s, document, "saved current\nincoming\n", "Use incoming block")
        assert not git("ls-files", "--unmerged") and not (repo / ".git/MERGE_HEAD").exists()
        _commit(s, git, "M4 STASH RESULT")
        assert git("show", "-s", "--format=%P").strip() == advanced
        assert git("show", "HEAD:code.txt") == b"saved current\nincoming\n"
        assert git("rev-parse", "stash@{0}").strip() == stash
        s.finish(); s.expect_terminal_restored()
    (regressions.root / "git-milestone-m4-facts.json").write_text(json.dumps({"merge_parents": [before.decode(), incoming.decode()], "merge_commit": merge_commit.decode(), "stash": stash.decode(), "advanced": advanced.decode(), "final": git("rev-parse", "HEAD").strip().decode(), "conflicting_stash_retained": True, "shared_result_resolved_and_committed": True}, indent=2))
