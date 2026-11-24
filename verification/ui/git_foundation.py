"""G2.0 acceptance: local Git settings, readable capabilities and a missing-Git refusal."""

import os
import shutil
import subprocess
import menus


def git_foundation(regressions):
    repository = regressions.root / "git-foundation-project"
    repository.mkdir()
    document = repository / "file.txt"
    document.write_text("foundation source\n", encoding="utf-8")
    environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    environment.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(repository / "no-global-config"))

    def git(*arguments):
        return subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                               "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(repository / "no-hooks"),
                               *arguments], cwd=repository, env=environment, stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE, check=True, timeout=15).stdout

    git("init", "-b", "main"); git("add", "file.txt"); git("commit", "-m", "FOUNDATION")
    index = (repository / ".git/index").read_bytes()
    head = git("rev-parse", "HEAD")
    home = regressions.root / "git-foundation-home"
    overrides = {"GIT_CONFIG_NOSYSTEM": "1", "GIT_CONFIG_GLOBAL": str(repository / "no-global-config")}
    choices = (("Refresh", "Manual only"), ("Limits", "Status and file lists", "1000 entries"),
               ("Limits", "History", "2000 commits"), ("Limits", "Diff input", "256 KiB per side"),
               ("Limits", "Operation output", "4 KiB per stream"))
    with regressions.session("git-foundation-settings", document, home=home, options=["--no-mouse"],
                             env_overrides=overrides, timeout=180) as session:
        session.resize(42, 120)
        session.expect_document_focus("Source before Git settings")
        session.send(b"\x1b[Hdraft ")
        session.expect(lambda: "draft foundation source" in session.screen.text, "dirty Source before settings")
        for path in choices:
            menus.activate(session, menus.SETTINGS, "Git", *path)
            session.expect(lambda: "Git settings updated" in session.screen.text, "Git preference applied")
        session.resize(12, 38)
        menus.open_path(session, menus.SETTINGS, "Git", "Refresh", "Manual only")
        assert menus.item(session, "Manual only")[2], "compact refresh radio selection"
        session.snapshot("compact-git-settings")
        menus.dismiss(session)
        session.resize(42, 120)
        menus.activate(session, menus.SETTINGS, "Git", "Capabilities...")
        session.expect(lambda: "Git capabilities" in session.screen.text and "Compatible Git detected" in session.screen.text,
                       "capabilities reported without blocking Source", timeout=12)
        session.snapshot("git-capabilities")
        session.send(b"\x06")
        session.expect(lambda: "Find:" in session.screen.text, "shared capability Find")
        session.send(b"post-index-change\r")
        session.expect(lambda: "post-index-change" in session.screen.text and "1/1" in session.screen.text,
                       "shared Find locates the Stage hook limitation")
        session.snapshot("capabilities-find")
        session.send(b"\x17")
        session.expect(lambda: "draft foundation source" in session.screen.text, "dirty Source survives diagnostics")
        session.send(b"\x1a")
        session.expect(lambda: "draft foundation source" not in session.screen.text and "foundation source" in session.screen.text,
                       "Undo survives diagnostics and settings")
        session.finish()

    preferences = dict(line.split("=", 1) for line in (home / ".config/tuink/tuink.properties").read_text().splitlines()
                       if line and not line.startswith("#"))
    assert {key: preferences["git." + key] for key in ("refreshSeconds", "maximumEntries", "historyCommits", "diffKiB", "logKiB")} == {
        "refreshSeconds": "0", "maximumEntries": "1000", "historyCommits": "2000", "diffKiB": "256", "logKiB": "4"}
    with regressions.session("git-foundation-reload", document, home=home, options=["--no-mouse"], env_overrides=overrides) as session:
        session.resize(42, 120)
        for path in choices:
            menus.open_path(session, menus.SETTINGS, "Git", *path)
            assert menus.item(session, path[-1])[2], path
            menus.dismiss(session)
        session.snapshot("git-settings-restored")
        session.finish()

    # Keep terminal utilities available, while Git is genuinely absent from the child's PATH.
    utilities = regressions.root / "git-foundation-without-git-bin"
    utilities.mkdir()
    for name in ("sh", "tty", "stty", "tput", "uname", "infocmp"):
        target = shutil.which(name)
        if target: (utilities / name).symlink_to(target)
    with regressions.session("git-foundation-missing-git", document, options=["--no-mouse"],
                             env_overrides=dict(overrides, PATH=str(utilities)), timeout=90) as session:
        session.resize(36, 110)
        menus.activate(session, menus.SETTINGS, "Git", "Refresh", "Refresh now")
        session.expect(lambda: "Cannot start Git; install Git 2.31 or newer" in session.screen.text,
                       "manual Refresh remains reachable with no Git", timeout=12)
        menus.activate(session, menus.SETTINGS, "Git", "Capabilities...")
        session.expect(lambda: "Cannot start Git; install Git 2.31 or newer" in session.screen.text,
                       "missing Git has a visible refusal", timeout=12)
        session.snapshot("missing-git-capabilities")
        session.send(b"\x17")
        session.expect_document_focus("Source remains available without Git")
        session.send(b"\x1b[Htemporary ")
        session.expect(lambda: "temporary foundation source" in session.screen.text, "Source still editable without Git")
        session.send(b"\x1a")
        session.finish()
    assert (repository / ".git/index").read_bytes() == index
    assert git("rev-parse", "HEAD") == head
    assert document.read_bytes() == b"foundation source\n"
