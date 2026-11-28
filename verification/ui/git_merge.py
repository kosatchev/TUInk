"""G2.6: real Merge/Result/Commit and an externally started Rebase, through F8."""
import json
import subprocess
import termios

import menus
from git_history_actions import _fixture
from git_workflow import GIT


def _action(s, label):
    menus.activate(s, GIT, "Merge & conflicts", label)


def _operation(s, label):
    menus.activate(s, GIT, "Current operation", label)


def _diverge(document, git):
    original = "".join("line " + str(i) + "\n" for i in range(60))
    document.write_text(original)
    git("commit", "-am", "LONG BASE")
    git("branch", "topic")
    current = original.replace("line 0\n", "current zero\n").replace("line 45\n", "current forty-five\n")
    incoming = original.replace("line 0\n", "incoming zero\n").replace("line 45\n", "incoming forty-five\n")
    document.write_text(current); git("commit", "-am", "CURRENT")
    git("switch", "topic"); document.write_text(incoming); git("commit", "-am", "INCOMING")
    git("switch", "main")
    return current, incoming


def _conflict(s):
    _action(s, "Conflicts...")
    s.expect(lambda: "unresolved paths" in s.screen.text and "code.txt" in s.screen.text, "native conflict list", timeout=20)
    s.send(b"\r")
    s.expect(lambda: "Result · 2 block(s)" in s.screen.text, "ordinary Source owns Result", timeout=20)
    s.expect_document_focus("editable Merge Result")


