#!/usr/bin/env python3
"""Isolated tmux screen oracle and gated process receipts for opt-in comparisons.

This module contains no editor profiles or benchmarks.  Its supervisor records
only the exec child's lifetime, never Python's inherited peak RSS.
"""
from __future__ import annotations

import argparse
import errno
import json
import os
from pathlib import Path
import queue
import shlex
import signal
import subprocess
import sys
import tempfile
import threading
import time


def _atomic_json(path: Path, value: dict) -> None:
    temporary = path.with_name(path.name + f'.{os.getpid()}.tmp')
    temporary.write_text(json.dumps(value) + '\n', encoding='utf-8')
    temporary.replace(path)


def _json_if_present(path: Path) -> dict | None:
    try:
        return json.loads(path.read_text(encoding='utf-8'))
    except FileNotFoundError:
        return None


class _Control:
    """One serial command stream; a reader continuously drains notifications."""
    def __init__(self, argv: list[str], log: Path):
        self.process = subprocess.Popen(argv, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        stderr=subprocess.STDOUT, bufsize=0)
        self._log = log.open('wb')
        self._remaining = 8 * 1024 * 1024
        self._lock = threading.Lock()
        self._receipts: queue.Queue = queue.Queue()
        self._reader = threading.Thread(target=self._read, name='comparison-tmux-control', daemon=True)
        self._reader.start()
        try:
            self._receive()  # The attach command also has a %begin/%end receipt.
        except BaseException:
            self.close()
            raise

    def _read(self) -> None:
        block, lines = None, []
        try:
            for raw in iter(self.process.stdout.readline, b''):
                if self._remaining:
                    kept = raw[:self._remaining]
                    self._log.write(kept)
                    self._remaining -= len(kept)
                line = raw.rstrip(b'\r\n').decode('utf-8', errors='replace')
                if block is None:
                    if line.startswith('%begin '):
                        block, lines = line[7:], []
                    elif line.startswith('%exit'):
                        self._receipts.put(RuntimeError('tmux control exited: ' + line))
                elif line == '%end ' + block or line == '%error ' + block:
                    self._receipts.put((line.startswith('%error '), lines))
                    block, lines = None, []
                else:
                    lines.append(line)
        except Exception as failure:
            self._receipts.put(failure)
        finally:
            self._log.flush()
            self._receipts.put(RuntimeError('tmux control stream closed'))

    def _receive(self) -> list[str]:
        try:
            receipt = self._receipts.get(timeout=5)
        except queue.Empty as failure:
            raise TimeoutError('tmux command did not complete within 5 seconds') from failure
        if isinstance(receipt, Exception):
            raise receipt
        failed, lines = receipt
        if failed:
            raise RuntimeError('tmux command failed: ' + '\n'.join(lines))
        return lines

    def command(self, *arguments: str) -> list[str]:
        with self._lock:
            command = shlex.join(str(argument) for argument in arguments)
            if '\n' in command or '\r' in command:
                raise ValueError('tmux command arguments must not contain newlines')
            self.process.stdin.write((command + '\n').encode('utf-8'))
            self.process.stdin.flush()
            return self._receive()

    def close(self) -> None:
        try:
            self.command('kill-server')
        except (OSError, RuntimeError, TimeoutError):
            pass
        try:
            self.process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            self.process.kill()  # Only this module's control client.
            self.process.wait(timeout=5)
        self._reader.join(timeout=5)
        self.process.stdin.close()
        self.process.stdout.close()
        if not self._reader.is_alive():
            self._log.close()


