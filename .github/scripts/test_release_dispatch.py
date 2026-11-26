#!/usr/bin/env python3
"""Verify source selection against real Git repositories without GitHub access."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import release_ci


class ReleaseDispatchTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.directory = Path(temporary.name)
        self.source = self.fixture('source', '0.25.0')
        self.controller = self.fixture('controller', '0.28.0')
        self.commit = self.git(self.source, 'rev-parse', 'HEAD')
        self.git(self.source, 'tag', '-a', 'v0.25.0', '-m', 'Release fixture')
        environment = patch.dict(os.environ, {'GITHUB_REF': 'refs/tags/v0.25.0'})
        environment.start()
        self.addCleanup(environment.stop)

    def git(self, root, *arguments):
        return subprocess.check_output(['git', '-C', str(root), *arguments],
                                       text=True, stderr=subprocess.PIPE).strip()

    def fixture(self, name, version):
        root = self.directory / name
        root.mkdir()
        self.git(root, 'init', '-q')
        self.git(root, 'config', 'user.name', 'Release workflow test')
        self.git(root, 'config', 'user.email', 'release@example.invalid')
        (root / 'gradle.properties').write_text('version=' + version + '\n')
        notes = root / 'docs/releases' / (version + '.md')
        notes.parent.mkdir(parents=True)
        notes.write_text('Release fixture\n')
        self.git(root, 'add', '.')
        self.git(root, 'commit', '-qm', 'Release fixture')
        return root

    def describe(self, **kwargs):
        return release_ci.metadata(self.source, self.controller, tag='v0.25.0', **kwargs)

    def advance(self, retag=False):
        (self.source / 'new-source.txt').write_text('Changed source\n')
        self.git(self.source, 'add', '.')
        self.git(self.source, 'commit', '-qm', 'Changed source fixture')
        if retag:
            self.git(self.source, 'tag', '-fa', 'v0.25.0', '-m', 'Retargeted fixture')

    def test_manual_build_selects_source_and_controller_independently(self):
        controller = self.git(self.controller, 'rev-parse', 'HEAD')
        data = self.describe(event='workflow_dispatch', event_sha=controller)
        self.assertEqual('0.25.0', data['version'])
        self.assertEqual(self.commit, data['source_commit'])
        self.assertEqual(controller, data['controller_commit'])
        self.assertNotEqual(self.commit, controller)

    def test_push_accepts_commit_or_annotated_tag_event(self):
        for sha in [self.commit, self.git(self.source, 'rev-parse', 'v0.25.0')]:
            with self.subTest(sha=sha):
                self.assertEqual(self.commit, self.describe(event='push', event_sha=sha)['source_commit'])

    def test_push_rejects_retargeted_source_after_the_event(self):
        self.advance(retag=True)
        with self.assertRaisesRegex(ValueError, 'frozen'):
            self.describe(event='push', event_sha=self.commit)

    def test_tag_must_point_to_checked_out_source(self):
        self.advance()
        with self.assertRaisesRegex(ValueError, 'selected source commit'):
            self.describe(event='workflow_dispatch')

    def test_tag_version_must_match_source(self):
        self.git(self.source, 'tag', 'v0.26.0')
        with self.assertRaisesRegex(ValueError, 'version differ'):
            release_ci.metadata(self.source, self.controller, tag='v0.26.0')

    def test_dirty_source_cannot_be_reported_as_verified(self):
        for name in ['gradle.properties', 'untracked.txt']:
            path = self.source / name
            original = path.read_text() if path.exists() else None
            path.write_text((original or '') + '# Dirty fixture\n')
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'changes'):
                self.describe()
            if original is None:
                path.unlink()
            else:
                path.write_text(original)

    def test_missing_notes_cannot_be_released(self):
        self.git(self.source, 'rm', 'docs/releases/0.25.0.md')
        self.git(self.source, 'commit', '-qm', 'Remove notes fixture')
        self.git(self.source, 'tag', '-fa', 'v0.25.0', '-m', 'Fixture without notes')
        with self.assertRaisesRegex(ValueError, 'notes'):
            self.describe()

    def test_noncanonical_and_unrelated_push_refs_are_rejected(self):
        for tag in ['', 'main', 'v0.25', 'v00.25.0', 'v0.25.0-rc.1', 'v0.25.0\n', '../tag']:
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                release_ci.validate_tag(tag)
        with self.assertRaises(ValueError):
            release_ci.validate_tag('v0.25.0', 'push', 'refs/heads/main')
        self.assertEqual('v0.25.0', release_ci.validate_tag('v0.25.0', 'workflow_dispatch', 'refs/heads/main'))


if __name__ == '__main__':
    unittest.main()
