"""Pure paste corpus/status/CLI checks; no native process or tmux is launched."""
import contextlib
import io
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

import native_paste_probe as probe


class NativePasteProbeTest(unittest.TestCase):
    def test_ascii_payload_has_exact_transport_size_sentinels_and_no_input_controls(self):
        for size in (32, 33, 63, 1024):
            with self.subTest(size=size):
                value = probe.payload(size, 'ascii')
                self.assertEqual(size, len(value))
                self.assertTrue(value.startswith(b'PASTE_BEGIN|'))
                self.assertTrue(value.endswith(b'|PASTE_END'))
                self.assertEqual(size - 22, value.count(b'a'))
                self.assertTrue(all(32 <= byte <= 126 for byte in value))

    def test_unicode_payload_preserves_surrogate_pair_and_labels_utf16_status_units(self):
        value = probe.payload(40, 'unicode')
        self.assertEqual(40, len(value))
        self.assertEqual('PASTE_BEGIN|λ😀éλ😀éxx|PASTE_END', value.decode('utf-8'))
        self.assertEqual(32, len(value.decode('utf-8').encode('utf-16-le')) // 2)
        self.assertEqual((2, 2, 36), probe.position([' Ln 2/2, Col 36/35  RW | INS']))
        for size in range(32, 48):
            value = probe.payload(size, 'unicode')
            self.assertEqual(size, len(value))
            self.assertNotIn('\n', value.decode('utf-8'))
            self.assertNotIn('\x1b', value.decode('utf-8'))

    def test_status_oracle_handles_large_and_compact_columns_and_requires_position_labels(self):
        self.assertEqual((2, 2, 1048580), probe.position([' Ln 2/2, Col 1048580/1048579 RW']))
        self.assertEqual((2, 2, 1048580), probe.position([' Ln 2/2, Col 1048580']))
        self.assertIsNone(probe.position(['EOF', 'Лог · 1048580 строк']))
        self.assertIsNone(probe.position(['Ln 2/2', 'Col 1048580']))

    def test_payload_rejects_a_size_smaller_than_its_required_sentinels(self):
        with self.assertRaises(ValueError):
            probe.payload(21, 'unicode')

    def invoke(self, root, *arguments):
        argv = ['native_paste_probe.py', '--binary', str(root / 'absent-native'),
                '--output-root', str(root / 'output'), *arguments]
        with mock.patch.object(sys, 'argv', argv), contextlib.redirect_stderr(io.StringIO()):
            return probe.main()

    def test_invalid_cli_guards_run_before_creating_any_output(self):
        for arguments in (('--paste-bytes', '31'), ('--paste-bytes', '4194305'),
                          ('--timeout', 'nan'), ('--timeout', '0'), ('--cpu', '-1'),
                          ('--kind', 'unknown')):
            with self.subTest(arguments=arguments), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                with self.assertRaises(SystemExit) as failure:
                    self.invoke(root, *arguments)
                self.assertEqual(2, failure.exception.code)
                self.assertFalse((root / 'output').exists())

    def test_absent_native_binary_is_rejected_without_creating_scratch(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with self.assertRaises(SystemExit) as failure:
                self.invoke(root, '--paste-bytes', '32')
            self.assertEqual(2, failure.exception.code)
            self.assertFalse((root / 'output').exists())

    def test_existing_output_is_never_reused_or_modified(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            output = root / 'output'
            output.mkdir()
            marker = output / 'keep.txt'
            marker.write_text('untouched')
            with mock.patch.object(probe.os, 'access', return_value=True), \
                 mock.patch.object(probe.shutil, 'which', return_value='/usr/bin/tmux'), \
                 mock.patch.object(probe, 'available_mib', return_value=1024):
                with self.assertRaises(FileExistsError):
                    self.invoke(root, '--paste-bytes', '32')
            self.assertEqual('untouched', marker.read_text())
            self.assertEqual(['keep.txt'], sorted(path.name for path in output.iterdir()))


if __name__ == '__main__':
    unittest.main()