class Pane:
    def __init__(self, terminal: TmuxTerminal, pane_id: str, case_dir: Path):
        self.terminal, self.pane_id, self.case_dir = terminal, pane_id, case_dir
        self._start: dict | None = None
        self._pidfd: int | None = None
        self._closed = False

    def _admit_start(self) -> None:
        deadline = time.monotonic() + 5
        while self._start is None:
            self._start = _json_if_present(self.case_dir / 'pid.json')
            if self._start is not None:
                try:
                    self._pidfd = os.pidfd_open(self.pid)
                except ProcessLookupError:
                    pass  # A very short child may already have an exit receipt.
                return
            if time.monotonic() >= deadline:
                raise TimeoutError('exec child did not publish pid.json within 5 seconds')
            time.sleep(.001)

    @property
    def pid(self) -> int:
        if self._start is None:
            raise RuntimeError('exec gate has not admitted this process')
        return self._start['pid']

    @property
    def start_ns(self) -> int:
        if self._start is None:
            raise RuntimeError('exec gate has not admitted this process')
        return self._start['start_ns']

    def send(self, data: bytes) -> None:
        for offset in range(0, len(data), 1024):
            self.terminal._control.command('send-keys', '-t', self.pane_id, '-H',
                *(f'{value:02x}' for value in data[offset:offset + 1024]))

    def screen(self) -> list[str]:
        rows = self.terminal.rows
        lines = self.terminal._control.command('capture-pane', '-p', '-N', '-t', self.pane_id,
                                               '-S', '0', '-E', str(rows - 1))
        return (lines + [''] * rows)[:rows]

    def exit_status(self) -> dict | None:
        return _json_if_present(self.case_dir / 'exit.json')

    def kill(self, sig: int = signal.SIGTERM) -> bool:
        if self.exit_status() is not None or self._pidfd is None:
            return False
        try:
            signal.pidfd_send_signal(self._pidfd, sig)
            return True
        except ProcessLookupError:
            return False

    def close(self) -> None:
        if self._closed:
            return
        if self._start is not None and self.exit_status() is None:
            self.kill(signal.SIGTERM)
            deadline = time.monotonic() + 1
            while self.exit_status() is None and time.monotonic() < deadline:
                time.sleep(.01)
            if self.exit_status() is None:
                self.kill(signal.SIGKILL)
                deadline = time.monotonic() + 1
                while self.exit_status() is None and time.monotonic() < deadline:
                    time.sleep(.01)
        try:
            self.terminal._control.command('kill-pane', '-t', self.pane_id)
        except (OSError, RuntimeError, TimeoutError):
            pass
        if self._pidfd is not None:
            os.close(self._pidfd)
            self._pidfd = None
        self._closed = True


class TmuxTerminal:
    def __init__(self, output: Path, rows: int = 24, cols: int = 80):
        if rows < 2 or cols < 2:
            raise ValueError('terminal dimensions must be at least 2 by 2')
        self.output = Path(output).resolve()
        self.rows, self.cols = rows, cols
        self._panes: list[Pane] = []
        self._control: _Control | None = None
        self._server_started = False
        requested_socket = self.output / 'tmux.sock'
        self._socket_directory = tempfile.TemporaryDirectory(prefix='tc-') \
            if len(os.fsencode(requested_socket)) > 100 else None
        self.socket_path = Path(self._socket_directory.name) / 'tmux.sock' \
            if self._socket_directory else requested_socket
        self.term = 'tmux-256color'
        self._base = ['tmux', '-f', '/dev/null', '-S', str(self.socket_path)]

    def __enter__(self) -> TmuxTerminal:
        self.output.mkdir(parents=True, exist_ok=True)
        if self.socket_path.exists():
            raise FileExistsError('refusing to reuse an existing tmux socket')
        try:
            subprocess.run(self._base + ['new-session', '-d', '-s', 'comparison', '-n', 'keeper',
                '-x', str(self.cols), '-y', str(self.rows), 'exec sleep 86400'],
                check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=5)
            self._server_started = True
            self._control = _Control(self._base + ['-C', 'attach-session', '-t', 'comparison'],
                                     self.output / 'control.log')
            for arguments in [('set-option', '-g', 'status', 'off'),
                              ('set-option', '-g', 'default-terminal', self.term),
                              ('set-option', '-g', 'default-shell', '/bin/sh'),
                              ('set-option', '-g', 'default-size', f'{self.cols}x{self.rows}'),
                              ('set-window-option', '-g', 'history-limit', '0'),
                              ('set-window-option', '-g', 'remain-on-exit', 'on')]:
                self._control.command(*arguments)
            self._control.command('set-window-option', '-t', 'comparison:keeper', 'window-size', 'manual')
            self._control.command('refresh-client', '-C', f'{self.cols}x{self.rows}')
            return self
        except BaseException:
            self.close()
            raise

    def launch(self, argv: list[str], case_dir: Path, env: dict[str, str], cpu: int | None,
               stderr_log: bool = False) -> Pane:
        if self._control is None:
            raise RuntimeError('enter the terminal context before launching a process')
        if not argv:
            raise ValueError('a child command is required')
        case_dir = Path(case_dir).resolve()
        case_dir.mkdir(parents=True, exist_ok=True)
        artifacts = ('manifest.json', 'pid.json', 'exit.json', 'exec.gate')
        for name in artifacts + (('native-stderr.log',) if stderr_log else ()):
            if (case_dir / name).exists():
                raise FileExistsError(f'refusing to reuse process artifacts: {case_dir / name}')
        manifest = case_dir / 'manifest.json'
        gate = case_dir / 'exec.gate'
        os.mkfifo(gate, 0o600)
        child_env = dict(env)
        child_env.setdefault('TERM', self.term)
        child_env.setdefault('PATH', os.defpath)
        specification = {'argv': [str(argument) for argument in argv], 'cwd': str(case_dir),
                         'env': child_env, 'cpu': cpu}
        if stderr_log:
            specification['stderr_log'] = True
        _atomic_json(manifest, specification)
        command = shlex.join([sys.executable, str(Path(__file__).resolve()), '--child', str(manifest)])
        pane_id = self._control.command('new-window', '-d', '-P', '-F', '#{pane_id}',
            '-t', 'comparison:', '-n', f'case-{len(self._panes)}', '-c', str(case_dir), 'exec ' + command)[0]
        pane = Pane(self, pane_id, case_dir)
        self._panes.append(pane)
        try:
            # tmux 3.4 crashes creating a window when the global default is manual.
            # Set the per-window policy only after creation, before admitting exec.
            self._control.command('set-window-option', '-t', pane_id, 'window-size', 'manual')
            self._control.command('resize-window', '-t', pane_id, '-x', str(self.cols), '-y', str(self.rows))
            dimensions = self._control.command('display-message', '-p', '-t', pane_id,
                                               '#{pane_width}x#{pane_height}')
            if dimensions != [f'{self.cols}x{self.rows}']:
                raise RuntimeError(f'tmux pane dimensions are {dimensions!r}')
            deadline = time.monotonic() + 5
            while True:
                try:
                    descriptor = os.open(gate, os.O_WRONLY | os.O_NONBLOCK)
                    break
                except OSError as failure:
                    if failure.errno != errno.ENXIO or time.monotonic() >= deadline:
                        raise
                    time.sleep(.001)
            try:
                os.write(descriptor, b'1')
            finally:
                os.close(descriptor)
            pane._admit_start()
            return pane
        except BaseException:
            pane.close()
            raise

    def close(self) -> None:
        if not self._server_started:
            return
        for pane in reversed(self._panes):
            pane.close()
        if self._control is not None:
            self._control.close()
            self._control = None
        else:
            # Only initialization can reach this fallback; never attach to another socket.
            subprocess.run(self._base + ['kill-server'], stdout=subprocess.DEVNULL,
                           stderr=subprocess.DEVNULL, timeout=5)
        self._server_started = False
        self.socket_path.unlink(missing_ok=True)
        if self._socket_directory:
            self._socket_directory.cleanup()

    def __exit__(self, exc_type, exc_value, traceback) -> None:
        self.close()


