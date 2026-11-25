"""G2.5: keyboard-only remotes, Clone/Commit/Push/Fetch/Pull, HTTPS prompts and real SSH agent."""
import json
import os
from pathlib import Path
import shlex
import subprocess
import time
import termios
import menus
from git_workflow import GIT, open_commit
from git_network_fixture import GitFixtures, USER, PASSWORD


def _git(repo, home):
    env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
    env.update(HOME=str(home), XDG_CONFIG_HOME=str(home / ".config"), GIT_CONFIG_NOSYSTEM="1")
    def run(*args):
        return subprocess.run(["git", "--no-optional-locks", "-c", "user.name=Network Fixture", "-c", "user.email=network@example.invalid", "-c", "commit.gpgsign=false", "-c", "tag.gpgsign=false", *args], cwd=repo, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=20).stdout
    return run, env


def _ready(s, label):
    s.expect(lambda: label in s.screen.text and "Reading Git…" not in s.screen.text, label + " ready", timeout=20)


def _open(s, action):
    menus.activate(s, GIT, "Remote", action)
    _ready(s, "Review")


def _review(s, tabs):
    s.send(b"\t" * tabs + b"\r")
    s.expect(lambda: "Destination:" in s.screen.text and "Reading Git…" not in s.screen.text, "exact network preview", timeout=25)


def _apply(s, condition, description):
    s.send(b"\r")
    s.expect(lambda: "Destination:" not in s.screen.text and condition(), description, timeout=25)


def _clone(s, bare, directory):
    menus.activate(s, b"\x1bOP", "Clone repository...")
    _ready(s, "Directory:")
    s.send(str(bare).encode() + b"\t\x01" + str(directory).encode() + b"\t\t\t\r")
    s.expect(lambda: "Directory:" not in s.screen.text and (directory / ".git").is_dir(), "Clone established", timeout=25)
    s.expect_document_focus("Source focus after Clone")


def _file(s, path, content):
    s.send(b"\x0f\x0c" + str(path).encode() + b"\r")
    s.expect(lambda: str(path) in "\n".join(s.screen.lines[:4]) and content in s.screen.text and "Open File" not in s.screen.text, "opened " + path.name, timeout=15)
    s.expect_document_focus("opened Source")


