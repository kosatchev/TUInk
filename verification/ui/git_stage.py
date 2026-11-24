"""Stage the pinned saved file from the real keyboard menu, preserving Source and Undo."""

import os
import subprocess
import menus

GIT = b"\x1b[19~"


def git_stage(regressions):
    repository = regressions.root / "git-stage-project"
    repository.mkdir()
    document = repository / "code.txt"
    other = repository / "other.txt"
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
    other.write_text("other base\n", encoding="utf-8")
    git("init", "-b", "main")
    git("config", "core.autocrlf", "false")
    git("add", ".")
    git("commit", "-m", "STAGE_BASE")
    document.write_text("previous stage\n", encoding="utf-8")
    git("add", "code.txt")
    document.write_text("working saved\n", encoding="utf-8")
    other.write_text("other staged\n", encoding="utf-8")
    git("add", "other.txt")
    other.write_text("other working\n", encoding="utf-8")
    head = git("rev-parse", "HEAD")
    other_index = git("show", ":other.txt")

    def actions(session):
        menus.open_path(session, GIT, "Actions for selection", "Stage saved version")
        menus.focus(session, "Stage saved version")
        session.expect(lambda: "File: code.txt" in session.screen.text, "pinned Stage target")

    with regressions.session("git-stage", document, options=["--no-mouse"], timeout=120) as session:
        session.resize(42, 120)
        # Keep the Stage/Undo assertion independent of the clean-buffer external reload policy.
        menus.activate(session, menus.SETTINGS, "Documents", "Auto reload unmodified files")
        menus.open_path(session, menus.SETTINGS, "Documents", "Auto reload unmodified files")
        assert not menus.item(session, "Auto reload unmodified files")[2]
        menus.dismiss(session)
        session.expect(lambda: "working saved" in session.screen.text, "opened Source")
        session.expect_document_focus("Source owns text navigation")
        session.send(b"\x1b[Hdraft ")
        session.expect(lambda: "draft working saved" in session.screen.text, "unsaved buffer")
        session.send(b"\x1bg")
        session.expect(lambda: "Unstaged (2)" in session.screen.text, "saved Git changes loaded", timeout=12)
        session.send(b"\x1b")
        session.expect_document_focus("Stage can be invoked directly from dirty Source")
        actions(session)
        session.snapshot("stage-saved-menu")
        session.resize(12, 38)
        session.expect(lambda: "‹ Back" in session.screen.text and "Stage saved version" in session.screen.text,
                       "compact Stage action")
        menus.focus(session, "Stage saved version")
        session.snapshot("compact-stage-menu")
        session.send(b"\r")
        session.expect(lambda: not menus.menu_open(session), "Stage closes its menu")
        session.resize(42, 120)
        session.expect(lambda: "Staged saved version" in session.screen.text and "draft working saved" in session.screen.text,
                       "Stage completed without saving the dirty buffer", timeout=12)
        session.snapshot("stage-complete")
        assert git("show", ":code.txt") == b"working saved\n"
        assert document.read_bytes() == b"working saved\n"
        assert git("show", ":other.txt") == other_index
        assert git("rev-parse", "HEAD") == head
        session.send(b"\x1a")
        session.expect(lambda: "working saved" in session.screen.text and "draft working saved" not in session.screen.text,
                       "Undo is preserved by Stage")
        session.send(b"\x1b[Hpending ")
        session.expect(lambda: "pending working saved" in session.screen.text, "new dirty buffer")
        document.write_text("second saved\n", encoding="utf-8")
        session.send(b"\x1br")
        session.expect(lambda: "Unstaged (2)" in session.screen.text, "refreshed next saved version", timeout=12)
        actions(session)
        index = (repository / ".git/index").read_bytes()
        document.write_text("third external\n", encoding="utf-8")
        session.send(b"\r")
        session.expect(lambda: "inputs changed" in session.screen.text and "pending working saved" in session.screen.text,
                       "external change revokes the captured Stage", timeout=12)
        session.snapshot("stale-stage-refused")
        assert (repository / ".git/index").read_bytes() == index
        actions(session)
        lock = repository / ".git/index.lock"
        lock.write_text("foreign lock", encoding="utf-8")
        try:
            session.send(b"\r")
            session.expect(lambda: "index is locked" in session.screen.text and "pending working saved" in session.screen.text,
                           "foreign index lock is reported", timeout=12)
            session.snapshot("locked-stage-refused")
            assert lock.read_text(encoding="utf-8") == "foreign lock"
            assert (repository / ".git/index").read_bytes() == index
        finally:
            lock.unlink()
        session.send(b"\x1a")
        session.expect(lambda: "working saved" in session.screen.text and "pending working saved" not in session.screen.text,
                       "Undo survives both failed writes")
        session.finish()

    assert document.read_bytes() == b"third external\n"
    assert other.read_bytes() == b"other working\n"
    assert git("show", ":code.txt") == b"working saved\n"
    assert git("show", ":other.txt") == other_index
    assert git("rev-parse", "HEAD") == head
