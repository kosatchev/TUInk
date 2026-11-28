"""G2.9/M5: native reset states, immutable reflog recovery and explicit server leases."""
import json
import os
import subprocess
import termios

import menus
from git_history_actions import _fixture
from git_workflow import GIT
from git_rewrite import _ready, _open, _review, _finish, _file


def _reset_preview(s, target, mode):
    menus.activate(s, GIT, "Recover history", "Reset HEAD...")
    _ready(s, "Reset HEAD")
    if mode == 0:
        s.send(b"\x01" + target.encode() + b"\r")
    else:
        s.send(b"\x01" + target.encode() + b"\t\r\x1b[H" + b"\x1b[B" * mode + b"\r\t\r")
    s.expect(lambda: "Target @" + target[:12] in s.screen.text and "[Reset]" in s.screen.text and "Reading Git…" not in s.screen.text,
             "reviewed reset effects and immutable target", timeout=25)


def _reset_apply(s, git, target):
    s.send(b"\r")
    s.expect(lambda: "┌─Reset HEAD" not in s.screen.text and git("rev-parse", "HEAD").strip().decode() == target,
             "native reset completed", timeout=30)


def _reflog(s, ref="HEAD"):
    menus.activate(s, GIT, "Recover history", "Reflog...")
    _ready(s, "Reflog"); s.send(b"\x01" + ref.encode() + b"\r")
    s.expect(lambda: "Reflog · " + ref in s.screen.text and "┌─Reflog" not in s.screen.text,
             "captured reflog text view", timeout=25)


def _find(s, text):
    s.send(b"\x06\x01" + text.encode() + b"\r\x1b")
    s.expect(lambda: text in s.screen.text and "Find:" not in s.screen.text, "selected reflog entry " + text, timeout=15)


def _branch_here(s, git, name, oid):
    menus.activate(s, GIT, "Actions for selection", "Create branch here...")
    _ready(s, "New branch"); s.send(b"\x01" + name.encode() + b"\t\t\r")
    s.expect(lambda: "┌─New branch" not in s.screen.text and git("rev-parse", name).strip().decode() == oid,
             "branch restored from the captured reflog object", timeout=25)


def _push_preview(s):
    menus.activate(s, GIT, "Remote", "Push with lease...")
    _ready(s, "Push · With lease"); s.send(b"\t" * 5 + b"\r")
    s.expect(lambda: "Expected server OID:" in s.screen.text and "[Push]" in s.screen.text and "Reading Git…" not in s.screen.text,
             "explicit expected server OID", timeout=25)


def _push_apply(s, server_git, expected):
    s.send(b"\r")
    s.expect(lambda: "┌─Push · With lease" not in s.screen.text and server_git("rev-parse", "main").strip().decode() == expected,
             "leased server update verified independently", timeout=30)


def _refresh_push(s):
    # Anchor through a real text field so the error path's focus does not matter.
    for _ in range(10):
        if s.screen.cursor_visible and "Server branch:" in s.screen.lines[s.screen.row]:
            break
        s.send(b"\t")
    else:
        raise AssertionError("Cannot focus the reviewed server branch")
    s.send(b"\t" * 4 + b"\r"); _ready(s, "Push · With lease")
    s.send(b"\t" * 5 + b"\r")
    s.expect(lambda: "Expected server OID:" in s.screen.text and "Reading Git…" not in s.screen.text,
             "explicit Refresh captures a new lease", timeout=25)


def _server(regressions, home, git, name, branch="main"):
    server, other = regressions.root / (name + "-server.git"), regressions.root / (name + "-other")
    git("init", "--bare", "-b", "main", str(server)); git("remote", "add", "origin", str(server))
    git("push", "-u", "origin", branch + ":main"); git("clone", str(server), str(other))
    env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
    env.update(HOME=str(home), XDG_CONFIG_HOME=str(home / ".config"), GIT_CONFIG_NOSYSTEM="1")
    def remote(*args):
        return subprocess.run(["git", "-c", "user.name=Server Author", "-c", "user.email=server@example.invalid", "-c", "commit.gpgsign=false", *args],
                              cwd=other, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=15).stdout
    def server_git(*args):
        return subprocess.run(["git", "--git-dir=" + str(server), *args], env=env,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=15).stdout
    return other, remote, server_git


