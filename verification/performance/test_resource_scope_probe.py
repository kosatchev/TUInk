"""Pure scope-proof tests; never create cgroups or launch native processes."""
import json
from pathlib import Path
import tempfile
import unittest

import resource_scope_probe as probe


class ResourceScopeFormatsTest(unittest.TestCase):
    def write(self, path, value):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(value))

    def test_existing_comparison_matrix_and_new_search_run_are_both_required(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.write(root / 'matrix/vim/pid.json', dict(pid=101))
            self.write(root / 'matrix/results.json', [dict(directory=str(root / 'matrix/vim'))])
            self.write(root / 'search/case/pid.json', dict(pid=202))
            self.write(root / 'search/result.json', dict(kind='native-search-resource', outcome='ok'))
            self.assertEqual({101, 202}, probe.required_editor_pids(root))
            groups = {101: '0::/scope\n', 202: '0::/scope/child\n'}
            self.assertEqual({'101': '/scope', '202': '/scope/child'},
                             probe.current_memberships(root, lambda pid: groups[pid]))
            self.assertTrue(probe.membership_proof('/scope', {101, 202}, {}, {101, 202})['valid'])

    def test_direct_search_format_is_supported_without_weakening_membership_proof(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.write(root / 'case/pid.json', dict(pid=303))
            self.write(root / 'result.json', dict(kind='native-search-resource', outcome='ok-observation'))
            self.assertEqual({303}, probe.required_editor_pids(root))
            self.assertFalse(probe.membership_proof('/scope', set(), {}, {303})['valid'])
            self.assertFalse(probe.membership_proof('/scope', {303}, {'303': '/sibling'}, {303})['valid'])
            self.assertFalse(probe.membership_proof('/scope', set(), {}, set())['valid'])

    def test_exited_or_partly_written_live_receipts_never_become_membership_evidence(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.write(root / 'search/case/pid.json', dict(pid=404))
            (root / 'search/case/pid.json').write_text('{')
            self.assertEqual({}, probe.current_memberships(root))
            self.write(root / 'search/case/pid.json', dict(pid=404))
            def exited(pid):
                raise ProcessLookupError(pid)
            self.assertEqual({}, probe.current_memberships(root, exited))
            for invalid in (0, -1, True, '404'):
                self.write(root / 'search/case/pid.json', dict(pid=invalid))
                with self.subTest(pid=invalid), self.assertRaises(ValueError):
                    probe.receipt_pid(root / 'search/case/pid.json')

    def test_successful_search_result_requires_its_actual_pid_receipt(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.write(root / 'search/result.json', dict(kind='native-search-resource', outcome='ok'))
            with self.assertRaises(FileNotFoundError):
                probe.required_editor_pids(root)


if __name__ == '__main__':
    unittest.main()
