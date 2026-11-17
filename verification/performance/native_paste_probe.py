#!/usr/bin/env python3
"""Native bracketed-paste diagnostic; edits only its newly owned scratch file.

Run serially. Timing includes tmux transport, decoding, editor work and the
confirmed status frame. This is not a pure decoder throughput measurement.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import sys
import time

REPO = next(path for path in Path(__file__).resolve().parents if (path / 'settings.gradle').is_file())
PERFORMANCE = REPO / 'verification/performance'
sys.path.insert(0, str(PERFORMANCE))
from comparison_terminal import TmuxTerminal
from editor_comparison import available_mib, profile, save
from search_resource_benchmark import ResourceMonitor
import render_benchmark as render

SEED = b'SEED\nEOF'
END = b'\x1b[1;5F'
POSITION = re.compile(r'\bLn (\d+)/(\d+), Col (\d+)')


def payload(size, kind):
    begin, end = b'PASTE_BEGIN|', b'|PASTE_END'
    unit = b'a' if kind == 'ascii' else 'λ😀é'.encode('utf-8')
    room = size - len(begin) - len(end)
    if room < 0:
        raise ValueError('payload is smaller than its sentinels')
    count, rest = divmod(room, len(unit))
    return begin + unit * count + b'x' * rest + end


def position(screen):
    match = POSITION.search('\n'.join(screen))
    return tuple(map(int, match.groups())) if match else None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--binary', type=Path, required=True)
    parser.add_argument('--output-root', type=Path, required=True)
    parser.add_argument('--paste-bytes', type=int, default=100 * 1024)
    parser.add_argument('--kind', choices=('ascii', 'unicode'), default='ascii')
    parser.add_argument('--cpu', type=int, default=min(os.sched_getaffinity(0)))
    parser.add_argument('--timeout', type=float, default=120)
    args = parser.parse_args()
    binary, root = args.binary.resolve(), args.output_root.resolve()
    if not 32 <= args.paste_bytes <= 4 * 1024 * 1024:
        parser.error('paste-bytes must be 32..4194304')
    if not math.isfinite(args.timeout) or args.timeout <= 0 or args.cpu not in os.sched_getaffinity(0):
        parser.error('positive finite timeout and an allowed CPU are required')
    if not os.access(binary, os.X_OK) or not shutil.which('tmux'):
        parser.error('native binary and tmux required')
    if available_mib() < 512:
        parser.error('insufficient host MemAvailable')
    root.mkdir(parents=True, exist_ok=False)
    seed_fixture = root / 'seed.txt'
    seed_fixture.write_bytes(SEED)
    paste = payload(args.paste_bytes, args.kind)
    payload_file = root / 'payload.txt'
    payload_file.write_bytes(paste)
    expected = SEED + paste
    expected_hash = hashlib.sha256(expected).hexdigest()
    expected_column = 4 + len(paste.decode('utf-8').encode('utf-16-le')) // 2
    case = root / 'case'
    case.mkdir()
    argv, environment = profile('tuink', binary, case, seed_fixture)
    source = case / 'source.txt'
    # profile normally supplies a read-only-comparison symlink. Saving here must
    # target a regular scratch file owned entirely by this new output directory.
    source.unlink()
    source.write_bytes(SEED)
    before = dict(bytes=len(SEED), sha256=render.sha256(source))
    binary_hash = render.sha256(binary)
    checkout = render.source_state(REPO)
    helper_paths = [Path(__file__).resolve()] + [PERFORMANCE / name for name in
        ('comparison_terminal.py', 'editor_comparison.py', 'search_resource_benchmark.py', 'render_benchmark.py')]
    hashes = {str(path): render.sha256(path) for path in helper_paths}
    result = dict(schema=1, kind='native-bracketed-paste', outcome='failed',
                  binary_sha256=binary_hash, build_provenance=render.build_provenance(binary, binary_hash, checkout),
                  run_checkout=checkout, arguments=vars(args) | dict(binary=str(binary), output_root=str(root)),
                  argv=argv, environment=environment, harness_sha256=hashes,
                  terminal=dict(rows=24, columns=80, TERM='tmux-256color'),
                  payload=dict(kind=args.kind, bytes=len(paste), sha256=render.sha256(payload_file),
                               utf16_units=expected_column - 4, newlines=0),
                  source=dict(path=str(source), initial=before, intentional_mutation=True,
                              expected=dict(bytes=len(expected), sha256=expected_hash)),
                  expected_status=dict(line=2, lines=2, column_utf16_1based=expected_column),
                  metric='paste-buffer send to confirmed cursor status; save to expected scratch SHA/size',
                  process_sampling_ms=20, cpu_tick_seconds=1 / os.sysconf('SC_CLK_TCK'), phases=[])
    with TmuxTerminal(root / 'terminal', rows=24, cols=80) as terminal:
        pane = terminal.launch(argv, case, environment, args.cpu)
        monitor = ResourceMonitor(pane, binary, max_rss=1024, min_available=512, interval=.02)
        screen = []

        def capture():
            nonlocal screen
            if monitor.reason or monitor.failure:
                raise RuntimeError(monitor.reason or monitor.failure)
            if pane.exit_status() is not None:
                raise RuntimeError('editor exited before requested quit')
            screen = pane.screen()
            return screen

        def until(predicate):
            deadline = time.monotonic() + args.timeout
            while True:
                capture()
                if predicate():
                    return
                if time.monotonic() >= deadline:
                    raise TimeoutError('paste/save acknowledgment timed out')
                time.sleep(.003)

        def snapshot(name):
            (case / (name + '.txt')).write_text('\n'.join(screen) + '\n')

        try:
            phase = monitor.phase('opening')
            until(lambda: position(screen) == (1, 2, 1) and 'SEED' in '\n'.join(screen))
            snapshot('opened')
            result['phases'].append(phase.finish())
            pane.send(END)
            until(lambda: position(screen) == (2, 2, 4))
            snapshot('eof')
            load_command = ['load-buffer', '-b', 'native-paste-probe', '--', str(payload_file)]
            paste_command = ['paste-buffer', '-b', 'native-paste-probe', '-d', '-p', '-t', pane.pane_id]
            result.update(load_buffer_command=load_command, paste_command=paste_command)
            terminal._control.command(*load_command)
            phase = monitor.phase('paste-to-status')
            sent = time.monotonic_ns()
            terminal._control.command(*paste_command)
            until(lambda: position(screen) == (2, 2, expected_column))
            acknowledged = time.monotonic_ns()
            snapshot('pasted')
            result['phases'].append(phase.finish(input_sent_ns=sent,
                status_acknowledgment_ms=(acknowledged - sent) / 1e6, observed_status=position(screen)))
            phase = monitor.phase('save-to-content-proof')
            sent_save = time.monotonic_ns()
            pane.send(b'\x13')
            until(lambda: source.stat().st_size == len(expected) and render.sha256(source) == expected_hash)
            saved = time.monotonic_ns()
            snapshot('saved')
            result['phases'].append(phase.finish(input_sent_ns=sent_save, saved_content_ms=(saved - sent_save) / 1e6))
            quit_sent = time.monotonic_ns()
            pane.send(b'\x11')
            deadline = time.monotonic() + args.timeout
            while pane.exit_status() is None:
                if monitor.reason or monitor.failure:
                    raise RuntimeError(monitor.reason or monitor.failure)
                if time.monotonic() >= deadline:
                    raise TimeoutError('normal quit timed out')
                time.sleep(.005)
            receipt = pane.exit_status()
            if not receipt['exited'] or receipt['exit_code'] != 0 or receipt['end_ns'] < quit_sent:
                raise RuntimeError('normal quit was not acknowledged')
            result.update(outcome='ok', shutdown_ms=(receipt['end_ns'] - quit_sent) / 1e6)
        except Exception as failure:
            result['diagnostic'] = str(failure)
            snapshot('failed')
        finally:
            pane.close()
            monitor.close()
            result.update(exit=pane.exit_status(), guard=monitor.reason, monitor_failure=monitor.failure,
                          observed_native_exec=monitor.observed_exec, process_last_sample=monitor.last)
            save(root / 'resource-samples.json', monitor.samples)
    result['source']['actual'] = dict(bytes=source.stat().st_size, sha256=render.sha256(source))
    result['source']['matches_expected'] = result['source']['actual'] == result['source']['expected']
    result['seed_fixture_unchanged'] = seed_fixture.read_bytes() == SEED
    result['payload_unchanged'] = render.sha256(payload_file) == result['payload']['sha256']
    result['hashes_unchanged'] = render.sha256(binary) == binary_hash and all(
        render.sha256(Path(path)) == digest for path, digest in hashes.items())
    if not all(result[key] for key in ('observed_native_exec', 'seed_fixture_unchanged', 'payload_unchanged', 'hashes_unchanged')) \
            or not result['source']['matches_expected']:
        result.update(outcome='failed', diagnostic=result.get('diagnostic') or 'native/hash/scratch-save proof failed')
    save(root / 'result.json', result)
    print(json.dumps(result, indent=2, ensure_ascii=False, default=str))
    return 0 if result['outcome'] == 'ok' else 1


if __name__ == '__main__':
    raise SystemExit(main())
