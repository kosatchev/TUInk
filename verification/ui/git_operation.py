"""Bounded live process diagnostics, explicit log snapshots and Stop through F8."""

import os
import shlex
import subprocess
import menus

GIT = b"\x1b[19~"


def git_operation(regressions):
    repository = regressions.root / "git-operation-project"
    repository.mkdir()
    control = regressions.root / "git-operation-control"
    control.mkdir()
    document = repository / "code.txt"
    ready, release, mode = (control / name for name in ("ready", "release", "mode"))
    environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    environment.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(control / "no-global-config"))

    def git(*args):
        return subprocess.run(
            ["git", "--no-optional-locks", "-c", "user.name=Fixture", "-c",
             "user.email=fixture@example.invalid", "-c", "commit.gpgsign=false",
             "-c", "core.hooksPath=" + str(control / "no-hooks"), *args],
            cwd=repository, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            check=True, timeout=15).stdout

    document.write_text("base\n", encoding="utf-8")
    (repository / ".gitattributes").write_text("code.txt filter=controlled\n", encoding="utf-8")
    git("init", "-b", "main")
    git("config", "core.autocrlf", "false")
    git("config", "core.hooksPath", str(control / "no-hooks"))
    git("add", ".")
    git("commit", "-m", "OPERATION_BASE")
    script = control / "filter.sh"
    script.write_text(
        '#!/bin/sh\nif test "$GIT_OPTIONAL_LOCKS" = 1; then\n'
        f"read -r mode < {shlex.quote(str(mode))}\n"
        'if test "$mode" = fail; then printf "CONTROLLED_REFUSAL\\n" >&2; exit 7; fi\n'
        'if test "$mode" = hold; then\n'
        'i=0; while test $i -lt 10000; do printf "diagnostic-%s\\n" "$i" >&2; i=$((i+1)); done\n'
        'printf "DIAGNOSTICS_READY\\n" >&2\n'
        f": > {shlex.quote(str(ready))}\n"
        f"while test ! -f {shlex.quote(str(release))}; do sleep 0.01; done\n"
        'printf "OPERATION_FINISHED\\n" >&2\nfi\nfi\ncat\n', encoding="utf-8")
    script.chmod(0o700)
    git("config", "filter.controlled.clean", shlex.quote(str(script)))
    git("config", "filter.controlled.required", "true")
    mode.write_text("hold\n", encoding="utf-8")
    document.write_text("working\n", encoding="utf-8")
    index = (repository / ".git/index").read_bytes()
    head = git("rev-parse", "HEAD")

    def stage(session):
        menus.open_path(session, GIT, "Actions for selection", "Stage saved version")
        menus.focus(session, "Stage saved version")
        session.send(b"\r")
        session.expect(lambda: not menus.menu_open(session), "Stage menu completed")

    def operation(session, label):
        menus.open_path(session, GIT, "Current operation", label)
        menus.focus(session, label)

    with regressions.session("git-operation", document, options=["--no-mouse"], timeout=150) as session:
        session.resize(42, 120)
        session.expect(lambda: "working" in session.screen.text, "opened Source")
        session.expect_document_focus("Source owns text navigation")
        session.send(b"\x1b[Hdraft ")
        session.expect(lambda: "draft working" in session.screen.text, "unsaved Source")
        session.send(b"\x1bg")
        session.expect(lambda: "Unstaged (1)" in session.screen.text, "fresh saved Git state", timeout=12)
        session.send(b"\x1b")
        stage(session)
        session.expect(lambda: ready.exists(), "controlled long-running process reached its barrier", timeout=12)
        session.expect(lambda: "Preparing saved version" in session.screen.text, "persistent operation progress")
        session.snapshot("running-source")
        session.send(b"more ")
        session.expect(lambda: "draft more working" in session.screen.text, "Source stays editable during large diagnostics")
        operation(session, "Operation details")
        session.send(b"\r")
        session.expect(lambda: "Output snapshot" in session.screen.text and "Captured stdout:" in session.screen.text,
                       "read-only operation details")
        session.send(b"\x06")
        session.expect(lambda: "Find:" in session.screen.text, "shared Find field opened")
        session.send(b"DIAGNOSTICS_READY\r")
        session.expect(lambda: sum("DIAGNOSTICS_READY" in row for row in session.screen.lines) >= 2,
                       "shared Find locates the retained diagnostic tail")
        session.snapshot("bounded-operation-details")
        operation(session, "Stop")
        session.resize(12, 38)
        session.expect(lambda: "‹ Back" in session.screen.text, "compact operation menu")
        # Resize retains the viewport; reveal keyboard selection before navigating.
        session.send(b"\x1b[H")
        menus.focus(session, "Stop")
        session.expect(lambda: "Stop" in session.screen.text, "compact operation controls")
        session.snapshot("compact-stop")
        session.send(b"\r")
        session.resize(42, 120)
        # Details is a frozen log snapshot. Reopen it, then explicitly refresh
        # until reconciliation has produced a completed verification snapshot.
        session.send(b"\x17")
        session.expect(lambda: "draft more working" in session.screen.text and "Output snapshot" not in session.screen.text,
                       "live Source after stopping from operation details")
        operation(session, "Operation details")
        session.send(b"\r")
        session.expect(lambda: "Output snapshot" in session.screen.text, "reopened completed operation log")

        def stopped_snapshot():
            if "Stopped" in session.screen.text and "index entry unchanged" in session.screen.text:
                return True
            session.send(b"\x1br")
            return False

        session.expect(stopped_snapshot, "Stop verifies the actual index", timeout=15)
        assert (repository / ".git/index").read_bytes() == index
        assert git("rev-parse", "HEAD") == head
        assert document.read_bytes() == b"working\n"
        session.send(b"\x1br")
        session.expect(lambda: "Stopped" in session.screen.text and "Output snapshot" in session.screen.text,
                       "explicit refresh captures the completed log")
        session.snapshot("stopped-and-verified")
        session.send(b"\x17")
        session.expect(lambda: "draft more working" in session.screen.text, "original dirty Source retained")
        mode.write_text("fail\n", encoding="utf-8")
        stage(session)
        session.expect(lambda: "Selected index entry unchanged" in session.screen.text,
                       "ordinary Git refusal keeps its error and known outcome", timeout=15)
        assert (repository / ".git/index").read_bytes() == index
        operation(session, "Operation details")
        session.send(b"\r")
        session.expect(lambda: "Output snapshot" in session.screen.text, "complete refusal diagnostics")
        session.send(b"\x06CONTROLLED_REFUSAL\r")
        session.expect(lambda: sum("CONTROLLED_REFUSAL" in row for row in session.screen.lines) >= 2,
                       "full diagnostic remains searchable when the Source status is truncated")
        session.snapshot("failed-and-verified")
        session.send(b"\x17")
        mode.write_text("pass\n", encoding="utf-8")
        stage(session)
        session.expect(lambda: "Staged saved version" in session.screen.text and "draft more working" in session.screen.text,
                       "later Stage succeeds without saving the buffer", timeout=15)
        session.snapshot("completed-and-verified")
        assert git("show", ":code.txt") == b"working\n"
        for _ in range(3):
            if "draft more working" not in session.screen.text and "draft working" not in session.screen.text:
                break
            session.send(b"\x1a")
        session.expect(lambda: "working" in session.screen.text and "draft" not in session.screen.text and "more working" not in session.screen.text,
                       "Undo survives progress, log views, Stop and another operation")
        session.finish()

    assert git("show", ":code.txt") == b"working\n"
    assert document.read_bytes() == b"working\n"
    assert git("rev-parse", "HEAD") == head
    assert not (repository / ".git/index.lock").exists()
