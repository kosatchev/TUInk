"""G2.11/M7: real Git, LFS storage, test keys and controlled test processes."""
import json
import os
import shutil
import subprocess
import termios
from pathlib import Path

import menus
from git_history_actions import _fixture
from git_workflow import GIT, open_commit
from git_local_tools import _ready, _click, _field


def field(s, label, value):
    _field(s, label, value)
    if str(value) == "":
        s.send(b"\x7f")


def _pick(s, label, index):
    s.expect(lambda: any(label in line for line in s.screen.lines) and "Reading Git…" not in s.screen.text, "loaded " + label, timeout=25)
    row = next(i for i, line in enumerate(s.screen.lines) if label in line)
    column = s.screen.lines[row].index("[", s.screen.lines[row].index(label) + len(label)) + 1
    s.mouse(0, row, column); s.mouse(0, row, column, release=True)
    s.expect(lambda: any("✓ " in line for line in s.screen.lines), "open " + label + " choices")
    s.send(b"\x1b[H" + b"\x1b[B" * index + b"\r")
    s.expect(lambda: not any("✓ " in line for line in s.screen.lines), "selected " + label)


def review(s, title):
    _click(s, "[Review]")
    s.expect(lambda: "Reading Git…" not in s.screen.text and any(
        button in s.screen.text for button in ("[Apply]", "[Run tests]")), title + " reviewed", timeout=40)


def apply(s, title, condition, button="Apply"):
    _click(s, "[" + button + "]")
    s.expect(lambda: "┌─" + title not in s.screen.text and condition(), title + " native result", timeout=45)


def facts(regressions, name, **values):
    (regressions.root / (name + "-facts.json")).write_text(json.dumps(values, indent=2))


