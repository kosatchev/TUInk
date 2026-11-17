#!/usr/bin/env python3
"""Opt-in native search probe: independent file tabs, active-only and All tabs.

Run serially on disk. CLI accepts one path, so extra files are opened through
Ctrl+O and its Location control. Full exact counts are required for success;
partial/cancelled observations never stand in for the completed All tabs count.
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
import sys
import time

from comparison_terminal import TmuxTerminal
from editor_comparison import available_mib, fingerprint, position, profile, save
import render_benchmark as render
import search_resource_benchmark as search

NEXT_TAB = b'\x1b[6;5~'
CANCEL_QUERY_INPUT = b'\x01aa'


def tab_position(screen):
    match = re.search(r'\bTab (\d+)/(\d+)\b', '\n'.join(screen))
    return tuple(map(int, match.groups())) if match else (1, 1)


def tab_ready(screen, index, total, lines, labels):
    return tab_position(screen) == (index, total) and position('tuink', screen) == (1, lines) \
        and search.body_contains(screen, 'SEARCH_BEGIN') \
        and all(label in '\n'.join(screen[:3]) for label in labels)


def all_tabs_checked(screen, checked):
    return any(re.search(r'\[' + ('✓ ' if checked else '  ') + r'All tabs\](?:\s|$|[│┃|])', row)
               for row in screen)


def literal_options_visible(screen):
    return any(search.FIELD.search(row) and all(token in row for token in ('[  Aa]', '[  Word]', '[Strict ▾]'))
               for row in screen)


def completed_count(screen, metrics, expected, scope, all_tabs, tabs):
    visible = search.search_count(screen)
    return search.field_ack(screen, 'a') and literal_options_visible(screen) and all_tabs_checked(screen, all_tabs) \
        and metrics is not None and metrics['query'] == 'a' and metrics['policy'] == 'fixed' \
        and metrics['unit'] == 'utf16' and metrics['scope'] == metrics['scanned'] == scope \
        and search.verified_full_count(expected, metrics, visible) \
        and visible is not None and not visible['pending'] and not visible['partial'] \
        and visible['count'] == expected \
        and (not all_tabs or f'in {tabs} tabs' in visible['row'])


def input_protocol():
    return dict(open='0f', location_focus_tabs=1, select_all='01', submit='0d',
                next_tab=NEXT_TAB.hex(), search='06', all_tabs_focus_tabs=4,
                toggle_all_tabs='20', cancel_query_setup=['1b', 'wait-search-closed', '06',
                    'wait-find-frame-literal-options-all-tabs-checked'],
                cancel_query_input=CANCEL_QUERY_INPUT.hex(),
                page_down='1b5b367e',
                cancel='1b', quit='11')


def classify_cancel_receipt(active, observed):
    if observed is None or any(observed[key] != active[key] for key in ('requestId', 'query', 'generation')):
        return 'unavailable'
    if observed['cancelled'] and not observed['complete']:
        return 'confirmed'
    if observed['complete'] and not observed['cancelled']:
        return 'completed'
    return 'unavailable'


class MultiTabDiagnostics(search.Diagnostics):
    """All-tabs generation is a signed Java-long fingerprint, not an offset."""
    def read(self):
        try:
            value = json.loads(self.path.read_text())
        except FileNotFoundError:
            return None
        if any(key not in value for key in self.REQUIRED):
            raise ValueError('incomplete search metrics record')
        for key in ('seq', 'requestId', 'generation', 'available', 'scope', 'scanned', 'count',
                    *[key for key in ('availableBytes', 'scopeBytes') if key in value]):
            minimum = -(1 << 63) if key == 'generation' else -1
            if isinstance(value[key], bool) or not isinstance(value[key], int) \
                    or not minimum <= value[key] < (1 << 63):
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


class Experiment(search.Experiment):
    def __init__(self, *arguments, paths, **keywords):
        super().__init__(*arguments, **keywords)
        self.paths = paths
        self.labels = [path.name for path in paths]
        self.lines = self.corpus['newlines'] + 1

    def ready(self, index, total=None):
        total = len(self.paths) if total is None else total
        return lambda screen: tab_ready(screen, index, total, self.lines, self.labels[:total])

    def check_highlights(self, baseline):
        rows = self.ansi()
        styles = search.body_character_styles(rows, 'a')
        if not styles or any(style == baseline for style in styles):
            raise RuntimeError('not every visible dense document character is highlighted')
        return dict(highlighted_cells=len(styles), visible_dense_cells=len(styles))

    def run(self):
        opening = self.monitor.phase('open-independent-tabs')
        self.until(self.ready(1, 1))
        self.snapshot('ready-tab-1')
        for total, path in enumerate(self.paths[1:], 2):
            self.pane.send(b'\x0f')
            self.until(lambda screen: 'Open File' in '\n'.join(screen)
                       and '(Loading...)' not in '\n'.join(screen))
            self.snapshot(f'picker-tab-{total}')
            self.pane.send(b'\t\x01' + str(path).encode() + b'\r')
            self.until(self.ready(total, total))
            self.snapshot(f'ready-tab-{total}')
        for index in range(1, len(self.paths) + 1):
            self.pane.send(NEXT_TAB)
            self.until(self.ready(index))
            self.snapshot(f'cycle-ready-tab-{index}')
        self.add_phase(opening, independent_tabs=len(self.paths), active_tab=tab_position(self.screen))

        self.pane.send(b'\x06')
        self.until(lambda screen: search.field_ack(screen, '') and literal_options_visible(screen)
                   and all_tabs_checked(screen, False))
        baseline = Counter(search.body_character_styles(self.ansi(), 'a')).most_common(1)
        if not baseline:
            raise RuntimeError('no dense body character available for the highlight baseline')
        base_style = baseline[0][0]
        expected = self.corpus['dense_count']
        units = self.corpus['searchable_utf16_units']
        self.set_query('active-only-dense', 'a', expected, highlight=True)
        self.until(lambda screen: completed_count(screen, self.diagnostics.read(), expected, units,
                                                 False, len(self.paths)))
        self.snapshot('active-only-complete')
        initial = self.diagnostics.read()

        phase = self.monitor.phase('all-tabs-dense')
        started = time.monotonic_ns()
        # Focus order: Find, Case, Word, Mode, All; Space toggles the real checkbox.
        self.pane.send(b'\t' * 4 + b' ')
        self.until(lambda screen: all_tabs_checked(screen, True))
        toggle_ms = (time.monotonic_ns() - started) / 1e6
        self.until(lambda _: self.current_metrics('a', initial['requestId']) is not None)
        at_scroll = self.current_metrics('a', initial['requestId'])
        if at_scroll['complete']:
            raise RuntimeError('All tabs count already complete; no running-count scroll evidence')
        before_anchor = search.viewport_anchor(self.screen)
        scroll_at = time.monotonic_ns()
        self.pane.send(b'\x1b[6~')
        self.until(lambda screen: search.viewport_anchor(screen) not in (None, before_anchor))
        scroll = dict(latency_ms=(time.monotonic_ns() - scroll_at) / 1e6,
                      before=before_anchor, after=search.viewport_anchor(self.screen), metrics_at_send=at_scroll)
        self.snapshot('all-tabs-scroll-during-count')
        count = expected * len(self.paths)
        self.until(lambda screen: completed_count(screen, self.current_metrics('a', initial['requestId']),
                                                 count, units * len(self.paths), True, len(self.paths)))
        highlight = self.check_highlights(base_style)
        (self.case / 'all-tabs-complete.ansi.txt').write_text('\n'.join(self.ansi()) + '\n')
        self.snapshot('all-tabs-complete')
        self.add_phase(phase, query='a', expected_full_count=count, input_sent_ns=started,
                       checkbox_echo_ms=toggle_ms, complete_count_ms=(time.monotonic_ns() - started) / 1e6,
                       visible_count=search.search_count(self.screen), metrics=self.diagnostics.read(),
                       scroll=scroll, **highlight)

        phase = self.monitor.phase('cancel-running-all-tabs-count')
        previous = self.diagnostics.read()['requestId']
        # Ctrl+F in an already-open search can mean Next. Close, acknowledge,
        # reopen and acknowledge the fresh Find frame before sending query text.
        self.pane.send(b'\x1b')
        self.until(lambda screen: not search.search_open(screen))
        self.pane.send(b'\x06')
        self.until(lambda screen: search.field_ack(screen, 'a') and literal_options_visible(screen)
                   and all_tabs_checked(screen, True))
        self.snapshot('cancel-reopened-find')
        self.pane.send(CANCEL_QUERY_INPUT)
        self.until(lambda screen: search.field_ack(screen, 'aa'))
        def running(_):
            value = self.current_metrics('aa', previous)
            if value is not None and value['complete']:
                raise RuntimeError('cancellation query completed before an active count was observed')
            return value is not None and not value['complete'] and value['scanned'] > 0
        self.until(running)
        active = self.current_metrics('aa', previous)
        self.snapshot('cancel-running')
        cancelled_at = time.monotonic_ns()
        self.pane.send(b'\x1b')
        self.until(lambda screen: not search.search_open(screen))
        ui_ms = (time.monotonic_ns() - cancelled_at) / 1e6
        at_ui_close = self.diagnostics.read()
        retention = self.monitor.phase('after-cancel-ui-close')
        # Best-effort diagnostics may omit the cancellation receipt when worker
        # I/O exits via InterruptedIOException. Bound observation, retain unknown.
        self.observe(self.args.hold_seconds)
        observation = retention.finish()
        after_cancel = self.diagnostics.read()
        self.snapshot('cancelled')
        self.add_phase(phase, active_metrics=active, cancel_ui_ms=ui_ms,
                       worker_cancel_receipt=classify_cancel_receipt(active, after_cancel),
                       metrics_at_ui_close=at_ui_close, metrics_after=after_cancel,
                       post_cancel_observation=observation)

        self.pane.send(search.HOME)
        self.until(self.ready(len(self.paths)))
        for index in range(1, len(self.paths) + 1):
            self.pane.send(NEXT_TAB)
            self.until(self.ready(index))
            self.snapshot(f'after-search-tab-{index}')
        quit_at = time.monotonic_ns()
        self.pane.send(b'\x11')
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
        self.result.update(outcome='ok', shutdown_ms=(receipt['end_ns'] - quit_at) / 1e6)


def argument_parser():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--binary', type=Path, required=True)
    parser.add_argument('--output-root', type=Path, required=True)
    parser.add_argument('--size-mib', type=int, default=1000)
    parser.add_argument('--tabs', type=int, choices=(2, 3), default=3)
    parser.add_argument('--cpu', type=int, default=min(os.sched_getaffinity(0)))
    parser.add_argument('--timeout', type=float, default=300)
    parser.add_argument('--hold-seconds', type=float, default=.5)
    parser.add_argument('--rss-limit-mib', type=int, default=1536)
    parser.add_argument('--min-available-mib', type=int, default=2048)
    parser.add_argument('--sample-ms', type=float, default=20)
    parser.set_defaults(rows=24, cols=120, operations='dense', mode='ordinary', stage='ready',
                        policy='fixed', require_all_highlights=True)
    return parser


def main(argv=None):
    parser = argument_parser()
    args = parser.parse_args(argv)
    if not 100 <= args.size_mib <= 10000 or args.cpu not in os.sched_getaffinity(0):
        parser.error('size-mib must be 100..10000 and cpu must belong to the allowed mask')
    if any(not math.isfinite(value) or value <= 0 for value in (args.timeout, args.hold_seconds, args.sample_ms)) \
            or args.rss_limit_mib < 64 or args.min_available_mib < 128:
        parser.error('timings must be finite/positive and guards must be valid')
    binary, root = args.binary.resolve(), args.output_root.resolve()
    if any(char in str(root) for char in '\r\n\x1b'):
        parser.error('output-root must be safe to enter into the Location field')
    if not os.access(binary, os.X_OK) or not shutil.which('tmux'):
        parser.error('an executable native binary and tmux are required')
    if available_mib() < args.min_available_mib:
        parser.error('insufficient host MemAvailable')
    root.mkdir(parents=True, exist_ok=False)
    size = args.size_mib * search.MIB + 1
    filesystem = subprocess.check_output(['stat', '-f', '-c', '%T', str(root)], text=True).strip()
    if filesystem in ('tmpfs', 'ramfs') or shutil.disk_usage(root).free < 4 * args.tabs * size + 2 * (1 << 30):
        parser.error('use disk storage with space for all independent corpora and snapshots')
    fixtures = [root / f'corpus-{index}.txt' for index in range(1, args.tabs + 1)]
    corpus = search.create_corpus(fixtures[0], size)
    for path in fixtures[1:]:
        shutil.copyfile(fixtures[0], path)
    before = [path.stat() for path in fixtures]
    if len({(value.st_dev, value.st_ino) for value in before}) != args.tabs:
        raise RuntimeError('corpora must own distinct filesystem identities')
    proofs = [fingerprint(path) for path in fixtures]
    if any(proof != proofs[0] for proof in proofs):
        raise RuntimeError('independent corpus copies differ before launch')
    case = root / 'case'; case.mkdir()
    command, environment = profile('tuink', binary, case, fixtures[0])
    paths = [case / 'source.txt'] + [case / f's{index}.txt' for index in range(2, args.tabs + 1)]
    for path, fixture in zip(paths[1:], fixtures[1:]):
        path.symlink_to(fixture)
    links = [path.lstat() for path in paths]
    metrics_path = case / 'search-metrics.json'
    command[1:1] = [f'-Dtuink.search.metrics={metrics_path}', '-Dtuink.search.scope=fixed']
    binary_hash = render.sha256(binary)
    checkout = render.source_state(next(parent for parent in Path(__file__).resolve().parents
                                        if (parent / 'settings.gradle').exists()))
    names = ('multi_tab_search_probe.py', 'search_resource_benchmark.py', 'comparison_terminal.py',
             'editor_comparison.py', 'render_benchmark.py')
    harness_hashes = {name: render.sha256(Path(__file__).with_name(name)) for name in names}
    result = dict(schema=1, kind='native-multi-tab-search', outcome='failed', phases=[], corpus=corpus,
                  expected_active_count=corpus['dense_count'], expected_all_tabs_count=args.tabs * corpus['dense_count'],
                  exceeds_signed_int=args.tabs * corpus['dense_count'] > (1 << 31) - 1,
                  arguments=vars(args) | {'binary': str(binary), 'output_root': str(root)},
                  argv=command, environment=environment, input_protocol=input_protocol(),
                  open_paths=[str(path) for path in paths],
                  binary_sha256=binary_hash, build_provenance=render.build_provenance(binary, binary_hash, checkout),
                  run_checkout=checkout, harness_sha256=harness_hashes,
                  terminal=dict(rows=args.rows, columns=args.cols, TERM='tmux-256color'),
                  harness_cpu_affinity=sorted(os.sched_getaffinity(0)), affinity_policy='pinned',
                  cache_policy='new independent ASCII copies; all SHA-read before launch; residency/cold cache not guaranteed',
                  metric='input send to confirmed field/style/count/navigation; includes terminal transport',
                  measurement_intent='complete-active-and-all-tabs-counts', process_sampling_ms=args.sample_ms,
                  cpu_tick_seconds=1 / os.sysconf('SC_CLK_TCK'), python=sys.version, platform=list(os.uname()))
    diagnostics = MultiTabDiagnostics(metrics_path)
    with TmuxTerminal(root / 'terminal', args.rows, args.cols) as terminal:
        pane = terminal.launch(command, case, environment, args.cpu)
        monitor = search.ResourceMonitor(pane, binary, args.rss_limit_mib, args.min_available_mib, args.sample_ms / 1000)
        experiment = Experiment(pane, monitor, diagnostics, case, args, corpus, result, paths=paths)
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
                          process_last_sample=monitor.last, guard=monitor.reason, monitor_failure=monitor.failure)
            save(root / 'resource-samples.json', monitor.samples)
    save(root / 'search-events.json', diagnostics.events)
    result['source_proofs'] = []
    for path, fixture, initial, link, proof in zip(paths, fixtures, before, links, proofs):
        final, final_link = fixture.stat(), path.lstat()
        result['source_proofs'].append(dict(path=str(fixture), initial=proof, final=fingerprint(fixture),
            initial_identity=[initial.st_dev, initial.st_ino],
            identity_unchanged=(initial.st_dev, initial.st_ino, initial.st_mtime_ns, initial.st_size)
                == (final.st_dev, final.st_ino, final.st_mtime_ns, final.st_size),
            source_link_unchanged=(link.st_dev, link.st_ino, link.st_mtime_ns)
                == (final_link.st_dev, final_link.st_ino, final_link.st_mtime_ns) and path.resolve() == fixture))
    if render.sha256(binary) != binary_hash or any(
            render.sha256(Path(__file__).with_name(name)) != digest for name, digest in harness_hashes.items()) \
            or not result['observed_native_exec'] or result['observed_cpu_affinity'] != [args.cpu] \
            or any(not proof['identity_unchanged'] or not proof['source_link_unchanged']
                   or proof['initial'] != proof['final'] for proof in result['source_proofs']):
        result.update(outcome='failed', diagnostic='source/native-exec/affinity/harness provenance proof failed')
    save(root / 'result.json', result)
    print(json.dumps({key: result.get(key) for key in ('outcome', 'diagnostic', 'expected_active_count',
                     'expected_all_tabs_count', 'exceeds_signed_int', 'phases', 'shutdown_ms')},
                     indent=2, ensure_ascii=False, default=str))
    return 0 if result['outcome'] == 'ok' else 1


if __name__ == '__main__':
    raise SystemExit(main())
