"""Optional in-memory save versions through the real terminal and process restart."""

import os
import subprocess
import menus


def _click(session, label, *, palette=False):
    def matches():
        return [(i, row) for i, row in enumerate(session.screen.lines)
                if label in (row[:30] if palette else row)]
    session.expect(lambda: bool(matches()), "visible " + label)
    row, text = matches()[0]
    column = text.index(label) + 2
    session.mouse(0, row, column); session.mouse(0, row, column, release=True)


def _toggle(session):
    menus.activate(session, menus.SETTINGS, "Documents", "Local history (session)")
    session.expect(lambda: "Session local history" in session.screen.text, "local history setting acknowledged")


def _history(session):
    from run import activate_menu_item
    activate_menu_item(session, b"\x1bv", "History", b"h")
    session.expect(lambda: "Compare:" in session.screen.text, "History palette")


def session_history(regressions):
    document = regressions.fixture("session-history-source", "base\n")
    with regressions.session("session-history", document, max_heap_mb=128, timeout=85) as session:
        session.resize(42, 120)
        assert "[LOCAL]" not in session.screen.text
        _toggle(session); _history(session)
        session.expect(lambda: "[LOCAL] Opened" in session.screen.text, "opening version outside Git")
        session.snapshot("opening-version")
        session.send(b"\x1b\x1b[200~saved \x1b[201~")
        session.save(document, "saved base\n", "successful Save adds a local version")
        session.expect(lambda: "[LOCAL] Saved" in session.screen.text, "saved version in History")
        session.send(b"\x1b[200~draft \x1b[201~")
        session.expect(lambda: "saved draft base" in session.screen.text, "unsaved Source")
        _history(session); _click(session, "[LOCAL] Opened", palette=True); session.send(b"\r")
        session.expect(lambda: "- base" in session.screen.text and "+ saved draft base" in session.screen.text,
                       "opening version compared with captured current buffer")
        session.snapshot("diff-to-current")
        from run import diff_layout
        diff_layout(session, "Parallel")
        session.expect(lambda: "Before" in session.screen.text and "After" in session.screen.text,
                       "local Diff reuses global Parallel layout")
        diff_layout(session, "Unified")
        session.send(b"\x17"); _history(session)
        _click(session, "[LOCAL] Saved", palette=True); session.send(b"m\r")
        session.expect(lambda: "- base" in session.screen.text and "+ saved base" in session.screen.text
                       and "+ saved draft base" not in session.screen.text,
                       "save compared with preceding opening version")
        session.snapshot("diff-to-previous")
        session.send(b"\x17"); _history(session)
        _click(session, "[LOCAL] Opened", palette=True); session.send(b"a")
        _click(session, "[LOCAL] Saved", palette=True); session.send(b"b")
        session.expect(lambda: "[LOCAL] L1 → [LOCAL] L2" in session.screen.text
                       and "+ saved base" in session.screen.text, "explicit local A/B pair")
        session.snapshot("marked-local-pair")
        session.send(b"\x17")
        session.send(b"\x1b[27u")
        session.send(b"\x1a")
        session.expect(lambda: "saved base" in session.screen.text and "saved draft base" not in session.screen.text,
                       "Save checkpoints do not add Undo steps")
        session.send(b"\x1a")
        session.expect(lambda: "saved base" not in session.screen.text and "draft base" not in session.screen.text,
                       "Undo returns to opening state before the new branch")
        session.send(b"\x1b[200~branch \x1b[201~")
        session.save(document, "branch base\n", "saving a branch after Undo")
        _history(session)
        session.expect(lambda: "L3 ·" in session.screen.text and "↰ L1" in session.screen.text,
                       "save order and known source are shown independently")
        session.snapshot("branch-provenance")
        _click(session, "[LOCAL] Opened", palette=True); session.send(b"\r")
        session.expect(lambda: "Previous local version is unavailable" in session.screen.text,
                       "an absent predecessor is never replaced by empty text")
        session.snapshot("missing-predecessor")
        session.send(b"\x1b[27u")
        session.send(b"\x13")  # A clean Save has no dirty-frame acknowledgement boundary.
        _history(session)
        session.expect(lambda: "L4 ·" in session.screen.text and "L3 ·" in session.screen.text,
                       "equal content retains separate save identities")
        session.send(b"\x1b[27u\x1a")
        session.expect(lambda: "branch base" not in session.screen.text, "repeated Saves do not add Undo steps")
        session.send(b"\x19")
        session.expect(lambda: "branch base" in session.screen.text and "*" not in session.screen.lines[0], "Redo restores the saved branch")
        home = session.home
        session.finish()
    settings = home / ".config/tuink/tuink.properties"
    assert "ui.localHistory=true" in settings.read_text(encoding="iso-8859-1")
    with regressions.session("session-history-restarted", document, home=home, max_heap_mb=128, timeout=40) as session:
        session.resize(42, 120); _history(session)
        session.expect(lambda: "[LOCAL] Opened" in session.screen.text, "new opening version after restart")
        assert "[LOCAL] Saved" not in session.screen.text, session.screen.text
        assert session.screen.text.count("[LOCAL] Opened") == 1, session.screen.text
        session.snapshot("restart-has-no-old-saves")
        _toggle(session)
        session.expect(lambda: "[LOCAL]" not in session.screen.text, "disable releases snapshots and hides History outside Git")
        session.finish()
    assert "ui.localHistory=false" in settings.read_text(encoding="iso-8859-1")
    assert document.read_text(encoding="utf-8") == "branch base\n"

    repository = regressions.root / "session-history-project"
    repository.mkdir(); tracked = repository / "tracked.txt"; tracked.write_text("tracked\n", encoding="utf-8")
    environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    environment.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(repository / "no-config"))

    def git(*args):
        return subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                               "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(repository / "no-hooks"), *args],
                              cwd=repository, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              check=True, timeout=15).stdout

    git("init", "-b", "main"); git("add", "."); git("commit", "-m", "SESSION_GIT_BASE")
    index = (repository / ".git/index").read_bytes(); head = git("rev-parse", "HEAD")
    with regressions.session("session-history-git", tracked, max_heap_mb=128, timeout=55) as session:
        session.resize(42, 120); _toggle(session)
        session.send(b"\x1b[200~local \x1b[201~")
        session.save(tracked, "local tracked\n", "saving tracked file creates a local version")
        _history(session)
        session.expect(lambda: "SESSION_GIT_BASE" in session.screen.text and "[LOCAL] Saved" in session.screen.text,
                       "local versions and Git commits coexist")
        _click(session, "[LOCAL] Saved", palette=True); session.send(b"a")
        _click(session, "SESSION_GIT_BASE", palette=True); session.send(b"b")
        session.expect(lambda: "- local tracked" in session.screen.text and "+ tracked" in session.screen.text,
                       "local-to-Git marked comparison")
        session.snapshot("local-to-git")
        session.finish()
    assert tracked.read_text(encoding="utf-8") == "local tracked\n"
    assert (repository / ".git/index").read_bytes() == index and git("rev-parse", "HEAD") == head
