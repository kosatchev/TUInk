"""Small exec-child receipts and stderr isolation; no tmux/native editor required."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

import comparison_terminal as terminal


class ChildStderrTest(unittest.TestCase):
    def run_child(self, root, log):
        manifest = root / 'manifest.json'
        specification = dict(argv=[sys.executable, '-c',
            'import os; os.write(1,b"STDOUT_PROOF\\n"); os.write(2,b"GC_PROOF\\n")'],
            cwd=str(root), env=dict(os.environ), cpu=None)
        if log:
            specification['stderr_log'] = True
        manifest.write_text(json.dumps(specification))
        (root / 'exec.gate').write_bytes(b'1')
        result = subprocess.run([sys.executable, '-B', str(Path(terminal.__file__).resolve()),
                                 '--child', str(manifest)], stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE, timeout=5)
        receipt = json.loads((root / 'exit.json').read_text())
        start = json.loads((root / 'pid.json').read_text())
        self.assertEqual(0, result.returncode)
        self.assertGreater(start['pid'], 0)
        self.assertGreaterEqual(receipt['end_ns'], start['start_ns'])
        return result, receipt

    def test_opt_in_keeps_stdout_and_normal_exit_receipt_while_isolating_stderr(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            result, receipt = self.run_child(root, True)
            self.assertEqual(b'STDOUT_PROOF\n', result.stdout)
            self.assertEqual(b'', result.stderr)
            self.assertEqual(b'GC_PROOF\n', (root / 'native-stderr.log').read_bytes())
            self.assertEqual(0o600, (root / 'native-stderr.log').stat().st_mode & 0o777)
            self.assertTrue(receipt['exited'])
            self.assertEqual(0, receipt['exit_code'])

    def test_default_retains_stderr_and_does_not_create_a_log(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            result, receipt = self.run_child(root, False)
            self.assertEqual(b'STDOUT_PROOF\n', result.stdout)
            self.assertEqual(b'GC_PROOF\n', result.stderr)
            self.assertFalse((root / 'native-stderr.log').exists())
            self.assertEqual(0, receipt['exit_code'])

    def test_existing_file_or_symlink_is_never_followed_or_overwritten(self):
        for symlink in (False, True):
            with self.subTest(symlink=symlink), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                target = root / 'keep.txt'; target.write_bytes(b'untouched')
                log = root / 'native-stderr.log'
                if symlink:
                    log.symlink_to(target)
                else:
                    log.write_bytes(b'untouched')
                result, receipt = self.run_child(root, True)
                self.assertEqual(b'', result.stdout)
                self.assertIn(b'comparison child exec failed:', result.stderr)
                self.assertEqual(127, receipt['exit_code'])
                self.assertEqual(b'untouched', log.read_bytes())
                self.assertEqual(b'untouched', target.read_bytes())


if __name__ == '__main__':
    unittest.main()