def git_merge(regressions):
    repo, home, document, _, git = _fixture(regressions, "git-merge")
    current, incoming = _diverge(document, git)
    before, target = git("rev-parse", "HEAD").strip(), git("rev-parse", "topic").strip()
    with regressions.session("git-merge", document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=240, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("Source before Merge")
        _action(s, "Merge...")
        s.expect(lambda: "Incoming ref/commit:" in s.screen.text and "Reading Git…" not in s.screen.text, "Merge form ready", timeout=20)
        s.send(b"\x01topic\t\t\r")
        s.expect(lambda: "OID:" in s.screen.text and target.decode()[:25] in s.screen.text, "immutable Merge preview", timeout=20)
        s.snapshot("merge-plan"); s.send(b"\r")
        s.expect(lambda: (repo / ".git/MERGE_HEAD").is_file() and "Incoming ref/commit:" not in s.screen.text, "Merge started with native conflicts", timeout=25)
        assert git("rev-parse", "HEAD").strip() == before
        assert len(git("ls-files", "--unmerged").splitlines()) == 3
        _conflict(s); s.snapshot("parallel-inputs-result")
        _action(s, "Use current block")
        s.expect(lambda: "Result · 1 block(s)" in s.screen.text, "one block resolved")
        s.send(b"\x1a"); s.expect(lambda: "Result · 2 block(s)" in s.screen.text, "shared Source Undo restores markers")
        _action(s, "Use current block")
        _action(s, "Next block"); _action(s, "Use incoming block")
        s.expect(lambda: "Result · 0 block(s)" in s.screen.text, "both explicit block choices applied")
        menus.activate(s, GIT, "Merge & conflicts", "Merge layout", "Stacked")
        s.resize(32, 88); s.expect(lambda: "Result · 0 block(s)" in s.screen.text, "narrow stacked layout keeps Result"); s.snapshot("stacked-result")
        s.resize(42, 120); s.send(b"\x13")
        expected = current.replace("current forty-five\n", "incoming forty-five\n")
        s.expect(lambda: document.read_text() == expected and "Merge result*" not in s.screen.text, "Source Save writes exact Result", timeout=20)
        _action(s, "Mark saved Result resolved...")
        s.expect(lambda: "┌─Mark resolved" in s.screen.text, "saved-result review", timeout=20)
        s.send(b"\x1b[Z\x1b[F")
        s.expect(lambda: "Saved bytes SHA256:" in s.screen.text, "scrollable exact saved-result details")
        s.send(b"\t")
        s.snapshot("resolution-review"); s.send(b"\r")
        s.expect(lambda: not git("ls-files", "--unmerged") and "┌─Mark resolved" not in s.screen.text, "native index marked resolved", timeout=25)
        assert git("show", ":code.txt") == expected.encode()
        _operation(s, "Inspect repository operation...")
        s.expect(lambda: "Continue: true" in s.screen.text, "resolved Merge can commit", timeout=20)
        _operation(s, "Commit merge...")
        s.expect(lambda: "Summary:" in s.screen.text and "Reading Git…" not in s.screen.text, "ordinary Commit form", timeout=20)
        s.send(b"\x01KEYBOARD MERGE\t\t\r")
        s.expect(lambda: not (repo / ".git/MERGE_HEAD").exists() and "Summary:" not in s.screen.text, "merge Commit finished", timeout=25)
        assert git("show", "-s", "--format=%P").strip() == before + b" " + target
        assert git("show", "HEAD:code.txt") == expected.encode()
        s.finish(); s.expect_terminal_restored()
    (regressions.root / "git-merge-facts.json").write_text(json.dumps({"parents": [before.decode(), target.decode()], "commit": git("rev-parse", "HEAD").strip().decode(), "result_equals_index_and_commit": True, "undo_preserved": True}, indent=2))


def git_merge_external(regressions):
    repo, home, document, _, git = _fixture(regressions, "git-merge-external")
    _, incoming = _diverge(document, git)
    git("switch", "topic"); before = git("rev-parse", "HEAD").strip()
    try:
        git("rebase", "main")
        raise AssertionError("Fixture must produce a real Rebase conflict")
    except subprocess.CalledProcessError as error:
        assert error.returncode == 1
    stages = git("ls-files", "--unmerged"); saved = document.read_bytes()
    with regressions.session("git-merge-external", document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=200, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("Source reopened during native Rebase")
        _operation(s, "Inspect repository operation...")
        s.expect(lambda: "Rebase" in s.screen.text and "Skip: true" in s.screen.text, "actual externally started operation", timeout=20)
        assert git("ls-files", "--unmerged") == stages and document.read_bytes() == saved
        s.snapshot("external-rebase-state"); _conflict(s)
        s.send(b"\x1b[Hdraft "); _operation(s, "Abort...")
        s.expect(lambda: "Unsaved documents" in s.screen.text and "Save copy" in s.screen.text, "Abort reconciles dirty Result", timeout=20)
        s.snapshot("abort-dirty-review"); s.send(b"\x1b")
        s.expect(lambda: "Unsaved documents" not in s.screen.text, "Abort cancelled")
        assert git("ls-files", "--unmerged") == stages and document.read_bytes() == saved
        s.expect_document_focus("dirty Result after cancel"); s.send(b"\x1a")
        _operation(s, "Abort...")
        s.expect(lambda: "Action: Abort Rebase" in s.screen.text and "ORIG_HEAD: " + before.decode() in s.screen.text, "Abort reviews the actual native operation and original HEAD", timeout=20)
        s.send(b"\r")
        s.expect(lambda: not (repo / ".git/rebase-merge").exists() and git("branch", "--show-current").strip() == b"topic" and "┌─Abort Rebase" not in s.screen.text and "incoming zero" in "\n".join(s.screen.lines[12:]), "Abort restored original branch", timeout=25)
        assert git("rev-parse", "HEAD").strip() == before and document.read_text() == incoming
        s.send(b"\x1b[1;5H")
        s.expect(lambda: "Ln 1/61, Col 1/13" in s.screen.lines[-1], "Source navigation and footer reconciled after Abort", timeout=15)
        _operation(s, "Inspect repository operation...")
        s.expect(lambda: "Continue: false" in s.screen.text and "Abort: false" in s.screen.text, "completed operation has no continuation", timeout=20)
        s.snapshot("after-native-abort"); s.finish(); s.expect_terminal_restored()
    (regressions.root / "git-merge-external-facts.json").write_text(json.dumps({"original_branch": "topic", "original_head": before.decode(), "reopened_native_rebase": True, "cancel_preserved_stages_and_disk": True, "abort_restored_branch_and_bytes": True}, indent=2))
