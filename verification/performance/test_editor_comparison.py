"""Checks that published comparisons preserve failed runs and pool raw samples."""
import unittest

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


if __name__ == '__main__':
    unittest.main()
