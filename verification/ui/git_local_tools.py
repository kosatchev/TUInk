"""G2.10/M6: independent native Git oracles for each local tool."""
import json
import shutil
import termios
from pathlib import Path

import menus
from git_history_actions import _fixture
from git_workflow import GIT
from git_stash import _conflict, _resolve


def _ready(s, title):
    s.expect(lambda: "┌─" + title in s.screen.text and "Reading Git…" not in s.screen.text,
             title + " ready", timeout=30)


def _click(s, needle):
    s.expect(lambda: any(needle in line for line in s.screen.lines) and "Reading Git…" not in s.screen.text, "visible " + needle)
    row = next(i for i, line in enumerate(s.screen.lines) if needle in line)
    column = s.screen.lines[row].index(needle) + 1
    s.mouse(0, row, column); s.mouse(0, row, column, release=True)


def _field(s, label, value):
    s.expect(lambda: any(label in line for line in s.screen.lines), "field " + label)
    row = next(i for i, line in enumerate(s.screen.lines) if label in line)
    column = s.screen.lines[row].index(label) + len(label) + 1
    s.mouse(0, row, column); s.mouse(0, row, column, release=True)
    s.expect(lambda: s.screen.cursor_visible and s.screen.row == row and "Reading Git…" not in s.screen.text, "focused " + label, timeout=25)
    s.send(b"\x01" + str(value).encode())


def _pick(s, label, index):
    s.expect(lambda: any(label in line for line in s.screen.lines) and "Reading Git…" not in s.screen.text, "loaded choice " + label, timeout=25)
    row = next(i for i, line in enumerate(s.screen.lines) if label in line)
    column = s.screen.lines[row].index(label) + len(label) + 2
    s.mouse(0, row, column); s.mouse(0, row, column, release=True)
    s.send(b"\x1b[H" + b"\x1b[B" * index + b"\r")


def _review(s, title):
    _click(s, "[Review]")
    s.expect(lambda: "Reading Git…" not in s.screen.text and "[Review]" not in s.screen.text
             and ("[Apply]" in s.screen.text or "[Export]" in s.screen.text or "[Edit document]" in s.screen.text),
             title + " reviewed before write", timeout=30)


def _apply(s, title, condition, *, export=False):
    _click(s, "[Export]" if export else "[Apply]")
    s.expect(lambda: "┌─" + title not in s.screen.text and condition(), title + " native result", timeout=35)


def _worktree(s, action, path=None, *, branch=None, reason=None):
    title = "Worktree · " + action
    menus.activate(s, GIT, "Worktrees", {"create": "Create...", "prune": "Prune preview..."}.get(action, action.capitalize() + "..."))
    _ready(s, title)
    if action not in ("create", "prune"):
        _pick(s, "Worktree:", 1)
    if path is not None: _field(s, "Destination:" if action != "repair" else "Actual folder:", path)
    if branch is not None: _field(s, "New branch:", branch)
    if reason is not None: _field(s, "Reason:", reason)
    return title


