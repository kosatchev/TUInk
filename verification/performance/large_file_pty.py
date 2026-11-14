#!/usr/bin/env python3
"""Opt-in native PTY checks for cold large-file input, save and recovery.

Build separately, then run with --large-files. All corpora, private homes,
cache files, terminal transcripts and receipts stay below the disk output root.
This script does not build the editor or use the caller's settings.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
from pathlib import Path
import platform
import re
import shutil
import sys
import tempfile
import time
import traceback

import render_benchmark as render

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ui"))
from terminal import Session  # noqa: E402


CTRL_TAB = b"\x1b[27;5;9~"
ESCAPE = b"\x1b[27u"
OLD_TOKEN = b"OLD_ONCE|"
NEW_TOKEN = b"NEW_ONLY|"
RECOVERY_TOKEN = b"RECOVER_LARGE|"
ROW_BYTES = 128
PROGRESS = ("Opening document:", "Loading document", "Preparing document:",
            "Restoring draft", "Recovering drafts:", "Preparing save", "Finishing save", "Checking file changes")
RECOVERABLE = ("Open failed:", "working memory", "working set", "Not enough memory",
               "viewport", "visible lines", "Reading failed:", "Document read failed:")


def size_bytes(value: str) -> int:
    match = re.fullmatch(r"([1-9][0-9]*)([kKmMgG](?:i?[bB])?)?", value)
    if not match:
        raise argparse.ArgumentTypeError("use bytes or a size such as 100MiB")
    power = {None: 0, "k": 1, "m": 2, "g": 3}[match[2][0].lower() if match[2] else None]
    return int(match[1]) * 1024 ** power


def disk_filesystem(path: Path) -> str:
    def unescape(value):
        return re.sub(r"\\([0-7]{3})", lambda found: chr(int(found[1], 8)), value)
    selected = (0, "unknown")
    for entry in Path("/proc/self/mountinfo").read_text().splitlines():
        fields, _, filesystem = entry.partition(" - ")
        mount = Path(unescape(fields.split()[4]))
        if path.is_relative_to(mount) and len(str(mount)) >= selected[0]:
            selected = (len(str(mount)), filesystem.split()[0])
    return selected[1]


def corpus(path: Path, size: int) -> int:
    """Fixed-width rows make a cold scrollbar target and exact insertion verifiable."""
    count = size // ROW_BYTES
    with path.open("wb") as stream:
        for first in range(0, count, 4096):
            rows = []
            for index in range(first, min(first + 4096, count)):
                prefix = f"ROW{index:08d}|".encode()
                last = index == count - 1
                rows.append(prefix + b"x" * (ROW_BYTES - len(prefix) - (not last))
                            + (b"" if last else b"\n"))
            stream.write(b"".join(rows))
    return count


def long_corpus(path: Path):
    with path.open("wb") as stream:
        for row in range(24):
            prefix = f"LONG{row:04d}|".encode()
            stream.write(prefix + b"x" * ((1 << 20) - len(prefix)))
            if row != 23:
                stream.write(b"\n")


class GuardedSession(Session):
    def __init__(self, *args, rss_limit_mib, binary, **kwargs):
        self.rss_limit_mib = rss_limit_mib
        self.peak_mib = self.rss_mib = self.cpu_seconds = 0.0
        self.executed = False
        self.guard_enabled = True
        self.binary = str(binary)
        super().__init__(*args, native_executable=binary, wait_for_startup=False, **kwargs)
        self.screen = render.terminal_screen(24, 80)

    def sample(self):
        if not self.guard_enabled:
            return
        try:
            self.executed = self.executed or os.readlink(f"/proc/{self.pid}/exe") == self.binary
            if not self.executed:
                return
            status = Path(f"/proc/{self.pid}/status").read_text()
            for key, field in (("VmRSS:", "rss_mib"), ("VmHWM:", "peak_mib")):
                found = re.search(r"(?m)^" + key + r"\s+(\d+)", status)
                if found:
                    setattr(self, field, max(getattr(self, field) if field == "peak_mib" else 0,
                                            int(found[1]) / 1024))
            fields = Path(f"/proc/{self.pid}/stat").read_text().split(") ", 1)[1].split()
            self.cpu_seconds = (int(fields[11]) + int(fields[12])) / os.sysconf("SC_CLK_TCK")
            if self.rss_mib > self.rss_limit_mib:
                raise MemoryError(f"PTY RSS guard: {self.rss_mib:.1f} > {self.rss_limit_mib:.1f} MiB")
        except FileNotFoundError:
            pass

    def drain(self, seconds=.18):
        super().drain(seconds)
        self.sample()

    def close(self):
        self.guard_enabled = False
        super().close()


def launch(binary, directory, document, heap, timeout, rss_limit_mib, home=None):
    home = (directory / "home") if home is None else home
    config = home / ".config/tuink"
    config.mkdir(parents=True, exist_ok=True)
    settings = config / "tuink.properties"
    if not settings.exists():
        render.create_settings_fixture(settings)
    return GuardedSession(directory, "unused", "unused", document=document, home=home,
                          binary=binary, rss_limit_mib=rss_limit_mib, timeout=timeout,
                          options=[f"-Xmx{heap}", f"-Duser.home={home}", "--theme=cyan"])


def position(session):
    found = re.search(r"Ln (\d+)/(\d+), Col (\d+)/(\d+)", session.screen.text)
    return tuple(map(int, found.groups())) if found else None


def ready(session):
    return position(session) is not None and not any(label in session.screen.text for label in PROGRESS)


def mouse(code, row, column, release=False):
    return f"\x1b[<{code};{column + 1};{row + 1}{'m' if release else 'M'}".encode()


def save_as(session, target: Path, expected: bytes, timeout):
    session.send(b"\x0b")
    session.expect(lambda: "Save As: " in session.screen.text, "Save As field", timeout=timeout)
    session.send(b"\x01\x1b[200~" + os.fsencode(target) + b"\x1b[201~\r")
    session.expect_saved(target, expected, "saved exact draft bytes", timeout=timeout)


def acknowledged_save(session, document, timeout):
    session.expect(lambda: "*" in session.screen.lines[0], "dirty source before Save", timeout=timeout)
    started = time.monotonic()
    session.send(b"\x13", wait=.01)
    session.expect(lambda: "Saved " in session.screen.text and "*" not in session.screen.lines[0]
                   and not any(label in session.screen.text for label in PROGRESS),
                   "fresh large save acknowledgement", timeout=timeout)
    if not document.is_file():
        raise AssertionError("Save acknowledgement has no resulting file")
    return (time.monotonic() - started) * 1000


def verify_insertion(path: Path, token: bytes, before_hash: str, forbidden: bytes | None = None):
    # Normal corpus rows stay short, so this never reads a large document into RAM.
    import hashlib
    digest, occurrences, offset, consumed = hashlib.sha256(), 0, None, 0
    with path.open("rb") as stream:
        for line in stream:
            found = line.count(token)
            if found:
                if offset is None:
                    offset = consumed + line.index(token)
                occurrences += found
            if forbidden and forbidden in line:
                raise AssertionError("Input from the new tab leaked into the original document")
            digest.update(line.replace(token, b""))
            consumed += len(line)
    if occurrences != 1 or digest.hexdigest() != before_hash:
        raise AssertionError(f"Expected one exact insertion and otherwise identical bytes: count={occurrences}")
    return offset


def cold_input_and_save(args, output, fixture, line_count, before_hash):
    result = {"scenario": "cold-middle-input-save-search"}
    started = time.monotonic()
    with launch(args.binary, output / "cold-input", fixture, args.heap, args.timeout, args.rss_limit_mib) as session:
        session.expect(lambda: ready(session) and "ROW00000000|" in session.screen.text,
                       "loaded first source frame", timeout=args.timeout)
        result["open_ms"] = (time.monotonic() - started) * 1000
        source_row, source_text = next((row, line) for row, line in enumerate(session.screen.lines)
                                       if "ROW00000000|" in line)
        text_col = source_text.index("ROW")
        track_col = session.screen.cols - 1
        thumb = next((row for row in range(source_row, session.screen.rows - 2)
                      if session.screen.lines[row][track_col] == "█"), None)
        if thumb is None:
            raise AssertionError("Visible scrollbar thumb was not found in the acknowledged source frame")
        target = (source_row + session.screen.rows - 3) // 2
        # One burst intentionally crosses a cold page fault and a tab creation.
        # No screen/readiness barrier is inserted between the pointer and keys.
        burst = (mouse(0, thumb, track_col) + mouse(32, target, track_col)
                 + mouse(0, target, track_col, True)
                 + mouse(0, source_row + 3, text_col) + mouse(0, source_row + 3, text_col, True)
                 + OLD_TOKEN + b"\x0e" + NEW_TOKEN)
        started = time.monotonic()
        session.send(burst, wait=.01)
        session.expect(lambda: "Tab 2/2" in session.screen.text and NEW_TOKEN.decode() in session.screen.text,
                       "queued input reaches the new tab after the cold source edit", timeout=args.timeout)
        result["queued_tab_ack_ms"] = (time.monotonic() - started) * 1000
        if OLD_TOKEN.decode() in session.screen.text:
            raise AssertionError("Old-document input was replayed into the new tab")
        save_as(session, output / "new-tab.txt", NEW_TOKEN, args.timeout)
        session.send(CTRL_TAB, wait=.01)
        session.expect(lambda: "Tab 1/2" in session.screen.text and OLD_TOKEN.decode() in session.screen.text
                       and ready(session), "original tab resumes its completed cold edit", timeout=args.timeout)
        location = position(session)
        if not location or not line_count * .25 < location[0] < line_count * .75:
            raise AssertionError("Scrollbar did not reach a cold middle range: " + repr(location))
        session.snapshot("cold-middle-source")
        result["save_ms"] = acknowledged_save(session, fixture, args.timeout)
        insertion = verify_insertion(fixture, OLD_TOKEN, before_hash, NEW_TOKEN)
        if insertion is None or not fixture.stat().st_size * .25 < insertion < fixture.stat().st_size * .75:
            raise AssertionError("Saved source insertion did not occur in the middle of the corpus")
        result["source_insertion_byte"] = insertion
        session.send(b"\x06")
        session.expect(lambda: "Find: " in session.screen.text, "Find field", timeout=args.timeout)
        session.send(b"__ABSENT_LARGE_FILE_QUERY__\r", wait=.01)
        session.expect(lambda: "Preparing document:" in session.screen.text
                       or "Searching… Esc cancels" in session.screen.text
                       or any(word in session.screen.text.lower() for word in ("not found", "no matches", "0 matches")),
                       "detached search progress or completed missing search", timeout=args.timeout)
        result["search_was_running_at_cancel"] = "Preparing document:" in session.screen.text
        started = time.monotonic()
        session.send(ESCAPE, wait=.01)
        session.expect(lambda: "Preparing document:" not in session.screen.text,
                       "search cancellation acknowledgement", timeout=args.timeout)
        if "Find: " in session.screen.text:
            session.send(ESCAPE, wait=.01)
        session.expect(lambda: "Find: " not in session.screen.text and ready(session),
                       "editor focus after cancelling search", timeout=args.timeout)
        result["search_cancel_ack_ms"] = (time.monotonic() - started) * 1000
        session.finish()
        result.update(status="passed", peak_mib=session.peak_mib, exit_status=session.status)
    return result


def recovery(args, output, fixture):
    home = output / "recovery-home"
    before_hash = render.sha256(fixture)
    result = {"scenario": "large-draft-crash-recovery"}
    with launch(args.binary, output / "recovery-crash", fixture, args.heap, args.timeout,
                args.rss_limit_mib, home) as session:
        session.expect(lambda: ready(session) and "ROW00000000|" in session.screen.text,
                       "recovery fixture ready", timeout=args.timeout)
        session.send(RECOVERY_TOKEN, wait=.01)
        session.expect(lambda: RECOVERY_TOKEN.decode() in session.screen.text and "*" in session.screen.lines[0],
                       "unsaved large-draft edit", timeout=args.timeout)
        started = time.monotonic()
        entries = home / ".config/tuink/recovery"
        def latest_checkpoint():
            for meta in entries.glob("*.meta.properties"):
                try:
                    text = meta.read_text(encoding="utf-8")
                    if (not re.search(r"^cursor.line=0$", text, re.M)
                            or not re.search(r"^cursor.col=" + str(len(RECOVERY_TOKEN)) + r"$", text, re.M)):
                        continue
                    generation = re.search(r"^textGeneration=([0-9a-f]{32})$", text, re.M)
                    if generation and (entries / (meta.name.removesuffix(".meta.properties")
                                                  + "." + generation[1] + ".txt")).is_file():
                        return True
                except FileNotFoundError:
                    pass
            return False
        session.expect(latest_checkpoint, "durably published checkpoint of the complete typed prefix", timeout=args.timeout)
        result["autosave_ack_ms"] = (time.monotonic() - started) * 1000
        session.crash()
        result["expected_crash_status"] = session.status
    if render.sha256(fixture) != before_hash:
        raise AssertionError("Unsaved recovery edit modified the original disk file")
    started = time.monotonic()
    with launch(args.binary, output / "recovery-restore", fixture, args.heap, args.timeout,
                args.rss_limit_mib, home) as session:
        session.expect(lambda: "Unsaved drafts:" in session.screen.text and "[Restore]" in session.screen.text
                       and ready(session) and "ROW00000000|" in session.screen.text,
                       "recovery confirmation after the crash", timeout=args.timeout)
        session.send(b"y", wait=.01)
        session.expect(lambda: RECOVERY_TOKEN.decode() in session.screen.text and ready(session)
                       and "Unsaved drafts:" not in session.screen.text,
                       "large immutable root restored and editable", timeout=args.timeout)
        result["restore_ms"] = (time.monotonic() - started) * 1000
        result["save_ms"] = acknowledged_save(session, fixture, args.timeout)
        if verify_insertion(fixture, RECOVERY_TOKEN, before_hash) != 0:
            raise AssertionError("Recovered insertion moved from its original position")
        session.finish()
        result.update(status="passed", peak_mib=session.peak_mib, exit_status=session.status)
    return result


def oversized_viewport(args, output):
    fixture = output / "viewport-24x1MiB.txt"
    long_corpus(fixture)
    result = {"scenario": "viewport-24-lines-of-1MiB", "bytes": fixture.stat().st_size}
    with launch(args.binary, output / "large-viewport", fixture, args.heap, args.timeout, args.rss_limit_mib) as session:
        def accepted():
            return ready(session) and len(re.findall(r"LONG\d{4}\|", session.screen.text)) >= 12
        def refused():
            text = session.screen.text.lower()
            return any(label.lower() in text for label in RECOVERABLE)
        session.expect(lambda: accepted() or refused(), "complete long-line viewport or recoverable admission error",
                       timeout=args.timeout)
        result["outcome"] = "accepted" if accepted() else "recoverable-error"
        session.snapshot(result["outcome"])
        if result["outcome"] == "recoverable-error":
            result["diagnostic"] = session.screen.text
            session.send(ESCAPE)
        session.send(b"\x0eUSABLE_AFTER_LARGE_VIEWPORT", wait=.01)
        session.expect(lambda: "USABLE_AFTER_LARGE_VIEWPORT" in session.screen.text and "Tab " in session.screen.text,
                       "new-tab navigation and typing after viewport admission", timeout=args.timeout)
        save_as(session, output / "after-large-viewport.txt", b"USABLE_AFTER_LARGE_VIEWPORT", args.timeout)
        session.drain(.5)
        session.sample()
        before_cpu, before_time = session.cpu_seconds, time.monotonic()
        session.drain(1)
        elapsed = time.monotonic() - before_time
        result["idle_cpu_percent"] = 100 * (session.cpu_seconds - before_cpu) / elapsed
        if result["idle_cpu_percent"] > 65:
            raise AssertionError("Editor is spinning after a completed viewport/admission decision")
        session.finish()
        result.update(status="passed", peak_mib=session.peak_mib, exit_status=session.status)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--binary", type=Path, required=True)
    parser.add_argument("--output-root", type=Path, default=Path("build/performance/large-file-pty"))
    parser.add_argument("--size", type=size_bytes, default=100 << 20)
    parser.add_argument("--heap", default="128m")
    parser.add_argument("--timeout", type=float, default=120)
    parser.add_argument("--large-files", action="store_true", help="explicitly enable disk-backed large-file cases")
    parser.add_argument("--rss-limit-mib", type=float, default=768)
    args = parser.parse_args()
    if not args.large_files:
        parser.error("this opt-in workload requires --large-files")
    if platform.system() != "Linux":
        parser.error("this native /proc and PTY harness requires Linux")
    args.binary = args.binary.resolve()
    if not args.binary.is_file() or not os.access(args.binary, os.X_OK):
        parser.error("--binary must select an existing native executable")
    if not 8 << 20 <= args.size <= 10 << 30 or args.timeout <= 0 or args.rss_limit_mib <= 0:
        parser.error("size must be 8 MiB–10 GiB and deadlines/guards must be positive")
    if not re.fullmatch(r"[1-9][0-9]*[kKmMgG]", args.heap):
        parser.error("--heap must be a native heap value such as 128m")
    args.output_root.mkdir(parents=True, exist_ok=True)
    output = Path(tempfile.mkdtemp(prefix=dt.datetime.now().strftime("%Y%m%d-%H%M%S-"),
                                 dir=args.output_root.resolve()))
    filesystem = disk_filesystem(output)
    if filesystem in ("tmpfs", "ramfs"):
        parser.error("--output-root must use a disk filesystem, not tmpfs/ramfs")
    if shutil.disk_usage(output).free < args.size * 6 + (256 << 20):
        parser.error("output disk needs space for corpora, immutable bases, save staging and recovery")
    digest = render.sha256(args.binary)
    project = Path(__file__).resolve().parents[2]
    metadata = {"binary": str(args.binary), "binary_sha256": digest,
                "harness_sha256": render.sha256(Path(__file__)), "filesystem": filesystem,
                "size": args.size, "heap": args.heap, "timeout": args.timeout,
                "rss_limit_mib": args.rss_limit_mib, "terminal": "24x80",
                "cache": "cold application middle pages; OS cache is not flushed",
                "provenance": render.build_provenance(args.binary, digest, render.source_state(project))}
    (output / "metadata.json").write_text(json.dumps(metadata, indent=2) + "\n")
    print(output, flush=True)
    results = []
    try:
        fixture = output / "large-source.txt"
        count = corpus(fixture, args.size)
        before_hash = render.sha256(fixture)
        results.append(cold_input_and_save(args, output, fixture, count, before_hash))
        (output / "results.json").write_text(json.dumps(results, indent=2) + "\n")
        results.append(recovery(args, output, fixture))
        (output / "results.json").write_text(json.dumps(results, indent=2) + "\n")
        results.append(oversized_viewport(args, output))
        if render.sha256(args.binary) != digest:
            raise AssertionError("Native binary changed during the PTY run")
        if render.sha256(Path(__file__)) != metadata["harness_sha256"]:
            raise AssertionError("PTY harness changed during its run")
        print(json.dumps(results, indent=2), flush=True)
    except BaseException as failure:
        results.append({"status": "failed", "error": str(failure), "traceback": traceback.format_exc()})
        raise
    finally:
        (output / "results.json").write_text(json.dumps(results, indent=2) + "\n")


if __name__ == "__main__":
    main()
