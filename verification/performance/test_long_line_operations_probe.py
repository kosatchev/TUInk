"""Pure long-line status/control/refusal checks; no native editor is launched."""
import contextlib
import io
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest import mock

import long_line_operations_probe as probe


class LongLineOperationsProbeTest(unittest.TestCase):
    def test_corpus_has_exact_bytes_full_line_width_and_unique_true_tails(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'corpus.txt'
            result = probe.create_corpus(path, 32769, 8192)
            value = path.read_bytes()
            rows = value.splitlines()
            self.assertEqual(32769, len(value))
            self.assertEqual(3, result['records'])
            self.assertGreater(result['newlines'], 64)
            self.assertEqual(1, value.count(probe.TAIL.encode()))
            for index, row in enumerate(rows[1:1 + result['records']]):
                self.assertEqual(8191, len(row))
                self.assertTrue(row.startswith(f'R{index:010d} '.encode()))
                self.assertTrue(row.endswith(f'OPS_LINE_TAIL_{index:010d}'.encode()))
            with self.assertRaises(FileExistsError):
                probe.create_corpus(path, 32769, 8192)

    def test_reused_fixture_has_the_same_exact_metadata_and_is_never_rewritten(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'corpus.txt'
            created = probe.create_corpus(path, 32769, 8192)
            before = path.stat()
            self.assertEqual(created, probe.inspect_corpus(path, 8192))
            after = path.stat()
            self.assertEqual((before.st_ino, before.st_size, before.st_mtime_ns),
                             (after.st_ino, after.st_size, after.st_mtime_ns))
            with self.assertRaises(ValueError):
                probe.inspect_corpus(path, 4096)

    def test_reused_fixture_rejects_changed_body_and_markers_even_at_the_same_size(self):
        for mutation in (b'R0000000000 ', b'OPS_PADDING', probe.TAIL.encode(), b'a' * 32):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as directory:
                path = Path(directory) / 'corpus.txt'
                probe.create_corpus(path, 32769, 8192)
                original = path.read_bytes()
                changed = original.replace(mutation, b'Z' + mutation[1:], 1)
                self.assertNotEqual(original, changed)
                path.write_bytes(changed)
                with self.assertRaises(ValueError):
                    probe.inspect_corpus(path, 8192)
                self.assertEqual(changed, path.read_bytes())

    def test_io_counters_require_the_measured_native_exec(self):
        binary = Path('/owned/probe-native')
        with mock.patch.object(probe.os, 'readlink', return_value='/other/executable'), \
             mock.patch.object(Path, 'read_text') as read:
            self.assertIsNone(probe.io_counters(123, binary))
            read.assert_not_called()
        with mock.patch.object(probe.os, 'readlink', return_value=str(binary)), \
             mock.patch.object(Path, 'read_text', return_value='rchar: 17\nread_bytes: 0\nwchar: 0\nwrite_bytes: 0\n'):
            self.assertEqual(dict(rchar=17, read_bytes=0, wchar=0, write_bytes=0),
                             probe.io_counters(123, binary))
        with mock.patch.object(probe.os, 'readlink', side_effect=FileNotFoundError):
            self.assertIsNone(probe.io_counters(123, binary))

    def test_io_delta_keeps_cached_reads_separate_and_does_not_invent_missing_samples(self):
        before = dict(rchar=10, read_bytes=0, wchar=20, write_bytes=4096)
        after = dict(rchar=110, read_bytes=0, wchar=60, write_bytes=8192)
        self.assertEqual(dict(rchar=100, read_bytes=0, wchar=40, write_bytes=4096),
                         probe.io_delta(before, after))
        self.assertIsNone(probe.io_delta(None, after))
        self.assertIsNone(probe.io_delta(before, None))
        self.assertIsNone(probe.io_delta(before, dict(after, rchar=0)))

    def test_operation_phase_publishes_the_actual_before_after_io_and_delta(self):
        operation = object.__new__(probe.Operations)
        operation.monitor, operation.pane = mock.Mock(), SimpleNamespace(pid=123)
        operation.args = SimpleNamespace(binary=Path('/owned/native'))
        operation.result = dict(phases=[])
        timing = operation.monitor.phase.return_value
        timing.finish.side_effect = lambda **values: dict(name='line-home', **values)
        before, after = dict(rchar=100, write_bytes=0), dict(rchar=180, write_bytes=0)
        with mock.patch.object(probe, 'io_counters', side_effect=(before, after)):
            phase = operation.phase('line-home')
            operation.add_phase(phase, acknowledgment_ms=1.5)
        row = operation.result['phases'][0]
        self.assertEqual(before, row['process_io_before'])
        self.assertEqual(after, row['process_io_after'])
        self.assertEqual(dict(rchar=80, write_bytes=0), row['process_io_delta'])
        self.assertEqual(1.5, row['acknowledgment_ms'])

    def test_log_tail_oracle_requires_a_numbered_document_row_and_accepts_signed_log_coordinates(self):
        for line in (2, -79):
            row = f' {line} aaaaa|{probe.TAIL} │'
            self.assertEqual(line, probe.body_row_with_token([row], probe.TAIL)['display_line'])
        self.assertIsNone(probe.body_row_with_token(['Find: ' + probe.TAIL], probe.TAIL))
        self.assertIsNone(probe.body_row_with_token(['2 ' + probe.TAIL + '1'], probe.TAIL))

    def test_end_oracle_requires_exact_line_total_and_utf16_column(self):
        screen = ['a' * 100, ' Ln 2/404, Col 262144/262143  RW | INS']
        self.assertTrue(probe.at_position(screen, 2, 404, 262144))
        self.assertFalse(probe.at_position(screen, 2, 404, 8192))
        self.assertFalse(probe.at_position(screen, 2, 403, 262144))
        self.assertFalse(probe.at_position(screen, 3, 404, 262144))
        self.assertFalse(probe.at_position(['Ln 2/404', 'Col 262144'], 2, 404, 262144))

    def test_ordinary_end_requires_the_rendered_canonical_tail_after_exact_status(self):
        status = ' Ln 2/404, Col 262144/262143  RW | INS'
        tail = ' 2 aaaaa|' + probe.TAIL + '│'
        self.assertTrue(probe.ordinary_end_ack([tail, status], 404, 262144))
        self.assertFalse(probe.ordinary_end_ack([' 2 … preparing …', status], 404, 262144))
        self.assertFalse(probe.ordinary_end_ack([tail, 'Ln 2/404, Col 8192'], 404, 262144))
        self.assertFalse(probe.ordinary_end_ack(['Find: ' + probe.TAIL, status], 404, 262144))

    def test_page_oracle_uses_current_body_height_when_notifications_change_the_layout(self):
        for body_height, target_line, first in ((20, 22, 21), (19, 21, 20)):
            with self.subTest(body_height=body_height):
                current = [f'{line} R{max(0, line - 2):010d} aaaa' for line in range(1, body_height + 1)]
                current += ['Ln 2/468, Col 1/262143']
                target = probe.page_down_target(current)
                self.assertEqual(((target_line, 468, 1), first), target)
                rendered = [f'{line} R{line - 2:010d} aaaa' for line in range(first, first + body_height)]
                self.assertTrue(probe.page_target_ack(rendered + [f'Ln {target_line}/468, Col 1/262143'], target))
                self.assertFalse(probe.page_target_ack(rendered + ['Ln 99/468, Col 1/262143'], target))
                self.assertFalse(probe.page_target_ack(['Find: R0000000018',
                    f'Ln {target_line}/468, Col 1/262143'], target))
        with self.assertRaises(ValueError):
            probe.page_down_target(['1 SEARCH_BEGIN', '3 R0000000001 aaaa', 'Ln 2/468, Col 1'])

    def test_mode_ack_requires_the_actual_find_controls(self):
        self.assertTrue(probe.mode_selected(['Find: a.a  [Aa] [Word] [Regex ▾]'], 'Regex'))
        self.assertFalse(probe.mode_selected([' 2 R0000000000 Regex', 'Find: [Strict ▾]'], 'Regex'))
        self.assertFalse(probe.mode_selected(['Find: [Wildcard ▾]'], 'Regex'))

    def invoke(self, root, *arguments):
        with contextlib.redirect_stderr(io.StringIO()):
            return probe.main(['--binary', str(root / 'absent-native'), '--output-root', str(root / 'output'),
                               *arguments])

    def test_invalid_sizes_timings_affinity_and_guards_are_refused_before_output(self):
        for arguments in (('--size-mib', '0'), ('--line-bytes', '0'),
                          ('--size-mib', '1', '--line-bytes', '1048576'),
                          ('--mode', 'log', '--size-mib', '99'),
                          ('--timeout', 'nan'), ('--hold-seconds', '0'),
                          ('--sample-ms', 'inf'), ('--cpu', '-1'),
                          ('--rss-limit-mib', '63'), ('--min-available-mib', '127')):
            with self.subTest(arguments=arguments), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                with self.assertRaises(SystemExit) as failure:
                    self.invoke(root, *arguments)
                self.assertEqual(2, failure.exception.code)
                self.assertFalse((root / 'output').exists())

    def test_existing_output_is_never_reused(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            output = root / 'output'; output.mkdir()
            marker = output / 'keep.txt'; marker.write_text('untouched')
            with mock.patch.object(probe.os, 'access', return_value=True), \
                 mock.patch.object(probe.shutil, 'which', return_value='/usr/bin/tmux'), \
                 mock.patch.object(probe, 'available_mib', return_value=4096):
                with self.assertRaises(FileExistsError):
                    self.invoke(root)
            self.assertEqual('untouched', marker.read_text())
            self.assertEqual(['keep.txt'], sorted(path.name for path in output.iterdir()))


if __name__ == '__main__':
    unittest.main()
