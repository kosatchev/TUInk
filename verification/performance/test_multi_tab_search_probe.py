"""Pure tests: no editor, tmux server, worker process, or large corpus."""
import json
from pathlib import Path
import tempfile
import unittest

import multi_tab_search_probe as probe


class MultiTabProbeOraclesTest(unittest.TestCase):
    def screen(self, count=2736783111, checked=True, pending=False):
        # Control spellings/order come from multi-r5-3x1000/case/failed.txt:
        # CheckButton puts both the mark and label inside Button's brackets.
        return [' File Explorer Edit View Tab Settings Help',
                '[source.txt x] [s2.txt x] [/s3.txt x]', '/case/s3.txt', '  1 SEARCH_BEGIN │',
                '  2 R0000000000 aaaaa │',
                'Find: a     [  Aa] [  Word] [Strict ▾] ' + ('[✓ All tabs]' if checked else '[  All tabs]'),
                'Replace: [Next] [Prev] [Replace] [Replace all]',
                'Ln 1/10485764, Col 1 · Tab 3/3 · Find ' + str(count)
                + ('+' if pending else '') + (' in 3 tabs' if checked else '')]

    def metrics(self, **changes):
        return dict(seq=1, requestId=1, query='a', policy='fixed', generation=-4382,
                    unit='utf16', available=3000, scope=3000, scanned=3000, count=2736783111,
                    complete=True, cancelled=False) | changes

    def test_ready_requires_each_named_tab_exact_positive_line_count_and_head(self):
        screen = self.screen()
        self.assertTrue(probe.tab_ready(screen, 3, 3, 10485764, ['source.txt', 's2.txt', 's3.txt']))
        self.assertFalse(probe.tab_ready(screen, 2, 3, 10485764, ['source.txt', 's2.txt', 's3.txt']))
        self.assertFalse(probe.tab_ready(screen, 3, 3, 2000, ['source.txt', 's2.txt', 's3.txt']))
        self.assertFalse(probe.tab_ready(screen, 3, 3, 10485764, ['not-open.txt']))
        self.assertFalse(probe.tab_ready(screen[4:], 3, 3, 10485764, []))

    def test_native_checkbox_layout_and_literal_controls_use_the_actual_bracketed_label(self):
        unchecked = ['Find:         [  Aa] [  Word] [Strict ▾] [  All tabs]']
        checked = ['Find: a       [  Aa] [  Word] [Strict ▾] [✓ All tabs]']
        self.assertTrue(probe.all_tabs_checked(unchecked, False))
        self.assertFalse(probe.all_tabs_checked(unchecked, True))
        self.assertTrue(probe.all_tabs_checked(checked, True))
        self.assertFalse(probe.all_tabs_checked(checked, False))
        self.assertFalse(probe.all_tabs_checked(['Find: a [x] All tabs'], True))
        self.assertTrue(probe.literal_options_visible(unchecked))
        self.assertFalse(probe.literal_options_visible(['Find: a [  Aa] [  Word] [Regex ▾] [✓ All tabs]']))
        self.assertFalse(probe.literal_options_visible(['Find: a [✓ Aa] [  Word] [Strict ▾] [✓ All tabs]']))

    def test_all_tabs_count_requires_long_exact_count_visible_scope_and_completion(self):
        screen, metric = self.screen(), self.metrics()
        self.assertTrue(probe.completed_count(screen, metric, 2736783111, 3000, True, 3))
        self.assertFalse(probe.completed_count(self.screen(pending=True), metric, 2736783111, 3000, True, 3))
        self.assertFalse(probe.completed_count(screen, metric | dict(complete=False), 2736783111, 3000, True, 3))
        self.assertFalse(probe.completed_count(screen, metric | dict(cancelled=True), 2736783111, 3000, True, 3))
        self.assertFalse(probe.completed_count(screen, metric | dict(scanned=2999), 2736783111, 3000, True, 3))
        self.assertFalse(probe.completed_count(screen, metric, 912261037, 3000, True, 3))
        self.assertFalse(probe.completed_count(self.screen(checked=False), metric, 2736783111, 3000, True, 3))
        self.assertFalse(probe.completed_count(screen, metric, 2736783111, 3000, True, 2))

    def test_active_only_count_does_not_accept_all_tabs_checkbox_or_multiplied_count(self):
        expected = 912261037
        metric = self.metrics(count=expected, scope=1000, scanned=1000)
        self.assertTrue(probe.completed_count(self.screen(expected, checked=False), metric, expected, 1000, False, 3))
        self.assertFalse(probe.completed_count(self.screen(expected), metric, expected, 1000, False, 3))

    def test_cancel_receipt_is_optional_and_never_inferred_from_stale_or_completed_metrics(self):
        active = self.metrics(complete=False, scanned=100, count=50)
        self.assertEqual('unavailable', probe.classify_cancel_receipt(active, None))
        self.assertEqual('unavailable', probe.classify_cancel_receipt(active, active))
        self.assertEqual('confirmed', probe.classify_cancel_receipt(active, active | dict(cancelled=True)))
        self.assertEqual('completed', probe.classify_cancel_receipt(active, active | dict(complete=True)))
        self.assertEqual('unavailable', probe.classify_cancel_receipt(active, active | dict(
            cancelled=True, complete=True)))
        for key, value in (('requestId', 2), ('query', 'aa'), ('generation', 10)):
            self.assertEqual('unavailable', probe.classify_cancel_receipt(active, active | dict(
                cancelled=True) | {key: value}))


class MultiTabProbeMetadataTest(unittest.TestCase):
    def test_protocol_uses_document_commands_and_real_focus_checkbox_traversal(self):
        protocol = probe.input_protocol()
        self.assertEqual('0f', protocol['open'])
        self.assertEqual(1, protocol['location_focus_tabs'])
        self.assertEqual(4, protocol['all_tabs_focus_tabs'])
        self.assertNotIn('return_to_find_tabs', protocol)
        self.assertEqual(['1b', 'wait-search-closed', '06',
                          'wait-find-frame-literal-options-all-tabs-checked'], protocol['cancel_query_setup'])
        self.assertEqual('016161', protocol['cancel_query_input'])
        self.assertEqual(b'\x01aa', probe.CANCEL_QUERY_INPUT,
                         'query payload follows acknowledged close and fresh Find frames, not repeated Ctrl+F')
        self.assertEqual('20', protocol['toggle_all_tabs'])
        self.assertEqual('1b5b363b357e', protocol['next_tab'])
        self.assertEqual('11', protocol['quit'])
        arguments = probe.argument_parser().parse_args(['--binary', '/native', '--output-root', '/new'])
        self.assertEqual((3, 1000, 120, 'ordinary', 'fixed'),
                         (arguments.tabs, arguments.size_mib, arguments.cols, arguments.mode, arguments.policy))

    def test_all_tabs_diagnostics_preserve_signed_generation_and_64_bit_count(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'metrics.json'
            reader = probe.MultiTabDiagnostics(path)
            value = MultiTabProbeOraclesTest().metrics()
            path.write_text(json.dumps(value))
            self.assertEqual(-4382, reader.read()['generation'])
            self.assertEqual(2736783111, reader.last['count'])
            self.assertEqual(1, len(reader.events))
            for changes in ({'seq': 0}, {'count': -2}, {'count': True}, {'generation': -(1 << 63) - 1}):
                path.write_text(json.dumps(value | changes))
                with self.assertRaises(ValueError):
                    reader.read()


if __name__ == '__main__':
    unittest.main()
