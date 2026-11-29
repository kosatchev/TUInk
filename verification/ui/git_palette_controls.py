"""Repository palette pointer lifecycles and file-history selectors in a real PTY."""

import json
import os
import subprocess


def _git(root):
    environment = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    environment.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=str(root / "no-global-config"))

    def run(*arguments):
        return subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(root / "no-hooks"), *arguments],
            cwd=root, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            check=True, timeout=15).stdout.decode().strip()
    return run


def _click(session, label, *, header=False):
    def locations():
        return [(i, line.index(label)) for i, line in enumerate(session.screen.lines[:1] if header else session.screen.lines)
                if label in line]
    session.expect(lambda: bool(locations()), "visible " + label)
    row, column = locations()[0]
    session.mouse(0, row, column + 1); session.mouse(0, row, column + 1, release=True)


def _history(session):
    from run import activate_menu_item
    activate_menu_item(session, b"\x1bv", "History", b"h")
    session.expect(lambda: "Compare:" in session.screen.text, "History controls")


def _dropdown(session, caption, choice):
    row = next(i for i, text in enumerate(session.screen.lines) if text.startswith(caption))
    column = 7 if caption == "View:" else 9
    session.mouse(0, row, column); session.mouse(0, row, column, release=True)
    _click(session, choice)
    session.expect(lambda: choice in session.screen.lines[row], "selected " + choice)


def palette_scrollbars(regressions):
    from run import maximize_palette
    root = regressions.root / "scrollbars"
    root.mkdir(); (root / ".tuink").mkdir(); (root / "notes").mkdir(); (root / "attachments").mkdir()
    (root / ".tuink/vault.json").write_text(json.dumps(dict(format=1, notesDirectory="notes",
        attachmentsDirectory="attachments", automatic=True)) + "\n", encoding="utf-8")
    for index in range(60):
        (root / "notes" / f"note-{index:02}.md").write_text(f"# Note {index:02}\nSCROLL_NEEDLE {index:02}\n", encoding="utf-8")
    document = root / "00-file.txt"
    git = _git(root); git("init", "-b", "main")
    for index in range(30):
        document.write_text(f"version {index:02}\n", encoding="utf-8")
        git("add", "."); git("commit", "-m", f"VERSION_{index:02}")
        git("branch", f"topic-{index:02}")
    for index in range(60):
        (root / f"untracked-{index:02}.txt").write_text("SCROLL_NEEDLE\n", encoding="utf-8")
    index_bytes = (root / ".git/index").read_bytes(); head = git("rev-parse", "HEAD")

    for name in ("Files", "File Search", "Notes", "Note Search", "Git Changes", "Git Branches & Tags", "History"):
        slug = name.lower().replace(" & ", "-").replace(" ", "-")
        with regressions.session("scrollbar-" + slug, root, timeout=75) as session:
            session.resize(32, 120)
            session.send(b"\x0f")
            session.expect(lambda: "Open File" in session.screen.text, "Open File ready before location input", timeout=12)
            session.send(b"\x0c" + str(document).encode() + b"\r")
            session.expect(lambda: "version 29" in session.screen.text, "active file")
            session.expect_document_focus("the active Source owns text navigation")
            if name == "Files": session.send(b"\x05")
            elif name == "File Search": session.send(b"\x1b[102;6uSCROLL_NEEDLE\r")
            elif name in ("Notes", "Note Search"):
                _click(session, " Notes ", header=True)
                _click(session, "Focus notes overview" if name == "Notes" else "Find in notes...")
                if name == "Note Search": session.send(b"SCROLL_NEEDLE\r")
            elif name == "Git Changes": session.send(b"\x1bg")
            elif name == "Git Branches & Tags": session.send(b"\x1bk")
            else: _history(session)
            if name == "File Search":
                session.expect(lambda: "120 matches in 120 files" in session.screen.text, "completed file search", timeout=12)
            elif name == "Note Search":
                session.expect(lambda: "60 matches in 60 notes" in session.screen.text, "completed note search", timeout=12)
            elif name == "Notes":
                session.expect(lambda: "All notes (60)" in session.screen.text, "loaded notes", timeout=12)
            elif name == "Git Changes":
                session.expect(lambda: "Untracked (60)" in session.screen.text, "loaded changes", timeout=12)
            elif name == "Git Branches & Tags":
                session.expect(lambda: "main ★" in session.screen.text and "Reading branches" not in session.screen.text,
                               "loaded branches", timeout=12)
            else:
                if name == "History": session.expect(lambda: "VERSION_29" in session.screen.text, "loaded file history", timeout=12)
            maximize_palette(session, name)

            def thumb():
                return next(((row, column) for row, line in enumerate(session.screen.lines[1:-1], 1)
                             for column, value in enumerate(line[:30]) if value == "█"), None)

            session.expect(lambda: thumb() is not None, name + " overflow scrollbar", timeout=12)
            start_row, column = thumb()
            session.snapshot("before-drag")
            session.mouse(0, start_row, column)
            session.snapshot("thumb-pressed")
            session.mouse(32, session.screen.rows - 2, session.screen.cols - 2)
            session.expect(lambda: thumb() is not None and thumb()[0] > start_row, name + " captured drag outside")
            session.mouse(0, 0, session.screen.cols - 1, release=True)
            session.snapshot("drag-release-outside")
            # Escape and resize must also end capture before the next input.
            row, column = thumb(); session.mouse(0, row, column)
            session.mouse(32, 0, session.screen.cols - 1)
            session.send(b"\x1b[27u")
            session.resize(29, 110); session.resize(32, 120)
            session.finish()
        assert document.read_text(encoding="utf-8") == "version 29\n"
        assert (root / ".git/index").read_bytes() == index_bytes and git("rev-parse", "HEAD") == head


