"""G2.8: reviewed native replay, editable execution plans and restart during all three sequencers."""
import json
import os
import subprocess
import termios

import menus
from git_history_actions import _fixture
from git_workflow import GIT
from git_stash import _conflict, _resolve


SHIFT_TAB = b"\x1b[Z"


def _ready(s, title):
    s.expect(lambda: "┌─" + title in s.screen.text and "Reading Git…" not in s.screen.text,
             title + " ready", timeout=25)


def _open(s, label, title, source):
    menus.activate(s, GIT, "Replay history", label)
    _ready(s, title)
    s.expect(lambda: s.screen.cursor_visible and any(label in s.screen.lines[s.screen.row] for label in ("Upstream:", "Commit/ref:")) and "Reading Git…" not in s.screen.text,
             "the loaded replay source field owns keyboard input", timeout=25)
    if "Source @" + source[:12] in s.screen.text:
        s.send(b"\t")  # The initial source already matches; Name -> Files.
        return
    if "Onto @" + source[:12] in s.screen.text:
        s.send(b"\t\t\t")  # Name -> Onto -> Flatten -> Files.
        return
    s.send(b"\x01" + source.encode() + b"\r")
    s.expect(lambda: "Reading Git…" not in s.screen.text and
             ("Source @" + source[:12] in s.screen.text or "Onto @" + source[:12] in s.screen.text),
             "the captured replay source and execution order", timeout=25)


def _review(s, *, from_message=False):
    if "[Start]" not in s.screen.text:
        s.send(b"\t\r")  # Files or the message is immediately before Review in these forms.
    s.expect(lambda: "[Start]" in s.screen.text and "Reading Git…" not in s.screen.text,
             "reviewed replay ready for explicit Start", timeout=25)


def _finish(s, title, condition):
    s.send(b"\r")
    s.expect(lambda: "┌─" + title not in s.screen.text and condition(),
             title + " native result", timeout=35)


def _file(repo, git, name, text, subject):
    (repo / name).write_text(text)
    git("add", name); git("commit", "-m", subject)
    return git("rev-parse", "HEAD").strip().decode()


