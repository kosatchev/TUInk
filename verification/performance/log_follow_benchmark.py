#!/usr/bin/env python3
"""Opt-in native Log experiment: real append -> visible tmux acknowledgment.

All corpus/profile files are new and owned by this experiment. No editor Save
or text-edit command is sent. Run serially on disk, never during another gate.
"""
from __future__ import annotations

import argparse
import contextlib
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import statistics
import subprocess
import sys
import time

from comparison_terminal import TmuxTerminal
from editor_comparison import Monitor, available_mib, fingerprint, position, profile, save
from memory_benchmark import create_fixture
import render_benchmark as render

MIB = 1 << 20
HOME, END = b'\x1b[1;5H', b'\x1b[1;5F'
REFRESH_INTERVALS = (100, 250, 500, 1000, 2000)


def preparation_visible(screen):
    return bool(re.search(r'Подготовка(?: файла)?:\s*\d', '\n'.join(screen)))


def log_state(screen):
    match = re.search(r'Лог\s*·\s*(слежение|пауза)', '\n'.join(screen))
    return match.group(1) if match else None


def marker_number(screen, token):
    pattern = re.compile(r'(?:^|[│┃|])\s*(-?[1-9]\d*)\s+' + re.escape(token) + r'\s*[│┃|█]?\s*$')
    for row in screen:
        match = pattern.search(row)
        if match:
            return int(match.group(1))
    return None


def negative_marker(screen, token):
    number = marker_number(screen, token)
    return number is not None and number < 0


def tail_ack(screen, token):
    # The unified viewer gains absolute tail numbers once the index is ready.
    return log_state(screen) == 'слежение' and position('tuink', screen)[0] is None \
        and marker_number(screen, token) is not None


def history_total(screen):
    line, total = position('tuink', screen)
    if line == 1:
        return total
    # A narrow status can clip the unit after a complete number. Require its
    # visible delimiter: a bare numeric right edge might itself be truncated.
    match = re.search(r'Лог[^\n]*доступно:\s*(\d+)[^\S\n]+(?:строк\b|(?:стро|стр|ст|с)?[^\S\n]*$)',
                      '\n'.join(screen), re.MULTILINE)
    return int(match.group(1)) if match else None


def history_ack(screen, initial_newlines=0):
    total = history_total(screen)
    return marker_number(screen, 'MEMORY_BEGIN') == 1 and '[Disable log]' in '\n'.join(screen) \
        and total is not None and total > 1 and total >= initial_newlines + 1


def history_pinned_ack(screen, appended_token):
    """Readiness was proved before append; a longer status may clip its line count."""
    text = '\n'.join(screen)
    return marker_number(screen, 'MEMORY_BEGIN') == 1 and log_state(screen) == 'пауза' \
        and '[Disable log]' in text and appended_token not in text


def search_open(screen):
    return any(re.search(r'(?:\bFind:|Поиск в хвосте:)', row) for row in screen)


def completed_search_count(screen):
    match = re.search(r'(?:Найдено:\s*|\bFind\s+)(\d+)(\+)?(?:\s|$)', '\n'.join(screen))
    return int(match.group(1)) if match and not match.group(2) else None


def ordinary_eof(screen, token, newlines):
    line, total = position('tuink', screen)
    return line == total == newlines + 1 and token in '\n'.join(screen) \
        and '[Disable log]' not in '\n'.join(screen) and log_state(screen) is None


def configure_log(path, refresh_ms):
    """Only alter a fresh isolated profile; preserve other strict settings."""
    if refresh_ms not in REFRESH_INTERVALS:
        raise ValueError('unsupported refresh interval')
    text = path.read_text()
    for name in ('logAutoThresholdMiB', 'logRefreshIntervalMs'):
        text = re.sub(r'(?m)^ui\.' + name + r'=.*\n?', '', text)
    path.write_text(text.rstrip('\n') + '\nui.logAutoThresholdMiB=100\n'
                    + f'ui.logRefreshIntervalMs={refresh_ms}\n')


