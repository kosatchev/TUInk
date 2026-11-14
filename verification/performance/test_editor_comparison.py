"""Measurement-protocol tests; no editors, tmux servers, SDKs or large corpora."""
from pathlib import Path
import tempfile
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import editor_comparison as benchmark
from editor_comparison import position, summarize


class ComparisonTest(unittest.TestCase):
    def test_positions_use_editor_status_instead_of_numbers_in_document(self):
        body = 'INFO request=123 status=200 representative text'
        cases = [('tuink', 'Ln 2/45, Col 1'), ('vim', 'BENCH:2/44:1'),
                 ('nano', 'line 2/45 (4%), col 1/13'),
                 ('mcedit', 'L:[  1+ 0   2/ 45] *(12 /4096b)')]
        for editor, status in cases:
            with self.subTest(editor=editor):
                self.assertEqual(position(editor, [body]), (None, None))
                self.assertEqual(position(editor, [body, status])[0], 2)

    def test_guard_is_retained_and_not_mixed_into_successful_statistics(self):
        def successful(values, rss):
            result = dict(kind='ascii', bytes=4096, editor='vim', outcome='ok')
            for metric in ('open_ms', 'open_rss_mib', 'peak_rss_mib', 'edited_rss_mib',
                           'jump_to_end_ms', 'jump_to_start_ms', 'shutdown_ms'):
                result[metric] = rss
            for metric in ('navigation', 'edit', 'undo', 'edit_undo'):
                result[metric + '_ms'] = values
            return result
        runs = [successful([1, 2, 3], 8), successful([100], 10),
                dict(kind='ascii', bytes=4096, editor='vim', outcome='resource_guard')]
        row, = summarize(runs)
        self.assertEqual(row['runs'], 3)
        self.assertEqual(row['outcomes'], {'ok': 2, 'resource_guard': 1})
        self.assertEqual(row['open_rss_mib_median'], 9)
        self.assertEqual(row['edit_undo_samples'], 4)
        self.assertEqual(row['edit_undo_p50_ms'], 2.5)
        self.assertAlmostEqual(row['edit_undo_p95_ms'], 85.45)


class OpeningReadinessTest(unittest.TestCase):
    def test_head_and_negative_tail_previews_cannot_be_reported_as_complete_documents(self):
        readiness = benchmark.OpeningReadiness('tuink', 100)
        readiness.observe(['MEMORY_BEGIN', 'Предпросмотр · начало · UTF-8'], 10)
        readiness.observe(['−2 row', '−1 MEMORY_END', 'Предпросмотр · конец · UTF-8'], 20)
        self.assertIsNone(readiness.full_ready_ms)
        readiness.observe(['MEMORY_BEGIN', 'Ln 1/1, Col 1'], 25)
        self.assertIsNone(readiness.full_ready_ms, 'A placeholder line count must not admit the whole file')
        readiness.observe(['MEMORY_END', 'Ln 101/101, Col 1'], 50)
        readiness.observe(['MEMORY_BEGIN', 'Ln 1/101, Col 1'], 60)
        self.assertEqual({'first_head_ms': 10, 'first_tail_ms': 20, 'full_ready_ms': 50,
                          'head_was_preview': True, 'tail_was_preview': True}, readiness.metrics())

    def test_a_complete_initial_frame_and_nano_position_confirmation_keep_distinct_milestones(self):
        vim = benchmark.OpeningReadiness('vim', 100)
        vim.observe(['MEMORY_BEGIN', 'BENCH:1/100:1'], 7)
        self.assertEqual(7, vim.full_ready_ms)
        self.assertFalse(vim.head_was_preview)
        nano = benchmark.OpeningReadiness('nano', 100)
        nano.observe(['MEMORY_BEGIN', '[ Read 100 lines ]'], 8)
        self.assertIsNone(nano.full_ready_ms)
        nano.observe(['MEMORY_BEGIN', 'line 1/101 (0%), col 1/12'], 9)
        self.assertEqual(8, nano.first_head_ms)
        self.assertEqual(9, nano.full_ready_ms)
        self.assertFalse(nano.head_was_preview)

    def test_summary_never_combines_different_storage_policies(self):
        def run(mode, opened):
            return dict(kind='ascii', bytes=100, editor='tuink', resource_mode=mode,
                        outcome='ok', open_ms=opened, full_ready_ms=opened,
                        navigation_ms=[], edit_ms=[], undo_ms=[], edit_undo_ms=[])
        rows = benchmark.summarize([run('memory', 2), run('time', 4)])
        self.assertEqual(2, len(rows))
        self.assertEqual({'memory': 2, 'time': 4},
                         {row['resource_mode']: row['full_ready_ms_median'] for row in rows})

    def test_auto_profile_can_also_launch_a_pre_resource_mode_baseline_binary(self):
        with tempfile.TemporaryDirectory(prefix='tuink-auto-profile-') as temporary:
            root = Path(temporary)
            fixture = root / 'fixture.txt'
            fixture.write_text('MEMORY_BEGIN\nMEMORY_END\n')
            case = root / 'case'
            case.mkdir()
            benchmark.profile('tuink', Path('/unused/old-tuink'), case, fixture)
            text = (case / 'home/.config/tuink/tuink.properties').read_text()
            self.assertNotIn('ui.resourceMode=', text,
                             'An optional AUTO preference must not trigger an old binary schema dialog')