def history_views(regressions):
    from run import maximize_palette
    root = regressions.root / "history-views-project"; root.mkdir()
    document = root / "file.txt"; git = _git(root); git("init", "-b", "main")
    document.write_text("base\n", encoding="utf-8"); git("add", "."); git("commit", "-m", "HISTORY_BASE")
    base = git("rev-parse", "HEAD")
    git("checkout", "-b", "topic")
    document.write_text("topic\n", encoding="utf-8"); git("add", "."); git("commit", "-m", "HISTORY_TOPIC")
    topic = git("rev-parse", "HEAD"); git("branch", "alias")
    git("checkout", "main")
    document.write_text("main\n", encoding="utf-8"); git("add", "."); git("commit", "-m", "HISTORY_MAIN")
    git("update-ref", "refs/remotes/origin/only", base)
    head = git("rev-parse", "HEAD"); index = (root / ".git/index").read_bytes()
    with regressions.session("history-views", document, timeout=80) as session:
        session.resize(40, 120); _history(session); maximize_palette(session, "History")
        def palette(): return "\n".join(line[:30] for line in session.screen.lines[1:-1])
        session.expect(lambda: "HISTORY_MAIN" in palette() and "HISTORY_BASE" in palette(), "current history")
        assert "HISTORY_TOPIC" not in palette()
        _dropdown(session, "View:", "All local branches")
        session.expect(lambda: "HISTORY_TOPIC" in palette() and "HISTORY_MAIN" in palette()
                       and "HISTORY_BASE" in palette(), "all local file events")
        assert palette().count("HISTORY_BASE") == 1
        _dropdown(session, "View:", "Latest per branch")
        session.expect(lambda: "HISTORY_TOPIC" in palette() and "HISTORY_MAIN" in palette()
                       and "HISTORY_BASE" not in palette() and "[alias, topic]" in palette(), "latest versions and shared labels")
        assert palette().count("HISTORY_TOPIC") == 1
        _dropdown(session, "Compare:", "Diff to previous")
        _click(session, "HISTORY_TOPIC"); session.send(b"\r")
        session.expect(lambda: "- base" in session.screen.text and "+ topic" in session.screen.text,
                       "the real predecessor survives the Latest filter")
        session.snapshot("latest-to-hidden-predecessor")
        session.finish()
    assert document.read_text(encoding="utf-8") == "main\n"
    assert (root / ".git/index").read_bytes() == index and git("rev-parse", "HEAD") == head
    assert git("rev-parse", "refs/heads/topic") == topic
