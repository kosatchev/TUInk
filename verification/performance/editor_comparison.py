#!/usr/bin/env python3
"""Opt-in, serial Linux comparison of TUInk, Vim, nano and mcedit.

Requires tmux and the editors on PATH. No editor sources are changed. Every
timing is acknowledged by the same tmux screen oracle, not by sleeping after
input. Raw samples and process receipts are retained for independent review.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import statistics
import subprocess
import sys
import threading
import time

from comparison_terminal import TmuxTerminal
from memory_benchmark import create_fixture
import render_benchmark as render

MIB = 1 << 20
EDITORS = ('tuink', 'tuink128', 'vim', 'vim128', 'nano', 'mcedit')


def save(path, value):
    temporary = path.with_suffix(path.suffix + '.tmp')
    temporary.write_text(json.dumps(value, indent=2, ensure_ascii=False) + '\n')
    temporary.replace(path)


def fingerprint(path):
    digest, lines = hashlib.sha256(), 0
    with path.open('rb') as stream:
        while chunk := stream.read(4 * MIB):
            digest.update(chunk)
            lines += chunk.count(b'\n')
    return {'sha256': digest.hexdigest(), 'bytes': path.stat().st_size, 'newlines': lines}


def warm(path):
    with path.open('rb') as stream:
        while stream.read(4 * MIB):
            pass


def signature(path):
    state = path.stat()
    return state.st_size, state.st_mtime_ns, state.st_ctime_ns


def available_mib():
    for line in Path('/proc/meminfo').read_text().splitlines():
        if line.startswith('MemAvailable:'):
            return int(line.split()[1]) / 1024
    raise RuntimeError('MemAvailable missing')


class Guarded(Exception):
    pass


class Monitor:
    """Independent sampling also guards while the screen oracle is blocked."""
    def __init__(self, pane, executable, rss_limit, min_available):
        self.pane, self.executable = pane, str(Path(executable).resolve())
        self.rss_limit, self.min_available = rss_limit, min_available
        self.rss = self.peak = self.cpu = self.swap = 0.0
        self.reason = None
        self.failure = None
        self.observed_exec = False
        self.samples = []
        self.stop = threading.Event()
        self.thread = threading.Thread(target=self.run, daemon=True)
        self.thread.start()

    def run(self):
        tick = os.sysconf('SC_CLK_TCK')
        sample_next = 0
        while not self.stop.wait(.005):
            try:
                if os.readlink(f'/proc/{self.pane.pid}/exe') != self.executable:
                    continue  # Exclude the pre-exec Python child and its inherited HWM.
                self.observed_exec = True
                fields = Path(f'/proc/{self.pane.pid}/stat').read_text().split(') ', 1)[1].split()
                self.cpu = (int(fields[11]) + int(fields[12])) / tick
                info = {}
                for line in Path(f'/proc/{self.pane.pid}/status').read_text().splitlines():
                    if line.startswith(('VmRSS:', 'VmHWM:', 'VmSwap:')):
                        info[line.split(':')[0]] = int(line.split()[1]) / 1024
                self.rss = info.get('VmRSS', self.rss)
                self.peak = max(self.peak, info.get('VmHWM', self.rss))
                self.swap = max(self.swap, info.get('VmSwap', 0))
                now = time.monotonic()
                if now >= sample_next:
                    free = available_mib()
                    self.samples.append([round((time.monotonic_ns() - self.pane.start_ns) / 1e6, 3),
                                         self.rss, self.peak, self.cpu, free])
                    sample_next = now + .1
                    if free < self.min_available:
                        self.reason = f'host MemAvailable {free:.1f} MiB < {self.min_available} MiB'
                if self.rss > self.rss_limit:
                    self.reason = f'editor RSS {self.rss:.1f} MiB > {self.rss_limit} MiB'
                if self.reason:
                    self.pane.kill(signal.SIGKILL)
                    return
            except (FileNotFoundError, ProcessLookupError):
                return
            except Exception as error:
                self.failure = repr(error)
                self.pane.kill(signal.SIGKILL)
                return

    def close(self):
        self.stop.set()
        self.thread.join(timeout=2)


def profile(editor, binary, directory, fixture, resource_mode='auto'):
    if resource_mode not in ('auto', 'memory', 'time'):
        raise ValueError('unknown resource mode')
    home = directory / 'home'
    env = {'PATH': os.defpath, 'HOME': str(home), 'TERM': 'tmux-256color',
           'LANG': 'C.UTF-8', 'LC_ALL': 'C.UTF-8', 'DISPLAY': '', 'WAYLAND_DISPLAY': '',
           'SHELL': '/bin/sh', 'MC_PROFILE_ROOT': str(home)}
    for variable, relative in [('XDG_CONFIG_HOME', '.config'), ('XDG_DATA_HOME', '.local/share'),
                               ('XDG_STATE_HOME', '.local/state'), ('XDG_CACHE_HOME', '.cache'),
                               ('TMPDIR', 'tmp')]:
        target = home / relative
        target.mkdir(parents=True, exist_ok=True)
        env[variable] = str(target)
    source = directory / 'source.txt'
    source.symlink_to(fixture)
    if editor.startswith('tuink'):
        config = home / '.config/tuink/tuink.properties'
        config.parent.mkdir(parents=True)
        render.create_settings_fixture(config)
        text = config.read_text()
        for key in ('wrapWords', 'mouseMode', 'highlightActiveLineNumber', 'smartHomeEnd',
                    'autoIndent', 'autoPairs', 'autoList', 'visibleWhitespace',
                    'syntaxHighlighting', 'rainbowBrackets', 'autoSelectionHighlight'):
            text = re.sub(rf'ui\.{key}=.*', f'ui.{key}=false', text)
        text = text.replace('ui.gutterDiffMode=myers', 'ui.gutterDiffMode=disabled')
        text = re.sub(r'(?m)^ui\.resourceMode=.*\n?', '', text)
        if resource_mode != 'auto':
            text += '\nui.resourceMode=' + resource_mode + '\n'
        config.write_text(text)
        args = [str(binary)] + (['-Xmx128m'] if editor == 'tuink128' else [])
        return args + [f'-Duser.home={home}', '--no-mouse', str(source)], env
    if editor.startswith('vim'):
        swap = directory / 'swap'
        swap.mkdir()
        env['BENCH_SWAP'] = str(swap)
        args = [shutil.which('vim'), '-N', '-u', 'NONE', '-i', 'NONE', '--noplugin',
                '--cmd', 'set laststatus=2 statusline=BENCH:%l/%L:%c nowrap nomodeline nospell',
                '--cmd', 'let &directory=$BENCH_SWAP']
        if editor == 'vim128':
            args += ['--cmd', 'set maxmem=131072 maxmemtot=131072']
        return args + ['--', str(source)], env
    if editor == 'nano':
        return [shutil.which('nano'), '-I', '-c', '-w', '+1,1', '--', str(source)], env
    config = home / '.config/mc/ini'
    config.parent.mkdir(parents=True)
    config.write_text('[Midnight-Commander]\n' + '\n'.join([
        'editor_syntax_highlighting=0', 'editor_option_typewriter_wrap=0',
        'editor_option_auto_para_formatting=0', 'editor_return_does_auto_indent=0',
        'editor_visible_spaces=0', 'editor_visible_tabs=0', 'editor_show_right_margin=0',
        'editor_line_state=0', 'editor_simple_statusbar=0', 'editor_tab_spacing=4',
        'editor_fake_half_tabs=0', 'editor_wordcompletion_collect_entire_file=0',
        'editor_wordcompletion_collect_all_files=0', 'editor_option_save_position=0']) + '\n')
    return [shutil.which('mcedit'), '-u', '-d', '--keymap=/etc/mc/mc.default.keymap',
            '+1', str(source)], env


def position(editor, screen):
    text = '\n'.join(screen)
    pattern = (r'Ln (\d+)/(\d+), Col' if editor.startswith('tuink') else
               r'BENCH:(\d+)/(\d+):' if editor.startswith('vim') else
               r'\bline\s+(\d+)/(\d+)\b' if editor == 'nano' else
               r'L:\[\s*\d+\+\s*\d+\s+(\d+)/\s*(\d+)\]')
    match = re.search(pattern, text)
    return tuple(map(int, match.groups())) if match else (None, None)


class OpeningReadiness:
    """Observed screen milestones; a bounded head/tail preview is never full readiness."""
    def __init__(self, editor, expected_newlines):
        self.editor, self.expected_newlines = editor, expected_newlines
        self.first_head_ms = self.first_tail_ms = self.full_ready_ms = None
        self.head_was_preview = self.tail_was_preview = False

    def observe(self, screen, elapsed_ms):
        text = '\n'.join(screen)
        line, total = position(self.editor, screen)
        sentinel = 'MEMORY_BEGIN' in text or 'MEMORY_END' in text
        full = (sentinel and line is not None and 1 <= line <= total
                and total in (self.expected_newlines, self.expected_newlines + 1))
        if self.first_head_ms is None and 'MEMORY_BEGIN' in text:
            self.first_head_ms = elapsed_ms
            self.head_was_preview = self.editor.startswith('tuink') and not full
        if self.first_tail_ms is None and 'MEMORY_END' in text:
            self.first_tail_ms = elapsed_ms
            self.tail_was_preview = self.editor.startswith('tuink') and not full
        if self.full_ready_ms is None and full:
            self.full_ready_ms = elapsed_ms

    def metrics(self):
        return {'first_head_ms': self.first_head_ms, 'first_tail_ms': self.first_tail_ms,
                'full_ready_ms': self.full_ready_ms, 'head_was_preview': self.head_was_preview,
                'tail_was_preview': self.tail_was_preview}


def keys(editor):
    if editor.startswith('vim'):
        return dict(home=b'gg0', end=b'G0', down=b'j', up=b'k', edit=b'iZ\x1b', undo=b'u', quit=b':q!\r')
    if editor == 'nano':
        return dict(home=b'\x1b\\', end=b'\x1b/', down=b'\x1b[B', up=b'\x1b[A',
                    edit=b'Z', undo=b'\x1bu', quit=b'\x18')
    if editor == 'mcedit':
        return dict(home=b'\x1b<', end=b'\x1b>', down=b'\x1bOB', up=b'\x1bOA',
                    edit=b'Z', undo=b'\x15', quit=b'\x1b[21~')
    return dict(home=b'\x1b[1;5H', end=b'\x1b[1;5F', down=b'\x1b[B', up=b'\x1b[A',
                edit=b'Z', undo=b'\x1a' if editor.startswith('tuink') else b'\x15',
                quit=b'\x11' if editor.startswith('tuink') else b'\x1b[21~')


def summarize(results):
    groups = {}
    for result in results:
        mode = result.get('resource_mode', 'auto' if result['editor'].startswith('tuink') else None)
        groups.setdefault((result['kind'], result['bytes'], result['editor'], mode), []).append(result)
    rows = []
    for (kind, size, editor, mode), runs in groups.items():
        row = {'kind': kind, 'bytes': size, 'editor': editor, 'runs': len(runs),
               'resource_mode': mode,
               'outcomes': {value: sum(run['outcome'] == value for run in runs)
                            for value in sorted({run['outcome'] for run in runs})}}
        successful = [run for run in runs if run['outcome'] == 'ok']
        for metric in ('first_head_ms', 'first_tail_ms', 'full_ready_ms', 'open_ms',
                       'open_rss_mib', 'peak_rss_mib', 'edited_rss_mib', 'initial_tail_navigation_ms',
                       'jump_to_end_ms', 'jump_to_start_ms', 'shutdown_ms'):
            values = [run[metric] for run in successful if run.get(metric) is not None]
            if values:
                row[metric + '_median'] = statistics.median(values)
                row[metric + '_max'] = max(values)
        for metric in ('navigation', 'edit', 'undo', 'edit_undo', 'preview_navigation'):
            values = [value for run in successful for value in run.get(metric + '_ms', [])]
            if values:
                row[metric + '_samples'] = len(values)
                row[metric + '_p50_ms'] = statistics.median(values)
                row[metric + '_p95_ms'] = render.percentile(values, .95)
        rows.append(row)
    return rows


def run_case(terminal, editor, binary, fixture, directory, args):
    directory.mkdir()
    argv, env = profile(editor, binary, directory, fixture, args.resource_mode)
    before = signature(fixture)
    warm(fixture)
    result = {'editor': editor, 'argv': argv, 'directory': str(directory),
              'kind': fixture.stem.rsplit('-', 1)[0], 'bytes': fixture.stat().st_size,
              'measurement_schema': 2, 'resource_mode': args.resource_mode if editor.startswith('tuink') else None,
              'cache_policy': 'full sequential pre-read; residency not guaranteed'}
    pane = terminal.launch(argv, directory, env, args.cpu)
    monitor = Monitor(pane, argv[0], args.rss_limit_mib, args.min_available_mib)
    key = keys(editor)
    screen = []
    warnings = []
    readiness = OpeningReadiness(editor, args.fixture_newlines)
    result.update(preview_navigation_ms=[], preview_navigation_attempts=[],
                  preview_navigation_overlapped_preparation=False)

    def capture():
        nonlocal screen
        if monitor.reason:
            raise Guarded(monitor.reason)
        if monitor.failure:
            raise RuntimeError('resource monitor failed: ' + monitor.failure)
        screen = pane.screen()
        ready_before = readiness.full_ready_ms
        readiness.observe(screen, (time.monotonic_ns() - pane.start_ns) / 1e6)
        if ready_before is None and readiness.full_ready_ms is not None:
            result['full_ready_cpu_seconds'] = monitor.cpu
            result['full_ready_peak_rss_mib'] = monitor.peak
        return '\n'.join(screen)

    def until(predicate, timeout=None):
        deadline = time.monotonic() + (args.open_timeout if timeout is None else timeout)
        while True:
            text = capture()
            if predicate(text):
                return
            if editor == 'mcedit' and all(token in text for token in ('Warning', 'Open it anyway?', '[ Yes ]', '[ No ]')):
                if not warnings:
                    warnings.append(text)
                    pane.send(b'y')
            if any(message in text for message in ('Open failed:', 'Error reading ', 'Cannot open file',
                                                    'E342: Out of memory', 'E484: Can\'t open file')):
                raise ValueError('editor explicitly refused: ' + text)
            if pane.exit_status() is not None:
                raise RuntimeError('editor exited before acknowledgment')
            if time.monotonic() >= deadline:
                raise TimeoutError('visible acknowledgment timed out')
            time.sleep(.001)

    def line():
        return position(editor, screen)[0]

    def acknowledged(data, predicate):
        start = time.monotonic_ns()
        pane.send(data)
        until(predicate)
        return (time.monotonic_ns() - start) / 1e6

    def snapshot(name):
        (directory / (name + '.txt')).write_text('\n'.join(screen) + '\n')

    try:
        until(lambda text: bool(text.strip()))
        result['first_paint_ms'] = (time.monotonic_ns() - pane.start_ns) / 1e6
        until(lambda text: 'MEMORY_BEGIN' in text)
        if editor == 'nano':
            pane.send(b'\x03')  # Show position only after loading, never interrupt a read.
        if not editor.startswith('tuink'):
            until(lambda text: 'MEMORY_BEGIN' in text and line() == 1)
        # Exercise the same first tail request before waiting for complete admission.
        # TUInk's bounded opening surface can answer this while its middle is still being prepared.
        result['initial_tail_navigation_ms'] = acknowledged(key['end'], lambda text: 'MEMORY_END' in text
            and ((editor.startswith('tuink') and line() is None)
                 or line() is not None and line() == position(editor, screen)[1]))
        if editor.startswith('tuink'):
            for step in range(6):  # At most three head/tail pairs, without delaying full admission.
                capture()
                if readiness.full_ready_ms is not None:
                    break
                head = step % 2 == 0
                marker, section = ('MEMORY_BEGIN', 'начало') if head else ('MEMORY_END', 'конец')
                started, cpu_before = time.monotonic_ns(), monitor.cpu
                pane.send(key['home'] if head else key['end'])
                until(lambda text: readiness.full_ready_ms is not None
                      or marker in text and 'Предпросмотр' in text and section in text and line() is None,
                      timeout=min(args.open_timeout, 5))
                elapsed = (time.monotonic_ns() - started) / 1e6
                completed_as_preview = readiness.full_ready_ms is None
                result['preview_navigation_attempts'].append(dict(
                    direction='head' if head else 'tail', elapsed_ms=elapsed,
                    started_ms=(started - pane.start_ns) / 1e6, preparation_pending_at_send=True,
                    preparation_pending_at_ack=completed_as_preview,
                    completed_as_preview=completed_as_preview, overlapped_preparation=completed_as_preview,
                    process_cpu_seconds_at_send=cpu_before, process_cpu_seconds_at_ack=monitor.cpu))
                if not completed_as_preview:
                    break
                result['preview_navigation_ms'].append(elapsed)
                result['preview_navigation_overlapped_preparation'] = True
                snapshot('preview-navigation')
        until(lambda text: readiness.full_ready_ms is not None)
        acknowledged(key['home'], lambda text: 'MEMORY_BEGIN' in text and line() == 1)
        result.update(readiness.metrics())
        result['open_ms'] = readiness.full_ready_ms  # Compatibility alias, never the first preview frame.
        snapshot('opened')
        # Verify actual navigation before measuring; a painted prefix alone is insufficient.
        acknowledged(key['down'], lambda text: line() == 2)
        acknowledged(key['up'], lambda text: line() == 1)
        time.sleep(.5)
        cpu, start = monitor.cpu, time.monotonic()
        time.sleep(1)
        result['post_open_cpu_percent'] = 100 * (monitor.cpu - cpu) / (time.monotonic() - start)
        result['open_rss_mib'] = monitor.rss
        result['load_peak_mib'] = monitor.peak
        result['jump_to_end_ms'] = acknowledged(key['end'], lambda text: 'MEMORY_END' in text and line() is not None and line() > 1 and line() == position(editor, screen)[1])
        result['reported_lines_at_end'] = position(editor, screen)
        if position(editor, screen)[1] not in (args.fixture_newlines, args.fixture_newlines + 1):
            raise RuntimeError('editor line count differs from the complete fixture')
        snapshot('end')
        result['jump_to_start_ms'] = acknowledged(key['home'], lambda text: 'MEMORY_BEGIN' in text and line() == 1)
        count = min(20, max(0, position(editor, screen)[1] - 2))
        navigation = [acknowledged(key['down'], lambda text, wanted=wanted: line() == wanted)
                      for wanted in range(2, count + 2)]
        acknowledged(key['home'], lambda text: 'MEMORY_BEGIN' in text and line() == 1)
        edits, undos, pairs = [], [], []
        for _ in range(args.edits):
            start = time.monotonic_ns()
            edits.append(acknowledged(key['edit'], lambda text: 'ZMEMORY_BEGIN' in text))
            undos.append(acknowledged(key['undo'], lambda text: 'MEMORY_BEGIN' in text and 'ZMEMORY_BEGIN' not in text))
            pairs.append((time.monotonic_ns() - start) / 1e6)
        snapshot('restored')
        time.sleep(.02)  # Let the independent RSS sampler observe the last Undo.
        result.update(navigation_ms=navigation, edit_ms=edits, undo_ms=undos, edit_undo_ms=pairs,
                      edited_rss_mib=monitor.rss, outcome='ok')
        for name, values in [('navigation', navigation), ('edit', edits), ('undo', undos), ('edit_undo', pairs),
                             ('preview_navigation', result['preview_navigation_ms'])]:
            if values:
                result[name + '_p50_ms'] = statistics.median(values)
                result[name + '_p95_ms'] = render.percentile(values, .95)
        start = time.monotonic_ns()
        pane.send(key['quit'])
        deadline = time.monotonic() + args.shutdown_timeout
        answered = False
        while pane.exit_status() is None:
            text = capture()
            if not answered and (('Save modified buffer' in text) or
                                 (editor == 'mcedit' and 'Save before close?' in text)):
                pane.send(b'n')
                answered = True
            if time.monotonic() >= deadline:
                raise TimeoutError('normal shutdown timed out')
            time.sleep(.01)
        result['shutdown_ms'] = (pane.exit_status()['end_ns'] - start) / 1e6
        if pane.exit_status().get('exit_code') != 0:
            result['outcome'] = 'abnormal_exit'
    except Guarded as error:
        result.update(outcome='resource_guard', diagnostic=str(error))
    except ValueError as error:
        result.update(outcome='refused', diagnostic=str(error))
    except TimeoutError as error:
        result.update(outcome='timeout', diagnostic=str(error))
    except RuntimeError as error:
        result.update(outcome='failed', diagnostic=str(error))
    finally:
        result.update(readiness.metrics())
        monitor.close()
        if monitor.reason:
            result.update(outcome='resource_guard', diagnostic=monitor.reason)
        elif monitor.failure or not monitor.observed_exec:
            result.update(outcome='failed', diagnostic='resource monitor: ' + str(monitor.failure or 'exec was never observed'))
        result.update(peak_rss_mib=monitor.peak, max_swap_mib=monitor.swap,
                      process_cpu_seconds=monitor.cpu, warnings=warnings)
        snapshot('final')
        if pane.exit_status() is None:
            pane.kill(signal.SIGKILL)  # Avoid emergency save of a multi-GB fixture.
        pane.close()
        result['exit'] = pane.exit_status()
        result['source_stat_unchanged'] = before == signature(fixture)
        source = directory / 'source.txt'
        result['source_link_unchanged'] = source.is_symlink() and source.resolve() == fixture
        save(directory / 'samples.json', {'columns': ['elapsed_ms', 'rss_mib', 'hwm_mib', 'cpu_s', 'host_available_mib'], 'samples': monitor.samples})
        save(directory / 'result.json', result)
    if not result['source_stat_unchanged'] or not result['source_link_unchanged']:
        raise RuntimeError('shared source changed; aborting matrix')
    return result


def calibration(terminal, directory, cpu):
    directory.mkdir()
    code = "import os,tty\ntty.setraw(0)\nn=0\nos.write(1,b'READY\\r\\n')\nwhile True:\n c=os.read(0,1)\n if c==b'q': break\n n+=1\n os.write(1,f'ACK:{n}\\r\\n'.encode())\n"
    pane = terminal.launch([sys.executable, '-c', code], directory, {'PATH': os.defpath, 'TERM': 'tmux-256color'}, cpu)
    values = []
    def wait(token):
        deadline = time.monotonic() + 5
        while token not in [line.strip() for line in pane.screen()]:
            if time.monotonic() > deadline:
                raise TimeoutError('echo calibration failed')
            time.sleep(.001)
    try:
        wait('READY')
        for number in range(1, 31):
            start = time.monotonic_ns()
            pane.send(b'x')
            wait(f'ACK:{number}')
            values.append((time.monotonic_ns() - start) / 1e6)
        pane.send(b'q')
        deadline = time.monotonic() + 5
        while pane.exit_status() is None and time.monotonic() < deadline:
            time.sleep(.01)
        if pane.exit_status() is None or pane.exit_status().get('exit_code') != 0:
            raise RuntimeError('echo calibration did not exit normally')
    finally:
        pane.close()
    return {'samples_ms': values, 'p50_ms': statistics.median(values), 'p95_ms': render.percentile(values, .95)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--tuink', type=Path, required=True)
    parser.add_argument('--output-root', type=Path, required=True)
    parser.add_argument('--resume', action='store_true', help='keep completed cases and archive/retry unfinished ones')
    parser.add_argument('--sizes', default='4096,1048576,10485760,52428800,104857600,1048576000,10485760000')
    parser.add_argument('--kinds', default='ascii')
    parser.add_argument('--editors', default=','.join(EDITORS))
    parser.add_argument('--resource-mode', choices=('auto', 'memory', 'time'), default='auto',
                        help='TUInk storage/cache policy for new opens; independent of the tuink128 heap budget')
    parser.add_argument('--repeats', type=int, default=3)
    parser.add_argument('--large-repeats', type=int, default=1)
    parser.add_argument('--edits', type=int, default=12)
    parser.add_argument('--cpu', type=int, default=min(os.sched_getaffinity(0)))
    parser.add_argument('--rss-limit-mib', type=float, default=1536)
    parser.add_argument('--min-available-mib', type=float, default=2048)
    parser.add_argument('--open-timeout', type=float, default=300)
    parser.add_argument('--shutdown-timeout', type=float, default=300)
    args = parser.parse_args()
    args.tuink = args.tuink.resolve()
    root = args.output_root.resolve()
    if args.resume:
        if not (root / 'metadata.json').is_file():
            parser.error('--resume requires an existing comparison directory')
    else:
        root.mkdir(parents=True, exist_ok=False)
    editors = args.editors.split(',')
    sizes = list(map(int, args.sizes.split(',')))
    kinds = args.kinds.split(',')
    if not all(editor in EDITORS for editor in editors) or len(editors) != len(set(editors)):
        parser.error('unknown or duplicate editor')
    if not all(kind in ('ascii', 'unicode', 'long-lines') for kind in kinds):
        parser.error('unknown fixture kind')
    if min(sizes) < 32 or min(args.repeats, args.large_repeats, args.edits) < 1:
        parser.error('sizes must be >=32 and repeats/edits positive')
    if not os.access(args.tuink, os.X_OK):
        parser.error('--tuink must be executable')
    filesystem = subprocess.check_output(['stat', '-f', '-c', '%T', str(root)], text=True).strip()
    if filesystem in ('tmpfs', 'ramfs'):
        parser.error('use disk storage, not tmpfs/ramfs, for fixtures and recovery data')
    required = sum(size for kind in kinds for size in sizes if not (root / f'{kind}-{size}.txt').exists()) + 3 * max(sizes) + 2 * (1 << 30)
    if shutil.disk_usage(root).free < required:
        parser.error(f'insufficient disk space; at least {required / (1 << 30):.1f} GiB required')
    versions = {}
    for name in ('vim', 'nano', 'mcedit', 'tmux'):
        executable = shutil.which(name)
        if not executable:
            parser.error(f'{name} is required on PATH')
        version = subprocess.run([executable, '-V' if name == 'tmux' else '--version'],
                                 capture_output=True, text=True, timeout=10)
        versions[name] = {'path': executable, 'realpath': str(Path(executable).resolve()),
                          'sha256': render.sha256(Path(executable)), 'version': version.stdout + version.stderr}
    metadata = {'measurement_schema': 2,
                'readiness_protocol': 'first visible head; immediate first CtrlEnd/tail; complete ordinary line-count status; '
                    'up to three acknowledged head/tail preview pairs only while full readiness is absent; then BOF/editing. '
                    'open_ms aliases full_ready_ms. Later jump_to_end is a revisit.',
                'started': time.strftime('%Y-%m-%dT%H:%M:%S%z'), 'arguments': vars(args) | {'tuink': str(args.tuink), 'output_root': str(root)},
                'platform': os.uname()._asdict() if hasattr(os.uname(), '_asdict') else list(os.uname()),
                'cpuinfo': Path('/proc/cpuinfo').read_text(), 'meminfo': Path('/proc/meminfo').read_text(),
                'versions': versions, 'tuink_sha256': render.sha256(args.tuink),
                'git_head': subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip(),
                'harness_sha256': {name: render.sha256(Path(__file__).with_name(name)) for name in ('editor_comparison.py', 'comparison_terminal.py', 'memory_benchmark.py', 'render_benchmark.py')}}
    receipt = args.tuink.with_name(args.tuink.name + '.build.json')
    if receipt.exists():
        metadata['tuink_build_receipt'] = json.loads(receipt.read_text())
    results, fixtures = [], []
    suffix = ''
    if args.resume:
        prior = json.loads((root / 'metadata.json').read_text())
        if prior.get('measurement_schema') != 2:
            parser.error('readiness protocol changed; use a new output directory for schema 2')
        for key in ('sizes', 'kinds', 'editors', 'repeats', 'large_repeats', 'edits', 'cpu',
                    'rss_limit_mib', 'min_available_mib', 'open_timeout', 'shutdown_timeout', 'resource_mode'):
            if prior['arguments'][key] != vars(args)[key]:
                parser.error(f'cannot resume with a changed {key}')
        if prior['tuink_sha256'] != metadata['tuink_sha256'] or prior['versions'] != metadata['versions']:
            parser.error('cannot resume with changed editor binaries/versions')
        suffix = '-resume-' + str(time.time_ns())
        results = json.loads((root / 'results.json').read_text())
        save(root / ('results-before' + suffix + '.json'), results)
        results = [result for result in results if result['outcome'] in ('ok', 'refused', 'resource_guard')
                   and not (result['outcome'] == 'resource_guard' and result.get('diagnostic', '').startswith('host'))]
        fixtures = json.loads((root / 'fixtures.json').read_text())
    save(root / ('metadata' + suffix + '.json'), metadata)
    completed = {result['directory'] for result in results}
    with TmuxTerminal(root / ('terminal' + suffix)) as terminal:
        save(root / ('calibration' + suffix + '.json'), calibration(terminal, root / ('calibration' + suffix), args.cpu))
        for kind in kinds:
            for size in sizes:
                fixture = root / f'{kind}-{size}.txt'
                print(f'fixture {kind} {size} bytes', flush=True)
                existing = next((record for record in fixtures if record['path'] == str(fixture)), None)
                if existing is None:
                    create_fixture(fixture, size, kind)
                info = fingerprint(fixture) | {'kind': kind, 'path': str(fixture)}
                args.fixture_newlines = info['newlines']
                if existing is not None:
                    if any(info[key] != existing[key] for key in ('sha256', 'bytes', 'newlines')):
                        raise RuntimeError('resume fixture differs from its original receipt')
                    info = existing
                else:
                    fixtures.append(info)
                save(root / 'fixtures.json', fixtures)
                repeats = args.repeats if size <= 100 * MIB else args.large_repeats
                for repeat in range(repeats):
                    order = editors[repeat % len(editors):] + editors[:repeat % len(editors)]
                    for editor in order:
                        if available_mib() < args.min_available_mib:
                            raise RuntimeError('host pressure before case; refusing to continue')
                        if shutil.disk_usage(root).free < 2 * size + 2 * (1 << 30):
                            raise RuntimeError('disk pressure before case; refusing to continue')
                        directory = root / f'{kind}-{size}-{repeat}-{editor}'
                        if str(directory) in completed:
                            continue
                        if directory.exists():
                            directory.rename(directory.with_name(directory.name + suffix + '-excluded'))
                        print(f'run {directory.name}', flush=True)
                        result = run_case(terminal, editor, args.tuink, fixture, directory, args)
                        results.append(result)
                        save(root / 'results.json', results)
                        save(root / 'summary.json', summarize(results))
                        print(json.dumps({key: result.get(key) for key in ('editor', 'outcome', 'open_ms', 'open_rss_mib', 'peak_rss_mib', 'edit_undo_p95_ms', 'diagnostic')}), flush=True)
                        if result['outcome'] in ('failed', 'timeout'):
                            raise RuntimeError(f'{editor}: invalid/unfinished case; inspect {directory}')
                        if result['outcome'] == 'resource_guard' and result['diagnostic'].startswith('host'):
                            raise RuntimeError('host pressure; matrix aborted')
                info['verified_after'] = fingerprint(fixture)
                if any(info[key] != info['verified_after'][key] for key in ('sha256', 'bytes', 'newlines')):
                    raise RuntimeError('fixture changed')
                save(root / 'fixtures.json', fixtures)
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
