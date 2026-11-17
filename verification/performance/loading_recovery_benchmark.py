#!/usr/bin/env python3
"""Opt-in loading/recovery PTY probe. Run before/after serially on the same fixture.

Normal confirmed quit discards drafts. The separate crash/restore scenario kills
only its own editor after a published checkpoint, restores it, and verifies an
independent Save As byte for byte. All source files remain unchanged.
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
import signal
import subprocess
import time

from comparison_terminal import TmuxTerminal
from editor_comparison import available_mib, fingerprint, profile, save
from native_paste_probe import position
import render_benchmark as render
import search_resource_benchmark as search

TOKEN = 'RECOVERY_CPU_PROBE_'
PROGRESS = ('Opening document:', 'Preparing document:', 'Restoring draft', 'Recovering drafts:')


def recovery_inventory(home):
    """Stat only; hashing large, concurrently written blobs would perturb CPU/I/O."""
    root = Path(home) / '.config/tuink/recovery'
    records = []
    for path in root.rglob('*'):
        try:
            info = path.lstat()
            if path.is_file() and not path.is_symlink():
                records.append(dict(path=str(path.relative_to(root)), bytes=info.st_size,
                                    inode=info.st_ino, modified_ns=info.st_mtime_ns))
        except FileNotFoundError:
            continue
    return dict(observed_ns=time.monotonic_ns(), files=len(records),
                bytes=sum(item['bytes'] for item in records), entries=sorted(records, key=lambda item: item['path']))


def capture_started(inventory):
    return any(Path(item['path']).name.startswith('.blob-') and item['bytes'] > 0
               for item in inventory['entries'])


def committed_checkpoint(home, column):
    """Require metadata for the complete typed prefix and its exact text generation."""
    root = Path(home) / '.config/tuink/recovery'
    for meta in root.glob('*.meta.properties'):
        try:
            text = meta.read_text(encoding='utf-8')
            generation = re.search(r'^textGeneration=([0-9a-f]{32})$', text, re.M)
            if (generation and re.search(r'^cursor.line=0$', text, re.M)
                    and re.search(r'^cursor.col=' + str(column) + r'$', text, re.M)
                    and (root / (meta.name.removesuffix('.meta.properties') + '.' + generation[1] + '.txt')).is_file()):
                return dict(metadata=meta.name, text_generation=generation[1])
        except FileNotFoundError:
            continue
    return None


def expected_prefixed_fingerprint(fixture, token=TOKEN.encode()):
    digest = hashlib.sha256(token)
    with Path(fixture).open('rb') as stream:
        for block in iter(lambda: stream.read(1 << 20), b''):
            digest.update(block)
    return dict(bytes=Path(fixture).stat().st_size + len(token), sha256=digest.hexdigest())


def io_counters(pid):
    try:
        return {key: int(value) for key, value in
                (row.split(':', 1) for row in Path(f'/proc/{pid}/io').read_text().splitlines())}
    except (FileNotFoundError, ProcessLookupError):
        return None


def io_delta(before, after):
    if before is None or after is None:
        return None
    return {key: after[key] - value for key, value in before.items() if key in after}


def head_fragment(fixture):
    # Character bounded: cutting a byte prefix could bisect a UTF-8 sequence.
    with Path(fixture).open('r', encoding='utf-8', newline='') as stream:
        return stream.readline(80).rstrip('\r\n')[:40]


def body_starts(screen, prefix):
    return any(re.search(r'(?:^|[│┃|])\s*-?\d+\s+' + re.escape(prefix), row) for row in screen)


def restore_prompt_ready(screen, total, original_head):
    text = '\n'.join(screen)
    return ('Unsaved drafts:' in text and '[Restore]' in text
            and position(screen) == (1, total, 1) and body_starts(screen, original_head)
            and not any(label in text for label in PROGRESS))


class RecoveryExperiment(search.Experiment):
    def __init__(self, *arguments, home, original_head, **keywords):
        super().__init__(*arguments, **keywords)
        self.home, self.original_head = home, original_head

    def phase(self, name):
        return self.monitor.phase(name), recovery_inventory(self.home), io_counters(self.pane.pid)

    def end(self, phase, **extra):
        timing, inventory, counters = phase
        self.add_phase(timing, recovery_before=inventory, recovery_after=recovery_inventory(self.home),
                       process_io_delta=io_delta(counters, io_counters(self.pane.pid)), **extra)

    def opened(self):
        phase = self.phase('opening-complete-editable-document')
        total = self.corpus['newlines'] + 1
        self.until(lambda screen: position(screen) == (1, total, 1)
                   and body_starts(screen, self.original_head)
                   and not any(label in '\n'.join(screen) for label in PROGRESS))
        self.snapshot('opened')
        self.end(phase, expected_position=(1, total, 1))

    def insert(self):
        phase = self.phase('insert-unsaved-prefix')
        self.pane.send(TOKEN.encode())
        self.until(lambda screen: position(screen) == (1, self.corpus['newlines'] + 1, len(TOKEN) + 1)
                   and body_starts(screen, TOKEN + self.original_head))
        self.snapshot('edited')
        self.end(phase)

    def checkpoint(self):
        phase = self.phase('wait-for-durable-dirty-checkpoint')
        self.until(lambda _: committed_checkpoint(self.home, len(TOKEN)) is not None)
        self.end(phase, checkpoint=committed_checkpoint(self.home, len(TOKEN)))

    def undo(self):
        phase = self.phase('wait-for-recovery-capture-before-undo')
        if self.args.undo_trigger == 'started':
            self.until(lambda _: capture_started(recovery_inventory(self.home)))
        elif self.args.undo_trigger == 'committed':
            self.until(lambda _: committed_checkpoint(self.home, len(TOKEN)) is not None)
        state = recovery_inventory(self.home)
        self.end(phase, trigger=self.args.undo_trigger, capture_observed_in_flight=capture_started(state))
        phase = self.phase('undo-to-original-content')
        self.pane.send(b'\x1a')
        self.until(lambda screen: position(screen) == (1, self.corpus['newlines'] + 1, 1)
                   and body_starts(screen, self.original_head)
                   and not body_starts(screen, TOKEN + self.original_head))
        self.snapshot('undone')
        self.end(phase, content_oracle='deterministic single prefix insertion undone; original head and caret restored')

    def idle(self):
        phase = self.phase('idle-before-quit')
        self.observe(self.args.hold_seconds)
        self.snapshot('before-quit')
        self.end(phase)

    def quit(self):
        phase = self.phase('normal-confirmed-quit')
        sent = time.monotonic_ns()
        self.pane.send(b'\x11')
        # Private settings disable the optional prompt. Ctrl+Q is explicit
        # discard: no dirty draft is expected to survive this normal exit.
        deadline = time.monotonic() + self.args.timeout
        while self.pane.exit_status() is None:
            if self.monitor.reason or self.monitor.failure:
                raise RuntimeError(self.monitor.reason or self.monitor.failure)
            if time.monotonic() >= deadline:
                raise TimeoutError('normal confirmed quit timed out')
            time.sleep(.005)
        receipt = self.pane.exit_status()
        if not receipt['exited'] or receipt['exit_code'] != 0 or receipt['end_ns'] < sent:
            raise RuntimeError('Ctrl+Q did not produce a normal exit receipt')
        self.end(phase, input_sent_ns=sent, shutdown_ms=(receipt['end_ns'] - sent) / 1e6,
                 exit=receipt, final_process_io_unavailable=True)
        self.result.update(outcome='ok', shutdown_ms=(receipt['end_ns'] - sent) / 1e6)
        if any(item['path'].endswith('.meta.properties') for item in recovery_inventory(self.home)['entries']):
            raise AssertionError('confirmed quit retained a recoverable draft')

    def crash(self):
        phase = self.phase('intentional-crash-after-durable-checkpoint')
        sent = time.monotonic_ns()
        if not self.pane.kill(signal.SIGKILL):
            raise RuntimeError('could not kill the owned editor after checkpoint')
        deadline = time.monotonic() + 5
        while self.pane.exit_status() is None:
            if time.monotonic() >= deadline:
                raise TimeoutError('intentional SIGKILL did not receive an exit receipt')
            time.sleep(.005)
        receipt = self.pane.exit_status()
        if receipt['exited'] or receipt['signal'] != signal.SIGKILL:
            raise RuntimeError('unexpected crash receipt')
        self.end(phase, intentional_crash=True, input_sent_ns=sent, exit=receipt)
        self.result.update(outcome='ok', intentional_crash=True)

    def restore(self, destination, expected):
        phase = self.phase('restore-durable-draft')
        # Discovery can publish the prompt before the command-line document
        # finishes opening. Restore input is unavailable until that I/O settles.
        self.until(lambda screen: restore_prompt_ready(screen, self.corpus['newlines'] + 1, self.original_head))
        self.snapshot('restore-prompt')
        self.pane.send(b'y')
        self.until(lambda screen: body_starts(screen, TOKEN + self.original_head)
                   and 'Unsaved drafts:' not in '\n'.join(screen)
                   and position(screen) == (1, self.corpus['newlines'] + 1, len(TOKEN) + 1))
        self.snapshot('restored')
        self.end(phase)
        phase = self.phase('save-restored-draft-as-independent-file')
        self.pane.send(b'\x0b')
        self.until(lambda screen: 'Save As: ' in '\n'.join(screen))
        self.pane.send(b'\x01\x1b[200~' + os.fsencode(destination) + b'\x1b[201~\r')
        self.until(lambda screen: 'Saved ' in '\n'.join(screen)
                   and 'Save As: ' not in '\n'.join(screen) and '*' not in screen[0])
        self.end(phase)
        proof = fingerprint(destination)
        if any(proof[key] != value for key, value in expected.items()):
            raise AssertionError('restored draft Save As differs from the exact expected bytes')
        self.result['restored_saved_proof'] = proof
        self.quit()


class NoDiagnostics:
    def read(self):
        return None


def run_session(terminal, args, root, fixture, corpus, original_head, name, operation, home=None):
    case = root / name
    case.mkdir()
    argv, env = profile('tuink', args.binary, case, fixture)
    own_home = case / 'home'
    if home is None:
        home = own_home
        settings = home / '.config/tuink/tuink.properties'
        settings.write_text(settings.read_text().replace('ui.confirmOnClose=true', 'ui.confirmOnClose=false'))
    else:
        argv = [argument.replace(str(own_home), str(home)) for argument in argv]
        env = {key: value.replace(str(own_home), str(home)) for key, value in env.items()}
    argv[1:1] = args.native_arg
    source_link = case / 'source.txt'
    link_before = source_link.lstat()
    result = dict(name=name, outcome='failed', phases=[], argv=argv, environment=env)
    pane = terminal.launch(argv, case, env, args.cpu)
    monitor = search.ResourceMonitor(pane, args.binary, args.rss_limit_mib, args.min_available_mib,
                                     args.sample_ms / 1000)
    experiment = RecoveryExperiment(pane, monitor, NoDiagnostics(), case, args, corpus, result,
                                    home=home, original_head=original_head)
    try:
        operation(experiment)
    except Exception as failure:
        result['diagnostic'] = str(failure)
        with contextlib.suppress(Exception):
            experiment.screen = pane.screen(); experiment.snapshot('failed')
    finally:
        pane.close(); monitor.close()
        link_after = source_link.lstat()
        link_unchanged = ((link_before.st_dev, link_before.st_ino, link_before.st_mtime_ns)
                          == (link_after.st_dev, link_after.st_ino, link_after.st_mtime_ns)
                          and source_link.is_symlink() and source_link.resolve() == fixture)
        result.update(exit=pane.exit_status(), observed_exec=monitor.observed_exec,
                      observed_cpu_affinity=monitor.observed_affinity,
                      guard=monitor.reason, monitor_failure=monitor.failure,
                      final_recovery_inventory=recovery_inventory(home), process_last_sample=monitor.last,
                      source_link_unchanged=link_unchanged)
        if not monitor.observed_exec or monitor.reason or monitor.failure or not link_unchanged:
            result['outcome'] = 'failed'
        save(case / 'resource-samples.json', monitor.samples)
        save(case / 'result.json', result)
    return result, home


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--binary', type=Path, required=True)
    parser.add_argument('--output-root', type=Path, required=True)
    parser.add_argument('--fixture', type=Path, help='reuse this exact unchanged corpus in both halves of a pair')
    parser.add_argument('--size-mib', type=int, default=100)
    parser.add_argument('--scenarios', default='control,undo,discard,crash-restore')
    parser.add_argument('--undo-trigger', choices=('started', 'committed', 'immediate'), default='started')
    parser.add_argument('--native-arg', action='append', default=[])
    parser.add_argument('--cpu', type=int, default=min(os.sched_getaffinity(0)))
    parser.add_argument('--timeout', type=float, default=300)
    parser.add_argument('--hold-seconds', type=float, default=2)
    parser.add_argument('--sample-ms', type=float, default=20)
    parser.add_argument('--rss-limit-mib', type=int, default=768)
    parser.add_argument('--min-available-mib', type=int, default=2048)
    args = parser.parse_args(argv)
    names = args.scenarios.split(',')
    if not names or len(set(names)) != len(names) or any(name not in ('control', 'undo', 'discard', 'crash-restore') for name in names):
        parser.error('select unique control,undo,discard,crash-restore scenarios')
    if not 1 <= args.size_mib <= 10000 or any(not math.isfinite(value) or value <= 0 for value in
            (args.timeout, args.hold_seconds, args.sample_ms)) or args.cpu not in os.sched_getaffinity(0):
        parser.error('positive finite timings, size-mib 1..10000 and an allowed CPU required')
    if args.rss_limit_mib < 64 or args.min_available_mib < 128:
        parser.error('resource guards are too small')
    args.binary, root = args.binary.resolve(), args.output_root.resolve()
    if not os.access(args.binary, os.X_OK) or not shutil.which('tmux'):
        parser.error('native binary and tmux required')
    if args.fixture and (not args.fixture.is_file() or args.fixture.stat().st_size < 1024):
        parser.error('--fixture must be an existing nonempty text corpus')
    if available_mib() < args.min_available_mib:
        parser.error('insufficient host MemAvailable')
    root.mkdir(parents=True, exist_ok=False)
    filesystem = subprocess.check_output(['stat', '-f', '-c', '%T', str(root)], text=True).strip()
    size = args.fixture.stat().st_size if args.fixture else args.size_mib * search.MIB + 1
    if filesystem in ('tmpfs', 'ramfs') or shutil.disk_usage(root).free < 6 * size + (1 << 30):
        parser.error('use disk storage with space for snapshots and checkpoints')
    fixture = args.fixture.resolve() if args.fixture else root / 'corpus.txt'
    if not args.fixture:
        search.create_corpus(fixture, size, 100, 'ascii')
    corpus, original_stat = fingerprint(fixture), fixture.stat()
    original_head = head_fragment(fixture)
    if not original_head or len(original_head) < 4:
        parser.error('fixture needs a distinctive first line of at least four UTF-8 characters')
    expected = expected_prefixed_fingerprint(fixture)
    digest = render.sha256(args.binary)
    checkout = render.source_state(Path(__file__).resolve().parents[2])
    helpers = ('loading_recovery_benchmark.py', 'comparison_terminal.py', 'editor_comparison.py',
               'native_paste_probe.py', 'search_resource_benchmark.py', 'render_benchmark.py')
    hashes = {name: render.sha256(Path(__file__).with_name(name)) for name in helpers}
    result = dict(schema=1, kind='native-loading-recovery', outcome='failed', corpus=corpus,
                  fixture=str(fixture), binary_sha256=digest,
                  build_provenance=render.build_provenance(args.binary, digest, checkout),
                  run_checkout=checkout, harness_sha256=hashes, cases=[],
                  arguments=vars(args) | dict(binary=str(args.binary), output_root=str(root), fixture=str(fixture)),
                  terminal=dict(rows=24, columns=120),
                  notes='OS page cache is not flushed. IO counters are process logical/physical counters, '
                        'not device bandwidth; final post-exit IO is unavailable. SIGKILL is intentional only '
                        'in crash-restore, after durable checkpoint. Confirmed quit discards drafts.')
    args.rows, args.cols, args.operations = 24, 120, 'control'
    try:
        with TmuxTerminal(root / 'terminal', 24, 120) as terminal:
            for name in names:
                def operation(experiment):
                    experiment.opened()
                    if name != 'control':
                        experiment.insert()
                    if name == 'undo':
                        experiment.undo()
                    if name == 'crash-restore':
                        experiment.checkpoint(); experiment.crash()
                    else:
                        experiment.idle(); experiment.quit()
                case, home = run_session(terminal, args, root, fixture, corpus, original_head, name, operation)
                result['cases'].append(case)
                if case['outcome'] != 'ok':
                    raise RuntimeError(name + ': ' + str(case.get('diagnostic')))
                if name == 'crash-restore':
                    destination = root / 'restored-save-as.txt'
                    case, _ = run_session(terminal, args, root, fixture, corpus, original_head, 'restore',
                        lambda experiment: experiment.restore(destination, expected), home)
                    result['cases'].append(case)
                    if case['outcome'] != 'ok':
                        raise RuntimeError('restore: ' + str(case.get('diagnostic')))
                save(root / 'result.json', result)
        result['outcome'] = 'ok'
    except Exception as failure:
        result['diagnostic'] = str(failure)
    final_stat = fixture.stat()
    result['source_proof'] = dict(initial=corpus, final=fingerprint(fixture), identity_unchanged=
        (original_stat.st_dev, original_stat.st_ino, original_stat.st_size, original_stat.st_mtime_ns)
        == (final_stat.st_dev, final_stat.st_ino, final_stat.st_size, final_stat.st_mtime_ns))
    result['hashes_unchanged'] = render.sha256(args.binary) == digest and all(
        render.sha256(Path(__file__).with_name(name)) == value for name, value in hashes.items())
    if result['source_proof']['final'] != corpus or not result['source_proof']['identity_unchanged'] or not result['hashes_unchanged']:
        result.update(outcome='failed', diagnostic=result.get('diagnostic') or 'source or executable/harness changed')
    save(root / 'result.json', result)
    print(json.dumps(result, ensure_ascii=False, indent=2, default=str))
    return 0 if result['outcome'] == 'ok' else 1


if __name__ == '__main__':
    raise SystemExit(main())