class PreviewProtocolTest(unittest.TestCase):
    def test_the_real_case_driver_waits_for_full_admission_before_typing_and_preserves_source(self):
        class FakePane:
            def __init__(self, finish_during_first_navigation=False):
                self.start_ns = time.monotonic_ns()
                self.full = False
                self.tail = False
                self.preview_commands = 0
                self.captures_since_send = 0
                self.finish_during_first_navigation = finish_during_first_navigation
                self.current_line = 1
                self.modified = False
                self.exit = None
                self.keys = benchmark.keys('tuink')
                self.sent = []

            def screen(self):
                if not self.full:
                    self.captures_since_send += 1
                    if ((self.finish_during_first_navigation and self.preview_commands >= 2)
                            or self.preview_commands >= 7 and self.captures_since_send > 1):
                        self.full = True
                        self.current_line = 4 if self.tail else 1
                    else:
                        return (['MEMORY_END', 'Предпросмотр · конец · UTF-8'] if self.tail
                                else ['MEMORY_BEGIN', 'Предпросмотр · начало · UTF-8'])
                marker = 'MEMORY_END' if self.tail else ('Z' if self.modified else '') + 'MEMORY_BEGIN'
                return [marker, f'Ln {self.current_line}/4, Col 1']

            def send(self, data):
                self.sent.append(data)
                if data in (self.keys['home'], self.keys['end']):
                    self.tail = data == self.keys['end']
                    if self.full:
                        self.current_line = 4 if self.tail else 1
                    else:
                        self.preview_commands += 1
                        self.captures_since_send = 0
                    return
                if not self.full:
                    raise AssertionError('A read-only opening preview received document input')
                if data == self.keys['down']:
                    self.current_line += 1
                elif data == self.keys['up']:
                    self.current_line -= 1
                elif data == self.keys['edit']:
                    self.modified = True
                elif data == self.keys['undo']:
                    self.modified = False
                elif data == self.keys['quit']:
                    self.exit = dict(exited=True, exit_code=0, signal=None, end_ns=time.monotonic_ns())
                else:
                    raise AssertionError(data)

            def exit_status(self):
                return self.exit

            def kill(self, sig):
                raise AssertionError('A valid normally exiting case must not be killed')

            def close(self):
                pass

        class FakeMonitor:
            reason = failure = None
            observed_exec = True
            rss, peak, cpu, swap = 1, 2, 0, 0
            samples = []

            def __init__(self, *args):
                pass

            def close(self):
                pass

        args = SimpleNamespace(resource_mode='memory', fixture_newlines=3, cpu=0, rss_limit_mib=100,
                               min_available_mib=1, open_timeout=1, shutdown_timeout=1, edits=1)
        with tempfile.TemporaryDirectory(prefix='tuink-preview-protocol-') as temporary:
            root = Path(temporary)
            fixture = root / 'ascii-32.txt'
            fixture.write_text('MEMORY_BEGIN\nrow\nMEMORY_END\n')
            original = fixture.read_bytes()
            for finish_early in (False, True):
                with self.subTest(full_admission_during_navigation=finish_early):
                    pane = FakePane(finish_early)
                    terminal = SimpleNamespace(launch=lambda *args: pane)
                    case = root / ('case-early' if finish_early else 'case-preview')
                    with patch.object(benchmark, 'Monitor', FakeMonitor), patch.object(benchmark.time, 'sleep'):
                        result = benchmark.run_case(terminal, 'tuink', Path('/unused/tuink'), fixture, case, args)
                    self.assertEqual('ok', result['outcome'])
                    self.assertTrue(result['head_was_preview'])
                    self.assertTrue(result['tail_was_preview'])
                    self.assertLessEqual(result['first_head_ms'], result['first_tail_ms'])
                    self.assertLessEqual(result['first_tail_ms'], result['full_ready_ms'])
                    self.assertEqual(result['full_ready_ms'], result['open_ms'])
                    self.assertEqual(0 if finish_early else 6, len(result['preview_navigation_ms']))
                    self.assertEqual(1 if finish_early else 6, len(result['preview_navigation_attempts']))
                    self.assertEqual(not finish_early, result['preview_navigation_overlapped_preparation'])
                    self.assertEqual(not finish_early, (case / 'preview-navigation.txt').exists())
                    for attempt in result['preview_navigation_attempts']:
                        self.assertTrue(attempt['preparation_pending_at_send'])
                        self.assertEqual(not finish_early, attempt['completed_as_preview'])
                    self.assertTrue(result['source_stat_unchanged'])
                    self.assertTrue(result['source_link_unchanged'])
                    self.assertEqual(original, fixture.read_bytes())
                    config = case / 'home/.config/tuink/tuink.properties'
                    self.assertIn('ui.resourceMode=memory', config.read_text())


if __name__ == '__main__':
    unittest.main()
