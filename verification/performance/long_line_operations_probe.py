#!/usr/bin/env python3
"""Opt-in native long-line End/Home, scroll and finite-pattern UI diagnostic.

Run serially on disk. Edit/Undo touches only the private in-memory document;
the new or reused disk corpus must remain byte-identical. Pattern phases prove visible prefix
decoration and acknowledged scrolling, never completion of a full-file count.
"""
from __future__ import annotations

import argparse
from collections import Counter
import contextlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import subprocess
import time

from comparison_terminal import TmuxTerminal
from editor_comparison import available_mib, fingerprint, profile, save
from native_paste_probe import position
import render_benchmark as render
import search_resource_benchmark as search

TAIL = 'OPS_LINE_TAIL_0000000000'
PADDING = b'OPS_PADDING\n' * 64


def create_corpus(path, size, line_bytes):
    """Exact bytes, unique heads/tails, plus enough short rows to pan an 8 MiB line."""
    short_rows = PADDING
    room = size - len(search.HEADER) - len(short_rows) - len(search.FOOTER)
    if line_bytes < 64 or room < 2 * line_bytes:
        raise ValueError('at least two complete long rows are required')
    records, remainder = divmod(room, line_bytes)
    with Path(path).open('xb') as output:
        output.write(search.HEADER)
        for index in range(records):
            head, tail = f'R{index:010d} '.encode(), f'|OPS_LINE_TAIL_{index:010d}'.encode()
            output.write(head + b'a' * (line_bytes - 1 - len(head) - len(tail)) + tail + b'\n')
        if remainder:
            output.write(b'.' * (remainder - 1) + b'\n')
        output.write(short_rows)
        output.write(search.FOOTER)
    proof = fingerprint(path)
    assert proof['bytes'] == size
    return dict(kind='ascii-unique-long-line-tails', line_bytes=line_bytes, records=records,
                remainder=remainder, first_long_line_1based=2, first_long_line_tail=TAIL, **proof)


def inspect_corpus(path, line_bytes):
    """Validate a reused canonical fixture with bounded reads, never a whole 8 MiB row."""
    path = Path(path)
    size = path.stat().st_size
    room = size - len(search.HEADER) - len(PADDING) - len(search.FOOTER)
    if line_bytes < 64 or room < 2 * line_bytes:
        raise ValueError('at least two complete long rows are required')
    records, remainder = divmod(room, line_bytes)

    def require(stream, expected):
        if stream.read(len(expected)) != expected:
            raise ValueError('fixture differs from the canonical long-line corpus')

    def repeated(stream, character, count):
        while count:
            length = min(count, 64 * 1024)
            require(stream, character * length)
            count -= length

    with path.open('rb') as stream:
        require(stream, search.HEADER)
        for index in range(records):
            head, tail = f'R{index:010d} '.encode(), f'|OPS_LINE_TAIL_{index:010d}'.encode()
            require(stream, head)
            repeated(stream, b'a', line_bytes - 1 - len(head) - len(tail))
            require(stream, tail + b'\n')
        if remainder:
            repeated(stream, b'.', remainder - 1)
            require(stream, b'\n')
        require(stream, PADDING + search.FOOTER)
        if stream.read(1):
            raise ValueError('fixture has an unexpected suffix')
    return dict(kind='ascii-unique-long-line-tails', line_bytes=line_bytes, records=records,
                remainder=remainder, first_long_line_1based=2, first_long_line_tail=TAIL, **fingerprint(path))


def io_counters(pid, binary):
    """Logical and storage-accounted process IO are distinct; missing is not zero."""
    try:
        if os.readlink(f'/proc/{pid}/exe') != str(Path(binary).resolve()):
            return None
        return {key: int(value) for key, value in
                (row.split(':', 1) for row in Path(f'/proc/{pid}/io').read_text().splitlines())}
    except (FileNotFoundError, ProcessLookupError, PermissionError):
        return None


def io_delta(before, after):
    if before is None or after is None:
        return None
    if any(after[key] < value for key, value in before.items() if key in after):
        return None
    return {key: after[key] - value for key, value in before.items() if key in after}


def body_row_with_token(screen, token):
    for row in screen:
        match = re.search(r'(?:^|[│┃|])\s*(-?\d+)\s+(.*)', row)
        if match and re.search(r'(?<![A-Za-z0-9_])' + re.escape(token) + r'(?![A-Za-z0-9_])', match[2]):
            return dict(display_line=int(match[1]), row=row)
    return None


def at_position(screen, line, total, column):
    return position(screen) == (line, total, column)


def ordinary_end_ack(screen, total, column):
    return at_position(screen, 2, total, column) and body_row_with_token(screen, TAIL) is not None


