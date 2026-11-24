"""Whole-file batch commands retain exact saved bytes and readable per-file receipts."""
import json
import os
import subprocess
import menus
from git_workflow import GIT


def git_batch(regressions):
    repo = regressions.root / "git-batch-project"
    repo.mkdir()
    document, other, added = repo / "code.txt", repo / "other.txt", repo / "new file.txt"
    document.write_text("base code\n"); other.write_text("base other\n")
    env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    env.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(repo / "no-global"))

    def git(*args):
        return subprocess.run(["git", "--no-optional-locks", "-c", "user.name=Batch", "-c", "user.email=batch@example.invalid",
                               "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(repo / "no-hooks"), *args],
                              cwd=repo, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              check=True, timeout=15).stdout

    git("init", "-b", "main"); git("add", "."); git("commit", "-m", "BATCH_BASE")
    head = git("rev-parse", "HEAD")
    document.write_text("saved code\n"); other.write_text("saved other\n"); added.write_text("saved new\n")
    with regressions.session("git-batch", document, options=["--no-mouse", "--theme=cyan"], timeout=120) as s:
        s.resize(36, 110)
        s.send(b"\x1b[Hbuffer ")
        s.expect(lambda: "buffer saved code" in s.screen.text, "dirty document before Stage all")
        s.send(b"\x1bg")
        s.expect(lambda: "Unstaged (2)" in s.screen.text and "Untracked (1)" in s.screen.text, "batch status", timeout=12)
        s.send(b"\x1b")
        menus.activate(s, GIT, "Prepare changes", "Stage all saved changes...")
        s.expect(lambda: "3 saved file(s) · 1 unsaved document(s)" in s.screen.text, "exact batch scope")
        s.snapshot("stage-all-confirmation")
        s.send(b"\r")
        s.expect(lambda: "3/3 applied" in s.screen.text, "Stage all receipt", timeout=15)
        assert git("show", ":code.txt") == b"saved code\n"
        assert git("show", ":other.txt") == b"saved other\n"
        assert git("show", ":new file.txt") == b"saved new\n"
        assert document.read_bytes() == b"saved code\n" and "buffer saved code" in s.screen.text
        menus.activate(s, GIT, "Current operation", "Operation details")
        s.expect(lambda: "Git operation · Stage all saved changes" in s.screen.text and "APPLIED" in s.screen.text,
                 "per-file batch details", timeout=12)
        s.snapshot("stage-all-details")
        s.send(b"\x06other.txt\r")
        s.expect(lambda: "Find:" in s.screen.text and "other.txt" in s.screen.text, "batch receipts use shared Find")
        s.snapshot("batch-find")
        s.send(b"\x17")
        s.expect_document_focus("Source after batch diagnostics")
        menus.activate(s, GIT, "Prepare changes", "Unstage all...")
        s.expect(lambda: "3 saved file(s)" in s.screen.text, "Unstage all confirmation", timeout=12)
        s.send(b"\r")
        s.expect(lambda: "Unstage all: 3/3 applied" in s.screen.text, "Unstage all receipt", timeout=15)
        assert git("diff", "--cached", "--name-only") == b""
        assert git("show", ":code.txt") == b"base code\n"
        assert git("show", ":other.txt") == b"base other\n"
        assert added.read_bytes() == b"saved new\n" and document.read_bytes() == b"saved code\n"
        assert "buffer saved code" in s.screen.text and git("rev-parse", "HEAD") == head
        s.snapshot("unstage-all-complete")
        s.send(b"\x1a")
        s.expect(lambda: "buffer saved code" not in s.screen.text, "batch operations retain Undo")
        s.finish()
    (regressions.root / "git-batch-manifest.json").write_text(json.dumps({"head": head.decode().strip(),
        "staged": git("diff", "--cached", "--name-only").decode(), "disk": document.read_text(),
        "index": git("show", ":code.txt").decode(), "untracked": added.read_text()}, indent=2) + "\n")
