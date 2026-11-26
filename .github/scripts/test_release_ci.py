#!/usr/bin/env python3
"""Check asset integrity, failure diagnostics and check-only behavior."""
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import release_ci


class ReleaseCiTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def assets(self):
        names = ['tuink-0.25.0.zip', 'tuink_0.25.0_amd64.deb',
                 'tuink-0.25.0-linux-x86_64.tar.gz', 'tuink-0.25.0-linux-x86_64-musl.tar.gz',
                 'tuink-0.25.0-linux-x86_64-pgo.tar.gz', 'tuink-0.25.0-linux-x86_64-musl-pgo.tar.gz']
        rows = []
        for name in names:
            data = ('Fixture ' + name).encode()
            (self.root / name).write_bytes(data)
            rows.append(hashlib.sha256(data).hexdigest() + '  ' + name)
        manifest = self.root / 'SHA256SUMS'
        manifest.write_text('\n'.join(rows) + '\n')
        return manifest

    def test_complete_set_returns_manifest_digest(self):
        manifest = self.assets()
        self.assertEqual(hashlib.sha256(manifest.read_bytes()).hexdigest(),
                         release_ci.verify_assets(self.root, '0.25.0'))

    def test_modified_asset_is_rejected(self):
        self.assets()
        (self.root / 'tuink-0.25.0.zip').write_bytes(b'Changed bytes')
        with self.assertRaisesRegex(ValueError, 'checksum mismatch'):
            release_ci.verify_assets(self.root, '0.25.0')

    def test_missing_or_extra_assets_are_rejected(self):
        self.assets()
        package = self.root / 'tuink-0.25.0.zip'
        package.unlink()
        with self.assertRaisesRegex(ValueError, 'asset set'):
            release_ci.verify_assets(self.root, '0.25.0')
        package.write_bytes(b'Placeholder')
        (self.root / 'unexpected.apk').touch()
        with self.assertRaisesRegex(ValueError, 'asset set'):
            release_ci.verify_assets(self.root, '0.25.0')

    def test_duplicate_missing_unsafe_and_wrong_version_manifest_entries(self):
        manifest = self.assets()
        original = manifest.read_text()
        rows = original.splitlines()
        for invalid in [original + rows[0] + '\n', '\n'.join(rows[:-1]) + '\n',
                        original.replace('tuink-0.25.0.zip', '../tuink-0.25.0.zip'),
                        original.replace('tuink-0.25.0.zip', 'tuink-0.26.0.zip')]:
            manifest.write_text(invalid)
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                release_ci.verify_assets(self.root, '0.25.0')

    def test_package_and_manifest_symlinks_are_rejected(self):
        manifest = self.assets()
        for path in [self.root / 'tuink-0.25.0.zip', manifest]:
            original = path.read_bytes()
            outside = self.root.parent / (self.root.name + '-outside')
            try:
                outside.write_bytes(original)
                path.unlink()
                path.symlink_to(outside)
                with self.assertRaisesRegex(ValueError, 'regular'):
                    release_ci.verify_assets(self.root, '0.25.0')
                path.unlink()
                path.write_bytes(original)
            finally:
                outside.unlink(missing_ok=True)

    def test_checks_do_not_train_or_compile_native_images(self):
        for mode in ['ci', 'release']:
            calls = []
            with patch.object(release_ci, 'run', side_effect=lambda cmd, **kw: calls.append((cmd, kw))):
                release_ci.checks(mode)
            gradle = calls[-1][0]
            self.assertIn('check', gradle)
            self.assertIn(':app:uiRegressionTest', gradle)
            self.assertFalse(any('native' in str(part).lower() for part in gradle))
            self.assertNotIn(':app:release', gradle)
            self.assertEqual(mode == 'release', 'clean' in gradle)
            self.assertEqual(mode == 'ci', ':app:distZip' in gradle)
            self.assertTrue(all(call[1]['cwd'] == release_ci.SOURCE for call in calls[4:]))

    def test_failed_command_keeps_diagnostic_log(self):
        with patch.object(release_ci, 'ROOT', self.root):
            with self.assertRaises(subprocess.CalledProcessError):
                release_ci.run([sys.executable, '-c', 'print("failure detail"); raise SystemExit(7)'],
                               cwd=self.root, name='failed-check')
        self.assertIn('failure detail', (self.root / 'build/ci-reports/failed-check.log').read_text())

    def render_summary(self, **values):
        path = self.root / 'summary.md'
        path.unlink(missing_ok=True)
        environment = dict(GITHUB_STEP_SUMMARY=str(path), GITHUB_REPOSITORY='owner/project',
                           RELEASE_TAG='v0.25.0', RELEASE_VERSION='0.25.0',
                           RELEASE_SOURCE_COMMIT='a' * 40, RELEASE_CONTROLLER_COMMIT='b' * 40,
                           GH_TOKEN='private-fixture-token', **values)
        with patch.dict(os.environ, environment, clear=True):
            release_ci.summary('build')
        result = path.read_text()
        self.assertNotIn('private-fixture-token', result)
        return result

    def test_failure_and_build_only_do_not_claim_publication(self):
        for values in [dict(SUMMARY_PUBLISH='failure'), dict(RELEASE_PUBLISH='false')]:
            text = self.render_summary(RELEASE_URL='https://github.com/owner/project/releases/tag/v0.25.0', **values)
            self.assertNotIn('[Published release]', text)
        self.assertIn('publication is disabled', self.render_summary(RELEASE_PUBLISH='false'))

    def test_only_verified_canonical_release_url_is_linked(self):
        for url in ['https://example.invalid/release', 'https://github.com/owner/project/releases/tag/untagged-id']:
            self.assertNotIn('[Published release]', self.render_summary(SUMMARY_PUBLISH='success', RELEASE_URL=url))
        self.assertIn('[Published release]', self.render_summary(SUMMARY_PUBLISH='success',
                      RELEASE_URL='https://github.com/owner/project/releases/tag/v0.25.0'))


if __name__ == '__main__':
    unittest.main()