class AppendLedger:
    """Expected full SHA is extended only by this writer's exact append bytes."""
    def __init__(self, path):
        self.path = Path(path)
        status = self.path.stat()
        self.identity = status.st_dev, status.st_ino
        self.digest = hashlib.sha256()
        self.bytes = self.newlines = 0
        with self.path.open('rb') as source:
            while chunk := source.read(4 * MIB):
                self.digest.update(chunk)
                self.bytes += len(chunk)
                self.newlines += chunk.count(b'\n')
        self.initial = self.expected()
        self.records = []

    def expected(self):
        return dict(sha256=self.digest.hexdigest(), bytes=self.bytes, newlines=self.newlines)

    def append(self, token):
        if not re.fullmatch(r'LOG_FOLLOW_[A-Z0-9_]{1,48}', token):
            raise ValueError('a bounded unique ASCII marker is required')
        if any(record['token'] == token for record in self.records):
            raise ValueError('marker must be unique')
        status = self.path.stat()
        if (status.st_dev, status.st_ino) != self.identity or status.st_size != self.bytes:
            raise RuntimeError('corpus identity/size changed outside the writer')
        data = (token + '\n').encode('ascii')
        started = time.monotonic_ns()
        with self.path.open('ab', buffering=0) as output:
            if output.write(data) != len(data):
                raise OSError('short marker append')
        written = time.monotonic_ns()
        self.digest.update(data)
        self.bytes += len(data)
        self.newlines += 1
        record = dict(token=token, started_ns=started, written_ns=written, bytes=len(data))
        self.records.append(record)
        return record

    def append_backlog(self, lines):
        """Put one marker outside the final 2000-row window in a single known append."""
        if not 2000 < lines <= 100000:
            raise ValueError('backlog must exceed the tail window and remain bounded')
        middle, latest = 'LOG_FOLLOW_BACKLOG_MIDDLE', 'LOG_FOLLOW_BACKLOG_LATEST'
        if any(record['token'] == latest for record in self.records):
            raise ValueError('backlog may only be appended once')
        status = self.path.stat()
        if (status.st_dev, status.st_ino) != self.identity or status.st_size != self.bytes:
            raise RuntimeError('corpus identity/size changed outside the writer')
        data = (middle + '\n').encode() + b'LOG_FOLLOW_BACKLOG_ROW\n' * (lines - 2) + (latest + '\n').encode()
        started = time.monotonic_ns()
        with self.path.open('ab', buffering=0) as output:
            if output.write(data) != len(data):
                raise OSError('short backlog append')
        written = time.monotonic_ns()
        middle_line = self.newlines + 1
        self.digest.update(data); self.bytes += len(data); self.newlines += lines
        record = dict(token=latest, middle_token=middle, middle_line=middle_line, lines=lines,
                      started_ns=started, written_ns=written, bytes=len(data),
                      payload_sha256=hashlib.sha256(data).hexdigest())
        self.records.append(record)
        return record

    def verify(self):
        status = self.path.stat()
        actual = fingerprint(self.path)
        return dict(expected=self.expected(), actual=actual,
                    identity_unchanged=(status.st_dev, status.st_ino) == self.identity,
                    matches=actual == self.expected())


