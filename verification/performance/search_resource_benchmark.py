#!/usr/bin/env python3
"""Opt-in native search experiment with screen acknowledgments and phased /proc samples.

Run serially on disk. The corpus/profile are owned by this experiment; the
editor receives search/navigation/quit commands, never text-edit or Save.
Use --wait-refresh-count to measure completion after F5 separately from its
acknowledgment. Expanding searches may complete a successor scope; both are recorded.
"""
from __future__ import annotations

import argparse
import contextlib
from collections import Counter
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import threading
import time

from comparison_terminal import TmuxTerminal
from editor_comparison import available_mib, fingerprint, position, profile, save
import render_benchmark as render

MIB = 1 << 20
HEADER = b'SEARCH_BEGIN\n'
FOOTER = b'SEARCH_RARE_EOF\nSEARCH_END\n'
HOME, END = b'\x1b[1;5H', b'\x1b[1;5F'
SGR = re.compile(r'\x1b\[([0-9;]*)m')
FIELD = re.compile(r'(?:\bFind:|Поиск в хвосте:)')
COUNT = re.compile(r'(?:\bFind\s+|Найдено:\s*)(\d+)(\+)?(?:\s|$|[│┃|])')
OPERATIONS = ('dense', 'typing', 'missing', 'rare', 'cancel', 'clear', 'scroll', 'refresh')
DEFAULT_OPERATIONS = ('dense', 'typing', 'missing', 'rare', 'cancel', 'clear')


