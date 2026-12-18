"""Local ref workflows exercised through real F8 menus and shared controls."""
import json
import os
import shlex
import subprocess
import menus
from git_workflow import GIT, TAB


def _fixture(regressions, name):
    repo = regressions.root / (name + "-project"); repo.mkdir()
    home = regressions.root / (name + "-home"); home.mkdir()
    env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
    env.update(HOME=str(home), XDG_CONFIG_HOME=str(home / ".config"), GIT_CONFIG_NOSYSTEM="1")

    def git(*args):
        return subprocess.run(["git", "--no-optional-locks", *args], cwd=repo, env=env,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=15).stdout

    document = repo / "code.txt"; document.write_text("TEXT_MAIN\n")
    git("init", "-b", "main"); git("config", "user.name", "Fixture"); git("config", "user.email", "fixture@example.invalid")
    git("config", "commit.gpgsign", "false"); git("config", "tag.gpgsign", "false")
    git("add", "."); git("commit", "-m", "REF_BASE")
    return repo, home, document, git


def _choose(s, name):
    s.send(b"\x1bk")
    s.expect(lambda: "Topological" in s.screen.text, "branches palette", timeout=12)
    s.send(b"\x06\x01" + name.encode() + b"\r")
    s.expect(lambda: name in s.screen.lines[-1], "selected ref " + name, timeout=12)


def _dialog(s, action):
    menus.activate(s, GIT, "Branch and tag actions", action + "...")
    s.expect(lambda: "Target:" in s.screen.text and "Reading Git" not in s.screen.text,
             "loaded " + action + " form", timeout=12)


def _done(s, git, ref, expected):
    s.expect(lambda: "Target:" not in s.screen.text and git("rev-parse", ref).strip() == expected,
             "verified ref " + ref, timeout=15)


def _source(s):
    for _ in range(4):
        s.send(b"\x1b")
    s.expect_document_focus("Source focus after ref actions")


def git_refs(regressions):
    repo, home, document, git = _fixture(regressions, "git-refs")
    base = git("rev-parse", "HEAD").strip()
    git("remote", "add", "origin", str(repo / "not-contacted.git")); git("update-ref", "refs/remotes/origin/main", base.decode())
    unmerged = git("commit-tree", git("rev-parse", "HEAD^{tree}").decode().strip(), "-p", base.decode(), "-m", "REF_UNMERGED").strip()
    git("branch", "work/unmerged", unmerged.decode())
    index = (repo / ".git/index").read_bytes()
    with regressions.session("git-refs", document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=150) as s:
        s.resize(38, 112); s.send(b"\x1b[Hdraft ")
        _choose(s, "main"); _dialog(s, "New branch")
        s.send(b"feature/local" + TAB + TAB + b"\r"); _done(s, git, "feature/local", base)
        assert git("branch", "--show-current").strip() == b"main"
        _choose(s, "feature/local"); _dialog(s, "Rename branch")
        s.send(b"\x01feature/renamed" + TAB + b"\r"); _done(s, git, "feature/renamed", base)
        _choose(s, "feature/renamed"); _dialog(s, "Delete local branch")
        s.snapshot("merged-branch-delete"); s.send(b"\r")
        s.expect(lambda: "Target:" not in s.screen.text and b"feature/renamed" not in git("branch", "--list"), "merged local branch deleted", timeout=12)
        _choose(s, "work/unmerged"); _dialog(s, "Delete local branch")
        s.expect(lambda: "Not merged into current HEAD" in s.screen.text, "unmerged branch requires explicit Force")
        s.snapshot("force-delete-choice"); s.send(b"\x1b[Z " + TAB + b"\r")  # Cancel -> Force checkbox -> Continue.
        s.expect(lambda: "Target:" not in s.screen.text and b"work/unmerged" not in git("branch", "--list"), "explicit force deletion", timeout=12)
        _choose(s, "origin/main"); _dialog(s, "New tracking branch")
        s.send(b"\x01tracking" + TAB + TAB + b"\r"); _done(s, git, "tracking", base)
        assert git("config", "branch.tracking.remote").strip() == b"origin"
        assert git("config", "branch.tracking.merge").strip() == b"refs/heads/main"
        _choose(s, "main"); _dialog(s, "Set upstream"); s.snapshot("tracking-direction"); s.send(b"\r")
        s.expect(lambda: "Target:" not in s.screen.text and git("rev-parse", "--symbolic-full-name", "main@{u}").strip() == b"refs/remotes/origin/main", "upstream applied", timeout=12)
        _choose(s,"main")
        s.expect(lambda: "origin/main ↑0 ↓0" in s.screen.lines[-1],"local tracking direction and counts",timeout=12)
        s.snapshot("tracking-counts")
        _choose(s, "main"); _dialog(s, "Clear upstream"); s.send(b"\r")
        s.expect(lambda: "Target:" not in s.screen.text, "upstream cleared", timeout=12)
        _choose(s, "main"); _dialog(s, "Create tag")
        s.send(b"v-light" + TAB + TAB + TAB + b"\r"); _done(s, git, "v-light", base)
        assert git("cat-file", "-t", "v-light").strip() == b"commit"
        _choose(s, "v-light"); s.send(b"\r")
        s.expect(lambda: "[v-light]" in s.screen.text, "new tag decorates its graph commit", timeout=12)
        s.snapshot("tag-commit-decoration")
        _choose(s, "main"); _dialog(s, "Create tag")
        s.send(b"v-annotated" + TAB + b"\r\x1b[B\r" + TAB + TAB + b"Release annotation\rSecond line" + TAB + b"\r")
        s.expect(lambda: "Target:" not in s.screen.text, "annotated tag created", timeout=15)
        assert git("cat-file", "-t", "v-annotated").strip() == b"tag"
        assert b"Release annotation\nSecond line" in git("cat-file", "tag", "v-annotated")
        _choose(s, "v-annotated")
        menus.activate(s, GIT, "Actions for selection", "Tag details")
        s.expect(lambda: "Type: tag" in s.screen.text and "Release annotation" in s.screen.text, "searchable annotation details", timeout=12)
        s.snapshot("annotated-tag-details"); s.send(b"\x17")
        _choose(s, "v-annotated"); _dialog(s, "Delete local tag"); s.snapshot("local-tag-delete"); s.send(b"\r")
        s.expect(lambda: "Target:" not in s.screen.text and b"v-annotated" not in git("tag", "--list"), "local tag removed", timeout=12)
        assert document.read_text() == "TEXT_MAIN\n" and (repo / ".git/index").read_bytes() == index
        assert git("rev-parse", "HEAD").strip() == base and not (repo / "not-contacted.git").exists()
        _source(s); s.expect(lambda: "draft TEXT_MAIN" in s.screen.text, "dirty text kept by all ref operations")
        s.send(b"\x1a"); s.expect(lambda: "draft TEXT_MAIN" not in s.screen.text, "Undo kept by all ref operations")
        s.finish()
    (regressions.root / "git-refs-manifest.json").write_text(json.dumps({"head": base.decode(), "branches": git("branch", "--list").decode(),
        "tags": git("tag", "--list").decode(), "disk": document.read_text(), "index": git("show", ":code.txt").decode(), "network_contacted": False}, indent=2))


