#!/usr/bin/env python3
"""Verify that metadata-only repackaging rejects changed application inputs."""
from pathlib import Path
import subprocess
import tempfile
import unittest
from repackage_release import metadata_changes


class RepackageBoundaryTest(unittest.TestCase):
    def test_only_metadata_changes_are_accepted(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            def git(*args):
                return subprocess.check_output(['git', *args], cwd=root, text=True).strip()
            git('init', '-q')
            git('config', 'user.name', 'Packaging fixture')
            git('config', 'user.email', 'packaging@example.invalid')
            (root / 'README.md').write_text('before')
            (root / 'App.java').write_text('class App {}')
            git('add', '.'); git('commit', '-qm', 'base')
            base = git('rev-parse', 'HEAD')
            (root / 'README.md').write_text('new documentation')
            git('commit', '-qam', 'docs')
            self.assertEqual(['README.md'], metadata_changes(root, base, git('rev-parse', 'HEAD')))
            (root / 'App.java').write_text('class App { int changed; }')
            git('commit', '-qam', 'application')
            with self.assertRaises(ValueError):
                metadata_changes(root, base, git('rev-parse', 'HEAD'))


if __name__ == '__main__':
    unittest.main()
