"""Pure recovery/provenance oracles; no editor, large corpus or profiler runs."""
import contextlib
import hashlib
import io
from pathlib import Path
import tempfile
import unittest
from unittest import mock

import loading_recovery_benchmark as probe


class LoadingRecoveryBenchmarkTest(unittest.TestCase):
    def test_inventory_includes_in_flight_bytes_and_never_follows_file_symlinks(self):
        with tempfile.TemporaryDirectory() as directory:
            home = Path(directory)
            root = home / '.config/tuink/recovery'
            blobs = root / 'entry.blobs'; blobs.mkdir(parents=True)
            (blobs / '.blob-live').write_bytes(b'partial')
            (root / 'entry.meta.properties').write_bytes(b'metadata')
            outside = home / 'unrelated'; outside.write_bytes(b'not-a-draft')
            (root / 'link').symlink_to(outside)
            inventory = probe.recovery_inventory(home)
            self.assertEqual(2, inventory['files'])
            self.assertEqual(15, inventory['bytes'])
            self.assertTrue(probe.capture_started(inventory))
            (blobs / '.blob-live').rename(blobs / 'committed.text')
            self.assertFalse(probe.capture_started(probe.recovery_inventory(home)))

    def test_empty_temporary_blob_is_not_evidence_that_capture_has_started(self):
        inventory = dict(entries=[dict(path='entry.blobs/.blob-pending', bytes=0),
                                  dict(path='entry.blobs/committed.text', bytes=100)])
        self.assertFalse(probe.capture_started(inventory))

    def test_checkpoint_requires_matching_cursor_and_generation_file(self):
        with tempfile.TemporaryDirectory() as directory:
            home = Path(directory)
            root = home / '.config/tuink/recovery'; root.mkdir(parents=True)
            generation = 'a' * 32
            meta = root / 'entry.meta.properties'
            meta.write_text(f'cursor.line=0\ncursor.col=18\ntextGeneration={generation}\n')
            self.assertIsNone(probe.committed_checkpoint(home, 18))
            (root / ('entry.' + generation + '.txt')).write_text('immutable manifest')
            self.assertIsNone(probe.committed_checkpoint(home, 17))
            self.assertEqual(generation, probe.committed_checkpoint(home, 18)['text_generation'])
            meta.write_text(f'cursor.line=1\ncursor.col=18\ntextGeneration={generation}\n')
            self.assertIsNone(probe.committed_checkpoint(home, 18))

    def test_expected_restore_proof_includes_exact_prefix_and_all_source_bytes(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'source'
            original = ('BEGIN\r\nλ😀\nEOF').encode()
            path.write_bytes(original)
            expected = probe.expected_prefixed_fingerprint(path)
            restored = probe.TOKEN.encode() + original
            self.assertEqual(dict(bytes=len(restored), sha256=hashlib.sha256(restored).hexdigest()), expected)
            self.assertEqual(original, path.read_bytes())

    def test_unavailable_io_is_not_fabricated_as_zero(self):
        self.assertIsNone(probe.io_delta(dict(rchar=100), None))
        self.assertEqual(dict(rchar=50, wchar=20), probe.io_delta(
            dict(rchar=100, wchar=10), dict(rchar=150, wchar=30)))

    def test_first_line_fragment_does_not_split_utf8_or_include_crlf(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'source'
            path.write_bytes(('λ😀' * 50 + '\r\nSECOND').encode())
            self.assertEqual('λ😀' * 20, probe.head_fragment(path))
            path.write_bytes(b'BEGIN\r\nSECOND')
            self.assertEqual('BEGIN', probe.head_fragment(path))

    def test_head_acknowledgment_requires_a_numbered_document_row_and_accepts_a_fragment(self):
        self.assertTrue(probe.body_starts(['│ 1 BEGIN_abcdefghijklmnopqrstuvwxyz │'], 'BEGIN_abcd'))
        self.assertFalse(probe.body_starts(['Find: BEGIN_abcd', 'Ln 1/100, Col 1'], 'BEGIN_abcd'))
        self.assertFalse(probe.body_starts(['│ 1 RECOVERY_CPU_PROBE_BEGIN_abcd │'], 'BEGIN_abcd'))

    def test_restore_input_waits_for_the_initial_document_to_finish_opening(self):
        prompt = 'Unsaved drafts: 1. [Restore] [Delete] [Later]'
        ready = ['│ 1 BEGIN │', 'Ln 1/100, Col 1', prompt]
        self.assertTrue(probe.restore_prompt_ready(ready, 100, 'BEGIN'))
        self.assertFalse(probe.restore_prompt_ready(ready + ['Opening document: 0 MiB'], 100, 'BEGIN'))
        self.assertFalse(probe.restore_prompt_ready([prompt, 'Opening document…'], 100, 'BEGIN'))
        self.assertFalse(probe.restore_prompt_ready(ready, 99, 'BEGIN'))

    def test_invalid_parameters_fail_before_creating_output(self):
        invalid = (('--scenarios', 'undo,undo'), ('--scenarios', 'invalid'), ('--size-mib', '0'),
                   ('--timeout', 'nan'), ('--hold-seconds', '0'), ('--sample-ms', 'inf'),
                   ('--cpu', '-1'), ('--rss-limit-mib', '63'), ('--min-available-mib', '127'))
        for arguments in invalid:
            with self.subTest(arguments=arguments), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as failure:
                    probe.main(['--binary', str(root / 'absent'), '--output-root', str(root / 'output'), *arguments])
                self.assertEqual(2, failure.exception.code)
                self.assertFalse((root / 'output').exists())

    def test_existing_output_is_not_reused_or_modified(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            output = root / 'output'; output.mkdir()
            marker = output / 'keep'; marker.write_text('unchanged')
            with mock.patch.object(probe.os, 'access', return_value=True), \
                 mock.patch.object(probe.shutil, 'which', return_value='/usr/bin/tmux'), \
                 mock.patch.object(probe, 'available_mib', return_value=4096):
                with self.assertRaises(FileExistsError):
                    probe.main(['--binary', str(root / 'absent'), '--output-root', str(output)])
            self.assertEqual('unchanged', marker.read_text())


if __name__ == '__main__':
    unittest.main()