def git_rewrite(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-rewrite")
    base = git("rev-parse", "HEAD").strip().decode()
    git("switch", "-c", "topic")
    picked = original.replace("line 0\n", "picked zero\n")
    target = _file(repo, git, "code.txt", picked, "PICKED SOURCE")
    git("switch", "main")
    index = (repo / ".git/index").read_bytes()
    with regressions.session("git-rewrite", document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=180, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("Source before replay")
        _open(s, "Cherry-pick...", "Cherry-pick", target); _review(s)
        s.snapshot("cherry-pick-review"); s.send(b"\x1b")
        assert git("rev-parse", "HEAD").strip().decode() == base and (repo / ".git/index").read_bytes() == index
        assert document.read_text() == original
        _open(s, "Cherry-pick...", "Cherry-pick", target); _review(s)
        _finish(s, "Cherry-pick", lambda: document.read_text() == picked and git("rev-parse", "HEAD").strip().decode() != base)
        cherry = git("rev-parse", "HEAD").strip().decode()
        assert git("show", "-s", "--format=%P").strip().decode() == base
        assert git("show", "-s", "--format=%s").strip() == b"PICKED SOURCE"
        _open(s, "Revert...", "Revert", cherry); _review(s)
        _finish(s, "Revert", lambda: document.read_text() == original and git("rev-parse", "HEAD").strip().decode() != cherry)
        assert git("show", "-s", "--format=%P").strip().decode() == cherry
        assert git("show", ":code.txt").decode() == original
        s.snapshot("reverted-source"); s.finish(after_git=True); s.expect_terminal_restored()
    (regressions.root / "git-rewrite-facts.json").write_text(json.dumps({"base": base, "source": target, "cherry": cherry, "cancel_kept_index": True, "revert_preserved_parent": True}, indent=2))


def _select(s, index):
    s.send(b"\x1b[H" + b"\x1b[B" * index)


def _action(s, index, action):
    _select(s, index)
    s.send(b"\t\r\x1b[H" + b"\x1b[B" * action + b"\r")


def git_interactive_rebase(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-interactive-rebase")
    base = git("rev-parse", "HEAD").strip().decode(); git("switch", "-c", "topic")
    ids = [_file(repo, git, name, text, subject) for name, text, subject in
           [("one.txt", "one\n", "ONE"), ("squash.txt", "squash\n", "SQUASH"),
            ("fix.txt", "fixed\n", "FIX"), ("drop.txt", "dropped\n", "DROP"), ("two.txt", "two\n", "TWO")]]
    old = git("rev-parse", "HEAD").strip().decode()
    with regressions.session("git-interactive-rebase", document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=240, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); _open(s, "Interactive rebase...", "Interactive rebase", base)
        if "[Start]" in s.screen.text:
            s.send(SHIFT_TAB * 4)
        s.resize(20, 86); s.send(b"\x1b[F")
        s.expect(lambda: "TWO" in s.screen.text and "ONE" not in s.screen.text, "execution list scrolls to the last commit")
        s.snapshot("scrolled-execution-list"); s.resize(42, 120)
        _select(s, 4); s.send(b"\x1b[1;3A" * 4)
        _action(s, 4, 4); s.send(SHIFT_TAB)  # Drop the last row; return from Action to Files.
        _action(s, 3, 3); s.send(SHIFT_TAB)
        _action(s, 1, 1); s.send(SHIFT_TAB)
        _action(s, 2, 2); s.send(SHIFT_TAB)
        s.expect(lambda: all(label in s.screen.text for label in ["Reword", "Squash", "Fixup", "Drop"]), "all reviewed replay actions")
        s.snapshot("edited-order-actions")
        s.resize(10, 34); s.snapshot("compact-retains-plan"); s.resize(42, 120)
        s.expect(lambda: all(label in s.screen.text for label in ["Reword", "Squash", "Fixup", "Drop"]), "actions retained after compact resize")
        s.send(b"\t" * 4)  # Compact Close remains Cancel, then Name/Onto/Flatten/Files.
        _action(s, 2, 2)
        s.send(b"\t" * 4 + b"\x01\x1b[200~FINAL REPLAY MESSAGE\n\nComplete UI body\n\x1b[201~\x1b[1;5H")
        s.expect(lambda: "FINAL REPLAY MESSAGE" in s.screen.text, "shared multiline message input")
        _review(s, from_message=True); s.snapshot("interactive-start-review")
        assert git("rev-parse", "HEAD").strip().decode() == old
        _finish(s, "Interactive rebase", lambda: git("rev-parse", "HEAD").strip().decode() != old and not (repo / ".git/rebase-merge").exists())
        assert git("rev-list", "--count", "main..HEAD").strip() == b"2"
        assert git("show", "-s", "--format=%s").strip() == b"FINAL REPLAY MESSAGE"
        assert git("show", "-s", "--format=%s", "HEAD^").strip() == b"TWO"
        assert git("rev-parse", "HEAD~2").strip().decode() == base
        assert (repo / "fix.txt").read_text() == "fixed\n" and (repo / "squash.txt").read_text() == "squash\n"
        assert not (repo / "drop.txt").exists() and document.read_text() == original
        s.finish(after_git=True); s.expect_terminal_restored()
    repo2, home2, doc2, original2, git2 = _fixture(regressions, "git-autosquash")
    base2 = git2("rev-parse", "HEAD").strip().decode(); git2("switch", "-c", "topic")
    _file(repo2, git2, "one.txt", "one\n", "ONE"); _file(repo2, git2, "two.txt", "two\n", "TWO"); _file(repo2, git2, "fix.txt", "fixed\n", "fixup! ONE")
    with regressions.session("git-autosquash", doc2, home=home2, options=["--no-mouse"], timeout=160, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); _open(s, "Interactive rebase...", "Interactive rebase", base2)
        if "[Start]" in s.screen.text: s.send(SHIFT_TAB * 4)
        s.send(b"\t\t\t\r"); s.expect(lambda: "Fixup" in s.screen.text, "explicit autosquash plan")
        s.send(b"\t\r"); s.expect(lambda: "[Start]" in s.screen.text, "autosquash reviewed", timeout=25)
        _finish(s, "Interactive rebase", lambda: git2("rev-list", "--count", "main..HEAD").strip() == b"2")
        assert git2("show", "HEAD^:fix.txt") == b"fixed\n" and doc2.read_text() == original2
        s.finish(after_git=True); s.expect_terminal_restored()
    (regressions.root / "git-interactive-rebase-facts.json").write_text(json.dumps({"base": base, "original": old, "commits": ids, "native_order_tree_and_messages": True, "compact_plan_retained": True, "autosquash": True}, indent=2))


def _continue(s, title, message):
    menus.activate(s, GIT, "Current operation", "Inspect repository operation...")
    s.expect(lambda: "Continue: true" in s.screen.text, "native operation is ready to continue", timeout=25); s.send(b"\x17")
    menus.activate(s, GIT, "Current operation", "Continue..."); _ready(s, "Continue " + title)
    s.send(b"\x01\x1b[200~" + message.encode() + b"\x1b[201~\t\r")
    s.expect(lambda: "[Continue]" in s.screen.text and "Reading Git…" not in s.screen.text, "pending message and operation reviewed", timeout=25)
    s.snapshot("continue-with-message"); s.send(b"\r")
    s.expect(lambda: "┌─Continue " + title not in s.screen.text, "native Continue completes", timeout=35)


def git_replay_resume(regressions):
    facts = []
    for kind, label, title in [("rebase", "Rebase...", "Rebase"), ("cherry", "Cherry-pick...", "Cherry-pick"), ("revert", "Revert...", "Revert")]:
        repo, home, document, original, git = _fixture(regressions, "git-resume-" + kind)
        if kind in ("rebase", "cherry"):
            git("switch", "-c", "topic"); incoming = original.replace("line 0\n", "topic zero\n")
            target = _file(repo, git, "code.txt", incoming, "TOPIC")
            git("switch", "main"); current = original.replace("line 0\n", "main zero\n")
            parent = _file(repo, git, "code.txt", current, "MAIN")
            if kind == "rebase": git("switch", "topic"); target = parent
            expected = incoming
        else:
            changed = original.replace("line 0\n", "changed zero\n")
            target = _file(repo, git, "code.txt", changed, "TO REVERT")
            parent = _file(repo, git, "code.txt", original.replace("line 0\n", "later zero\n"), "LATER")
            expected = original
        marker = repo / (".git/rebase-merge" if kind == "rebase" else ".git/CHERRY_PICK_HEAD" if kind == "cherry" else ".git/REVERT_HEAD")
        with regressions.session("git-resume-" + kind + "-before", document, home=home, options=["--no-mouse"], timeout=180, terminal_baud=termios.B38400) as s:
            s.resize(42, 120); _open(s, label, title, target); _review(s)
            _finish(s, title, marker.exists); assert git("ls-files", "--unmerged")
            s.snapshot("paused-before-restart"); s.finish(after_git=True); s.expect_terminal_restored()
        assert marker.exists(), "Closing TUInk must not abort native Git"
        with regressions.session("git-resume-" + kind + "-after", document, home=home, options=["--no-mouse"], timeout=180, terminal_baud=termios.B38400) as s:
            s.resize(42, 120); _conflict(s)
            _resolve(s, document, expected, "Use incoming block")
            message = "RESUMED " + kind.upper() + "\n\nMessage after restart\n"
            _continue(s, title, message)
            s.expect(lambda: not marker.exists(), "native operation metadata removed", timeout=25)
            assert git("show", "-s", "--format=%s").strip().decode() == "RESUMED " + kind.upper()
            assert git("show", "-s", "--format=%P").strip().decode() == parent
            assert document.read_text() == expected and not git("ls-files", "--unmerged")
            assert not (repo / ".git/tuink-rewrite-session").exists()
            s.finish(after_git=True); s.expect_terminal_restored()
        facts.append({"kind": kind, "source": target, "parent": parent, "restart": True, "message_applied": True})
    (regressions.root / "git-replay-resume-facts.json").write_text(json.dumps(facts, indent=2))


def git_rebase_pull(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-rebase-ordinary")
    git("switch", "-c", "topic"); _file(repo, git, "one.txt", "one\n", "ONE"); _file(repo, git, "two.txt", "two\n", "TWO")
    git("switch", "main"); onto = _file(repo, git, "main.txt", "main\n", "MAIN"); git("switch", "topic")
    with regressions.session("git-rebase-ordinary", document, home=home, options=["--no-mouse"], timeout=150, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); _open(s, "Rebase...", "Rebase", onto); _review(s)
        _finish(s, "Rebase", lambda: git("rev-parse", "HEAD~2").strip().decode() == onto)
        assert git("branch", "--show-current").strip() == b"topic" and git("rev-parse", "main").strip().decode() == onto
        assert git("log", "-2", "--format=%s").strip() == b"TWO\nONE" and document.read_text() == original
        s.finish(after_git=True); s.expect_terminal_restored()
    repo, home, document, original, git = _fixture(regressions, "git-pull-rebase")
    server, other = regressions.root / "git-rebase-server.git", regressions.root / "git-rebase-other"
    git("init", "--bare", "-b", "main", str(server)); git("remote", "add", "origin", str(server)); git("push", "-u", "origin", "main"); git("clone", str(server), str(other))
    env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}; env.update(HOME=str(home), XDG_CONFIG_HOME=str(home / ".config"), GIT_CONFIG_NOSYSTEM="1")
    def server_git(*args):
        return subprocess.run(["git", "-c", "user.name=Server Author", "-c", "user.email=server@example.invalid", "-c", "commit.gpgsign=false", *args], cwd=other, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=15).stdout
    (other / "server.txt").write_text("server\n"); server_git("add", "."); server_git("commit", "-m", "SERVER"); server_git("push", "origin", "main"); upstream = server_git("rev-parse", "HEAD").strip().decode()
    _file(repo, git, "local.txt", "local\n", "LOCAL")
    with regressions.session("git-pull-rebase", document, home=home, options=["--no-mouse"], timeout=180, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); menus.activate(s, GIT, "Remote", "Pull (Rebase)..."); _ready(s, "Pull · Rebase")
        s.send(b"\t\t\t\r"); s.expect(lambda: "LOCAL" in s.screen.text and "Reading Git…" not in s.screen.text and "[Pull]" in s.screen.text, "fetched target and local replay reviewed", timeout=30)
        s.snapshot("pull-rebase-local-series"); _finish(s, "Pull · Rebase", lambda: git("rev-parse", "HEAD^").strip().decode() == upstream)
        assert git("show", "-s", "--format=%s").strip() == b"LOCAL" and (repo / "server.txt").read_text() == "server\n" and (repo / "local.txt").read_text() == "local\n"
        assert server_git("rev-parse", "HEAD").strip().decode() == upstream and document.read_text() == original
        s.finish(after_git=True); s.expect_terminal_restored()
    (regressions.root / "git-rebase-pull-facts.json").write_text(json.dumps({"onto": onto, "server": upstream, "ordinary_and_pull_rebase": True}, indent=2))