def git_network(regressions):
    root = regressions.root / "network-project"; root.mkdir()
    home = regressions.root / "network-home"; home.mkdir()
    seed = root / "seed"; seed.mkdir(); git, env = _git(seed, home)
    bare = root / "server.git"
    git("config", "--global", "user.name", "Network Fixture"); git("config", "--global", "user.email", "network@example.invalid")
    git("init", "--bare", "--initial-branch=main", str(bare)); git("init", "-b", "main")
    (seed / "code.txt").write_text("base\n"); git("add", "."); git("commit", "-m", "NETWORK_BASE"); git("remote", "add", "origin", str(bare)); git("push", "origin", "main")
    outside = root / "outside.txt"; outside.write_text("outside document stays open\n")
    clone_a, clone_b = root / "clone-a", root / "clone-b"
    a, _ = _git(clone_a, home); b, _ = _git(clone_b, home)
    facts = {}
    with regressions.session("git-network", outside, home=home, options=["--no-mouse", "--theme=cyan"], timeout=300, terminal_baud=termios.B38400) as s:
        s.resize(42, 120); s.expect_document_focus("outside Git Source")
        _clone(s, bare, clone_a); _file(s, clone_a / "code.txt", "base")
        s.send(b"\x1b[HM3 saved \x13")
        s.expect(lambda: (clone_a / "code.txt").read_text() == "M3 saved base\n", "saved first clone")
        menus.activate(s, GIT, "Refresh"); s.expect(lambda: "Unstaged (1)" in s.screen.text, "working change detected", timeout=15)
        menus.activate(s, GIT, "Actions for selection", "Stage saved version")
        s.expect(lambda: a("show", ":code.txt") == b"M3 saved base\n", "exact staged bytes", timeout=15)
        open_commit(s); s.send(b"NETWORK COMMIT\t\t\r")
        s.expect(lambda: "Summary:" not in s.screen.text and a("show", "-s", "--format=%s").strip() == b"NETWORK COMMIT", "Commit established", timeout=20)
        first = a("rev-parse", "HEAD").strip()
        _open(s, "Push..."); _review(s, 5); s.snapshot("push-preview")
        _apply(s, lambda: git("--git-dir=" + str(bare), "rev-parse", "main").strip() == first, "Push server OID established")
        a("tag", "network-v1"); _open(s, "Push tags..."); _review(s, 4)
        _apply(s, lambda: bool(git("--git-dir=" + str(bare), "for-each-ref", "--format=%(objectname)", "refs/tags/network-v1").strip()), "selected tag pushed")
        _clone(s, bare, clone_b); _file(s, clone_b / "code.txt", "M3 saved base")
        (clone_a / "code.txt").write_text("server updated code\n"); a("add", "code.txt"); a("commit", "-m", "SECOND SERVER VERSION"); a("push", "origin", "main")
        expected = a("rev-parse", "HEAD").strip(); s.send(b"\x1b[HUNSAVED ")
        _open(s, "Fetch..."); _review(s, 2)
        _apply(s, lambda: b("rev-parse", "origin/main").strip() == expected, "Fetch tracking OID established")
        assert b("rev-parse", "HEAD").strip() == first and (clone_b / "code.txt").read_text() == "M3 saved base\n"
        s.expect(lambda: "UNSAVED M3 saved base" in s.screen.text, "Fetch keeps Buffer")
        _open(s, "Pull (Fast-forward only)..."); _review(s, 3); s.send(b"\r")
        s.expect(lambda: "Unsaved documents" in s.screen.text and "Save copy" in s.screen.text, "Pull uses shared dirty-document decision", timeout=15)
        s.snapshot("dirty-pull"); s.send(b"\x1b"); s.expect(lambda: "Unsaved documents" not in s.screen.text, "Pull cancelled")
        assert b("rev-parse", "HEAD").strip() == first
        s.expect_document_focus("dirty Source after Pull cancel"); s.send(b"\x1a")
        s.expect(lambda: "UNSAVED M3 saved base" not in s.screen.text, "Undo retained after cancel")
        _open(s, "Pull (Fast-forward only)..."); _review(s, 3)
        _apply(s, lambda: b("rev-parse", "HEAD").strip() == expected, "Pull fast-forward established")
        s.expect(lambda: "server updated code" in s.screen.text, "Source reconciled after Pull", timeout=15)
        assert (clone_b / "code.txt").read_text() == "server updated code\n" and b("diff", "--cached", "--name-only") == b""
        assert b("rev-parse", "--abbrev-ref", "main@{upstream}").strip() == b"origin/main"
        menus.activate(s, GIT, "Remote", "Remotes...")
        s.expect(lambda: "Last Fetch:" in s.screen.text and "unknown" not in "\n".join(line for line in s.screen.lines if "Last Fetch:" in line), "known Fetch time in Remotes", timeout=15)
        s.snapshot("remotes-and-fetch-time"); s.finish(); s.expect_terminal_restored()
        facts = {"first_push": first.decode(), "server": expected.decode(), "second_clone": b("rev-parse", "HEAD").decode().strip(), "tracking": "origin/main", "tag": git("--git-dir=" + str(bare), "rev-parse", "refs/tags/network-v1").decode().strip(), "outside": outside.read_text(), "buffer_and_undo_preserved": True}
    (regressions.root / "git-network-facts.json").write_text(json.dumps(facts, indent=2))


def git_network_auth(regressions):
    root = regressions.root / "network-auth-project"; root.mkdir()
    home = regressions.root / "network-auth-home"; home.mkdir()
    fixture = GitFixtures(root / "https")
    work = root / "work"; work.mkdir(); git, env = _git(work, home)
    git("init", "-b", "main"); (work / "code.txt").write_text("authenticated content\n"); git("add", "."); git("commit", "-m", "AUTH_BASE"); git("remote", "add", "origin", fixture.info["https"])
    git("config", "http.sslCAInfo", fixture.info["ca"]); git("config", "credential.helper", "")
    try:
        with regressions.session("git-network-auth", work / "code.txt", home=home, options=["--no-mouse", "--theme=cyan"], timeout=160, terminal_baud=termios.B38400) as s:
            s.resize(42, 120); s.expect_document_focus("HTTPS Source")
            _open(s, "Push..."); s.send(b"\t\t\x01authenticated\t\t\t\r")
            s.expect(lambda: "Git authentication" in s.screen.text and "Username" in s.screen.text, "username askpass", timeout=20)
            s.send(USER.encode() + b"\r")
            s.expect(lambda: "Git authentication" in s.screen.text and "Password" in s.screen.text, "password askpass", timeout=20)
            s.send(PASSWORD.encode()); assert PASSWORD not in s.screen.text; s.snapshot("masked-authentication"); s.send(b"\r")
            s.expect(lambda: "Destination:" in s.screen.text and "Git authentication" not in s.screen.text, "credentials return to the same preview", timeout=20)
            _apply(s, lambda: fixture.git("--git-dir=" + str(fixture.bare), "for-each-ref", "--format=%(objectname)", "refs/heads/authenticated").strip() == git("rev-parse", "HEAD").strip(), "authenticated Push established")
            s.snapshot("authenticated-push")
            assert PASSWORD not in (work / ".git/config").read_text()
            for target, cancel in [("rejected", False), ("cancelled", True)]:
                _open(s, "Push..."); s.send(b"\t\t\x01" + target.encode() + b"\t\t\t\r")
                s.expect(lambda: "Git authentication" in s.screen.text and "Username" in s.screen.text, "fresh authentication request", timeout=20)
                s.send(USER.encode() + b"\r")
                s.expect(lambda: "Git authentication" in s.screen.text and "Password" in s.screen.text, "password request", timeout=20)
                s.send((PASSWORD + "-incorrect").encode() + (b"\x1b" if cancel else b"\r"))
                s.expect(lambda: "Git authentication" not in s.screen.text and "Reading Git…" not in s.screen.text and "Push" in s.screen.text and ("authentication" in s.screen.text.lower()), "authentication cancelled or rejected", timeout=20)
                s.snapshot(target + "-authentication"); s.send(b"\x1b")
                s.expect_document_focus("Source after authentication failure")
                assert not fixture.git("--git-dir=" + str(fixture.bare), "for-each-ref", "--format=%(objectname)", "refs/heads/" + target).strip()
            s.finish(); s.expect_terminal_restored()
        for session in regressions.sessions:
            if session.root.name == "git-network-auth":
                assert PASSWORD.encode() not in (session.root / "terminal.log").read_bytes()
    finally:
        fixture.close()
    (regressions.root / "git-network-auth-facts.json").write_text(json.dumps({"https_trust_verified": True, "sequential_masked_prompts": True, "server_oid": git("rev-parse", "HEAD").decode().strip(), "secret_in_reports": False, "rejection_and_cancel": True, "terminal_restored": True}, indent=2))


