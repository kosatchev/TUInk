#!/usr/bin/env python3
import unittest
from render_docs import render, replacements


class DebianDocumentationTest(unittest.TestCase):
    def test_epoch_controls_changelog_and_manual_dates(self):
        values = replacements('0.28.0', 1796142974)
        self.assertEqual(values['@VERSION@'], '0.28.0')
        self.assertEqual(values['@RELEASE_DATE@'], 'Tue, 01 Dec 2026 16:36:14 +0000')
        self.assertEqual(values['@MAN_MONTH@'], 'December 2026')

    def test_fallback_epoch_is_reproducible(self):
        self.assertEqual(replacements('1.0.0', 946684800)['@RELEASE_DATE@'], 'Sat, 01 Jan 2000 00:00:00 +0000')

    def test_template_has_version_and_date_without_current_clock(self):
        self.assertEqual('tuink 1.2.3 — January 1970', render('1.2.3', 0, 'tuink @VERSION@ — @MAN_MONTH@'))

    def test_negative_epoch_is_rejected(self):
        with self.assertRaises(ValueError):
            replacements('1.0.0', -1)


if __name__ == '__main__':
    unittest.main()