def git_reset(regressions):
    facts = []
    for mode, label in enumerate(["soft", "mixed", "hard"]):
        repo, home, document, original, git = _fixture(regressions, "git-reset-" + label)
        base = git("rev-parse", "HEAD").strip().decode(); head_text = original.replace("line 0\n", "head zero\n")
        head = _file(repo, git, "code.txt", head_text, "RESET HEAD")
        staged = head_text.replace("head zero\n", "staged zero\n"); working = head_text.replace("head zero\n", "working zero\n")
        if mode < 2:
            document.write_text(staged); git("add", "code.txt"); document.write_text(working)
        else:
            staged = working = head_text
        (repo / "untracked.txt").write_text("preserved\n")
        index = (repo / ".git/index").read_bytes()
        with regressions.session("git-reset-" + label, document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=180, terminal_baud=termios.B38400) as s:
            s.resize(42, 120); s.expect_document_focus("Source before " + label + " reset"); s.send(b"\x1b[1;5HBUFFER ")
            _reset_preview(s, base, mode); s.snapshot(label + "-reset-review")
            if mode == 2:
                s.send(b"\r"); s.expect(lambda: "Unsaved documents" in s.screen.text and "Save copy" in s.screen.text,
                                         "Hard Reset reconciles unsaved Source", timeout=20)
                s.snapshot("hard-dirty-cancel"); s.send(b"\x1b"); s.expect(lambda: "Unsaved documents" not in s.screen.text, "dirty Reset cancelled before Source Undo")
                assert git("rev-parse", "HEAD").strip().decode() == head and (repo / ".git/index").read_bytes() == index
                assert document.read_text() == working
                s.send(b"\x1a"); _reset_preview(s, base, mode); _reset_apply(s, git, base)
                s.expect(lambda: "line 0" in s.screen.text, "Hard Reset reconciles Source", timeout=20)
                s.send(b"\x1b[1;5HEDITED "); s.save(document, "EDITED " + original, "Source is bound to the actual reset bytes", timeout=20)
                s.send(b"\x1a"); s.save(document, original, "Undo after Hard Reset", timeout=20)
            else:
                if mode == 0:
                    s.resize(8, 30); s.snapshot("compact-retains-reset"); s.resize(42, 120); s.send(b"\x1b[Z\x1b[Z")
                _reset_apply(s, git, base)
                assert document.read_text() == working
                assert git("show", ":code.txt").decode() == (staged if mode == 0 else original)
                if mode == 0: assert (repo / ".git/index").read_bytes() == index
                s.save(document, "BUFFER " + working, "Reset retains the unsaved Source", timeout=20)
                s.send(b"\x1a"); s.save(document, working, "Reset retains Source Undo", timeout=20)
            assert (repo / "untracked.txt").read_text() == "preserved\n"
            assert git("rev-parse", "HEAD").strip().decode() == base
            s.snapshot(label + "-reset-result"); s.finish(after_git=True); s.expect_terminal_restored()
        facts.append({"mode": label, "before": head, "after": base, "source_undo_and_untracked_preserved": True})
    (regressions.root / "git-reset-facts.json").write_text(json.dumps(facts, indent=2))