class Experiment:
    def __init__(self, pane, monitor, directory, args, ledger, result):
        self.pane, self.monitor, self.directory = pane, monitor, directory
        self.args, self.ledger, self.result = args, ledger, result
        self.screen = []

    def capture(self):
        if self.monitor.reason or self.monitor.failure:
            raise RuntimeError(self.monitor.reason or self.monitor.failure)
        if self.pane.exit_status() is not None:
            raise RuntimeError('editor exited before the requested quit')
        self.screen = self.pane.screen()
        elapsed = (time.monotonic_ns() - self.pane.start_ns) / 1e6
        if self.result.get('first_tail_ms') is None and tail_ack(self.screen, 'MEMORY_END'):
            self.result['first_tail_ms'] = elapsed
            self.result['first_tail_while_preparing'] = preparation_visible(self.screen)
        return self.screen

    def until(self, predicate, timeout=None):
        deadline = time.monotonic() + (self.args.timeout if timeout is None else timeout)
        while True:
            screen = self.capture()
            if predicate(screen):
                return screen
            if time.monotonic() >= deadline:
                raise TimeoutError('visible acknowledgment timed out')
            time.sleep(.002)

    def snapshot(self, name):
        (self.directory / (name + '.txt')).write_text('\n'.join(self.screen) + '\n')

    def append_and_ack(self, token, previous=None):
        self.capture()
        preparing = preparation_visible(self.screen)
        record = self.ledger.append(token)
        self.until(lambda screen: tail_ack(screen, token)
                   and (previous is None or previous in '\n'.join(screen)))
        elapsed = (time.monotonic_ns() - record['started_ns']) / 1e6
        return dict(token=token, latency_ms=elapsed,
                    write_ms=(record['written_ns'] - record['started_ns']) / 1e6,
                    preparing_at_send=preparing, preparing_at_ack=preparation_visible(self.screen),
                    process_rss_mib=self.monitor.rss, process_hwm_mib=self.monitor.peak,
                    process_cpu_seconds=self.monitor.cpu)

    def stable(self, predicate, seconds):
        deadline = time.monotonic() + seconds
        while True:
            if not predicate(self.capture()):
                raise RuntimeError('paused/history screen moved or lost its pinned marker')
            if time.monotonic() >= deadline:
                return
            time.sleep(.01)

    def catchup_backlog(self):
        backlog = self.ledger.append_backlog(self.args.catchup_lines)
        self.pane.send(END)
        self.until(lambda screen: tail_ack(screen, backlog['token']))
        self.snapshot('backlog-live-tail')
        if marker_number(self.screen, backlog['middle_token']) is not None:
            raise RuntimeError('backlog marker unexpectedly fits in the live tail window')
        started, next_request = time.monotonic_ns(), 0.0
        deadline = time.monotonic() + self.args.timeout
        while not history_ack(self.capture(), self.ledger.newlines):
            now = time.monotonic()
            if now >= deadline:
                raise TimeoutError('history failed to catch up beyond the live tail window')
            if now >= next_request:
                self.pane.send(HOME); next_request = now + .25
            time.sleep(.002)
        ready = time.monotonic_ns()
        self.snapshot('backlog-history-caught-up')
        # Begin at the latest tail, then find a row which has already left that window.
        self.pane.send(END)
        self.until(lambda screen: tail_ack(screen, backlog['token']))
        self.pane.send(b'\x06')
        self.until(search_open)
        find_started = time.monotonic_ns()
        self.pane.send(b'\x01' + backlog['middle_token'].encode())
        self.until(lambda screen: completed_search_count(screen) == 1)
        self.pane.send(b'\r')
        self.until(lambda screen: marker_number(screen, backlog['middle_token']) == backlog['middle_line'])
        self.snapshot('backlog-middle-found-in-history')
        self.result['backlog'] = dict(lines=backlog['lines'], middle_line=backlog['middle_line'],
                                      tail_ack_ms=(started - backlog['started_ns']) / 1e6,
                                      history_catchup_ms=(ready - backlog['started_ns']) / 1e6,
                                      search_middle_ms=(time.monotonic_ns() - find_started) / 1e6)
        self.pane.send(b'\x1b')
        self.until(lambda screen: not search_open(screen))
        self.pane.send(END)
        self.until(lambda screen: tail_ack(screen, backlog['token']))

    def run(self):
        self.until(lambda screen: tail_ack(screen, 'MEMORY_END') and preparation_visible(screen))
        self.result['preparation_observed_before_first_append'] = True
        self.snapshot('first-tail-preparing')
        updates, previous = [], 'MEMORY_END'
        self.result['updates'] = updates
        for index in range(self.args.updates):
            token = f'LOG_FOLLOW_{index + 1:04d}'
            updates.append(self.append_and_ack(token, previous))
            previous = token
            self.snapshot(f'update-{index + 1:04d}')
        overlap = [sample for sample in updates if sample['preparing_at_send'] and sample['preparing_at_ack']]
        self.result['updates_overlapping_preparation'] = len(overlap)
        if not overlap:
            raise RuntimeError('no acknowledged update overlapped visible preparation; retry a larger file')
        latencies = [sample['latency_ms'] for sample in updates]
        self.result.update(update_latency_p50_ms=statistics.median(latencies),
                           update_latency_p95_ms=render.percentile(latencies, .95),
                           preparing_update_latency_ms=[sample['latency_ms'] for sample in overlap],
                           preparing_update_latency_p50_ms=statistics.median(sample['latency_ms'] for sample in overlap),
                           preparing_update_latency_p95_ms=render.percentile([sample['latency_ms'] for sample in overlap], .95))

        # Left at column zero pauses without removing the last visible marker.
        self.pane.send(b'\x1b[D')
        self.until(lambda screen: log_state(screen) == 'пауза' and previous in '\n'.join(screen))
        paused = self.ledger.append('LOG_FOLLOW_PAUSED')
        self.until(lambda screen: log_state(screen) == 'пауза' and 'новые данные' in '\n'.join(screen)
                   and previous in '\n'.join(screen) and paused['token'] not in '\n'.join(screen))
        self.snapshot('paused-new-data')
        started = time.monotonic_ns()
        self.pane.send(END)
        self.until(lambda screen: tail_ack(screen, paused['token']) and previous in '\n'.join(screen))
        self.result['resume_tail_ms'] = (time.monotonic_ns() - started) / 1e6
        self.snapshot('resumed-tail')

        # History readiness is observed by requesting it, not inferred from tail paint.
        started, next_request = time.monotonic_ns(), 0.0
        deadline, requests = time.monotonic() + self.args.timeout, 0
        while not history_ack(self.capture(), self.ledger.initial['newlines']):
            now = time.monotonic()
            if now >= deadline:
                raise TimeoutError('prepared ordinary history did not become available')
            if now >= next_request:
                self.pane.send(HOME)
                next_request = now + .25
                requests += 1
            time.sleep(.002)
        self.result['history_request_to_first_head_ms'] = (time.monotonic_ns() - started) / 1e6
        self.result['history_first_head_ms'] = (time.monotonic_ns() - self.pane.start_ns) / 1e6
        self.result['history_home_requests'] = requests
        self.snapshot('history-head')
        if self.args.catchup_lines:
            self.catchup_backlog()
            self.pane.send(HOME)
            self.until(lambda screen: history_ack(screen, self.ledger.newlines))
        last = 'LOG_FOLLOW_HISTORY'
        self.ledger.append(last)
        self.stable(lambda screen: history_pinned_ack(screen, last),
                    2 * self.args.refresh_ms / 1000 + .1)
        self.snapshot('history-pinned-after-append')
        self.pane.send(END)
        self.until(lambda screen: tail_ack(screen, last))
        self.snapshot('history-returned-to-tail')

        # Default View mnemonic G selects the checked Log item (L/O/R already used).
        self.pane.send(b'\x1bv')
        self.until(lambda screen: any(re.search(r'\[x\] Log(?:\s|[│┃|]|$)', row) for row in screen))
        started = time.monotonic_ns()
        self.pane.send(b'g')
        self.until(lambda screen: position('tuink', screen)[0] is not None
                   and '[Disable log]' not in '\n'.join(screen) and log_state(screen) is None)
        self.pane.send(END)
        self.until(lambda screen: ordinary_eof(screen, last, self.ledger.newlines))
        self.result['disable_to_ordinary_eof_ms'] = (time.monotonic_ns() - started) / 1e6
        self.result['ordinary_lines_at_end'] = position('tuink', self.screen)
        self.snapshot('ordinary-editor-eof')

        started = time.monotonic_ns()
        self.pane.send(b'\x11')
        deadline = time.monotonic() + self.args.timeout
        while self.pane.exit_status() is None:
            if time.monotonic() >= deadline:
                raise TimeoutError('normal quit timed out')
            if self.monitor.reason or self.monitor.failure:
                raise RuntimeError(self.monitor.reason or self.monitor.failure)
            time.sleep(.01)
        receipt = self.pane.exit_status()
        if not receipt['exited'] or receipt['exit_code'] != 0 or receipt['end_ns'] < started:
            raise RuntimeError('normal exit receipt missing or predates the quit request')
        self.result['shutdown_ms'] = (receipt['end_ns'] - started) / 1e6
        self.result['outcome'] = 'ok'


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--binary', type=Path, required=True)
    parser.add_argument('--output-root', type=Path, required=True)
    parser.add_argument('--size-mib', type=int, default=100)
    parser.add_argument('--updates', type=int, default=8)
    parser.add_argument('--catchup-lines', type=int, default=0)
    parser.add_argument('--refresh-ms', type=int, choices=REFRESH_INTERVALS, default=250)
    parser.add_argument('--cpu', type=int, default=min(os.sched_getaffinity(0)))
    parser.add_argument('--timeout', type=float, default=300)
    args = parser.parse_args(argv)
    if not 100 <= args.size_mib <= 10000 or not 1 <= args.updates <= 1000 \
            or args.catchup_lines != 0 and not 2000 < args.catchup_lines <= 100000 \
            or not math.isfinite(args.timeout) or args.timeout <= 0:
        parser.error('size-mib must be 100..10000, updates 1..1000, catchup-lines 0 or 2001..100000, timeout positive')
    if args.cpu not in os.sched_getaffinity(0):
        parser.error('--cpu must belong to the allowed affinity mask')
    binary, root = args.binary.resolve(), args.output_root.resolve()
    if not os.access(binary, os.X_OK) or not shutil.which('tmux'):
        parser.error('an executable native binary and tmux on PATH are required')
    if available_mib() < 2048:
        parser.error('host MemAvailable must be at least 2048 MiB')
    root.mkdir(parents=True, exist_ok=False)
    filesystem = subprocess.check_output(['stat', '-f', '-c', '%T', str(root)], text=True).strip()
    size = args.size_mib * MIB + 1  # Strictly greater than the 100 MiB automatic threshold.
    if filesystem in ('tmpfs', 'ramfs') or shutil.disk_usage(root).free < 4 * size + 2 * (1 << 30):
        parser.error('use disk storage with space for four corpus copies plus 2 GiB')
    fixture = root / f'log-{size}.txt'
    create_fixture(fixture, size, 'ascii')
    ledger = AppendLedger(fixture)
    case = root / 'case'
    case.mkdir()
    command, environment = profile('tuink', binary, case, fixture)
    configure_log(case / 'home/.config/tuink/tuink.properties', args.refresh_ms)
    source = case / 'source.txt'
    source_link = source.lstat()
    result = dict(schema=1, kind='native-log-follow', outcome='failed', bytes_initial=size,
                  first_tail_ms=None, preparation_observed_before_first_append=False,
                  updates_overlapping_preparation=0, arguments=vars(args) | {'binary': str(binary), 'output_root': str(root)},
                  binary_sha256=render.sha256(binary), initial_source=ledger.initial,
                  argv=command, environment=environment,
                  terminal=dict(rows=24, columns=80, TERM='tmux-256color'),
                  cache_policy='fresh corpus then full sequential SHA read; residency not guaranteed',
                  metric='writer append start to confirmed numbered EOF marker with Log following; includes terminal transport',
                  rss_guard_mib=1536, host_min_available_mib=2048,
                  python=sys.version, platform=list(os.uname()),
                  harness_sha256={name: render.sha256(Path(__file__).with_name(name)) for name in
                      ('log_follow_benchmark.py', 'comparison_terminal.py', 'editor_comparison.py',
                       'memory_benchmark.py', 'render_benchmark.py')})
    receipt = binary.with_name(binary.name + '.build.json')
    if receipt.exists():
        result['build_receipt'] = json.loads(receipt.read_text())
    with TmuxTerminal(root / 'terminal') as terminal:
        pane = terminal.launch(command, case, environment, args.cpu)
        monitor = Monitor(pane, binary, 1536, 2048)
        experiment = Experiment(pane, monitor, case, args, ledger, result)
        try:
            experiment.run()
        except Exception as failure:
            result['diagnostic'] = str(failure)
            with contextlib.suppress(Exception):
                experiment.screen = pane.screen()
                experiment.snapshot('failed')
        finally:
            pane.close()
            monitor.close()
            result.update(exit=pane.exit_status(), process_rss_mib=monitor.rss,
                          process_hwm_mib=monitor.peak, process_swap_peak_mib=monitor.swap,
                          process_cpu_seconds=monitor.cpu, observed_native_exec=monitor.observed_exec,
                          writer_appends=ledger.records)
            save(root / 'memory-samples.json', monitor.samples)
    result['source_proof'] = ledger.verify()
    current_link = source.lstat()
    result['source_link_unchanged'] = (source_link.st_dev, source_link.st_ino, source_link.st_mtime_ns) \
        == (current_link.st_dev, current_link.st_ino, current_link.st_mtime_ns) and source.resolve() == fixture
    if not result['source_proof']['matches'] or not result['source_proof']['identity_unchanged'] \
            or not result['source_link_unchanged'] or not result['observed_native_exec']:
        result['outcome'] = 'failed'
        result['diagnostic'] = 'source/exec proof failed'
    save(root / 'result.json', result)
    print(json.dumps(result, ensure_ascii=False, default=str))
    return 0 if result['outcome'] == 'ok' else 1


if __name__ == '__main__':
    raise SystemExit(main())