def numbered_rows(screen):
    rows = []
    for row in screen:
        match = re.search(r'(?:^|[│┃|])\s*(\d+)\s+(.*)', row)
        if match:
            rows.append(int(match[1]))
    return rows


def page_down_target(screen):
    """Page moves by current painted body height; notifications can change it."""
    current, rows = position(screen), numbered_rows(screen)
    if current is None or len(rows) < 2 or rows != list(range(rows[0], rows[0] + len(rows))):
        raise ValueError('complete consecutive numbered body rows and caret status required')
    step = len(rows)
    line = min(current[1], current[0] + step)
    first = rows[0] + step
    return (line, current[1], current[2]), first


def page_target_ack(screen, target):
    expected_position, first = target
    return position(screen) == expected_position and bool(numbered_rows(screen)) \
        and numbered_rows(screen)[0] == first \
        and body_row_with_token(screen, f'R{first - 2:010d}') is not None


def mode_selected(screen, mode):
    return any(search.FIELD.search(row) and mode in row for row in screen)


class Operations(search.Experiment):
    def phase(self, name):
        return self.monitor.phase(name), io_counters(self.pane.pid, self.args.binary)

    def add_phase(self, phase, **extra):
        if isinstance(phase, tuple):
            timing, before = phase
            after = io_counters(self.pane.pid, self.args.binary)
            super().add_phase(timing, process_io_before=before, process_io_after=after,
                              process_io_delta=io_delta(before, after), **extra)
        else:
            # Inherited input fences have no before-IO capture. Do not invent one.
            super().add_phase(phase, process_io_before=None, process_io_after=None,
                              process_io_delta=None, **extra)

    def run_log(self):
        opening = self.phase('opening-full-log-history')
        self.until(lambda screen: search.body_contains(screen, 'SEARCH_END'))
        deadline, next_home = time.monotonic() + self.args.timeout, 0.0
        while not search.history_ready(self.capture(), self.corpus['newlines'] + 1):
            now = time.monotonic()
            if now >= deadline:
                raise TimeoutError('full Log history did not become available')
            if now >= next_home:
                self.pane.send(search.HOME); next_home = now + .25
            time.sleep(.002)
        self.snapshot('opened-full-log-history')
        self.add_phase(opening)
        self.pane.send(search.HOME)
        self.until(lambda screen: search.body_contains(screen, 'SEARCH_BEGIN'))
        self.pane.send(b'\x1b[B')
        self.until(lambda screen: body_row_with_token(screen, 'R0000000000') is not None
                   and not search.body_contains(screen, 'SEARCH_BEGIN'))
        for repeat in range(2):
            name = 'cold' if repeat == 0 else 'warm'
            self.action(name + '-read-only-line-end', b'\x1b[F',
                        lambda screen: body_row_with_token(screen, TAIL) is not None)
            self.result['phases'][-1].update(expected_logical_line_1based=2,
                true_tail_ack=body_row_with_token(self.screen, TAIL), numeric_caret_status_available=False)
            self.action(name + '-read-only-line-home', b'\x1b[H',
                        lambda screen: body_row_with_token(screen, 'R0000000000') is not None
                        and body_row_with_token(screen, TAIL) is None)
        self.quit_normally()

    def action(self, name, keys, predicate):
        phase = self.phase(name)
        sent = time.monotonic_ns()
        self.pane.send(keys)
        self.until(predicate)
        self.snapshot(name)
        self.add_phase(phase, input_sent_ns=sent,
                       acknowledgment_ms=(time.monotonic_ns() - sent) / 1e6,
                       position=position(self.screen), viewport=search.viewport_anchor(self.screen))
        return position(self.screen), search.viewport_anchor(self.screen)

    def top(self):
        total = self.corpus['newlines'] + 1
        self.pane.send(search.HOME)
        self.until(lambda screen: at_position(screen, 1, total, 1)
                   and search.body_contains(screen, 'SEARCH_BEGIN'))
        self.pane.send(b'\x1b[B')
        self.until(lambda screen: at_position(screen, 2, total, 1)
                   and search.viewport_anchor(screen) == 'R0000000000')

    def select_mode(self, name):
        phase = self.phase(name.lower() + '-mode-selection')
        self.pane.send(b'\x01\x7f')
        self.until(lambda screen: search.field_ack(screen, ''))
        # Find -> case -> whole word -> mode. Return along the same focus path.
        self.pane.send(b'\t\t\t ')
        self.until(lambda screen: any('literal text' in row for row in screen))
        self.pane.send((b'\x1b[F' if name == 'Regex' else b'\x1b[H\x1b[B') + b'\r')
        self.until(lambda screen: mode_selected(screen, name)
                   and not any('literal text' in row for row in screen))
        self.pane.send(b'\x1b[Z\x1b[Z\x1b[Z')
        self.snapshot(name.lower() + '-mode-selected')
        self.add_phase(phase, match_mode=name, selected_control_confirmed=True)

    def pattern(self, name, mode, query):
        self.top()
        self.pane.send(b'\x06')
        self.until(search.search_open)
        self.select_mode(mode)
        baseline = search.body_character_styles(self.ansi(), 'a')
        if not baseline:
            raise RuntimeError('no dense document cells before pattern input')
        base_style = Counter(baseline).most_common(1)[0][0]
        phase = self.phase(name + '-prefix-highlight')
        sent = time.monotonic_ns()
        self.pane.send(b'\x01' + query.encode())
        self.until(lambda screen: search.field_ack(screen, query))
        field_ms = (time.monotonic_ns() - sent) / 1e6

        def highlighted(_):
            styles = search.body_character_styles(self.ansi(), 'a')
            return bool(styles) and all(style != base_style for style in styles)

        self.until(highlighted)
        styles = search.body_character_styles(self.ansi(), 'a')
        self.snapshot(name + '-prefix-highlight')
        (self.case / (name + '.ansi.txt')).write_text('\n'.join(self.ansi()) + '\n')
        self.add_phase(phase, query=query, match_mode=mode, input_sent_ns=sent,
                       field_echo_ms=field_ms, all_visible_highlight_ms=(time.monotonic_ns() - sent) / 1e6,
                       visible_dense_cells=len(styles), highlighted_cells=len(styles),
                       metrics_at_ack=self.diagnostics.read(), full_count_required=False)
        before = search.viewport_anchor(self.screen)
        metrics = self.diagnostics.read()
        self.action(name + '-pgdn', b'\x1b[6~',
                    lambda screen: search.viewport_anchor(screen) not in (None, before))
        self.result['phases'][-1]['metrics_at_send'] = metrics
        self.until(highlighted)
        self.snapshot(name + '-scrolled-highlight')
        self.close_search_for_shutdown()
        phase = self.phase(name + '-after-close')
        self.observe(self.args.hold_seconds)
        self.add_phase(phase, metrics_after=self.diagnostics.read())

    def run(self):
        if self.args.mode == 'log':
            self.run_log()
            return
        total = self.corpus['newlines'] + 1
        opening = self.phase('opening')
        self.until(lambda screen: at_position(screen, 1, total, 1)
                   and search.body_contains(screen, 'SEARCH_BEGIN'))
        self.snapshot('opened')
        self.add_phase(opening)
        self.top()
        original = position(self.screen), search.viewport_anchor(self.screen)
        cold = self.action('cold-pgdn', b'\x1b[6~',
                           lambda screen: position(screen) is not None and position(screen)[0] > 2
                           and search.viewport_anchor(screen) not in (None, original[1]))
        self.action('warm-pgup', b'\x1b[5~',
                    lambda screen: position(screen) == original[0]
                    and search.viewport_anchor(screen) == original[1])
        self.action('warm-pgdn', b'\x1b[6~',
                    lambda screen: position(screen) == cold[0]
                    and search.viewport_anchor(screen) == cold[1])
        self.action('return-pgup', b'\x1b[5~', lambda screen: position(screen) == original[0])
        self.action('line-end', b'\x1b[F',
                    lambda screen: ordinary_end_ack(screen, total, self.args.line_bytes))
        self.action('line-home', b'\x1b[H',
                    lambda screen: at_position(screen, 2, total, 1)
                    and search.viewport_anchor(screen) == original[1])
        self.action('edit', b'Z', lambda screen: at_position(screen, 2, total, 2)
                    and any('ZR0000000000' in row for row in screen))
        self.action('undo', b'\x1a', lambda screen: at_position(screen, 2, total, 1)
                    and search.viewport_anchor(screen) == original[1]
                    and not any('ZR0000000000' in row for row in screen))
        # A notification or scrollbar can reduce the body/page height. Derive
        # this move from the post-Undo layout, not the initial cold PgDn.
        target = page_down_target(self.screen)
        self.action('after-undo-pgdn', b'\x1b[6~', lambda screen: page_target_ack(screen, target))
        self.result['phases'][-1].update(expected_position=target[0], expected_first_numbered_row=target[1],
                                        oracle='current-painted-body-height')
        self.pattern('regex', 'Regex', 'a.a')
        self.pattern('wildcard', 'Wildcard', 'a?a')
        self.quit_normally()

    def quit_normally(self):
        phase = self.phase('final-idle')
        self.observe(self.args.hold_seconds)
        self.snapshot('final-idle')
        self.add_phase(phase, hold_seconds=self.args.hold_seconds,
                       after_last_read_only_home=self.args.mode == 'log',
                       viewport=search.viewport_anchor(self.screen))
        sent = time.monotonic_ns()
        self.pane.send(b'\x11')
        deadline = time.monotonic() + self.args.timeout
        while self.pane.exit_status() is None:
            if self.monitor.reason or self.monitor.failure:
                raise RuntimeError(self.monitor.reason or self.monitor.failure)
            if time.monotonic() >= deadline:
                raise TimeoutError('normal quit timed out')
            time.sleep(.005)
        receipt = self.pane.exit_status()
        if not receipt['exited'] or receipt['exit_code'] != 0 or receipt['end_ns'] < sent:
            raise RuntimeError('normal exit was not acknowledged')
        self.result.update(outcome='ok', shutdown_ms=(receipt['end_ns'] - sent) / 1e6)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--binary', type=Path, required=True)
    parser.add_argument('--output-root', type=Path, required=True)
    parser.add_argument('--fixture', type=Path,
                        help='reuse an unchanged canonical long-line corpus instead of creating a new one')
    parser.add_argument('--size-mib', type=int, default=100)
    parser.add_argument('--line-bytes', type=int, default=262144)
    parser.add_argument('--mode', choices=('ordinary', 'log'), default='ordinary')
    parser.add_argument('--native-arg', action='append', default=[])
    parser.add_argument('--native-stderr-log', action='store_true',
                        help='write diagnostics to fresh case/native-stderr.log without altering the PTY oracle')
    parser.add_argument('--cpu', type=int, default=min(os.sched_getaffinity(0)))
    parser.add_argument('--timeout', type=float, default=300)
    parser.add_argument('--hold-seconds', type=float, default=2)
    parser.add_argument('--rss-limit-mib', type=int, default=768)
    parser.add_argument('--min-available-mib', type=int, default=2048)
    parser.add_argument('--sample-ms', type=float, default=20)
    args = parser.parse_args(argv)
    if not 1 <= args.size_mib <= 1000 or not 1024 <= args.line_bytes <= 8 * search.MIB:
        parser.error('size-mib must be 1..1000 and line-bytes 1024..8388608')
    if args.fixture and (not args.fixture.is_file() or not 1024 <= args.fixture.stat().st_size <= 1000 * search.MIB + 1):
        parser.error('--fixture must be an existing canonical corpus of 1024..1048576001 bytes')
    size = args.fixture.stat().st_size if args.fixture else args.size_mib * search.MIB + 1
    if args.mode == 'log' and size < 100 * search.MIB:
        parser.error('automatic Log experiment needs size-mib >= 100')
    if args.mode == 'ordinary' and size // args.line_bytes < 64:
        parser.error('at least 64 long rows are required for page navigation')
    if any(not math.isfinite(value) or value <= 0 for value in
           (args.timeout, args.hold_seconds, args.sample_ms)) or args.cpu not in os.sched_getaffinity(0):
        parser.error('positive finite timings and an allowed CPU are required')
    if args.rss_limit_mib < 64 or args.min_available_mib < 128:
        parser.error('resource guards are too small')
    binary, root = args.binary.resolve(), args.output_root.resolve()
    args.binary = binary
    if not os.access(binary, os.X_OK) or not shutil.which('tmux'):
        parser.error('native binary and tmux are required')
    if available_mib() < args.min_available_mib:
        parser.error('insufficient host MemAvailable')
    fixture = args.fixture.resolve() if args.fixture else root / 'corpus.txt'
    if args.fixture:
        initial_stat = fixture.stat()
        corpus = inspect_corpus(fixture, args.line_bytes)
    root.mkdir(parents=True, exist_ok=False)
    filesystem = subprocess.check_output(['stat', '-f', '-c', '%T', str(root)], text=True).strip()
    if filesystem in ('tmpfs', 'ramfs') or shutil.disk_usage(root).free < 4 * size + 2 * (1 << 30):
        parser.error('use disk storage with space for corpus snapshots')
    if not args.fixture:
        corpus = create_corpus(fixture, size, args.line_bytes)
        initial_stat = fixture.stat()
    case = root / 'case'; case.mkdir()
    command, environment = profile('tuink', binary, case, fixture)
    if args.mode == 'log':
        from log_follow_benchmark import configure_log
        configure_log(case / 'home/.config/tuink/tuink.properties', 250)
    command[1:1] = args.native_arg
    link = case / 'source.txt'
    initial_link = link.lstat()
    metrics_path = case / 'search-metrics.json'
    command[1:1] = [f'-Dtuink.search.metrics={metrics_path}', '-Dtuink.search.scope=fixed']
    binary_hash = render.sha256(binary)
    checkout = render.source_state(Path(__file__).resolve().parents[2])
    names = ('long_line_operations_probe.py', 'native_paste_probe.py', 'search_resource_benchmark.py',
             'comparison_terminal.py', 'editor_comparison.py', 'render_benchmark.py')
    hashes = {name: render.sha256(Path(__file__).with_name(name)) for name in names}
    result = dict(schema=1, kind='native-long-line-operations', outcome='failed', phases=[], corpus=corpus,
                  binary_sha256=binary_hash, build_provenance=render.build_provenance(binary, binary_hash, checkout),
                  run_checkout=checkout, harness_sha256=hashes, argv=command, environment=environment,
                  arguments=vars(args) | dict(binary=str(binary), output_root=str(root), fixture=str(fixture)),
                  terminal=dict(rows=24, columns=120, TERM='tmux-256color'),
                  measurement_intent='acknowledged-long-line-operations-and-prefix-highlights',
                  metric='input send to confirmed status, viewport or cell style; includes terminal transport',
                  process_sampling_ms=args.sample_ms, cpu_tick_seconds=1 / os.sysconf('SC_CLK_TCK'),
                  full_file_count_required=False, intentional_in_memory_edit_undone=args.mode == 'ordinary',
                  cache_policy='created or reused canonical corpus, validated/hash-read sequentially; residency not guaranteed',
                  timing_notes='cold/warm names mean first/repeated commands, not OS page-cache residency. '
                               'Phase rchar/wchar include cached reads and terminal IO; read_bytes/write_bytes are '
                               'process storage-accounting counters, not physical-device bandwidth.')
    args.rows, args.cols, args.operations = 24, 120, 'control'
    diagnostics = search.Diagnostics(metrics_path)
    with TmuxTerminal(root / 'terminal', 24, 120) as terminal:
        pane = terminal.launch(command, case, environment, args.cpu, stderr_log=args.native_stderr_log)
        monitor = search.ResourceMonitor(pane, binary, args.rss_limit_mib, args.min_available_mib, args.sample_ms / 1000)
        experiment = Operations(pane, monitor, diagnostics, case, args, corpus, result)
        try:
            experiment.run()
        except Exception as failure:
            result['diagnostic'] = str(failure)
            with contextlib.suppress(Exception):
                experiment.screen = pane.screen(); experiment.snapshot('failed')
        finally:
            pane.close(); monitor.close()
            result.update(exit=pane.exit_status(), observed_native_exec=monitor.observed_exec,
                          observed_cpu_affinity=monitor.observed_affinity, observed_cpu_affinity_pid=pane.pid,
                          process_last_sample=monitor.last,
                          guard=monitor.reason, monitor_failure=monitor.failure)
            save(root / 'resource-samples.json', monitor.samples)
    save(root / 'search-events.json', diagnostics.events)
    final_stat, final_link = fixture.stat(), link.lstat()
    result['source_proof'] = dict(initial=corpus, final=fingerprint(fixture), identity_unchanged=
        (initial_stat.st_dev, initial_stat.st_ino, initial_stat.st_mtime_ns, initial_stat.st_size)
        == (final_stat.st_dev, final_stat.st_ino, final_stat.st_mtime_ns, final_stat.st_size))
    result['source_link_unchanged'] = (initial_link.st_dev, initial_link.st_ino, initial_link.st_mtime_ns) \
        == (final_link.st_dev, final_link.st_ino, final_link.st_mtime_ns) and link.resolve() == fixture
    result['hashes_unchanged'] = render.sha256(binary) == binary_hash and all(
        render.sha256(Path(__file__).with_name(name)) == digest for name, digest in hashes.items())
    if not all(result[key] for key in ('observed_native_exec', 'source_link_unchanged', 'hashes_unchanged')) \
            or not result['source_proof']['identity_unchanged'] \
            or result['source_proof']['final'] != {key: corpus[key] for key in ('sha256', 'bytes', 'newlines')}:
        result.update(outcome='failed', diagnostic=result.get('diagnostic') or 'source/native/hash proof failed')
    save(root / 'result.json', result)
    print(json.dumps({key: result.get(key) for key in ('outcome', 'diagnostic', 'phases', 'shutdown_ms')},
                     indent=2, ensure_ascii=False, default=str))
    return 0 if result['outcome'] == 'ok' else 1


if __name__ == '__main__':
    raise SystemExit(main())