def git_reflog(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-reflog")
    base = git("rev-parse", "HEAD").strip().decode(); lost = _file(repo, git, "lost.txt", "lost\n", "LOST REFLOG ENTRY")
    git("reset", "--hard", base)
    for i in range(210): git("update-ref", "-m", "REFLOG EVENT " + str(i), "refs/heads/main", lost if i % 2 == 0 else base)
    index = (repo / ".git/index").read_bytes()
    with regressions.session("git-reflog", document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=220, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("Source before reflog"); s.send(b"BUFFER "); _reflog(s, "main")
        s.send(b"\x1b[1;5F"); s.expect(lambda: "Load older entries" in s.screen.text, "bounded first reflog page", timeout=15)
        s.snapshot("reflog-first-page"); s.send(b"\r"); s.expect(lambda: "LOST REFLOG ENTRY" in s.screen.text, "older reflog entries appended", timeout=25)
        _find(s, "LOST REFLOG ENTRY"); s.snapshot("lost-reflog-selection"); s.send(b"\r")
        s.expect(lambda: "Commit: " + lost in s.screen.text and "Committer:" in s.screen.text, "View uses the lost object", timeout=20); s.send(b"\x17")
        menus.activate(s, GIT, "Actions for selection", "Compare to HEAD...")
        s.expect(lambda: "Before:" in s.screen.text and "After:" in s.screen.text, "immutable reflog comparison"); s.send(b"\t\t\r")
        s.expect(lambda: "committed trees" in s.screen.text and "lost.txt" in s.screen.text, "reflog comparison uses shared Diff", timeout=20)
        s.snapshot("lost-reflog-comparison"); s.send(b"\x17"); _branch_here(s, git, "recovered", lost)
        assert git("show", "recovered:lost.txt") == b"lost\n" and git("rev-parse", "HEAD").strip().decode() == base
        assert document.read_text() == original and (repo / ".git/index").read_bytes() == index
        s.send(b"\x17"); s.expect_document_focus("Source after reflog recovery"); s.send(b"\x1a"); s.finish(); s.expect_terminal_restored()
    (regressions.root / "git-reflog-facts.json").write_text(json.dumps({"base": base, "lost": lost, "recovered": lost, "paged": True, "view_compare_branch": True}, indent=2))


def git_push_lease(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-push-lease")
    shared = _file(repo, git, "code.txt", original.replace("line 0\n", "shared zero\n"), "SHARED")
    other, remote, server_git = _server(regressions, home, git, "git-push-lease")
    rewritten = original.replace("line 0\n", "rewritten zero\n"); document.write_text(rewritten); git("add", "code.txt"); git("commit", "--amend", "-m", "REWRITTEN"); local = git("rev-parse", "HEAD").strip().decode()
    with regressions.session("git-push-lease", document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=200, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("Source before leased Push"); s.send(b"BUFFER "); _push_preview(s)
        s.expect(lambda: "Expected server OID: " + shared in s.screen.text, "lease captured from the server")
        (other / "foreign.txt").write_text("foreign\n"); remote("add", "."); remote("commit", "-m", "FOREIGN"); remote("push", "origin", "main"); foreign = remote("rev-parse", "HEAD").strip().decode(); git("fetch", "origin")
        s.snapshot("lease-after-background-fetch"); assert "Expected server OID: " + shared in s.screen.text
        s.send(b"\r"); s.expect(lambda: "Server ref changed" in s.screen.text and "Reading Git…" not in s.screen.text, "moved server refuses the old lease", timeout=25)
        assert server_git("rev-parse", "main").strip().decode() == foreign and git("rev-parse", "HEAD").strip().decode() == local
        assert "Expected server OID: " + shared in s.screen.text
        s.snapshot("lease-rejected-pinned"); _refresh_push(s)
        s.expect(lambda: "Expected server OID: " + foreign in s.screen.text, "new expectation appears only after Refresh")
        _push_apply(s, server_git, local); s.save(document, "BUFFER " + rewritten, "Push keeps dirty Source", timeout=20)
        s.send(b"\x1a"); s.save(document, rewritten, "Push keeps Source Undo", timeout=20)
        s.finish(); s.expect_terminal_restored()
    (regressions.root / "git-push-lease-facts.json").write_text(json.dumps({"expected": shared, "foreign": foreign, "local": local, "fetch_kept_lease": True, "rejection_kept_foreign": True, "explicit_refresh_then_publish": True}, indent=2))


def git_milestone_m5(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-milestone-m5")
    git("switch", "-c", "topic"); old = _file(repo, git, "topic.txt", "topic\n", "M5 TOPIC")
    git("switch", "main"); onto = _file(repo, git, "main.txt", "main\n", "M5 MAIN"); git("switch", "topic")
    other, remote, server_git = _server(regressions, home, git, "git-m5", "topic")
    with regressions.session("git-milestone-m5", document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=280, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); _open(s, "Rebase...", "Rebase", onto); _review(s)
        _finish(s, "Rebase", lambda: git("rev-parse", "HEAD^").strip().decode() == onto)
        rebased = git("rev-parse", "HEAD").strip().decode(); assert rebased != old
        _reset_preview(s, onto, 0); _reset_apply(s, git, onto); assert git("show", ":topic.txt") == b"topic\n"
        _reflog(s); _find(s, rebased[:12]); _branch_here(s, git, "recovered", rebased)
        _reset_preview(s, rebased, 1); _reset_apply(s, git, rebased); assert not git("diff", "--cached", "--name-only")
        s.send(b"\x17"); s.expect_document_focus("Source after M5 recovery")
        _push_preview(s); s.expect(lambda: "Expected server OID: " + old in s.screen.text, "M5 original published OID")
        _push_apply(s, server_git, rebased); assert git("rev-parse", "recovered").strip().decode() == rebased
        local = _file(repo, git, "after.txt", "after\n", "M5 AFTER RECOVERY"); _push_preview(s)
        remote("fetch", "origin"); remote("reset", "--hard", "origin/main"); (other / "foreign.txt").write_text("foreign\n"); remote("add", "."); remote("commit", "-m", "M5 FOREIGN"); remote("push", "origin", "main"); foreign = remote("rev-parse", "HEAD").strip().decode(); git("fetch", "origin")
        s.send(b"\r"); s.expect(lambda: "Server ref changed" in s.screen.text and "Reading Git…" not in s.screen.text, "M5 lease rejects another writer", timeout=25)
        assert server_git("rev-parse", "main").strip().decode() == foreign and git("rev-parse", "topic").strip().decode() == local
        assert git("rev-parse", "main").strip().decode() == onto and git("rev-parse", "recovered").strip().decode() == rebased
        assert "Expected server OID: " + rebased in s.screen.text and document.read_text() == original
        s.snapshot("m5-recovered-and-foreign-preserved"); s.send(b"\x1b"); s.expect(lambda: "┌─Push · With lease" not in s.screen.text, "rejected lease dialog closed"); s.finish(); s.expect_terminal_restored()
    (regressions.root / "git-milestone-m5-facts.json").write_text(json.dumps({"original": old, "onto": onto, "rebased": rebased, "recovered": rebased, "local": local, "server": foreign, "positive_and_negative_lease": True}, indent=2))