def _hold_checkout(repo, home):
    """Keep the native checkout running while the test controls the live file."""
    ready, release = home / "checkout-ready", home / "checkout-release"
    hook = repo / ".git/hooks/post-checkout"
    hook.write_text(
        "#!/bin/sh\n"
        f": > {shlex.quote(str(ready))}\n"
        "i=0\n"
        f"while test ! -f {shlex.quote(str(release))}; do\n"
        '    i=$((i+1)); test "$i" -lt 1000 || exit 1\n'
        "    sleep 0.01\n"
        "done\n", encoding="utf-8")
    hook.chmod(0o700)
    return ready, release


def git_switch(regressions):
    repo, home, document, git = _fixture(regressions, "git-switch")
    git("switch", "-c", "other"); document.write_text("TEXT_OTHER\n"); (repo / "appeared.txt").write_text("appeared\n")
    git("add", "."); git("commit", "-m", "REF_OTHER"); git("switch", "main")
    ready, release = _hold_checkout(repo, home)
    with regressions.session("git-switch", document, home=home, options=["--no-mouse"], timeout=100) as s:
        s.resize(36, 112)
        menus.activate(s, menus.SETTINGS, "Documents", "Auto reload unmodified files")
        s.send(b"\x1b[Hdraft "); _choose(s, "other"); _dialog(s, "Switch branch"); s.send(b"\r")
        s.expect(lambda: "Unsaved documents" in s.screen.text, "Switch dirty decision")
        s.snapshot("dirty-switch"); s.send(b"\x1b")
        assert git("branch", "--show-current").strip() == b"main" and document.read_text() == "TEXT_MAIN\n"
        _source(s); s.send(b"\x1a"); s.expect(lambda: "draft TEXT_MAIN" not in s.screen.text, "Cancel preserves Undo")
        _choose(s, "other"); _dialog(s, "Switch branch"); s.send(b"\r")
        try:
            s.expect(ready.exists, "native checkout reached the test hook", timeout=12)
            # Hold the gap between retiring and publishing a path across a full observer interval.
            saved = document.rename(home / "retained.txt")
            try:
                s.drain(1.5)
                s.snapshot("during-replacement")
                assert "File deleted or moved:" not in s.screen.text and "(Draft)" not in s.screen.text, s.screen.text
            finally:
                saved.rename(document)
        finally:
            release.touch()
        s.expect(lambda: git("branch", "--show-current").strip() == b"other" and "Target:" not in s.screen.text and "TEXT_OTHER" in s.screen.text,
                 "Source reconciled after Switch", timeout=15)
        s.snapshot("switched-source"); assert document.read_text() == "TEXT_OTHER\n" and (repo / "appeared.txt").exists()
        _choose(s, "main"); _dialog(s, "Switch branch"); s.send(b"\r")
        s.expect(lambda: git("branch", "--show-current").strip() == b"main" and "Target:" not in s.screen.text and "TEXT_MAIN" in s.screen.text,
                 "Source reconciled after switching back", timeout=15)
        assert not (repo / "appeared.txt").exists(); _source(s); s.finish()
    git("switch", "other")
    removed = repo / "appeared.txt"
    with regressions.session("git-switch-deleted", removed, home=home, options=["--no-mouse"]) as s:
        s.resize(36, 112)
        _choose(s, "main"); _dialog(s, "Switch branch"); s.send(b"\r")
        s.expect(lambda: "File deleted or moved:" in s.screen.text and "(Draft)" in s.screen.text,
                 "Switch retained the deleted document", timeout=15)
        assert not removed.exists() and git("branch", "--show-current").strip() == b"main"
        assert any(line.rstrip().endswith(" appeared") for line in s.screen.lines), s.screen.text
        s.snapshot("deleted-source")
        _source(s)
        s.send(b"\x11")
        s.expect(lambda: "Unsaved (1)" in s.screen.text, "the retained draft requires confirmation")
        s.finish()
        assert not removed.exists()
    (regressions.root / "git-switch-manifest.json").write_text(json.dumps({"head": git("rev-parse", "HEAD").decode().strip(),
        "branch": git("branch", "--show-current").decode().strip(), "disk": document.read_text(), "index": git("show", ":code.txt").decode()}, indent=2))