def git_worktrees(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-worktrees")
    linked, moved, repaired = (regressions.root / name for name in ("linked-local", "moved-local", "repaired-local"))
    head = git("rev-parse", "HEAD").strip().decode(); index = (repo / ".git/index").read_bytes()
    with regressions.session("git-worktrees", document, home=home, options=["--theme=cyan"], timeout=260, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("Source before worktrees")
        title = _worktree(s, "create", linked, branch="local-tool")
        _review(s, title); s.snapshot("create-review"); _apply(s, title, lambda: linked.is_dir())
        assert "refs/heads/local-tool" in git("worktree", "list", "--porcelain").decode()
        admin = Path(git("-C", str(linked), "rev-parse", "--absolute-git-dir").strip().decode()); lock = admin / "index.lock"
        lock.write_bytes(b"external operation\n")
        title = _worktree(s, "remove"); _click(s, "[Review]")
        s.expect(lambda: "Worktree administration is locked" in s.screen.text,
                 "linked index lock refuses deletion", timeout=25)
        assert linked.is_dir() and lock.read_bytes() == b"external operation\n"
        s.snapshot("external-index-lock-refused"); s.send(b"\x1b"); lock.unlink()
        title = _worktree(s, "lock", reason="Retain folder"); _review(s, title)
        _apply(s, title, lambda: b"locked Retain folder" in git("worktree", "list", "--porcelain"))
        title = _worktree(s, "move", moved); _click(s, "[Review]")
        s.expect(lambda: "Unlock this worktree" in s.screen.text, "locked move refused", timeout=25)
        assert linked.is_dir() and not moved.exists(); s.snapshot("locked-move-refused"); s.send(b"\x1b")
        title = _worktree(s, "unlock"); _review(s, title)
        _apply(s, title, lambda: b"locked" not in git("worktree", "list", "--porcelain"))
        title = _worktree(s, "move", moved); _review(s, title)
        s.resize(8, 30); s.snapshot("compact-worktree-review"); s.resize(42, 120)
        _apply(s, title, lambda: moved.is_dir() and not linked.exists())
        moved.rename(repaired)
        title = _worktree(s, "repair", repaired); _review(s, title)
        _apply(s, title, lambda: str(repaired).encode() in git("worktree", "list", "--porcelain"))
        title = _worktree(s, "remove"); _review(s, title); s.snapshot("remove-exact-folder")
        _apply(s, title, lambda: not repaired.exists())
        assert git("rev-parse", "local-tool").strip().decode() == head
        title = _worktree(s, "create", linked, branch="prune-local"); _review(s, title); _apply(s, title, linked.is_dir)
        shutil.rmtree(linked)
        before = git("worktree", "list", "--porcelain")
        title = _worktree(s, "prune"); _review(s, title); s.snapshot("prune-preview"); s.send(b"\x1b")
        assert git("worktree", "list", "--porcelain") == before
        title = _worktree(s, "prune"); _review(s, title)
        _apply(s, title, lambda: str(linked).encode() not in git("worktree", "list", "--porcelain"))
        assert git("rev-parse", "HEAD").strip().decode() == head and (repo / ".git/index").read_bytes() == index
        assert document.read_text() == original
        menus.activate(s, GIT, "Worktrees", "List / Open...")
        s.expect(lambda: "Worktrees · 1" in s.screen.text and "Enter Open folder" in s.screen.text, "shared worktree text list", timeout=25)
        s.snapshot("worktrees-final"); s.finish(); s.expect_terminal_restored()
    (regressions.root / "git-worktrees-facts.json").write_text(json.dumps({"head": head, "native_create_lock_move_repair_remove_prune": True, "locked_move_and_preview_cancel_preserved_data": True}, indent=2))


def git_patches(regressions):
    facts = []
    for scope, label in enumerate(("Working tree", "Index", "Both")):
        repo, home, document, original, git = _fixture(regressions, "git-patch-" + str(scope))
        changed = original.replace("line 0\n", "PATCHED_SOURCE\n"); document.write_text(changed)
        payload = git("diff", "--binary", "--full-index", "--no-ext-diff", "--no-textconv", "--no-color", "--")
        incoming = regressions.root / ("incoming-" + str(scope) + ".patch"); incoming.write_bytes(payload)
        outgoing = regressions.root / ("outgoing-" + str(scope) + ".patch")
        with regressions.session("git-patch-" + str(scope), document, home=home, options=["--theme=cyan"], timeout=220, terminal_baud=termios.B38400) as s:
            s.resize(42, 120); s.expect_document_focus("patch Source")
            if scope == 0:
                menus.activate(s, GIT, "Patches", "Export patch..."); _ready(s, "Export patch"); _field(s, "Patch file:", outgoing)
                _review(s, "Export patch"); s.snapshot("exact-export-review"); _apply(s, "Export patch", outgoing.is_file, export=True)
                assert outgoing.read_bytes() == payload
            git("restore", "code.txt")
            menus.activate(s, GIT, "Patches", "Import patch..."); _ready(s, "Import patch"); _field(s, "Patch file:", incoming); _pick(s, "Target:", scope)
            _review(s, "Import patch"); s.snapshot("import-" + label)
            if scope == 2:
                incoming.write_bytes(payload + b"changed input\n"); _click(s, "[Apply]")
                s.expect(lambda: "Review again" in s.screen.text or "changed" in s.screen.text.lower(), "stale patch input refused", timeout=30)
                assert document.read_text() == original and git("show", ":code.txt").decode() == original
                s.send(b"\x1b"); incoming.write_bytes(payload)
                menus.activate(s, GIT, "Patches", "Import patch..."); _ready(s, "Import patch"); _field(s, "Patch file:", incoming); _pick(s, "Target:", scope); _review(s, "Import patch")
            _click(s, "[Preview Diff]")
            s.expect(lambda: "Patch preview" in s.screen.text and "F8 Apply" in s.screen.text, "shared patch file accordion", timeout=25)
            s.send(b"\r"); s.expect(lambda: "PATCHED_SOURCE" in s.screen.text, "expanded native patch preview", timeout=25)
            s.snapshot("shared-diff-" + label)
            menus.activate(s, GIT, "Actions for selection", "Apply patch...")
            s.expect(lambda: "┌─Apply patch" in s.screen.text and "[Continue]" in s.screen.text, "explicit patch confirmation", timeout=25)
            _click(s, "[Continue]")
            s.expect(lambda: "┌─Apply patch" not in s.screen.text and document.read_text() == (original if scope == 1 else changed)
                     and git("show", ":code.txt").decode() == (original if scope == 0 else changed), "native scope independently verified", timeout=35)
            s.finish(after_git=True); s.expect_terminal_restored()
        facts.append({"scope": label, "exact_index_and_working_bytes": True, "shared_preview": True})
    (regressions.root / "git-patches-facts.json").write_text(json.dumps(facts, indent=2))


def git_ignore(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-ignore")
    rules = repo / "nested/.gitignore"; rules.parent.mkdir(); rules.write_bytes(b"\xef\xbb\xbf# retained\r\n")
    target = rules.parent / "[draft] !.txt"; target.write_text("keep\n")
    expected = "\ufeff# retained\r\n/\\[draft\\]\\ \\!.txt\r\n"
    with regressions.session("git-ignore", document, home=home, options=["--theme=cyan"], timeout=150, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("Source before ignore")
        menus.activate(s, GIT, "Add to .gitignore..."); _ready(s, "Add to .gitignore")
        _field(s, "Ignore path:", "nested/[draft] !.txt"); _field(s, "Rules file:", rules)
        _click(s, "[Review]"); s.expect(lambda: "[Edit document]" in s.screen.text and "Pattern:" in s.screen.text, "escaped literal rule review", timeout=25)
        s.snapshot("literal-ignore-review"); _click(s, "[Edit document]")
        s.expect(lambda: "Ignore rule inserted" in s.screen.text, "ordinary unsaved rules Source", timeout=25)
        assert rules.read_bytes() == b"\xef\xbb\xbf# retained\r\n"
        s.send(b"\x1a"); s.save(rules, b"\xef\xbb\xbf# retained\r\n", "Undo removes only the inserted rule")
        s.send(b"\x19"); s.save(rules, expected.encode(), "Redo and Save use the existing format")
        assert rules.read_bytes() == expected.encode()
        assert git("check-ignore", "nested/[draft] !.txt").strip() == b"nested/[draft] !.txt"
        config = (repo / ".git/config").read_bytes()
        menus.activate(s, GIT, "Add to .gitignore..."); _ready(s, "Add to .gitignore"); _field(s, "Ignore path:", ".git/config")
        _click(s, "[Review]"); s.expect(lambda: "[Edit document]" not in s.screen.text and "Reading Git…" not in s.screen.text
            and any(word in s.screen.text.lower() for word in ("metadata", "administration")), "metadata ignore refused", timeout=25)
        assert (repo / ".git/config").read_bytes() == config
        s.snapshot("unsafe-ignore-refused"); s.send(b"\x1b"); s.expect(lambda: "┌─Add to .gitignore" not in s.screen.text, "ignore dialog closed before quit"); assert rules.read_bytes() == expected.encode()
        s.finish(); s.expect_terminal_restored()
    (regressions.root / "git-ignore-facts.json").write_text(json.dumps({"literal_native_match": True, "undo_redo_save_preserved_bom_crlf": True, "unsafe_rule_refused": True}, indent=2))


def git_bisect(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-bisect")
    ids = [git("rev-parse", "HEAD").strip().decode()]
    for i in range(1, 7):
        (repo / "probe.txt").write_text("version " + str(i) + "\n"); git("add", "probe.txt"); git("commit", "-m", "VERSION " + str(i)); ids.append(git("rev-parse", "HEAD").strip().decode())
    with regressions.session("git-bisect", document, home=home, options=["--theme=cyan"], timeout=240, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("Source before manual Bisect"); s.send(b"BUFFER ")
        menus.activate(s, GIT, "Bisect", "Start..."); _ready(s, "Bisect · start"); _field(s, "Good:", ids[0]); _field(s, "Bad:", ids[-1]); _review(s, "Bisect · start"); _click(s, "[Apply]")
        s.expect(lambda: "Unsaved documents" in s.screen.text and "Save copy" in s.screen.text, "Bisect reconciles Source", timeout=25)
        s.send(b"\x1b"); s.expect(lambda: "Unsaved documents" not in s.screen.text, "cancel dirty Bisect")
        assert not (repo / ".git/BISECT_START").exists() and git("rev-parse", "HEAD").strip().decode() == ids[-1]
        s.send(b"\x1a")
        menus.activate(s, GIT, "Bisect", "Start..."); _ready(s, "Bisect · start"); _field(s, "Good:", ids[0]); _field(s, "Bad:", ids[-1]); _review(s, "Bisect · start")
        s.snapshot("bisect-boundaries"); _apply(s, "Bisect · start", lambda: (repo / ".git/BISECT_START").exists())
        marks = []
        for _ in range(7):
            log = (repo / ".git/BISECT_LOG").read_text()
            if "# first bad commit:" in log.replace("# first 'bad' commit:", "# first bad commit:"): break
            candidate = git("rev-parse", "HEAD").strip().decode(); action = "bad" if ids.index(candidate) >= 3 else "good"; marks.append({"candidate": candidate, "mark": action})
            menus.activate(s, GIT, "Bisect", action.capitalize() + "..."); _ready(s, "Bisect · " + action); _review(s, "Bisect · " + action)
            _apply(s, "Bisect · " + action, lambda: (repo / ".git/BISECT_LOG").read_text() != log)
        assert "# first bad commit: [" + ids[3] + "]" in (repo / ".git/BISECT_LOG").read_text().replace("# first 'bad' commit:", "# first bad commit:")
        menus.activate(s, GIT, "Bisect", "Status..."); s.expect(lambda: ids[3] in s.screen.text and "first bad" in s.screen.text.lower(), "known culprit in native Bisect status", timeout=25)
        s.snapshot("known-first-bad")
        menus.activate(s, GIT, "Bisect", "Reset..."); _ready(s, "Bisect · reset"); _review(s, "Bisect · reset")
        _apply(s, "Bisect · reset", lambda: not (repo / ".git/BISECT_START").exists() and git("rev-parse", "HEAD").strip().decode() == ids[-1])
        assert git("branch", "--show-current").strip() == b"main" and document.read_text() == original
        s.finish(); s.expect_terminal_restored()
    (regressions.root / "git-bisect-facts.json").write_text(json.dumps({"culprit": ids[3], "restored": ids[-1], "marks": marks, "dirty_cancel_preserved_head": True}, indent=2))


def git_commit_series(regressions):
    repo, home, document, original, git = _fixture(regressions, "git-commit-series")
    base = git("rev-parse", "HEAD").strip().decode(); git("switch", "-c", "sender")
    incoming = original.replace("line 0\n", "SERIES_INCOMING\n"); document.write_text(incoming)
    git("-c", "user.name=Series Author One", "-c", "user.email=one@example.invalid", "commit", "-am", "SERIES ONE\n\nFirst message body α")
    first = git("rev-parse", "HEAD").strip().decode(); (repo / "second.txt").write_text("second commit\n"); git("add", "second.txt")
    git("-c", "user.name=Series Author Two", "-c", "user.email=two@example.invalid", "commit", "-m", "SERIES TWO\n\nSecond message body")
    sender = git("rev-parse", "HEAD").strip().decode(); tree = git("rev-parse", "HEAD^{tree}")
    expected_messages = git("log", "--reverse", "--format=%an%x00%ae%x00%aI%x00%B", base + "..HEAD")
    mailbox = regressions.root / "reviewed-commits.mbox"
    with regressions.session("git-series-export", document, home=home, options=["--theme=cyan"], timeout=150, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("series sender Source")
        menus.activate(s, GIT, "Patches", "Export commits..."); _ready(s, "Export commits")
        _field(s, "Patch file:", mailbox); _field(s, "After:", base); _field(s, "Through:", sender)
        _review(s, "Export commits"); s.snapshot("authors-messages-range")
        _apply(s, "Export commits", mailbox.is_file, export=True); assert git("rev-parse", "HEAD").strip().decode() == sender
        s.finish(); s.expect_terminal_restored()
    git("switch", "main")
    with regressions.session("git-series-apply", document, home=home, options=["--theme=cyan"], timeout=160, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("series receiver Source")
        menus.activate(s, GIT, "Patches", "Apply commit series..."); _ready(s, "Apply commit series"); _field(s, "Patch file:", mailbox)
        _review(s, "Apply commit series"); s.snapshot("mailbox-review")
        _apply(s, "Apply commit series", lambda: git("rev-parse", "HEAD^{tree}") == tree)
        assert git("log", "--reverse", "--format=%an%x00%ae%x00%aI%x00%B", base + "..HEAD") == expected_messages
        assert git("rev-list", "--count", base + "..HEAD").strip() == b"2"
        s.finish(after_git=True); s.expect_terminal_restored()
    git("reset", "--hard", base); document.write_text(original.replace("line 0\n", "SERIES_RECEIVER\n")); git("commit", "-am", "DIVERGENT RECEIVER")
    receiver = git("rev-parse", "HEAD").strip().decode(); receiver_text = document.read_text()
    with regressions.session("git-series-conflict", document, home=home, options=["--theme=cyan"], timeout=180, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("conflicting receiver Source")
        menus.activate(s, GIT, "Patches", "Apply commit series..."); _ready(s, "Apply commit series"); _field(s, "Patch file:", mailbox); _review(s, "Apply commit series")
        _click(s, "[Apply]"); s.expect(lambda: "unresolved paths" in s.screen.text and "┌─Apply commit series" not in s.screen.text, "native AM uses common conflict list", timeout=35)
        assert (repo / ".git/rebase-apply/applying").exists(); assert git("ls-files", "--unmerged")
        s.snapshot("am-common-conflicts"); s.finish(); s.expect_terminal_restored()
    with regressions.session("git-series-resume", document, home=home, options=["--theme=cyan"], timeout=180, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("reopened native AM")
        _conflict(s); _resolve(s, document, incoming, "Use incoming block")
        (repo / ".git/info/exclude").write_text("second.txt\n"); protected = repo / "second.txt"; protected.write_text("precious ignored\n")
        menus.activate(s, GIT, "Current operation", "Continue...")
        s.expect(lambda: "Untracked or ignored data" in s.screen.text, "reopened AM protects the next message's ignored destination", timeout=25)
        assert protected.read_text() == "precious ignored\n" and git("rev-parse", "HEAD").strip().decode() == receiver
        s.snapshot("am-ignored-future-refused"); protected.unlink()
        menus.activate(s, GIT, "Current operation", "Continue...")
        s.expect(lambda: "[Continue]" in s.screen.text and "┌─Continue" in s.screen.text, "AM Continue reviewed", timeout=25)
        _click(s, "[Continue]"); s.expect(lambda: "┌─Continue" not in s.screen.text and not (repo / ".git/rebase-apply").exists() and (repo / "second.txt").is_file(), "reopened AM continued both messages", timeout=35)
        assert git("rev-parse", "HEAD~2").strip().decode() == receiver
        assert git("show", "-s", "--format=%an").strip() == b"Series Author Two" and document.read_text() == incoming
        s.snapshot("am-resumed"); s.finish(after_git=True); s.expect_terminal_restored()
    git("reset", "--hard", receiver)
    with regressions.session("git-series-abort", document, home=home, options=["--theme=cyan"], timeout=180, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("Abort receiver Source")
        menus.activate(s, GIT, "Patches", "Apply commit series..."); _ready(s, "Apply commit series"); _field(s, "Patch file:", mailbox); _review(s, "Apply commit series"); _click(s, "[Apply]")
        s.expect(lambda: "unresolved paths" in s.screen.text, "second AM conflict", timeout=35)
        menus.activate(s, GIT, "Current operation", "Abort...")
        s.expect(lambda: "[Continue]" in s.screen.text and "┌─Abort" in s.screen.text, "AM Abort reviewed", timeout=25)
        _click(s, "[Continue]"); s.expect(lambda: "┌─Abort" not in s.screen.text and not (repo / ".git/rebase-apply").exists() and document.read_text() == receiver_text, "Abort restored original receiver", timeout=35)
        assert git("rev-parse", "HEAD").strip().decode() == receiver and git("branch", "--show-current").strip() == b"main"
        assert git("show", ":code.txt").decode() == receiver_text
        s.snapshot("am-aborted"); s.finish(); s.expect_terminal_restored()
    (regressions.root / "git-commit-series-facts.json").write_text(json.dumps({"sender": sender, "receiver": receiver, "exact_authors_dates_messages_trees": True, "conflict_restart_continue_and_abort": True}, indent=2))
