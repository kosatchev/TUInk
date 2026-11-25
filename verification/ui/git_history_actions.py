"""G2.4 and M2: inspect/filter real history and finish Switch → partial Stage → Commit → Amend."""
import json
import os
import subprocess
import menus
from git_workflow import GIT, open_commit
from git_refs import _choose, _dialog, _source
from markdown_preview import preview_selected
from notes import _vault, _raw


def _fixture(regressions, name):
    repo = regressions.root / (name + "-project"); repo.mkdir()
    home = regressions.root / (name + "-home"); home.mkdir()
    env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
    env.update(HOME=str(home), XDG_CONFIG_HOME=str(home / ".config"), GIT_CONFIG_NOSYSTEM="1")
    def git(*args):
        return subprocess.run(["git", "--no-optional-locks", *args], cwd=repo, env=env,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=15).stdout
    document = repo / "code.txt"
    original = "".join("line " + str(i) + "\n" for i in range(24))
    document.write_text(original)
    git("init", "-b", "main"); git("config", "user.name", "History Author"); git("config", "user.email", "history@example.invalid")
    git("config", "commit.gpgsign", "false"); git("config", "tag.gpgsign", "false"); git("config", "core.autocrlf", "false")
    git("add", "."); git("commit", "-m", "HISTORY_BASE\n\nComplete message with searchable needle α")
    return repo, home, document, original, git