def _child(manifest: Path) -> int:
    specification = json.loads(manifest.read_text(encoding='utf-8'))
    case_dir = manifest.parent
    pid = os.fork()
    if pid == 0:
        try:
            with (case_dir / 'exec.gate').open('rb', buffering=0) as gate:
                if gate.read(1) != b'1':
                    os._exit(125)
            if specification['cpu'] is not None:
                os.sched_setaffinity(0, {specification['cpu']})
            os.chdir(specification['cwd'])
            os.environ.clear()
            os.environ.update(specification['env'])
            _atomic_json(case_dir / 'pid.json', {'pid': os.getpid(), 'start_ns': time.monotonic_ns()})
            if specification.get('stderr_log', False):
                descriptor = os.open(case_dir / 'native-stderr.log',
                    os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC, 0o600)
                if descriptor != 2:
                    try:
                        os.dup2(descriptor, 2)
                    finally:
                        os.close(descriptor)
                else:
                    os.set_inheritable(2, True)
            argv = specification['argv']
            os.execvpe(argv[0], argv, os.environ)  # Keep argv[0], including the mcedit symlink name.
        except BaseException as failure:
            os.write(2, f'comparison child exec failed: {failure}\n'.encode('utf-8', errors='replace'))
            os._exit(127)
    def forward(signum, frame):
        try:
            os.kill(pid, signum)
        except ProcessLookupError:
            pass
    signal.signal(signal.SIGHUP, forward)
    signal.signal(signal.SIGTERM, forward)
    while True:
        try:
            _, status = os.waitpid(pid, 0)
            break
        except InterruptedError:
            pass
    _atomic_json(case_dir / 'exit.json', {'exited': os.WIFEXITED(status),
        'exit_code': os.WEXITSTATUS(status) if os.WIFEXITED(status) else None,
        'signal': os.WTERMSIG(status) if os.WIFSIGNALED(status) else None, 'end_ns': time.monotonic_ns()})
    return 0


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--child', type=Path, required=True)
    raise SystemExit(_child(parser.parse_args().child.resolve()))
