"""Pure tests: no native binary, tmux server, or large corpus is launched."""
import json
import contextlib
import io
import os
from pathlib import Path
import tempfile
import threading
from types import SimpleNamespace
import unittest
from unittest import mock

import search_resource_benchmark as search


class SearchResourceCliTest(unittest.TestCase):
    def test_all_cpus_explicitly_inherits_affinity_while_omission_still_pins(self):
        parser = search.argument_parser()
        required = ['--binary', '/missing-native', '--output-root', '/missing-output']
        first = min(os.sched_getaffinity(0))
        self.assertEqual(first, search.resolve_cpu(parser.parse_args(required)))
        self.assertEqual(first, search.resolve_cpu(parser.parse_args(required + ['--cpu', str(first)])))
        self.assertIsNone(search.resolve_cpu(parser.parse_args(required + ['--all-cpus'])))
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            parser.parse_args(required + ['--cpu', str(first), '--all-cpus'])
        diagnostic = io.StringIO()
        with contextlib.redirect_stderr(diagnostic), self.assertRaises(SystemExit):
            search.main(required + ['--all-cpus'])
        self.assertIn('executable native binary', diagnostic.getvalue(), 'None affinity must pass CPU validation')

    def test_documented_smoke_command_has_a_complete_runtime_namespace(self):
        parser = search.argument_parser()
        arguments = ['--binary', '/tmp/tuink', '--output-root', '/tmp/new-output',
                     '--size-mib', '1', '--cpu', '0', '--mode', 'ordinary', '--stage', 'ready',
                     '--operations', 'dense,typing,missing,rare,cancel,clear', '--timeout', '120']
        defaults = parser.parse_args(arguments)
        self.assertFalse(defaults.require_all_highlights)
        checked = parser.parse_args(arguments + ['--require-all-highlights'])
        self.assertTrue(checked.require_all_highlights)
        self.assertEqual('baseline', checked.policy)
        self.assertEqual(20, checked.sample_ms)
        self.assertEqual(0, checked.dense_observation_seconds)
        self.assertFalse(checked.wait_refresh_count)
        self.assertEqual([], defaults.native_arg)
        self.assertFalse(defaults.native_stderr_log)
        profiled = parser.parse_args(arguments + ['--native-arg=--profile-file',
                                                  '--native-arg=/tmp/native.profile',
                                                  '--native-arg=-XX:+PrintGC'])
        self.assertEqual(['--profile-file', '/tmp/native.profile', '-XX:+PrintGC'], profiled.native_arg)
        self.assertTrue(parser.parse_args(arguments + ['--native-stderr-log']).native_stderr_log)
        bounded = parser.parse_args(arguments + ['--dense-observation-seconds', '10'])
        self.assertEqual(10, bounded.dense_observation_seconds)
        refreshed = parser.parse_args(arguments + ['--wait-refresh-count', '--policy', 'fixed', '--operations', 'dense,refresh'])
        self.assertTrue(refreshed.wait_refresh_count)

    def test_refresh_wait_rejects_missing_refresh_or_missing_diagnostics_before_launch(self):
        for policy, operations in (('fixed', 'dense'), ('expanding', 'control'), ('baseline', 'dense,refresh')):
            with self.subTest(policy=policy, operations=operations), contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as failure:
                    search.main(['--binary', '/missing-native', '--output-root', '/missing-output',
                                 '--policy', policy, '--operations', operations, '--wait-refresh-count'])
                self.assertEqual(2, failure.exception.code)