def git_submodules(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-submodules")
    source = regressions.root / "submodule-source"; source.mkdir()
    git("-C", str(source), "init", "-b", "main")
    git("-C", str(source), "config", "user.name", "Child Author")
    git("-C", str(source), "config", "user.email", "child@example.invalid")
    (source / "data.txt").write_text("one\n")
    git("-C", str(source), "add", "."); git("-C", str(source), "commit", "-m", "CHILD ONE")
    one = git("-C", str(source), "rev-parse", "HEAD").strip().decode()
    (source / "data.txt").write_text("two\n"); git("-C", str(source), "commit", "-am", "CHILD TWO")
    two = git("-C", str(source), "rev-parse", "HEAD").strip().decode()
    git("-c", "protocol.file.allow=always", "submodule", "add", str(source), "child")
    child = repo / "child"; git("-C", str(child), "checkout", "--detach", one)
    git("add", ".gitmodules", "child"); git("commit", "-m", "ADD SUBMODULE")
    git("update-index", "--cacheinfo", "160000," + two + ",child")
    head, index = git("rev-parse", "HEAD"), git("ls-files", "--stage", "-z")
    with regressions.session("git-submodules", document, home=home, options=["--theme=cyan"], timeout=240, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("parent Source")
        s.send(b"parent-draft ")
        (child / "data.txt").write_text("dirty child\n")
        menus.activate(s, GIT, "Submodules", "Update..."); _ready(s, "Submodule · update")
        _click(s, "[Review]"); s.expect(lambda: "Submodule contains changes" in s.screen.text, "dirty child refused", timeout=35)
        assert (child / "data.txt").read_text() == "dirty child\n"
        assert git("-C", str(child), "rev-parse", "HEAD").strip().decode() == one
        s.snapshot("dirty-child-refused"); s.send(b"\x1b")
        git("-C", str(child), "restore", "data.txt")
        menus.activate(s, GIT, "Submodules", "Update..."); _ready(s, "Submodule · update")
        review(s, "Submodule update"); s.snapshot("staged-gitlink-review")
        apply(s, "Submodule · update", lambda: git("-C", str(child), "rev-parse", "HEAD").strip().decode() == two)
        assert git("ls-files", "--stage", "-z") == index and git("rev-parse", "HEAD") == head
        menus.activate(s, GIT, "Submodules", "List / Open...")
        s.expect(lambda: "Submodules · 1" in s.screen.text and two[:12] in s.screen.text, "bound child catalog", timeout=35)
        s.snapshot("current-and-target-oids"); s.send(b"\r")
        s.expect(lambda: "child/" in s.screen.lines[2].split("│")[0], "ordinary child folder open", timeout=25)
        s.send(b"\x17\x1b"); s.expect_document_focus("retained parent Source")
        s.expect(lambda: "parent-draft line 0" in s.screen.text, "parent draft retained")
        s.send(b"\x1a"); s.expect(lambda: "parent-draft" not in s.screen.text, "parent Undo retained")
        s.finish(); s.expect_terminal_restored()
    assert document.read_text() == original
    facts(regressions, "git-submodules", target=two, parent_head=head.decode().strip(), parent_gitlink_index_preserved=True, dirty_child_refused=True, parent_buffer_undo_retained=True)


def git_lfs(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-lfs")
    git("lfs", "install", "--local"); git("lfs", "track", "*.bin")
    asset = repo / "asset [x].bin"; payload = b"native LFS payload\n" * 64; asset.write_bytes(payload)
    git("add", "."); git("commit", "-m", "LFS CONTENT")
    remote = regressions.root / "lfs-server.git"; git("init", "--bare", str(remote)); git("remote", "add", "origin", str(remote)); git("push", "origin", "main")
    pointer = git("show", ":asset [x].bin"); asset.write_bytes(pointer); shutil.rmtree(repo / ".git/lfs/objects")
    index, head = git("ls-files", "--stage", "-z"), git("rev-parse", "HEAD")
    with regressions.session("git-lfs", document, home=home, options=["--theme=cyan"], timeout=260, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("LFS Source")
        menus.activate(s, GIT, "Git LFS", "Status...")
        s.expect(lambda: "pointer" in s.screen.text and "object missing" in s.screen.text, "pointer and missing object distinct", timeout=30)
        s.snapshot("pointer-and-missing-object"); s.send(b"\x17"); s.expect_document_focus("Source before LFS transfer")
        menus.activate(s, GIT, "Git LFS", "Fetch..."); _ready(s, "Git LFS · fetch"); review(s, "LFS fetch")
        apply(s, "Git LFS · fetch", lambda: (repo / ".git/lfs/objects").exists())
        assert asset.read_bytes() == pointer
        menus.activate(s, GIT, "Git LFS", "Pull..."); _ready(s, "Git LFS · pull"); review(s, "LFS pull")
        s.snapshot("hydrate-reviewed-pointers"); apply(s, "Git LFS · pull", lambda: asset.read_bytes() == payload)
        assert git("ls-files", "--stage", "-z") == index and git("rev-parse", "HEAD") == head
        menus.activate(s, GIT, "Git LFS", "Track..."); _ready(s, "Git LFS · track"); field(s, "Pattern:", "*.dat"); review(s, "LFS tracking")
        apply(s, "Git LFS · track", lambda: "*.dat filter=lfs" in (repo / ".gitattributes").read_text())
        menus.activate(s, GIT, "Git LFS", "Untrack..."); _ready(s, "Git LFS · untrack"); field(s, "Pattern:", "*.dat"); review(s, "LFS untracking")
        apply(s, "Git LFS · untrack", lambda: "*.dat" not in (repo / ".gitattributes").read_text())
        assert "*.bin filter=lfs" in (repo / ".gitattributes").read_text()
        menus.activate(s, GIT, "Git LFS", "Status...")
        s.expect(lambda: "content" in s.screen.text and "object available" in s.screen.text, "hydrated native LFS status", timeout=30)
        s.snapshot("content-and-local-object"); s.send(b"\x17"); s.expect_document_focus("Source after LFS")
        s.finish(); s.expect_terminal_restored()
    assert document.read_text() == original
    facts(regressions, "git-lfs", real_extension=git("lfs", "version").decode().strip(), native_local_store_fetch_pull=True, staged_pointer_preserved=True, exact_payload=asset.read_bytes() == payload)


def git_signing(regressions):
    from git_refs import _choose, _dialog
    repo, home, document, original, git = _fixture(regressions, "git-signing")
    key, allowed = regressions.root / "signing-key", regressions.root / "signing-allowed"
    subprocess.run(["ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", str(key)], check=True, capture_output=True)
    allowed.write_text("history@example.invalid " + key.with_suffix(".pub").read_text())
    git("config", "gpg.format", "ssh"); git("config", "user.signingkey", str(key)); git("config", "gpg.ssh.allowedSignersFile", str(allowed))
    git("-c", "commit.gpgsign=true", "commit", "--allow-empty", "-m", "SIGNED_PRIMED")
    signed = git("rev-parse", "HEAD"); (repo / "staged.txt").write_text("prepared bytes\n"); git("add", "staged.txt")
    staged = git("ls-files", "--stage", "-z")
    with regressions.session("git-signing", document, home=home, options=["--theme=cyan"], timeout=280, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("signing Source")
        menus.activate(s, GIT, "Inspect history", "Verify signature...")
        s.expect(lambda: "Signature · VALID" in s.screen.text and "Trust:" in s.screen.text, "native valid signature and trust", timeout=35)
        s.snapshot("valid-ssh-signature"); assert git("ls-files", "--stage", "-z") == staged
        s.send(b"\x17"); s.expect_document_focus("Source before signing settings")
        menus.activate(s, menus.SETTINGS, "Git", "Signing..."); _ready(s, "Signing")
        _pick(s, "Format:", 2); field(s, "Key (blank = inherit):", key); _pick(s, "Commits:", 1); _pick(s, "Tags:", 1)
        before = (repo / ".git/config").read_bytes(); review(s, "Signing settings"); assert (repo / ".git/config").read_bytes() == before
        s.snapshot("repository-signing-review"); apply(s, "Signing", lambda: git("config", "--local", "--get", "commit.gpgsign").strip() == b"true")
        assert git("config", "--local", "--get", "gpg.format").strip() == b"ssh"
        assert git("config", "--local", "--get", "tag.gpgsign").strip() == b"true"
        open_commit(s); field(s, "Summary:", "UNSIGNED_EXPLICIT")
        _pick(s, "Signing:", 1); field(s, "Key (blank = default):", regressions.root / "missing-private-key")
        _click(s, "[Commit]")
        s.expect(lambda: "No such file" in s.screen.text or "Couldn't load public key" in s.screen.text or "failed to write commit" in s.screen.text.lower(), "missing key is a failure", timeout=35)
        assert git("rev-parse", "HEAD") == signed and git("ls-files", "--stage", "-z") == staged
        s.snapshot("missing-key-preserves-index"); _pick(s, "Signing:", 2); _click(s, "[Refresh]"); _ready(s, "Commit"); _click(s, "[Commit]")
        s.expect(lambda: "Summary:" not in s.screen.text and git("log", "-1", "--format=%s").strip() == b"UNSIGNED_EXPLICIT", "explicit unsigned override", timeout=35)
        assert b"gpgsig " not in git("cat-file", "commit", "HEAD")
        _choose(s, "main"); _dialog(s, "Create tag"); field(s, "Name:", "signed-tag"); _pick(s, "Type:", 1); _pick(s, "Signing:", 1)
        row = next(i for i, line in enumerate(s.screen.lines) if "Annotation" in line)
        column = s.screen.lines[row].index("Annotation")
        s.mouse(0, row + 1, column); s.mouse(0, row + 1, column, release=True)
        s.expect(lambda: s.screen.cursor_visible and s.screen.row == row + 1, "annotation owns focus")
        s.send(b"Native signed tag"); _click(s, "[Continue]")
        s.expect(lambda: "Target:" not in s.screen.text and b"refs/tags/signed-tag" in git("for-each-ref", "--format=%(refname)", "refs/tags/signed-tag"), "native signed tag", timeout=35)
        assert b"-----BEGIN SSH SIGNATURE-----" in git("cat-file", "tag", "signed-tag")
        git("verify-tag", "--raw", "signed-tag")
        s.snapshot("signed-tag-created"); s.finish(); s.expect_terminal_restored()
    assert document.read_text() == original
    facts(regressions, "git-signing", signed_commit=signed.decode().strip(), explicit_unsigned_commit=True, signed_annotated_tag=True, missing_key_kept_head_and_index=True, native_verification=True)


def git_rebase_merges(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-rebase-merges")
    base = git("rev-parse", "HEAD").strip().decode(); git("branch", "side")
    (repo / "a.txt").write_text("a\n"); git("add", "a.txt"); git("commit", "-m", "TOPIC_A")
    git("switch", "side"); (repo / "b.txt").write_text("b\n"); git("add", "b.txt"); git("commit", "-m", "TOPIC_B")
    git("switch", "main"); git("merge", "--no-ff", "side", "-m", "TOPIC_MERGE"); git("branch", "topic")
    git("switch", "-c", "target", base); (repo / "upstream.txt").write_text("upstream\n"); git("add", "upstream.txt"); git("commit", "-m", "UPSTREAM")
    target = git("rev-parse", "HEAD").strip().decode(); git("switch", "topic"); before = git("rev-parse", "HEAD")
    with regressions.session("git-rebase-merges", document, home=home, options=["--theme=cyan"], timeout=220, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("merge rebase Source")
        def prepared():
            menus.activate(s, GIT, "Replay history", "Rebase preserving merges..."); _ready(s, "Rebase preserving merges")
            field(s, "Upstream:", base); field(s, "Onto:", "target"); _click(s, "[Review]")
            s.expect(lambda: "Reading Git…" not in s.screen.text and "Onto @" + target[:12] in s.screen.text and "3 commits" in s.screen.text, "reviewed graph", timeout=35)
            if "[Start]" not in s.screen.text: _click(s, "[Review]")
            s.expect(lambda: "[Start]" in s.screen.text and "Reading Git…" not in s.screen.text, "preserve graph ready", timeout=35)
        prepared(); s.snapshot("preserved-parent-preview"); assert "Flatten merges" not in s.screen.text
        git("branch", "-f", "target", base); _click(s, "[Start]")
        s.expect(lambda: "Upstream or onto moved" in s.screen.text, "moved onto revokes plan", timeout=35)
        assert git("rev-parse", "HEAD") == before; s.snapshot("moved-target-refused"); s.send(b"\x1b"); git("branch", "-f", "target", target)
        prepared(); _click(s, "[Start]")
        s.expect(lambda: "┌─Rebase preserving merges" not in s.screen.text and git("show", "-s", "--format=%P", "HEAD").strip().count(b" ") == 1 and git("rev-parse", "HEAD") != before, "native merged graph replay", timeout=45)
        assert git("show", "-s", "--format=%s", "HEAD^1").strip() == b"TOPIC_A"
        assert git("show", "-s", "--format=%s", "HEAD^2").strip() == b"TOPIC_B"
        assert git("rev-parse", "HEAD^1^").strip().decode() == target == git("rev-parse", "HEAD^2^").strip().decode()
        assert document.read_text() == original
        s.snapshot("native-merge-parents"); s.finish(after_git=True); s.expect_terminal_restored()
    facts(regressions, "git-rebase-merges", onto=target, parents=git("show", "-s", "--format=%P", "HEAD").decode().strip().split(), moved_target_refused=True, native_ordered_parent_graph_retained=True)


def git_bisect_run(regressions):
    from git_local_tools import _review, _apply
    repo, home, document, original, git = _fixture(regressions, "git-bisect-run")
    ids = []
    for i in range(7):
        (repo / "test.txt").write_text(str(i) + "\n"); git("add", "test.txt"); git("commit", "-m", "TEST REV " + str(i)); ids.append(git("rev-parse", "HEAD").strip().decode())
    git("bisect", "start", ids[-1], ids[0]); candidate = git("rev-parse", "HEAD")
    log_before = (repo / ".git/BISECT_LOG").read_text()
    marker, late = regressions.root / "test-started", regressions.root / "late-test-write"
    with regressions.session("git-bisect-run", document, home=home, options=["--theme=cyan"], timeout=260, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("Source during Bisect")
        menus.activate(s, GIT, "Bisect", "Run tests..."); _ready(s, "Automatic Bisect")
        command = "printf started > '" + str(marker) + "'; (sleep 5; printf late > '" + str(late) + "') & wait"
        field(s, "Command:", command); field(s, "Seconds per test (1–600):", "20"); review(s, "Bisect run")
        assert not marker.exists() and (repo / ".git/BISECT_LOG").read_text() == log_before
        s.snapshot("explicit-command-before-run"); _click(s, "[Run tests]")
        s.expect(lambda: marker.exists() and "[Stop]" in s.screen.text, "controlled test running", timeout=35)
        _click(s, "[Stop]"); s.expect(lambda: "[Review]" in s.screen.text and "cancelled" in s.screen.text.lower(), "test process and result verification stopped", timeout=35)
        assert git("rev-parse", "HEAD") == candidate and (repo / ".git/BISECT_LOG").read_text() == log_before
        s.snapshot("stopped-without-mark"); _click(s, "[Cancel]"); s.expect(lambda: "┌─Automatic Bisect" not in s.screen.text, "close stopped test form")
        menus.activate(s, GIT, "Bisect", "Run tests..."); _ready(s, "Automatic Bisect")
        field(s, "Command:", 'test "$(cat test.txt)" -lt 3'); field(s, "Seconds per test (1–600):", "5"); review(s, "Bisect run")
        apply(s, "Automatic Bisect", lambda: "# first bad commit: [" + ids[3] + "]" in (repo / ".git/BISECT_LOG").read_text().replace("# first 'bad' commit:", "# first bad commit:"), button="Run tests")
        menus.activate(s, GIT, "Bisect", "Status..."); s.expect(lambda: ids[3] in s.screen.text and "first bad" in s.screen.text.lower(), "actual first bad result", timeout=30)
        s.snapshot("automatic-first-bad-log"); assert not late.exists()
        menus.activate(s, GIT, "Bisect", "Reset..."); _ready(s, "Bisect · reset"); _review(s, "Bisect reset")
        _apply(s, "Bisect · reset", lambda: not (repo / ".git/BISECT_START").exists() and git("rev-parse", "HEAD").strip().decode() == ids[-1])
        assert git("branch", "--show-current").strip() == b"main" and document.read_text() == original
        s.finish(); s.expect_terminal_restored()
    assert not late.exists()
    facts(regressions, "git-bisect-run", culprit=ids[3], original_main=ids[-1], no_command_before_run=True, stop_preserved_candidate_and_marks=True, owned_descendant_stopped=True, explicit_reset=True)


def git_changed_text(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-changed-text")
    base = git("rev-parse", "HEAD").strip().decode(); ids = []
    for label, content in (("ADDED", "[x].a+ first\n"), ("REPLACED", "[x].a+ second\n"), ("REMOVED", "nothing\n")):
        (repo / "history.txt").write_text(content); git("add", "history.txt"); git("commit", "-m", label); ids.append(git("rev-parse", "HEAD").strip().decode())
    head, index, refs = git("rev-parse", "HEAD"), git("ls-files", "--stage", "-z"), git("show-ref")
    with regressions.session("git-changed-text", document, home=home, options=["--theme=cyan"], timeout=220, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("history search Source"); s.send(b"dirty-search ")
        def search(text, path="history.txt", limit="200"):
            menus.activate(s, GIT, "Inspect history", "Search changed text..."); _ready(s, "Search changed text")
            field(s, "Changed text:", text); field(s, "After (excluded):", base); field(s, "Only path:", path); field(s, "Examine commits (1–2000):", limit)
            _click(s, "[Search]")
            s.expect(lambda: "Changed text ·" in s.screen.text and "┌─Search changed text" not in s.screen.text, "bounded history results", timeout=35)
        search("[x].a+")
        s.expect(lambda: all(label in s.screen.text for label in ("ADDED", "REPLACED", "REMOVED")), "literal added replaced removed hits", timeout=20)
        s.snapshot("literal-history-hits"); s.send(b"\r")
        s.expect(lambda: "history.txt" in s.screen.text and "committed trees" in s.screen.text, "result opens common Diff", timeout=30)
        s.send(b"\r"); s.expect(lambda: "[x].a+ " in s.screen.text, "expanded shared Diff text")
        s.snapshot("common-diff-from-search"); s.send(b"\x17"); s.expect(lambda: "Changed text ·" in s.screen.text, "return to search results")
        s.send(b"\x17"); s.expect_document_focus("Source retained after search")
        s.expect(lambda: "dirty-search line 0" in s.screen.text, "unsaved text preserved"); s.send(b"\x1a"); s.expect(lambda: "dirty-search" not in s.screen.text, "Source Undo preserved")
        search("[x].a+", limit="1"); s.expect(lambda: "limit" in s.screen.text.lower(), "bounded scan clearly labelled")
        s.snapshot("explicit-search-limit"); s.send(b"\x17"); s.expect_document_focus("Source before empty results")
        search("ABSENT_LITERAL_TEXT"); s.expect(lambda: "0 result(s)" in s.screen.text, "no history matches")
        s.snapshot("no-history-match"); s.send(b"\x17"); s.expect_document_focus("Source after empty results")
        assert git("rev-parse", "HEAD") == head and git("ls-files", "--stage", "-z") == index and git("show-ref") == refs
        assert document.read_text() == original
        s.finish(); s.expect_terminal_restored()
    facts(regressions, "git-changed-text", expected_hits=ids, literal_not_regex=True, path_and_range=True, bounded_scan=True, no_matches=True, common_diff=True, head_refs_index_disk_buffer_undo_preserved=True)