def git_history_actions(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-history-actions")
    base = git("rev-parse", "HEAD").strip().decode()
    document.write_text(original.replace("line 0\n", "committed first\n")); git("commit", "-am", "HISTORY_NEXT\n\n" + "\n".join("Full message line " + str(i) for i in range(1000)) + "\nlong-tail-needle")
    head = git("rev-parse", "HEAD").strip().decode(); index = (repo / ".git/index").read_bytes()
    with regressions.session("git-history-actions", document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=180) as s:
        s.resize(42, 120); s.expect_document_focus("history Source")
        menus.activate(s, GIT, "Actions for selection", "Commit details")
        s.expect(lambda: "Committer:" in s.screen.text and head in s.screen.text, "full commit metadata", timeout=12)
        s.snapshot("commit-details"); s.send(b"\x06long-tail-needle\r")
        s.expect(lambda: "long-tail-needle" in s.screen.text and "Full message line 999" in s.screen.text, "Find reaches full long message", timeout=12)
        s.snapshot("long-message-find"); s.send(b"\x1b"); s.expect(lambda: "Find:" not in s.screen.text, "details search closed")
        s.send(b"\x17"); s.expect_document_focus("back to Source")
        menus.activate(s, GIT, "Inspect history", "Compare trees...")
        s.expect(lambda: "Before:" in s.screen.text and "After:" in s.screen.text, "two immutable trees")
        s.send(b"\x01" + base.encode() + b"\t\x01" + head.encode() + b"\t\r")
        s.expect(lambda: "committed trees" in s.screen.text and "code.txt" in s.screen.text, "tree file list", timeout=12)
        s.send(b"\r"); s.expect(lambda: "committed first" in s.screen.text, "expanded shared Diff", timeout=12)
        s.snapshot("tree-diff"); s.send(b"\x17"); s.expect_document_focus("Source after trees")
        menus.activate(s, GIT, "Inspect history", "Blame column")
        s.expect(lambda: "History Author" in s.screen.text and head[:7] in s.screen.text, "native line authorship", timeout=12)
        s.snapshot("blame"); s.send(b"\x1b[Hunsaved\r")
        s.expect(lambda: "Uncommitted" in s.screen.text and "History Author" in s.screen.text, "unsaved lines are not attributed", timeout=12)
        s.snapshot("blame-unsaved")
        menus.activate(s, GIT, "Inspect history", "Show line commit")
        s.expect(lambda: "Original: code.txt:" in s.screen.text and "Committer:" in s.screen.text, "line commit details", timeout=12)
        s.snapshot("line-details"); s.send(b"\x17"); s.expect_document_focus("Source after line details")
        menus.activate(s, GIT, "Inspect history", "Open previous revision")
        s.expect(lambda: "Previous file revision" in s.screen.text and "line 0" in s.screen.text, "immutable previous revision", timeout=12)
        s.snapshot("previous-revision")
        menus.activate(s, GIT, "Actions for selection", "Compare version to HEAD...")
        s.expect(lambda: "Before:" in s.screen.text, "previous revision comparison")
        s.send(b"\t\t\r"); s.expect(lambda: "committed trees" in s.screen.text, "previous revision uses shared Diff", timeout=12)
        s.send(b"\r"); s.expect(lambda: "committed first" in s.screen.text, "previous revision expanded", timeout=12)
        s.snapshot("previous-diff"); s.send(b"\x17"); s.send(b"\x17"); s.expect_document_focus("Source after previous revision")
        menus.activate(s, menus.VIEW, "Palette layout", "Single")
        menus.activate(s, GIT, "File history")
        s.expect(lambda: "Diff to current" in s.screen.text, "file history palette", timeout=12)
        menus.activate(s, GIT, "Inspect history", "History filters...")
        s.expect(lambda: "Text/hash:" in s.screen.text and "Through:" in s.screen.text, "history filters form")
        s.send(b"no-such-message\t\t\t\t\t\r")
        s.expect(lambda: "no-such-message" in s.screen.text and "Text/hash:" not in s.screen.text, "visible filter summary", timeout=12)
        s.snapshot("filtered-history")
        menus.activate(s, GIT, "Inspect history", "Clear history filters")
        s.expect(lambda: "no-such-message" not in s.screen.text, "filters cleared", timeout=12)
        assert git("rev-parse", "HEAD").strip().decode() == head
        assert (repo / ".git/index").read_bytes() == index
        assert document.read_text() == original.replace("line 0\n", "committed first\n")
    (regressions.root / "git-history-actions-facts.json").write_text(json.dumps({"base": base, "head": head, "inspection_kept_index_and_disk": True}, indent=2))


def _setting(s, label, enabled):
    _, _, checked = menus.open_item(s, menus.SETTINGS, label)
    if checked != enabled:
        menus.focus(s, menus.menu_path(label)[-1]); s.send(b"\r")
        s.expect(lambda: not menus.menu_open(s), "keyboard preference applied")
    else:
        menus.dismiss(s)


def git_milestone_m2(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-milestone-m2")
    _vault(repo); (repo / "notes/m2.md").write_bytes(_raw("M2 retained note", "M2_NOTE_BODY"))
    preview = repo / "retained.md"; preview.write_text("# M2 retained preview\n\nM2_PREVIEW_BODY\n")
    git("add", "."); git("commit", "-m", "M2_CONTEXT"); git("branch", "topic")
    with regressions.session("git-milestone-m2", document, home=home, options=["--no-mouse", "--theme=cyan"], timeout=180) as s:
        s.resize(42, 120); s.expect_document_focus("M2 Source")
        menus.activate(s, menus.SETTINGS, "Documents", "Auto reload unmodified files")
        s.send(b"\x0f\x0c" + str(preview).encode() + b"\r")
        s.expect(lambda: "M2_PREVIEW_BODY" in s.screen.text, "second document opened", timeout=12)
        if preview_selected(s.screen.text):
            s.send(b"\x10"); s.expect_document_focus("Markdown Source")
        _setting(s, "Open both Markdown tabs", True)
        _setting(s, "Open Markdown in Preview", False)
        _setting(s, "Replace Markdown tab on Ctrl+P", False)
        s.send(b"\x10"); s.expect(lambda: preview_selected(s.screen.text) and "M2_PREVIEW_BODY" in s.screen.text, "retained Preview", timeout=12)
        s.send(b"\x1b[27;5;9~"); s.expect(lambda: "line 0" in s.screen.text and not preview_selected(s.screen.text), "code Source with other views retained")
        _choose(s, "topic"); _dialog(s, "Switch branch"); s.send(b"\r")
        s.expect(lambda: "Target:" not in s.screen.text and git("branch", "--show-current").strip() == b"topic", "verified Switch", timeout=15)
        _source(s)
        saved = original.replace("line 0\n", "FIRST\n").replace("line 23\n", "LAST\n"); document.write_text(saved)
        menus.activate(s, GIT, "Refresh")
        s.expect(lambda: "Unstaged (1)" in s.screen.text, "refreshed external working change", timeout=12)
        menus.activate(s, GIT, "Actions for selection", "Open Diff")
        s.expect(lambda: "Index → Working tree" in s.screen.text and "FIRST" in s.screen.text, "saved two-hunk Diff", timeout=12)
        s.send(b"\x06FIRST\r\x1b"); s.expect(lambda: not any("Find:" in line[31:] for line in s.screen.lines), "Diff search closed")
        menus.activate(s, GIT, "Actions for selection", "Stage current hunk...")
        s.expect(lambda: "Changed lines:" in s.screen.text and "Reading Git" not in s.screen.text, "partial Stage confirmation", timeout=12)
        s.send(b"\r"); s.expect(lambda: "Changed lines:" not in s.screen.text, "partial Stage finished", timeout=15)
        staged = original.replace("line 0\n", "FIRST\n"); assert git("show", ":code.txt") == staged.encode()
        open_commit(s); s.send(b"M2 PARTIAL\t\t\r")
        s.expect(lambda: "Summary:" not in s.screen.text and git("show", "-s", "--format=%s").strip() == b"M2 PARTIAL", "partial Commit verified", timeout=15)
        old = git("rev-parse", "HEAD"); parents = git("show", "-s", "--format=%P"); tree = git("rev-parse", "HEAD^{tree}")
        assert git("show", "HEAD:code.txt") == staged.encode()
        menus.activate(s, GIT, "Amend HEAD...")
        s.expect(lambda: "Replace HEAD:" in s.screen.text and "Reading Git" not in s.screen.text and s.screen.cursor_visible and "Summary:" in s.screen.lines[s.screen.row], "Amend ready", timeout=12)
        s.snapshot("amend-ready"); s.send(b"\x01M2 AMENDED\t\t\r")
        s.expect(lambda: "Summary:" not in s.screen.text and git("show", "-s", "--format=%s").strip() == b"M2 AMENDED", "Amend verified", timeout=15)
        assert old != git("rev-parse", "HEAD")
        assert parents == git("show", "-s", "--format=%P") and tree == git("rev-parse", "HEAD^{tree}")
        assert git("show", "HEAD:code.txt") == staged.encode() and document.read_text() == saved
        assert git("diff", "--cached", "--name-only") == b"" and b"LAST" in git("diff")
        s.snapshot("m2-complete"); s.send(b"\x17\x1b[27;5;9~"); s.expect_document_focus("code Source after M2")
        menus.activate(s, GIT + b"\x1b[C", "Focus notes overview")
        s.expect(lambda: "All notes (1)" in s.screen.text and "M2 retained note" in s.screen.text, "Notes retained across M2", timeout=12)
        s.snapshot("m2-notes"); s.send(b"\x1b"); s.send(b"\x1b[27;5;9~\x1b[27;5;9~")
        s.expect(lambda: preview_selected(s.screen.text) and "M2_PREVIEW_BODY" in s.screen.text, "second Source and Preview retained across M2", timeout=12)
        s.snapshot("m2-retained-preview")
        facts = {"branch": "topic", "retained_sources": 2, "retained_preview": True, "notes": 1, "before_amend": old.decode().strip(), "after_amend": git("rev-parse", "HEAD").decode().strip(), "parents": parents.decode().strip(), "tree": tree.decode().strip(), "committed": staged, "working": saved}
    (regressions.root / "git-milestone-m2-facts.json").write_text(json.dumps(facts, indent=2))