def create_corpus(path, size, line_bytes=100, kind='ascii'):
    """Periodic numbered rows give known counts without building a source-sized string."""
    if size < len(HEADER) + len(FOOTER) or line_bytes < 16 or kind not in ('ascii', 'unicode'):
        raise ValueError('invalid corpus dimensions/kind')
    unit = b'a' if kind == 'ascii' else 'λ'.encode()
    payload_units, padding = divmod(line_bytes - 13, len(unit))
    payload = unit * payload_units + b'.' * padding + b'\n'
    records, remainder = divmod(size - len(HEADER) - len(FOOTER), line_bytes)
    batch_rows = max(1, min(10000, (4 * MIB) // line_bytes))
    # A long row can exceed this generation buffer; it remains one bounded line.
    batch = b''.join(f'R{index:010d} '.encode() + payload for index in range(batch_rows))
    with Path(path).open('xb') as output:
        output.write(HEADER)
        batches, rest_rows = divmod(records, batch_rows)
        for _ in range(batches):
            output.write(batch)
        if rest_rows:
            output.write(batch[:rest_rows * line_bytes])
        if remainder:
            output.write(b'.' * (remainder - 1) + b'\n')
        output.write(FOOTER)
    proof = fingerprint(path)
    assert proof['bytes'] == size
    return dict(kind=kind, line_bytes=line_bytes, records=records, remainder=remainder,
                dense_query=unit.decode(), dense_count=records * payload_units
                + (HEADER + FOOTER).decode().casefold().count(unit.decode()),
                pair_count=records * (payload_units // 2), rare_query='SEARCH_RARE_EOF',
                rare_line=proof['newlines'] - 1,
                searchable_utf16_units=size - proof['newlines'] - records * payload_units * (len(unit) - 1),
                **proof)


def field_ack(screen, query):
    for row in screen:
        match = FIELD.search(row)
        if match is None:
            continue
        tail = row[match.end():].lstrip()
        if query:
            if re.match(re.escape(query) + r'(?=\s|[│┃|]|$)', tail):
                return True
        elif not tail or tail.startswith(('[', '│', '┃', '|', 'Enter —', 'Esc —')):
            return True
    return False


def search_open(screen):
    return any(FIELD.search(row) for row in screen)


def shutdown_search_closed(screen, elapsed_ns):
    # Admission can remove Find before legacy Esc's 500 ms ambiguity expires.
    # An immediate Ctrl+Q would then be decoded as Alt+Ctrl+Q.
    return elapsed_ns >= 600_000_000 and not search_open(screen)


def owner_count_ready(screen, query, expected):
    """A completed worker metric may precede owner admission and the visible count."""
    count = search_count(screen)
    return field_ack(screen, query) and count is not None and count['count'] == expected \
        and not count['pending'] and not count['partial']


def history_ready(screen, total):
    if not body_contains(screen, 'SEARCH_BEGIN'):
        return False
    if position('tuink', screen)[1] == total:
        return True
    match = re.search(r'Лог[^\n]*доступно:\s*(\d+)\s+строк', '\n'.join(screen))
    return match is not None and int(match.group(1)) == total


def search_count(screen):
    for row in reversed(screen):
        match = COUNT.search(row)
        if match:
            return dict(count=int(match.group(1)), pending=bool(match.group(2)),
                        partial='частично' in row, row=row)
    return None


def body_contains(screen, token):
    return any(re.search(r'(?:^|[│┃|])\s*-?\d+\s+' + re.escape(token) + r'(?:\s|[│┃|]|$)', row)
               for row in screen)


def viewport_anchor(screen):
    for row in screen:
        match = re.search(r'(?:^|[│┃|])\s*-?\d+\s+(R\d{10})\s+', row)
        if match:
            return match.group(1)
    return None


def coverage(metrics):
    if metrics is None:
        return None
    raw = metrics.get('scopeBytes', -1)
    if raw >= 0:
        return raw, 'bytes'
    return (metrics['scope'], metrics['unit']) if metrics['scope'] >= 0 else None


def refresh_count_completed(metrics, refreshed):
    """Completion is scoped; expanding may replace F5's request while history grows."""
    if metrics is None or refreshed is None or not metrics['complete'] or metrics['cancelled']:
        return False
    if any(metrics[key] != refreshed[key] for key in ('query', 'generation', 'policy')):
        return False
    if refreshed['policy'] not in ('fixed', 'expanding') or metrics['requestId'] < refreshed['requestId']:
        return False
    if refreshed['policy'] == 'fixed' and metrics['requestId'] != refreshed['requestId']:
        return False
    initial, completed = coverage(refreshed), coverage(metrics)
    return initial is not None and completed is not None and initial[1] == completed[1] and completed[0] >= initial[0]


def preparing(screen):
    return bool(re.search(r'Подготовка(?: файла)?:\s*\d', '\n'.join(screen)))


def apply_sgr(style, arguments):
    style = dict(style)
    values = [int(value or 0) for value in arguments.split(';')]
    index = 0
    while index < len(values):
        value = values[index]
        if value == 0:
            style = {}
        elif value in (38, 48) and index + 2 < len(values) and values[index + 1] == 5:
            style['fg' if value == 38 else 'bg'] = ('indexed', values[index + 2]); index += 2
        elif value in (38, 48) and index + 4 < len(values) and values[index + 1] == 2:
            style['fg' if value == 38 else 'bg'] = ('rgb', *values[index + 2:index + 5]); index += 4
        elif 30 <= value <= 37 or 90 <= value <= 97:
            style['fg'] = ('ansi', value)
        elif 40 <= value <= 47 or 100 <= value <= 107:
            style['bg'] = ('ansi', value)
        elif value in (39, 49):
            style.pop('fg' if value == 39 else 'bg', None)
        elif value in (1, 2, 3, 4, 5, 7, 8, 9):
            style[str(value)] = True
        elif value in (22, 23, 24, 25, 27, 28, 29):
            for removed in {22: ('1', '2'), 23: ('3',), 24: ('4',), 25: ('5',),
                            27: ('7',), 28: ('8',), 29: ('9',)}[value]:
                style.pop(removed, None)
        index += 1
    return style


def body_character_styles(ansi_rows, character):
    """Only numbered dense corpus rows count, never query controls/status."""
    result = []
    for row in ansi_rows:
        plain = SGR.sub('', row)
        if not re.search(r'(?:^|[│┃|])\s*-?\d+\s+R\d{10}\s+', plain):
            continue
        style, offset = {}, 0
        for match in SGR.finditer(row):
            result.extend(tuple(sorted(style.items())) for char in row[offset:match.start()] if char == character)
            style = apply_sgr(style, match.group(1)); offset = match.end()
        result.extend(tuple(sorted(style.items())) for char in row[offset:] if char == character)
    return result


def verified_full_count(expected, metrics, visible):
    if expected is None:
        return False
    if metrics is not None:
        return metrics['complete'] and not metrics['cancelled'] and metrics['count'] == expected
    return visible is not None and not visible['pending'] and not visible['partial'] and visible['count'] == expected


class Diagnostics:
    REQUIRED = ('seq', 'requestId', 'query', 'policy', 'generation', 'unit', 'available',
                'scope', 'scanned', 'count', 'complete', 'cancelled')

    def __init__(self, path):
        self.path, self.events, self.last = Path(path), [], None

    def read(self):
        try:
            value = json.loads(self.path.read_text())
        except FileNotFoundError:
            return None
        if any(key not in value for key in self.REQUIRED):
            raise ValueError('incomplete search metrics record')
        for key in ('seq', 'requestId', 'generation', 'available', 'scope', 'scanned', 'count',
                    *[key for key in ('availableBytes', 'scopeBytes') if key in value]):
            if isinstance(value[key], bool) or not isinstance(value[key], int) or value[key] < -1:
                raise ValueError('invalid numeric search metric: ' + key)
        if not isinstance(value['query'], str) or value['unit'] not in ('bytes', 'utf16') \
                or not isinstance(value['complete'], bool) or not isinstance(value['cancelled'], bool):
            raise ValueError('invalid search metric types')
        if self.last is not None and value['seq'] < self.last['seq']:
            raise ValueError('search metric sequence moved backward')
        if self.last is None or value['seq'] != self.last['seq']:
            value = dict(value, observed_ns=time.monotonic_ns())
            self.events.append(value); self.last = value
        return value


def process_io(pid):
    """Logical bytes/syscalls and storage accounting; unavailable counters stay unknown."""
    try:
        values = {key: int(value) for key, value in
                  (row.split(':', 1) for row in Path(f'/proc/{pid}/io').read_text().splitlines())}
        required = {'rchar', 'wchar', 'syscr', 'syscw', 'read_bytes', 'write_bytes'}
        return values if required <= values.keys() and all(value >= 0 for value in values.values()) else None
    except (OSError, ValueError):
        return None


def process_io_delta(before, after):
    if before is None or after is None or before.keys() != after.keys():
        return None
    if any(after[key] < value for key, value in before.items()):
        return None
    return {key: after[key] - value for key, value in before.items()}


class ResourceMonitor:
    """Only /proc of the hash-bound native exec; sampler CPU is outside the editor."""
    def __init__(self, pane, binary, max_rss, min_available, interval=.02):
        self.pane, self.binary = pane, str(Path(binary).resolve())
        self.max_rss, self.min_available, self.interval = max_rss, min_available, interval
        self.samples, self.last = [], None
        self.observed_affinity = None
        self.reason = self.failure = None
        self.observed_exec = False
        self._stop, self._lock = threading.Event(), threading.Lock()
        self._thread = threading.Thread(target=self._run, name='search-resource-monitor', daemon=True)
        self._thread.start()

    def snapshot(self):
        try:
            if os.readlink(f'/proc/{self.pane.pid}/exe') != self.binary:
                return self.last
            if self.observed_affinity is None:
                self.observed_affinity = sorted(os.sched_getaffinity(self.pane.pid))
            fields = Path(f'/proc/{self.pane.pid}/stat').read_text().split(') ', 1)[1].split()
            tick = os.sysconf('SC_CLK_TCK')
            values = {}
            for row in Path(f'/proc/{self.pane.pid}/status').read_text().splitlines():
                if row.startswith(('VmRSS:', 'VmHWM:', 'VmSwap:', 'Threads:')):
                    values[row.split(':')[0]] = int(row.split()[1])
            # exec/stat/status reads are not atomic. An exiting process can lose
            # its memory fields after the exec check; missing is not a zero peak.
            if 'VmRSS' not in values or 'VmHWM' not in values:
                return self.last
            sample = dict(at_ns=time.monotonic_ns(), user_seconds=int(fields[11]) / tick,
                          system_seconds=int(fields[12]) / tick, rss_mib=values['VmRSS'] / 1024,
                          hwm_mib=values['VmHWM'] / 1024, swap_mib=values.get('VmSwap', 0) / 1024,
                          threads=values.get('Threads', 0), process_io=process_io(self.pane.pid))
            with self._lock:
                self.observed_exec = True
                self.samples.append(sample); self.last = sample
            return sample
        except (FileNotFoundError, ProcessLookupError):
            return self.last

    def _run(self):
        next_guard = 0
        try:
            while not self._stop.wait(self.interval):
                sample = self.snapshot()
                if sample is None:
                    continue
                if sample['rss_mib'] > self.max_rss:
                    self.reason = f'editor RSS exceeds {self.max_rss} MiB'
                if time.monotonic() >= next_guard:
                    if available_mib() < self.min_available:
                        self.reason = f'host MemAvailable below {self.min_available} MiB'
                    next_guard = time.monotonic() + .1
                if self.reason:
                    self.pane.kill(signal.SIGKILL); return
        except Exception as failure:
            self.failure = repr(failure); self.pane.kill(signal.SIGKILL)

    def phase(self, name):
        return ResourcePhase(self, name)

    def close(self):
        self._stop.set(); self._thread.join(timeout=2)


class ResourcePhase:
    def __init__(self, monitor, name):
        self.monitor, self.record = monitor, dict(name=name, started_ns=time.monotonic_ns())
        self.start = monitor.snapshot()

    def finish(self, **extra):
        finish = self.monitor.snapshot()
        ended = time.monotonic_ns()
        samples = [sample for sample in self.monitor.samples
                   if self.record['started_ns'] <= sample['at_ns'] <= ended]
        self.record.update(ended_ns=ended, wall_ms=(ended - self.record['started_ns']) / 1e6,
                           rss_peak_sampled_mib=max((sample['rss_mib'] for sample in samples), default=None), **extra)
        if self.start is not None and finish is not None:
            self.record.update(user_cpu_seconds=finish['user_seconds'] - self.start['user_seconds'],
                               system_cpu_seconds=finish['system_seconds'] - self.start['system_seconds'],
                               rss_before_mib=self.start['rss_mib'], rss_after_mib=finish['rss_mib'],
                               process_hwm_before_mib=self.start['hwm_mib'], process_hwm_after_mib=finish['hwm_mib'])
        before_io = self.start.get('process_io') if self.start is not None else None
        after_io = finish.get('process_io') if finish is not None else None
        # Boundaries follow resource snapshots, not individual input acknowledgments.
        # Explicit operation probes can retain their own finer phase IO counters.
        self.record.update(sampled_process_io_before=before_io, sampled_process_io_after=after_io,
                           sampled_process_io_delta=process_io_delta(before_io, after_io))
        return self.record


class Experiment:
    def __init__(self, pane, monitor, diagnostics, case, args, corpus, result):
        self.pane, self.monitor, self.diagnostics, self.case = pane, monitor, diagnostics, case
        self.args, self.corpus, self.result = args, corpus, result
        self.screen = []
        self.operations = [] if args.operations == 'control' else args.operations.split(',')

    def capture(self):
        if self.monitor.reason or self.monitor.failure:
            raise RuntimeError(self.monitor.reason or self.monitor.failure)
        if self.pane.exit_status() is not None:
            raise RuntimeError('editor exited before requested quit')
        self.screen = self.pane.screen()
        self.diagnostics.read()
        return self.screen

    def until(self, predicate, timeout=None):
        deadline = time.monotonic() + (self.args.timeout if timeout is None else timeout)
        while True:
            if predicate(self.capture()):
                return self.screen
            if time.monotonic() >= deadline:
                raise TimeoutError('visible search acknowledgment timed out')
            time.sleep(.002)

    def snapshot(self, name):
        (self.case / (name + '.txt')).write_text('\n'.join(self.screen) + '\n')

    def ansi(self):
        return self.pane.terminal._control.command('capture-pane', '-e', '-p', '-N', '-t', self.pane.pane_id,
                                                    '-S', '0', '-E', str(self.args.rows - 1))

    def observe(self, seconds):
        deadline = time.monotonic() + seconds
        while True:
            self.capture()
            if time.monotonic() >= deadline:
                return
            time.sleep(.005)

    def add_phase(self, phase, **extra):
        self.result['phases'].append(phase.finish(**extra))

    def current_metrics(self, query, after=-1):
        value = self.diagnostics.read()
        return value if value is not None and value['query'] == query and value['requestId'] > after \
            and not value['cancelled'] else None

    def close_search_for_shutdown(self):
        phase = self.monitor.phase('shutdown-input-fence')
        sent = time.monotonic_ns()
        self.pane.send(b'\x1b')
        self.until(lambda screen: shutdown_search_closed(screen, time.monotonic_ns() - sent))
        self.snapshot('before-quit')
        self.add_phase(phase, input_sent_ns=sent, minimum_ambiguity_guard_ms=600,
                       search_closed=True, preparing=preparing(self.screen))

    def set_query(self, name, query, expected=None, wait_count=True, highlight=False):
        previous = self.diagnostics.read()
        request_before = previous['requestId'] if previous else -1
        if previous is not None and previous['query'] == query:
            request_before -= 1  # Identical text may legitimately reuse its captured query.
        phase = self.monitor.phase(name)
        baseline_styles = body_character_styles(self.ansi(), query) if highlight and len(query) == 1 else []
        base_style = Counter(baseline_styles).most_common(1)[0][0] if baseline_styles else None
        sent = time.monotonic_ns()
        self.pane.send(b'\x01' + query.encode() if query else b'\x01\x7f')
        self.until(lambda screen: field_ack(screen, query))
        field_ms = (time.monotonic_ns() - sent) / 1e6
        first_style_ms, highlighted, visible = None, None, None
        if highlight and base_style is not None:
            deadline = time.monotonic() + self.args.timeout
            while True:
                styles = body_character_styles(self.ansi(), query)
                visible = len(styles); highlighted = sum(style != base_style for style in styles)
                if highlighted:
                    first_style_ms = (time.monotonic_ns() - sent) / 1e6; break
                if time.monotonic() >= deadline:
                    raise TimeoutError('dense query produced no changed document-cell style')
                self.capture(); time.sleep(.002)
            (self.case / (name + '.ansi.txt')).write_text('\n'.join(self.ansi()) + '\n')
            if self.args.require_all_highlights and highlighted != visible:
                raise RuntimeError('not all visible dense characters are highlighted')
        if query and (self.args.policy != 'baseline' or self.args.stage == 'preparing'):
            self.until(lambda _: self.current_metrics(query, request_before) is not None)
            metrics = self.current_metrics(query, request_before)
            if metrics['policy'] != self.args.policy:
                raise RuntimeError('observed search policy differs from requested policy')
        scroll = None
        if name == 'first-dense-symbol' and 'scroll' in self.operations:
            before_anchor = viewport_anchor(self.screen)
            at_send = self.diagnostics.read()
            sent_scroll = time.monotonic_ns()
            self.pane.send(b'\x1b[6~' if self.args.mode == 'ordinary' else b'\x1b[5~')
            self.until(lambda screen: viewport_anchor(screen) not in (None, before_anchor))
            scroll = dict(latency_ms=(time.monotonic_ns() - sent_scroll) / 1e6,
                          before=before_anchor, after=viewport_anchor(self.screen), metrics_at_send=at_send)
        complete_ms = None
        if wait_count:
            if self.args.mode == 'log' and self.args.policy == 'baseline' and self.diagnostics.read() is None:
                self.observe(.25)
            else:
                def done(screen):
                    metrics = self.current_metrics(query, request_before)
                    if metrics is not None:
                        return metrics['complete'] and (expected is None or metrics['count'] == expected)
                    count = search_count(screen)
                    return expected is not None and count is not None and not count['pending'] \
                        and count['count'] == expected and not count['partial']
                self.until(done)
                complete_ms = (time.monotonic_ns() - sent) / 1e6
        self.snapshot(name)
        metrics = self.current_metrics(query, request_before)
        self.add_phase(phase, query=query, expected_full_count=expected, input_sent_ns=sent, field_echo_ms=field_ms,
                       first_highlight_ms=first_style_ms, highlighted_cells=highlighted, visible_dense_cells=visible,
                       complete_count_ms=complete_ms, visible_count=search_count(self.screen), metrics=metrics,
                       scroll=scroll)
        return metrics

    def observe_dense(self, query, expected):
        phase = self.monitor.phase('dense-bounded-observation')
        input_sent = self.result['phases'][-1]['input_sent_ns']
        deadline = time.monotonic() + self.args.dense_observation_seconds
        completed_ms = None
        last_metrics = None
        last_count = None
        while True:
            self.capture()
            last_metrics = self.current_metrics(query)
            last_count = search_count(self.screen)
            verified = verified_full_count(expected, last_metrics, last_count)
            if verified and completed_ms is None:
                completed_ms = (time.monotonic_ns() - input_sent) / 1e6
            if time.monotonic() >= deadline:
                break
            time.sleep(.002)
        self.snapshot('dense-bounded-observation')
        count_completed = last_metrics['complete'] if last_metrics is not None \
            else last_count is not None and not last_count['pending']
        observation = dict(requested_seconds=self.args.dense_observation_seconds,
                           count_completed=count_completed, full_count_verified=completed_ms is not None,
                           complete_count_ms=completed_ms, expected_full_count=expected,
                           observed_count=last_count, metrics=last_metrics,
                           outcome='complete-full-count-observed' if completed_ms is not None
                           else 'complete-scoped-count-observed' if count_completed else 'unfinished-count-observation')
        self.result['dense_observation'] = observation
        self.add_phase(phase, **observation)

    def run(self):
        opening = self.monitor.phase('opening')
        if self.args.mode == 'ordinary' and self.args.stage == 'ready':
            self.until(lambda screen: body_contains(screen, 'SEARCH_BEGIN')
                       and position('tuink', screen) == (1, self.corpus['newlines'] + 1))
        elif self.args.mode == 'log' and self.args.stage == 'ready':
            self.until(lambda screen: body_contains(screen, 'SEARCH_END'))
            deadline, next_home = time.monotonic() + self.args.timeout, 0.0
            while not history_ready(self.capture(), self.corpus['newlines'] + 1):
                now = time.monotonic()
                if now >= deadline:
                    raise TimeoutError('full Log history did not become available')
                if now >= next_home:
                    self.pane.send(HOME); next_home = now + .25
                time.sleep(.002)
            self.pane.send(END)
            self.until(lambda screen: body_contains(screen, 'SEARCH_END'))
        else:
            self.until(lambda screen: preparing(screen) and
                       body_contains(screen, 'SEARCH_BEGIN' if self.args.mode == 'ordinary' else 'SEARCH_END'))
        self.snapshot('opened')
        self.add_phase(opening, preparing=preparing(self.screen), position=position('tuink', self.screen))
        control = self.monitor.phase('idle-control')
        self.observe(.01 if self.args.stage == 'preparing' and self.operations else self.args.hold_seconds)
        self.add_phase(control)
        if self.operations:
            self.pane.send(b'\x06')
            self.until(lambda screen: field_ack(screen, ''))
            if 'dense' in self.operations:
                expected = self.corpus['dense_count'] if self.args.stage == 'ready' and self.args.mode == 'ordinary' else None
                initial = self.set_query('first-dense-symbol', self.corpus['dense_query'], expected,
                                         wait_count=self.args.stage == 'ready' and self.args.dense_observation_seconds == 0, highlight=True)
                if self.args.dense_observation_seconds > 0:
                    self.observe_dense(self.corpus['dense_query'], expected)
                initial_coverage = coverage(initial)
                if self.args.stage == 'preparing' and initial_coverage is not None:
                    full = self.corpus['bytes'] if initial_coverage[1] == 'bytes' else self.corpus['searchable_utf16_units']
                    if initial_coverage[0] >= full:
                        raise RuntimeError('query captured a complete file; partial-load comparison not established')
                growth = self.monitor.phase('unchanged-query-growth')
                self.observe(self.args.hold_seconds)
                final = self.diagnostics.read()
                if self.args.stage == 'preparing' and self.args.policy != 'baseline':
                    final_coverage = coverage(final)
                    if initial_coverage is None or final_coverage is None or initial_coverage[1] != final_coverage[1]:
                        raise RuntimeError('partial scope has no comparable observed coverage')
                    if self.args.policy == 'fixed' and final_coverage != initial_coverage:
                        raise RuntimeError('fixed query changed its captured scope')
                    if self.args.policy == 'expanding' and final_coverage[0] <= initial_coverage[0]:
                        raise RuntimeError('no observed scope growth; run cannot prove expansion cost')
                self.add_phase(growth, initial_metrics=initial, final_metrics=final,
                               initial_coverage=initial_coverage, final_coverage=coverage(final))
            if 'refresh' in self.operations:
                previous = self.diagnostics.read()
                if previous is None:
                    raise RuntimeError('explicit scope-refresh experiment requires search diagnostics')
                phase = self.monitor.phase('refresh-query-scope')
                sent_refresh = time.monotonic_ns(); self.pane.send(b'\x1b[15~')
                refreshed = None
                def refresh_acknowledged(_):
                    nonlocal refreshed
                    value = self.current_metrics(previous['query'], previous['requestId'])
                    if value is None:
                        return False
                    refreshed = value
                    return True
                self.until(refresh_acknowledged)
                self.snapshot('refreshed-scope')
                self.add_phase(phase, acknowledgment_ms=(time.monotonic_ns() - sent_refresh) / 1e6,
                               previous_metrics=previous, refreshed_metrics=refreshed)
                if self.args.wait_refresh_count:
                    completion = self.monitor.phase('refresh-count-completion')
                    completed = None
                    def refresh_done(_):
                        nonlocal completed
                        value = self.diagnostics.read()
                        if not refresh_count_completed(value, refreshed):
                            return False
                        completed = value
                        return True
                    self.until(refresh_done)
                    completed_at = time.monotonic_ns()
                    self.snapshot('refresh-count-completed')
                    self.add_phase(completion, input_sent_ns=sent_refresh,
                                   complete_count_ms=(completed_at - sent_refresh) / 1e6,
                                   initial_metrics=refreshed, completed_metrics=completed,
                                   initial_coverage=coverage(refreshed), completed_coverage=coverage(completed),
                                   superseded_by_growth=completed['requestId'] != refreshed['requestId'],
                                   completion_kind='complete-scoped-count-observed')
            if 'typing' in self.operations:
                phase = self.monitor.phase('rapid-typing-backspace')
                self.pane.send(b'\x01' + self.corpus['dense_query'].encode())
                time.sleep(.01); self.pane.send(self.corpus['dense_query'].encode())
                time.sleep(.01); self.pane.send(b'\x7fb')
                time.sleep(.01); self.pane.send(b'\x01NOT_PRESENT_42')
                self.until(lambda screen: field_ack(screen, 'NOT_PRESENT_42'))
                self.snapshot('rapid-typing-backspace')
                self.add_phase(phase, final_query='NOT_PRESENT_42')
            if 'missing' in self.operations:
                self.set_query('missing-query', 'NOT_PRESENT_42', 0)
            if 'rare' in self.operations:
                expected = 1 if self.args.stage == 'ready' and self.args.mode == 'ordinary' else None
                self.set_query('rare-query', self.corpus['rare_query'], expected)
                if expected is not None:
                    owner_ready = self.monitor.phase('rare-owner-count-ready')
                    self.until(lambda screen: owner_count_ready(screen, self.corpus['rare_query'], expected))
                    self.snapshot('rare-owner-count-ready')
                    self.add_phase(owner_ready, visible_count=search_count(self.screen))
                phase = self.monitor.phase('rare-next')
                sent = time.monotonic_ns(); self.pane.send(b'\r')
                self.until(lambda screen: body_contains(screen, self.corpus['rare_query']))
                self.snapshot('rare-next')
                self.add_phase(phase, first_visible_result_ms=(time.monotonic_ns() - sent) / 1e6)
            if 'cancel' in self.operations:
                self.set_query('cancel-query-start', self.corpus['dense_query'], wait_count=False)
                # Distinguish cancellation of a running count from a task already complete.
                deadline, active = time.monotonic() + min(2, self.args.timeout), False
                while time.monotonic() < deadline:
                    self.capture(); metrics = self.diagnostics.read()
                    if metrics is not None and metrics['query'] == self.corpus['dense_query']:
                        if metrics['complete']: break
                        if metrics['scanned'] > 0: active = True; break
                    elif re.search(r'Searching[^\n]*[1-9]\d*/', '\n'.join(self.screen)):
                        active = True; break
                    elif search_count(self.screen) is not None:
                        break
                    time.sleep(.002)
                phase = self.monitor.phase('cancel-and-retention')
                sent = time.monotonic_ns(); self.pane.send(b'\x1b')
                self.until(lambda screen: not search_open(screen))
                ui_ms = (time.monotonic_ns() - sent) / 1e6
                self.observe(self.args.hold_seconds)
                self.snapshot('cancelled')
                self.add_phase(phase, active_count_observed=active, cancel_ui_ms=ui_ms,
                               metrics_after=self.diagnostics.read())
            if 'clear' in self.operations:
                self.pane.send(b'\x06')
                self.until(lambda screen: search_open(screen))
                self.set_query('clear-query', '', wait_count=False)
                phase = self.monitor.phase('after-clear-retention')
                self.observe(self.args.hold_seconds)
                self.add_phase(phase, metrics_after=self.diagnostics.read())
            self.close_search_for_shutdown()
        quit_at = time.monotonic_ns(); self.pane.send(b'\x11')
        deadline = time.monotonic() + self.args.timeout
        while self.pane.exit_status() is None:
            if self.monitor.reason or self.monitor.failure:
                raise RuntimeError(self.monitor.reason or self.monitor.failure)
            if time.monotonic() >= deadline:
                raise TimeoutError('normal quit timed out')
            time.sleep(.01)
        receipt = self.pane.exit_status()
        if not receipt['exited'] or receipt['exit_code'] != 0 or receipt['end_ns'] < quit_at:
            raise RuntimeError('normal exit did not acknowledge requested quit')
        observation = self.result.get('dense_observation')
        self.result.update(outcome='ok-observation' if observation is not None and not observation['full_count_verified'] else 'ok',
                           shutdown_ms=(receipt['end_ns'] - quit_at) / 1e6)


def argument_parser():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--binary', type=Path, required=True)
    parser.add_argument('--output-root', type=Path, required=True)
    parser.add_argument('--size-mib', type=int, default=100)
    parser.add_argument('--line-bytes', type=int, default=100)
    parser.add_argument('--kind', choices=('ascii', 'unicode'), default='ascii')
    parser.add_argument('--mode', choices=('ordinary', 'log'), default='ordinary')
    parser.add_argument('--stage', choices=('ready', 'preparing'), default='ready')
    parser.add_argument('--policy', choices=('baseline', 'fixed', 'expanding'), default='baseline')
    parser.add_argument('--resource-mode', choices=('auto', 'memory', 'time'), default='auto')
    parser.add_argument('--native-arg', action='append', default=[],
                        help='append an editor argument after the binary; repeat with --native-arg=VALUE')
    parser.add_argument('--native-stderr-log', action='store_true',
                        help='write native stderr to a fresh case/native-stderr.log; stdout remains on the PTY')
    parser.add_argument('--operations', default=','.join(DEFAULT_OPERATIONS))
    parser.add_argument('--hold-seconds', type=float, default=.5)
    parser.add_argument('--dense-observation-seconds', type=float, default=0)
    parser.add_argument('--wait-refresh-count', action='store_true',
                        help='wait for F5 count completion; expanding may complete a successor scope, recorded separately')
    parser.add_argument('--rows', type=int, default=24)
    parser.add_argument('--cols', type=int, default=120)
    affinity = parser.add_mutually_exclusive_group()
    affinity.add_argument('--cpu', type=int, default=None,
                          help='pin editor to one allowed CPU (default: first allowed CPU)')
    affinity.add_argument('--all-cpus', action='store_true',
                          help='inherit the allowed CPU mask instead of pinning the editor')
    parser.add_argument('--timeout', type=float, default=300)
    parser.add_argument('--rss-limit-mib', type=int, default=1536)
    parser.add_argument('--min-available-mib', type=int, default=2048)
    parser.add_argument('--sample-ms', type=float, default=20)
    parser.add_argument('--require-all-highlights', action='store_true')
    return parser


def resolve_cpu(arguments):
    if arguments.all_cpus:
        return None
    return min(os.sched_getaffinity(0)) if arguments.cpu is None else arguments.cpu


def main(argv=None):
    parser = argument_parser()
    args = parser.parse_args(argv)
    args.cpu = resolve_cpu(args)
    if not 1 <= args.size_mib <= 10000 or not 16 <= args.line_bytes <= 64 * MIB:
        parser.error('size-mib must be 1..10000 and line-bytes 16..67108864')
    if args.operations != 'control' and (not args.operations or any(value not in OPERATIONS for value in args.operations.split(','))):
        parser.error('unknown operation; use ' + ','.join(OPERATIONS) + ' or control')
    if args.wait_refresh_count and ('refresh' not in args.operations.split(',') or args.policy == 'baseline'):
        parser.error('wait-refresh-count requires the refresh operation and fixed or expanding diagnostics')
    if not math.isfinite(args.dense_observation_seconds) or args.dense_observation_seconds < 0:
        parser.error('dense-observation-seconds must be finite and nonnegative')
    if args.dense_observation_seconds and (args.operations == 'control' or 'dense' not in args.operations.split(',')):
        parser.error('dense-observation-seconds requires the dense operation')
    if any(not math.isfinite(value) or value <= 0 for value in (args.timeout, args.hold_seconds, args.sample_ms)):
        parser.error('timings must be finite and positive')
    if args.rows < 12 or args.cols < 80 or args.rss_limit_mib < 64 or args.min_available_mib < 128:
        parser.error('terminal/resource guards are too small')
    if args.cpu is not None and args.cpu not in os.sched_getaffinity(0):
        parser.error('cpu is outside allowed affinity mask')
    binary, root = args.binary.resolve(), args.output_root.resolve()
    if not os.access(binary, os.X_OK) or not shutil.which('tmux'):
        parser.error('an executable native binary and tmux are required')
    if args.mode == 'log' and args.size_mib < 100:
        parser.error('automatic Log experiment needs size-mib >= 100')
    if available_mib() < args.min_available_mib:
        parser.error('insufficient host MemAvailable')
    root.mkdir(parents=True, exist_ok=False)
    size = args.size_mib * MIB + 1
    filesystem = subprocess.check_output(['stat', '-f', '-c', '%T', str(root)], text=True).strip()
    if filesystem in ('tmpfs', 'ramfs') or shutil.disk_usage(root).free < 4 * size + 2 * (1 << 30):
        parser.error('use disk storage with space for corpus snapshots')
    fixture = root / 'corpus.txt'
    corpus = create_corpus(fixture, size, args.line_bytes, args.kind)
    before = fixture.stat()
    case = root / 'case'; case.mkdir()
    command, environment = profile('tuink', binary, case, fixture, args.resource_mode)
    command[1:1] = args.native_arg
    source_link_before = (case / 'source.txt').lstat()
    metrics_path = case / 'search-metrics.json'
    command[1:1] = [f'-Dtuink.search.metrics={metrics_path}']
    if args.policy != 'baseline':
        command.insert(1, f'-Dtuink.search.scope={args.policy}')
    if args.mode == 'log':
        from log_follow_benchmark import configure_log
        configure_log(case / 'home/.config/tuink/tuink.properties', 250)
    binary_hash = render.sha256(binary)
    checkout_root = next(parent for parent in Path(__file__).resolve().parents if (parent / 'settings.gradle').exists())
    checkout = render.source_state(checkout_root)
    harness_names = ('search_resource_benchmark.py', 'comparison_terminal.py', 'editor_comparison.py', 'render_benchmark.py')
    harness_hashes = {name: render.sha256(Path(__file__).with_name(name)) for name in harness_names}
    result = dict(schema=1, kind='native-search-resource', outcome='failed', phases=[], corpus=corpus,
                  arguments=vars(args) | {'binary': str(binary), 'output_root': str(root)},
                  argv=command, environment=environment, binary_sha256=binary_hash,
                  build_provenance=render.build_provenance(binary, binary_hash, checkout),
                  run_checkout=checkout, harness_sha256=harness_hashes,
                  terminal=dict(rows=args.rows, columns=args.cols, TERM='tmux-256color'),
                  harness_cpu_affinity=sorted(os.sched_getaffinity(0)),
                  affinity_policy='inherited' if args.cpu is None else 'pinned',
                  cache_policy='fresh corpus then full sequential SHA read; residency not guaranteed',
                  metric='input send to confirmed field/style/count/result; includes terminal transport',
                  measurement_intent='bounded-first-symbol-observation' if args.dense_observation_seconds else 'complete-search-counts',
                  process_sampling_ms=args.sample_ms, cpu_tick_seconds=1 / os.sysconf('SC_CLK_TCK'),
                  python=sys.version, platform=list(os.uname()))
    diagnostics = Diagnostics(metrics_path)
    with TmuxTerminal(root / 'terminal', args.rows, args.cols) as terminal:
        pane = terminal.launch(command, case, environment, args.cpu, stderr_log=args.native_stderr_log)
        monitor = ResourceMonitor(pane, binary, args.rss_limit_mib, args.min_available_mib, args.sample_ms / 1000)
        experiment = Experiment(pane, monitor, diagnostics, case, args, corpus, result)
        try:
            experiment.run()
        except Exception as failure:
            result['diagnostic'] = str(failure)
            with contextlib.suppress(Exception):
                experiment.screen = pane.screen(); experiment.snapshot('failed')
        finally:
            pane.close(); monitor.close()
            result.update(exit=pane.exit_status(), observed_native_exec=monitor.observed_exec,
                          observed_cpu_affinity=monitor.observed_affinity,
                          observed_cpu_affinity_pid=pane.pid,
                          process_last_sample=monitor.last, guard=monitor.reason, monitor_failure=monitor.failure)
            save(root / 'resource-samples.json', monitor.samples)
    save(root / 'search-events.json', diagnostics.events)
    after = fixture.stat()
    result['source_proof'] = dict(initial=corpus, final=fingerprint(fixture),
                                identity_unchanged=(before.st_dev, before.st_ino, before.st_mtime_ns, before.st_size)
                                == (after.st_dev, after.st_ino, after.st_mtime_ns, after.st_size))
    source_link_after = (case / 'source.txt').lstat()
    result['source_link_unchanged'] = (source_link_before.st_dev, source_link_before.st_ino, source_link_before.st_mtime_ns) \
        == (source_link_after.st_dev, source_link_after.st_ino, source_link_after.st_mtime_ns) \
        and (case / 'source.txt').resolve() == fixture
    hashes_unchanged = render.sha256(binary) == binary_hash and all(
        render.sha256(Path(__file__).with_name(name)) == digest for name, digest in harness_hashes.items())
    if not hashes_unchanged or not result['source_proof']['identity_unchanged'] \
            or result['source_proof']['final'] != {key: corpus[key] for key in ('sha256', 'bytes', 'newlines')} \
            or not result['observed_native_exec'] or not result['source_link_unchanged']:
        result.update(outcome='failed', diagnostic='source/native-exec/harness provenance proof failed')
    save(root / 'result.json', result)
    print(json.dumps({key: result.get(key) for key in ('outcome', 'diagnostic', 'measurement_intent', 'dense_observation', 'phases', 'shutdown_ms')},
                     indent=2, ensure_ascii=False, default=str))
    return 0 if result['outcome'] in ('ok', 'ok-observation') else 1


if __name__ == '__main__':
    raise SystemExit(main())
