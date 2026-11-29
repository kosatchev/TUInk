"""M1's keyboard path in Mono and a narrow terminal, with shared palette groups."""
import json
import os
import subprocess
import menus
from git_workflow import GIT, TAB, open_commit


def git_workflow_compact(regressions):
    repo = regressions.root / "git-workflow-compact-project"
    repo.mkdir()
    home = regressions.root / "git-workflow-compact-home"
    home.mkdir()
    document = repo / "code.txt"
    document.write_text("base\n", encoding="utf-8")
    env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    env.update(HOME=str(home), XDG_CONFIG_HOME=str(home / ".config"), GIT_CONFIG_NOSYSTEM="1")

    def git(*args):
        return subprocess.run(["git", "--no-optional-locks", *args], cwd=repo, env=env,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=15).stdout

    git("init", "-b", "main"); git("config", "user.name", "Compact")
    git("config", "user.email", "compact@example.invalid"); git("config", "commit.gpgsign", "false")
    git("add", "."); git("commit", "-m", "COMPACT_BASE")
    head = git("rev-parse", "HEAD")
    document.write_text("saved mono\n", encoding="utf-8")
    with regressions.session("git-workflow-compact", document, home=home,
                             options=["--no-mouse", "--theme=monochrome"], timeout=180) as s:
        s.resize(32, 100)
        s.send(b"\x1bg")
        s.expect(lambda: "Unstaged (1)" in s.screen.text, "regular repository discovered", timeout=12)
        s.send(b"\x1b")
        before_config = (repo / ".git/config").read_bytes()
        menus.activate(s, menus.SETTINGS, "Git", "Identity...")
        s.expect(lambda: "Effective:" in s.screen.text and "Reading Git" not in s.screen.text, "local identity loaded")
        s.send(b"\r")
        s.expect(lambda:any("✓ Repository" in line for line in s.screen.lines),"identity scope popup")
        s.send(b"\x1b[B\r")
        def global_ready():
            name=next((line.split("Name:",1)[1].split("│",1)[0].strip() for line in s.screen.lines if "Name:" in line),None)
            return "Scope:[Global▾]" in s.screen.text.replace(" ","") and "Reading Git" not in s.screen.text and name=="" and not any("✓ Repository" in line for line in s.screen.lines)
        s.expect(global_ready,"loaded Global identity fields",timeout=15)
        s.send(TAB + b"Global Author" + TAB + b"global@example.invalid" + TAB + b"\r")
        s.expect(lambda: "Git identity updated" in s.screen.text and "Email:" not in s.screen.text,
                 "Global identity applied", timeout=12)
        assert (repo / ".git/config").read_bytes() == before_config
        assert git("config", "--global", "user.name").strip() == b"Global Author"
        s.send(b"\x1b[Hdraft ")
        s.expect(lambda: "draft saved mono" in s.screen.text, "dirty Mono Source")
        s.send(b"\x1bg")
        s.expect(lambda: "Unsaved (1)" in s.screen.text and "Unstaged (1)" in s.screen.text, "separate Unsaved group", timeout=12)
        s.send(b"\x1b")
        s.resize(14, 38)
        menus.open_path(s, GIT, "Actions for selection", "Stage file...")
        s.expect(lambda: "‹ Back" in s.screen.text, "shared compact menu Back")
        s.snapshot("mono-compact-stage-menu")
        menus.focus(s, "Stage file..."); s.send(b"\r")
        s.expect(lambda: "Save and stage" in s.screen.text, "dirty choice in narrow Mono")
        s.snapshot("mono-dirty-choice")
        s.send(TAB + b"\r")
        s.expect(lambda: git("show", ":code.txt") == b"saved mono\n", "Stage saved in narrow Mono", timeout=12)
        assert document.read_bytes() == b"saved mono\n"
        s.resize(32, 100)
        open_commit(s)
        s.send(b"MONO_M1" + TAB + b"Mono description\rSecond line")
        s.resize(14, 38)
        s.expect(lambda: "MONO_M1" in s.screen.text and "Second line" in s.screen.text, "retained narrow multiline message")
        s.snapshot("mono-compact-commit")
        s.send(TAB + b"\r")
        s.expect(lambda: git("rev-parse", "HEAD") != head and "Summary:" not in s.screen.text, "Mono commit created", timeout=15)
        assert git("show", "HEAD:code.txt") == b"saved mono\n"
        assert git("show", "-s", "--format=%s").strip() == b"MONO_M1"
        s.resize(32, 100)
        s.expect(lambda: "draft saved mono" in s.screen.text, "Mono Commit keeps dirty Source")
        s.send(b"\x1a")
        s.expect(lambda: "draft saved mono" not in s.screen.text and "saved mono" in s.screen.text, "Mono Undo preserved")
        s.finish()
    (regressions.root / "git-workflow-compact-manifest.json").write_text(json.dumps({
        "head": git("rev-parse", "HEAD").decode().strip(), "files": git("ls-tree", "-r", "--name-only", "HEAD").decode().splitlines(),
        "disk": document.read_text(), "index": git("show", ":code.txt").decode()}, indent=2) + "\n")
