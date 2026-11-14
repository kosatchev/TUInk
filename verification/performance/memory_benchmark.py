#!/usr/bin/env python3
"""Opt-in Linux PTY memory and acknowledged-input benchmark for native TUInk."""
import argparse
import fcntl
import json
import os
from pathlib import Path
import pty
import re
import select
import signal
import shutil
import statistics
import struct
import tempfile
import termios
import time

import render_benchmark as render


def create_fixture(path, size, kind):
    """Exact-size valid UTF-8, with unique first/last-line readiness sentinels."""
    first = b'MEMORY_BEGIN\n'
    last = b'MEMORY_END\n'
    if size < len(first) + len(last):
        raise ValueError('fixture is too small')
    row = ('INFO request=123 status=200 representative text '.ljust(99) + '\n').encode()
    if kind == 'unicode':
        row = ('Русский текст 中文 😀 e\u0301\n').encode()
    elif kind == 'long-lines':
        row = b'x' * 16383 + b'\n'
    count, rest = divmod(size - len(first) - len(last), len(row))
    with path.open('wb') as stream:
        stream.write(first)
        chunk_count = max(1, (1 << 20) // len(row))
        while count:
            batch = min(count, chunk_count)
            stream.write(row * batch)
            count -= batch
        if rest:
            stream.write(b'.' * (rest - 1) + b'\n')
        stream.write(last)
    assert path.stat().st_size == size


def run_case(binary, fixture, directory, cpu, heap=None, edit_repeats=1, timeout=30, shutdown_timeout=3):
    home = directory / 'home'
    config = home / '.config/tuink'
    config.mkdir(parents=True)
    render.create_settings_fixture(config / 'tuink.properties')
    with fixture.open('rb') as stream:
        while stream.read(1 << 20):
            pass
    screen = render.terminal_screen(24, 80)
    args = [str(binary), f'-Duser.home={home}', '--no-mouse', str(fixture)]
    if heap:
        args.insert(1, f'-Xmx{heap}')
    start = time.monotonic()
    pid, master = pty.fork()
    if not pid:
        try:
            os.sched_setaffinity(0, {cpu})
            fcntl.ioctl(0, termios.TIOCSWINSZ, struct.pack('HHHH', 24, 80, 0, 0))
            os.environ.update(TERM='xterm-256color', LANG='C.UTF-8', LC_ALL='C.UTF-8',
                              XDG_CONFIG_HOME=str(home / '.config'), HOME=str(home),
                              XDG_CACHE_HOME=str(home / '.cache'))
            os.chdir(directory)
            os.execv(str(binary), args)
        except BaseException as error:
            os.write(2, str(error).encode())
            os._exit(127)
    os.set_blocking(master, False)
    status = None
    peak = rss = used_cpu = 0
    executed = False
    measuring = True
    result = {'bytes': fixture.stat().st_size, 'heap': heap, 'args': args}

    def poll():
        nonlocal status, peak, rss, used_cpu, executed
        if status is not None:
            return
        found, code = os.waitpid(pid, os.WNOHANG)
        if found:
            status = code
            return
        try:
            executed = executed or os.readlink(f'/proc/{pid}/exe') == str(binary)
            if not executed:
                return
            fields = Path(f'/proc/{pid}/stat').read_text().split(') ', 1)[1].split()
            used_cpu = (int(fields[11]) + int(fields[12])) / os.sysconf('SC_CLK_TCK')
            for line in Path(f'/proc/{pid}/status').read_text().splitlines():
                if line.startswith('VmHWM:'):
                    peak = max(peak, int(line.split()[1]) / 1024)
                elif line.startswith('VmRSS:'):
                    rss = int(line.split()[1]) / 1024
            if measuring and rss > 2048:
                raise MemoryError('resource probe guard exceeded 2 GiB RSS')
        except FileNotFoundError:
            pass

    def pump(duration=.01):
        deadline = time.monotonic() + duration
        while time.monotonic() < deadline and status is None:
            if select.select([master], [], [], min(.01, max(0, deadline - time.monotonic())))[0]:
                try:
                    data = os.read(master, 65536)
                except OSError:
                    data = b''
                if data:
                    screen.feed(data)
            poll()

    def until(predicate, limit=None):
        deadline = time.monotonic() + (timeout if limit is None else limit)
        while not predicate():
            if status is not None:
                raise RuntimeError('editor exited before acknowledgment')
            if time.monotonic() > deadline:
                raise TimeoutError(screen.text)
            pump(.001)

    def cursor_line():
        match = re.search(r'Ln (\d+)/', screen.lines[-1])
        return int(match[1]) if match else None

    try:
        until(lambda: bool(screen.text.strip()))
        result['first_paint_ms'] = (time.monotonic() - start) * 1000
        until(lambda: ('MEMORY_BEGIN' in screen.text and cursor_line() == 1)
              or 'Open failed:' in screen.text)
        if 'Open failed:' in screen.text:
            result.update(outcome='refused', diagnostic=screen.text)
        else:
            result['open_ms'] = (time.monotonic() - start) * 1000
            result['load_peak_mib'] = peak
            pump(.5)
            idle_cpu, idle_start = used_cpu, time.monotonic()
            pump(1)
            result['idle_cpu_percent'] = 100 * (used_cpu - idle_cpu) / (time.monotonic() - idle_start)
            result['open_rss_mib'] = rss
            tick = time.monotonic()
            os.write(master, b'\x1b[1;5F')
            until(lambda: 'MEMORY_END' in screen.text and cursor_line() is not None and cursor_line() > 1)
            result['jump_to_end_ms'] = (time.monotonic() - tick) * 1000
            tick = time.monotonic()
            os.write(master, b'\x1b[1;5H')
            until(lambda: 'MEMORY_BEGIN' in screen.text and cursor_line() == 1)
            result['jump_to_start_ms'] = (time.monotonic() - tick) * 1000
            latencies = []
            for line in range(2, 32):
                tick = time.monotonic()
                os.write(master, b'\x1b[B')
                until(lambda: cursor_line() == line)
                latencies.append((time.monotonic() - tick) * 1000)
            result['navigation_p50_ms'] = statistics.median(latencies)
            result['navigation_p95_ms'] = render.percentile(latencies, .95)
            os.write(master, b'\x1b[1;5H')
            until(lambda: cursor_line() == 1 and 'MEMORY_BEGIN' in screen.text)
            edits, undos = [], []
            for _ in range(edit_repeats):
                tick = time.monotonic()
                os.write(master, b'Z')
                until(lambda: 'ZMEMORY_BEGIN' in screen.text)
                edits.append((time.monotonic() - tick) * 1000)
                tick = time.monotonic()
                os.write(master, b'\x1a')
                until(lambda: 'ZMEMORY_BEGIN' not in screen.text and 'MEMORY_BEGIN' in screen.text)
                undos.append((time.monotonic() - tick) * 1000)
            result.update(edit_ms=statistics.median(edits), undo_ms=statistics.median(undos),
                          edit_p95_ms=render.percentile(edits, .95), undo_p95_ms=render.percentile(undos, .95),
                          edit_samples_ms=edits, undo_samples_ms=undos)
            result['after_edit_rss_mib'] = rss
            result['outcome'] = 'opened'
    finally:
        measuring = False
        shutdown_start = time.monotonic()
        try:
            if status is None:
                os.write(master, b'\x11')
                deadline = time.monotonic() + shutdown_timeout
                while status is None and time.monotonic() < deadline:
                    pump(.05)
            if status is None:
                os.kill(pid, signal.SIGTERM)
                pump(.5)
            if status is None:
                os.kill(pid, signal.SIGKILL)
                _, status = os.waitpid(pid, 0)
        finally:
            os.close(master)
        result.update(peak_mib=peak, exit_code=os.waitstatus_to_exitcode(status),
                      shutdown_ms=(time.monotonic() - shutdown_start) * 1000)
        (directory / 'screen.txt').write_text(screen.text)
        (directory / 'result.json').write_text(json.dumps(result, indent=2))
    if result['exit_code']:
        raise RuntimeError(f'editor exit {result["exit_code"]}')
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--binary', type=Path, required=True)
    parser.add_argument('--output-root', type=Path, default=Path('build/performance/memory'))
    parser.add_argument('--label', default='memory')
    parser.add_argument('--sizes', default='4096,1048576,10485760,52428800')
    parser.add_argument('--kinds', default='ascii,unicode,long-lines')
    parser.add_argument('--repeats', type=int, default=3)
    parser.add_argument('--edits', type=int, default=1, help='insert/Undo pairs per process')
    parser.add_argument('--heap', default=None)
    parser.add_argument('--large-files', action='store_true',
                        help='allow opt-in disk-backed files up to 10 GiB; use a disk output root')
    parser.add_argument('--timeout', type=float, default=30, help='acknowledgment deadline in seconds')
    parser.add_argument('--shutdown-timeout', type=float, default=3,
                        help='normal exit deadline; pending first recovery export may need more time')
    parser.add_argument('--remove-fixtures', action='store_true', help='remove each corpus after its cases finish')
    args = parser.parse_args()
    binary = args.binary.resolve()
    sizes = [int(value) for value in args.sizes.split(',')]
    kinds = args.kinds.split(',')
    maximum = 10 << 30 if args.large_files else 128 << 20
    if (args.repeats < 1 or args.edits < 1 or not sizes or min(sizes) < 4096
            or max(sizes) > maximum or args.timeout <= 0 or args.shutdown_timeout <= 0):
        parser.error('positive repeats/deadlines and sizes within the selected range required')
    if set(kinds) - {'ascii', 'unicode', 'long-lines'}:
        parser.error('unknown fixture kind')
    args.output_root.mkdir(parents=True, exist_ok=True)
    output = Path(tempfile.mkdtemp(prefix=args.label + '-', dir=args.output_root.resolve()))
    project = Path(__file__).resolve().parents[2]
    digest = render.sha256(binary)
    metadata = {'binary': str(binary), 'sha256': digest, 'harness_sha256': render.sha256(Path(__file__)),
                'cpu': min(os.sched_getaffinity(0)), 'cache': 'pre-read; residency not guaranteed',
                'terminal': '24x80', 'edit_repeats': args.edits,
                'provenance': render.build_provenance(binary, digest, render.source_state(project))}
    (output / 'metadata.json').write_text(json.dumps(metadata, indent=2))
    print(str(output), flush=True)
    rows = []
    for size in sizes:
        for kind in kinds:
            # Even the long-line small fixture has enough lines for the navigation probe.
            if kind == 'long-lines' and size < 1 << 20:
                continue
            if shutil.disk_usage(output).free < 3 * size + (256 << 20):
                raise OSError('insufficient output-disk space for corpus and private text snapshots')
            fixture = output / f'{kind}-{size}.txt'
            create_fixture(fixture, size, kind)
            for repeat in range(args.repeats):
                directory = output / f'{kind}-{size}-{repeat}'
                directory.mkdir()
                row = run_case(binary, fixture, directory, metadata['cpu'], args.heap, args.edits,
                               args.timeout, args.shutdown_timeout)
                row.update(kind=kind, repeat=repeat)
                rows.append(row)
                (output / 'results.json').write_text(json.dumps(rows, indent=2))
                print(json.dumps({key: value for key, value in row.items() if key != 'args'}), flush=True)
            if args.remove_fixtures:
                fixture.unlink()


if __name__ == '__main__':
    main()