class SearchResourceCorpusTest(unittest.TestCase):
    def test_ascii_and_unicode_corpora_have_exact_counts_and_sizes(self):
        for kind, query in (('ascii', 'a'), ('unicode', 'λ')):
            with self.subTest(kind=kind), tempfile.TemporaryDirectory() as directory:
                path = Path(directory) / 'corpus.txt'
                result = search.create_corpus(path, 12345, 100, kind)
                text = path.read_text()
                self.assertEqual(12345, path.stat().st_size)
                self.assertEqual(result['dense_count'], text.casefold().count(query))
                self.assertEqual(result['pair_count'], text.count(query + query))
                self.assertEqual(1, text.count(result['rare_query']))
                self.assertEqual(result['newlines'], text.count('\n'))
                self.assertEqual(result['searchable_utf16_units'], len(text.replace('\n', '')))
                self.assertEqual(result['rare_line'], text.splitlines().index(result['rare_query']) + 1)
                self.assertTrue(text.startswith('SEARCH_BEGIN\n'))
                self.assertTrue(text.endswith('SEARCH_RARE_EOF\nSEARCH_END\n'))

    def test_long_rows_preserve_numbered_navigation_markers_and_reject_reuse(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'long.txt'
            result = search.create_corpus(path, 32769, 8192)
            body = path.read_bytes().splitlines()[1:1 + result['records']]
            self.assertEqual(3, len(body))
            self.assertTrue(body[0].startswith(b'R0000000000 '))
            self.assertTrue(body[1].startswith(b'R0000000001 '))
            self.assertEqual({8191}, {len(row) for row in body})
            with self.assertRaises(FileExistsError):
                search.create_corpus(path, 32769, 8192)

    def test_invalid_dimensions_do_not_create_a_file(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'invalid.txt'
            for size, width, kind in ((1, 100, 'ascii'), (100, 12, 'ascii'), (100, 100, 'bad')):
                with self.assertRaises(ValueError):
                    search.create_corpus(path, size, width, kind)
            self.assertFalse(path.exists())


class SearchResourceOracleTest(unittest.TestCase):
    def test_navigation_after_count_requires_owner_visible_complete_count(self):
        field = 'Find: SEARCH_RARE_EOF  [  Aa] [  Word]'
        self.assertTrue(search.owner_count_ready([field, 'Ln 1/10 · Find 1'], 'SEARCH_RARE_EOF', 1))
        self.assertFalse(search.owner_count_ready([field, 'Searching… 10/10 lines'], 'SEARCH_RARE_EOF', 1))
        self.assertFalse(search.owner_count_ready([field, 'Найдено: 1+'], 'SEARCH_RARE_EOF', 1))
        self.assertFalse(search.owner_count_ready([field, 'Найдено: 1 · частично'], 'SEARCH_RARE_EOF', 1))
        self.assertFalse(search.owner_count_ready([field, 'Ln 1/10 · Find 0'], 'SEARCH_RARE_EOF', 1))
        self.assertFalse(search.owner_count_ready(['Find: a [  Aa]', 'Ln 1/10 · Find 1'], 'SEARCH_RARE_EOF', 1))

    def test_shutdown_admission_without_find_does_not_acknowledge_a_still_ambiguous_escape(self):
        admitted = [' 1 SEARCH_BEGIN', ' Ln 1/10485764, Col 1/12  RW | INS']
        self.assertFalse(search.shutdown_search_closed(admitted, 100_000_000))
        self.assertFalse(search.shutdown_search_closed(admitted, 599_999_999))
        self.assertTrue(search.shutdown_search_closed(admitted, 600_000_000))
        self.assertFalse(search.shutdown_search_closed(['Find: a  Enter — дальше'], 2_000_000_000))

    def test_field_ack_requires_exact_query_and_distinguishes_an_empty_field(self):
        self.assertTrue(search.field_ack(['Find: a    [ ] Aa [ ] Word'], 'a'))
        self.assertTrue(search.field_ack(['Find: λλ  [x] Aa'], 'λλ'))
        self.assertFalse(search.field_ack(['Find: aa   [ ] Aa'], 'a'))
        self.assertFalse(search.field_ack(['Find: a    [ ] Aa'], ''))
        self.assertTrue(search.field_ack(['Find:      [ ] Aa'], ''))
        self.assertTrue(search.field_ack(['Find:       '], ''))
        self.assertTrue(search.field_ack(['Find:   Enter — дальше · F5 — обновить'], ''))
        self.assertTrue(search.field_ack(['Поиск в хвосте: a  Enter — дальше · Esc — закрыть'], 'a'))
        self.assertFalse(search.field_ack(['Поиск в хвосте: a  Enter — дальше'], ''))
        self.assertTrue(search.search_open(['Поиск в хвосте:   Enter — дальше']))
        self.assertFalse(search.search_open(['Лог · слежение']))
        self.assertFalse(search.field_ack(['Searching… 100/200 lines'], ''))

    def test_coverage_uses_raw_bytes_when_available_and_labels_utf16_fallback(self):
        self.assertEqual((200, 'bytes'), search.coverage(dict(scopeBytes=200, scope=100, unit='utf16')))
        self.assertEqual((100, 'utf16'), search.coverage(dict(scopeBytes=-1, scope=100, unit='utf16')))
        self.assertIsNone(search.coverage(dict(scope=-1, unit='utf16')))
        self.assertIsNone(search.coverage(None))
        self.assertEqual('R0000000020', search.viewport_anchor(['  22 R0000000020 aaaaaa│']))
        self.assertIsNone(search.viewport_anchor(['Find: R0000000020']))

    def test_count_accepts_64_bits_and_keeps_pending_and_partial_separate(self):
        full = search.search_count(['Ln 1/10, Col 1 · Find 4294967299'])
        self.assertEqual(4294967299, full['count'])
        self.assertFalse(full['pending'])
        self.assertFalse(full['partial'])
        partial = search.search_count(['Найдено: 37+ · частично'])
        self.assertEqual(37, partial['count'])
        self.assertTrue(partial['pending'])
        self.assertTrue(partial['partial'])
        self.assertIsNone(search.search_count(['Find: 37    [ ] Aa']))
        self.assertIsNone(search.search_count(['Searching… 37/100 lines']))

    def test_bounded_observation_never_calls_partial_pending_or_cancelled_counts_full(self):
        complete = dict(count=4294967299, pending=False, partial=False)
        self.assertTrue(search.verified_full_count(4294967299, None, complete))
        self.assertFalse(search.verified_full_count(4294967299, None, complete | dict(partial=True)))
        self.assertFalse(search.verified_full_count(4294967299, None, complete | dict(pending=True)))
        self.assertFalse(search.verified_full_count(None, None, complete))
        metrics = dict(count=4294967299, complete=True, cancelled=False)
        self.assertTrue(search.verified_full_count(4294967299, metrics, None))
        self.assertFalse(search.verified_full_count(4294967299, metrics | dict(cancelled=True), complete))
        self.assertFalse(search.verified_full_count(4294967299, metrics | dict(complete=False), complete))
        self.assertFalse(search.verified_full_count(1, metrics, None))

    def test_body_ack_never_accepts_a_marker_only_in_the_search_field(self):
        self.assertFalse(search.body_contains(['Find: SEARCH_RARE_EOF'], 'SEARCH_RARE_EOF'))
        self.assertTrue(search.body_contains([' 104 SEARCH_RARE_EOF │'], 'SEARCH_RARE_EOF'))
        self.assertTrue(search.body_contains(['   -2 SEARCH_END │'], 'SEARCH_END'))
        self.assertFalse(search.body_contains([' 104 SEARCH_RARE_EOF_SUFFIX │'], 'SEARCH_RARE_EOF'))

    def test_ready_log_requires_every_line_not_only_an_early_head_and_tail(self):
        head = [' 1 SEARCH_BEGIN │']
        self.assertTrue(search.history_ready(head + ['Ln 1/10000, Col 1'], 10000))
        self.assertTrue(search.history_ready(head + ['Лог · пауза · доступно: 10000 строк'], 10000))
        self.assertFalse(search.history_ready(head + ['Лог · пауза · доступно: 2200 строк'], 10000))
        self.assertFalse(search.history_ready(['Лог · пауза · доступно: 10000 строк'], 10000))

    def test_style_oracle_only_counts_dense_document_characters(self):
        rows = ['\x1b[31mFind: aaa\x1b[0m',
                '\x1b[36m  2 R0000000000 \x1b[30;43maa\x1b[39;49ma│']
        styles = search.body_character_styles(rows, 'a')
        self.assertEqual(3, len(styles))
        self.assertEqual(styles[0], styles[1])
        self.assertNotEqual(styles[1], styles[2])
        self.assertEqual((), styles[2])
        indexed = search.apply_sgr({}, '38;5;220;48;2;1;2;3;7')
        self.assertEqual(('indexed', 220), indexed['fg'])
        self.assertEqual(('rgb', 1, 2, 3), indexed['bg'])
        self.assertNotIn('7', search.apply_sgr(indexed, '27'))
        self.assertEqual({}, search.apply_sgr(indexed, '0'))


class SearchResourceMonitorTest(unittest.TestCase):
    def monitor(self):
        monitor = object.__new__(search.ResourceMonitor)
        monitor.pane, monitor.binary = SimpleNamespace(pid=424242), '/tmp/native'
        monitor.samples, monitor.last = [], None
        monitor.observed_affinity, monitor.observed_exec = [0], False
        monitor._lock = threading.Lock()
        return monitor

    def snapshot(self, monitor, status):
        fields = ['0'] * 20
        fields[11], fields[12] = '150', '25'
        stat = '424242 (native) ' + ' '.join(fields)
        with mock.patch.object(search.os, 'readlink', return_value=monitor.binary), \
             mock.patch.object(search.os, 'sysconf', return_value=100), \
             mock.patch.object(search.Path, 'read_text', side_effect=[stat, status]), \
             mock.patch.object(search, 'process_io', return_value=None):
            return monitor.snapshot()

    def test_partial_exit_status_never_replaces_last_valid_rss_hwm_or_cpu_sample(self):
        valid = 'VmRSS:\t4096 kB\nVmHWM:\t8192 kB\nVmSwap:\t0 kB\nThreads:\t4\n'
        for partial in ('Threads:\t1\n', 'VmRSS:\t0 kB\nThreads:\t1\n',
                        'VmHWM:\t8192 kB\nThreads:\t1\n'):
            with self.subTest(partial=partial):
                monitor = self.monitor()
                before = self.snapshot(monitor, valid)
                self.assertEqual((4, 8, 1.5, .25),
                    (before['rss_mib'], before['hwm_mib'], before['user_seconds'], before['system_seconds']))
                self.assertIs(before, self.snapshot(monitor, partial))
                self.assertIs(before, monitor.last)
                self.assertEqual([before], monitor.samples)
                self.assertTrue(monitor.observed_exec)

    def test_explicit_zero_memory_values_remain_valid_samples(self):
        monitor = self.monitor()
        sample = self.snapshot(monitor, 'VmRSS:\t0 kB\nVmHWM:\t0 kB\nThreads:\t1\n')
        self.assertEqual((0, 0, 1.5, .25),
            (sample['rss_mib'], sample['hwm_mib'], sample['user_seconds'], sample['system_seconds']))
        self.assertEqual([sample], monitor.samples)
        self.assertTrue(monitor.observed_exec)


class SearchResourceIoTest(unittest.TestCase):
    def test_logical_reads_are_distinct_from_zero_storage_reads(self):
        counters = 'rchar: 1048576\nwchar: 90\nsyscr: 128\nsyscw: 2\nread_bytes: 0\nwrite_bytes: 4096\n'
        with mock.patch.object(search.Path, 'read_text', return_value=counters):
            sample = search.process_io(42)
        self.assertEqual(1048576, sample['rchar'])
        self.assertEqual(0, sample['read_bytes'])
        self.assertEqual(4096, sample['write_bytes'])

    def test_missing_denied_or_malformed_io_remains_unknown(self):
        for result in ('rchar: 1\n', 'rchar: not-a-number\n', PermissionError('denied')):
            with self.subTest(result=result):
                with mock.patch.object(search.Path, 'read_text', **(
                        {'side_effect': result} if isinstance(result, Exception) else {'return_value': result})):
                    self.assertIsNone(search.process_io(42))

    def test_reset_or_missing_phase_counters_do_not_invent_zero_delta(self):
        self.assertIsNone(search.process_io_delta(None, {'rchar': 10}))
        self.assertIsNone(search.process_io_delta({'rchar': 10}, None))
        self.assertIsNone(search.process_io_delta({'rchar': 10}, {'rchar': 9}))
        self.assertIsNone(search.process_io_delta({'rchar': 10}, {'rchar': 11, 'read_bytes': 0}))

    def test_phase_keeps_io_snapshot_boundaries_and_explicit_probe_fields(self):
        before = dict(at_ns=0, user_seconds=1, system_seconds=0, rss_mib=4, hwm_mib=5,
                      process_io=dict(rchar=1000, read_bytes=0, write_bytes=4096))
        after = dict(before, at_ns=1, user_seconds=1.1,
                     process_io=dict(rchar=2000, read_bytes=0, write_bytes=4096))
        monitor = SimpleNamespace(snapshot=mock.Mock(side_effect=[before, after]), samples=[])
        phase = search.ResourcePhase(monitor, 'navigate')
        result = phase.finish(process_io_delta={'rchar': 700})
        self.assertEqual({'rchar': 1000, 'read_bytes': 0, 'write_bytes': 0},
                         result['sampled_process_io_delta'])
        self.assertEqual({'rchar': 700}, result['process_io_delta'])
        self.assertEqual(before['process_io'], result['sampled_process_io_before'])

    def test_phase_without_io_preserves_cpu_and_reports_unknown_io(self):
        before = dict(at_ns=0, user_seconds=1, system_seconds=0, rss_mib=4, hwm_mib=5)
        after = dict(before, user_seconds=1.5)
        monitor = SimpleNamespace(snapshot=mock.Mock(side_effect=[before, after]), samples=[])
        result = search.ResourcePhase(monitor, 'unknown-io').finish()
        self.assertEqual(.5, result['user_cpu_seconds'])
        self.assertIsNone(result['sampled_process_io_delta'])


class SearchResourceDiagnosticsTest(unittest.TestCase):
    def metric(self, **changes):
        return dict(seq=1, requestId=1, query='a', policy='fixed', generation=1,
                    unit='bytes', available=1000, scope=200, scanned=200, count=100,
                    complete=True, cancelled=False) | changes

    def test_missing_metrics_are_unavailable_not_invented_coverage(self):
        with tempfile.TemporaryDirectory() as directory:
            reader = search.Diagnostics(Path(directory) / 'metrics.json')
            self.assertIsNone(reader.read())
            self.assertEqual([], reader.events)

    def test_refresh_completion_requires_current_query_generation_policy_and_uncancelled_completion(self):
        initial = self.metric(requestId=10, complete=False)
        self.assertTrue(search.refresh_count_completed(self.metric(requestId=10), initial))
        for changes in (dict(complete=False), dict(cancelled=True), dict(query='z'),
                        dict(generation=2), dict(policy='expanding'), dict(requestId=9), dict(scope=199)):
            with self.subTest(changes=changes):
                self.assertFalse(search.refresh_count_completed(self.metric(requestId=10) | changes, initial))
        self.assertFalse(search.refresh_count_completed(None, initial))
        self.assertFalse(search.refresh_count_completed(self.metric(), None))

    def test_fixed_requires_exact_f5_request_but_expanding_can_finish_a_larger_successor(self):
        fixed = self.metric(requestId=10, complete=False)
        self.assertFalse(search.refresh_count_completed(self.metric(requestId=11, scope=300), fixed))
        expanding = fixed | dict(policy='expanding', scopeBytes=300, unit='utf16')
        successor = expanding | dict(requestId=11, complete=True, scopeBytes=500)
        self.assertTrue(search.refresh_count_completed(successor, expanding))
        self.assertFalse(search.refresh_count_completed(successor | dict(scopeBytes=299), expanding))
        self.assertFalse(search.refresh_count_completed(successor | dict(scopeBytes=-1, scope=500), expanding))
        unknown = expanding | dict(scopeBytes=-1, scope=-1)
        self.assertFalse(search.refresh_count_completed(successor, unknown))

    def test_atomic_records_keep_query_generation_and_units(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'metrics.json'
            reader = search.Diagnostics(path)
            path.write_text(json.dumps(self.metric()))
            self.assertEqual(200, reader.read()['scope'])
            reader.read()
            self.assertEqual(1, len(reader.events))
            path.write_text(json.dumps(self.metric(seq=2, requestId=2, unit='utf16', scope=400)))
            self.assertEqual('utf16', reader.read()['unit'])
            self.assertEqual(2, len(reader.events))
            path.write_text(json.dumps(self.metric(seq=1)))
            with self.assertRaisesRegex(ValueError, 'backward'):
                reader.read()

    def test_malformed_or_ambiguous_records_are_refused(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'metrics.json'
            reader = search.Diagnostics(path)
            for record in (dict(seq=1), self.metric(count=True), self.metric(unit='unknown'),
                           self.metric(scope=-2), self.metric(complete=1)):
                path.write_text(json.dumps(record))
                with self.assertRaises(ValueError):
                    reader.read()


if __name__ == '__main__':
    unittest.main()