def git_network_ssh(regressions):
    root = regressions.root / "network-ssh-project"; root.mkdir()
    home = regressions.root / "network-ssh-home"; home.mkdir()
    fixture = GitFixtures(root / "ssh", ssh=True)
    key = fixture.root / "client"
    subprocess.run(["ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", str(key)], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    agent_socket = root / "agent.sock"
    agent = subprocess.Popen(["ssh-agent", "-D", "-a", str(agent_socket)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    until = time.monotonic() + 5
    while not agent_socket.exists() and time.monotonic() < until:
        time.sleep(0.025)
    agent_env = dict(os.environ, SSH_AUTH_SOCK=str(agent_socket))
    subprocess.run(["ssh-add", str(key)], env=agent_env, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    work = root / "work"; work.mkdir(); git, env = _git(work, home)
    git("init", "-b", "main"); (work / "code.txt").write_text("SSH content\n"); git("add", "."); git("commit", "-m", "SSH_BASE"); git("remote", "add", "origin", fixture.info["ssh"])
    command = "ssh -F /dev/null -o StrictHostKeyChecking=yes -o UserKnownHostsFile=" + shlex.quote(fixture.info["known_hosts"]) + " -o IdentitiesOnly=yes -o IdentityAgent=" + shlex.quote(str(agent_socket)) + " -i " + shlex.quote(str(key))
    git("config", "core.sshCommand", command)
    try:
        with regressions.session("git-network-ssh", work / "code.txt", home=home, options=["--no-mouse"], timeout=160, terminal_baud=termios.B38400) as s:
            s.resize(42, 120); s.expect_document_focus("SSH Source")
            _open(s, "Push..."); s.send(b"\t\t\x01agent\t\t\t\r")
            s.expect(lambda: "Destination:" in s.screen.text, "SSH agent preview without a password dialog", timeout=20)
            assert "Git authentication" not in s.screen.text
            _apply(s, lambda: fixture.git("--git-dir=" + str(fixture.bare), "for-each-ref", "--format=%(objectname)", "refs/heads/agent").strip() == git("rev-parse", "HEAD").strip(), "SSH agent Push established")
            s.snapshot("ssh-agent")
            passphrase = "fixture-key-passphrase"
            subprocess.run(["ssh-keygen", "-p", "-P", "", "-N", passphrase, "-f", str(key)], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            git("config", "core.sshCommand", command.replace("IdentityAgent=" + shlex.quote(str(agent_socket)), "IdentityAgent=none"))
            _open(s, "Push..."); s.send(b"\t\t\x01key-passphrase\t\t\t\r")
            s.expect(lambda: "Git authentication" in s.screen.text and "passphrase" in s.screen.text.lower(), "SSH key passphrase bridge", timeout=20)
            s.send(passphrase.encode()); assert passphrase not in s.screen.text; s.snapshot("ssh-passphrase"); s.send(b"\r")
            s.expect(lambda: "Destination:" in s.screen.text and "Git authentication" not in s.screen.text, "SSH passphrase accepted", timeout=20)
            _apply(s, lambda: fixture.git("--git-dir=" + str(fixture.bare), "for-each-ref", "--format=%(objectname)", "refs/heads/key-passphrase").strip() == git("rev-parse", "HEAD").strip(), "SSH passphrase Push established")
            s.finish(); s.expect_terminal_restored()
        (regressions.root / "git-network-ssh-facts.json").write_text(json.dumps({"real_openssh_agent": True, "host_key_checked": True, "passphrase_bridge": True}, indent=2))
    finally:
        agent.terminate(); agent.wait(timeout=5); fixture.close()
