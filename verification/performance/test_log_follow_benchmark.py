import hashlib
from pathlib import Path
import tempfile
import unittest

import log_follow_benchmark as benchmark


class LogFollowOraclesTest(unittest.TestCase):
    def test_tail_ack_requires_exact_marker_negative_gutter_and_following_status(self):
        marker = 'LOG_FOLLOW_0001'
        screen = ['   -2 ' + marker + '       │', '   -1        █',
                  'Лог · слежение · окно: 2000 строк']
        self.assertTrue(benchmark.tail_ack(screen, marker))
        self.assertFalse(benchmark.tail_ack(screen, 'LOG_FOLLOW_000'))
        self.assertFalse(benchmark.tail_ack(screen, 'LOG_FOLLOW_0002'))
        self.assertFalse(benchmark.tail_ack([row.replace('слежение', 'пауза') for row in screen], marker))
        self.assertFalse(benchmark.tail_ack([row.replace('-2', '42') for row in screen], marker))
        self.assertFalse(benchmark.tail_ack(screen + ['Ln 10/10, Col 1'], marker))
        self.assertFalse(benchmark.tail_ack([marker, screen[-1]], marker))

    def test_visible_numeric_progress_is_distinct_from_error_and_tail_bootstrap(self):
        self.assertTrue(benchmark.preparation_visible(['Лог: только чтение · Подготовка: 5,0/100,0 МиБ [Disable log]']))
        self.assertFalse(benchmark.preparation_visible(['Подготовка хвоста лога…']))
        self.assertFalse(benchmark.preparation_visible(['Подготовка редактора: Invalid input']))
        self.assertFalse(benchmark.preparation_visible(['Предпросмотр · конец']))

    def test_history_requires_a_complete_positive_model_while_log_remains_enabled(self):
        history = ['1 MEMORY_BEGIN', 'Лог: только чтение [Disable log]', 'Ln 1/1001, Col 1']
        self.assertTrue(benchmark.history_ack(history, 1000))
        self.assertFalse(benchmark.history_ack(history, 2000))
        self.assertFalse(benchmark.history_ack([row.replace('1/1001', '1/1') for row in history]))
        self.assertFalse(benchmark.history_ack([row.replace('[Disable log]', '') for row in history]))
        self.assertFalse(benchmark.history_ack(['-2000 MEMORY_BEGIN', 'Лог · пауза']))

    def test_ordinary_eof_requires_the_latest_append_and_exact_full_line_count(self):
        marker = 'LOG_FOLLOW_HISTORY'
        screen = ['1000 ' + marker, 'Ln 1001/1001, Col 1']
        self.assertTrue(benchmark.ordinary_eof(screen, marker, 1000))
        self.assertFalse(benchmark.ordinary_eof(screen, marker, 999))
        self.assertFalse(benchmark.ordinary_eof(screen, 'LOG_FOLLOW_MISSING', 1000))
        self.assertFalse(benchmark.ordinary_eof(screen + ['[Disable log]'], marker, 1000))
        self.assertFalse(benchmark.ordinary_eof([marker, 'Ln 1/1001, Col 1'], marker, 1000))


class LogFollowFilesTest(unittest.TestCase):
    def test_profile_changes_are_additive_canonical_and_do_not_duplicate_keys(self):
        with tempfile.TemporaryDirectory() as directory:
            config = Path(directory) / 'settings.properties'
            config.write_text('format=2\nui.resourceMode=time\nui.mouseMode=false\n'
                              'ui.logAutoThresholdMiB=0\nui.logRefreshIntervalMs=1000\n')
            benchmark.configure_log(config, 500)
            text = config.read_text()
            self.assertIn('format=2\n', text)
            self.assertIn('ui.resourceMode=time\n', text)
            self.assertIn('ui.mouseMode=false\n', text)
            self.assertEqual(1, text.count('ui.logAutoThresholdMiB='))
            self.assertEqual(1, text.count('ui.logRefreshIntervalMs='))
            self.assertIn('ui.logAutoThresholdMiB=100\n', text)
            self.assertIn('ui.logRefreshIntervalMs=500\n', text)
            with self.assertRaises(ValueError):
                benchmark.configure_log(config, 125)
            self.assertEqual(text, config.read_text())

    def test_writer_proves_exact_append_content_and_detects_same_size_foreign_changes(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'log.txt'
            initial = b'MEMORY_BEGIN\nMEMORY_END\n'
            path.write_bytes(initial)
            ledger = benchmark.AppendLedger(path)
            self.assertEqual(hashlib.sha256(initial).hexdigest(), ledger.initial['sha256'])
            ledger.append('LOG_FOLLOW_0001')
            ledger.append('LOG_FOLLOW_0002')
            self.assertTrue(ledger.verify()['matches'])
            self.assertEqual(initial + b'LOG_FOLLOW_0001\nLOG_FOLLOW_0002\n', path.read_bytes())
            self.assertEqual(2, len(ledger.records))
            self.assertEqual(4, ledger.newlines)
            with self.assertRaises(ValueError):
                ledger.append('LOG_FOLLOW_0001')
            with self.assertRaises(ValueError):
                ledger.append('LOG_FOLLOW_\nINJECTED')
            changed = path.read_bytes().replace(b'MEMORY_BEGIN', b'MEMORY_OTHER')
            path.write_bytes(changed)
            proof = ledger.verify()
            self.assertTrue(proof['identity_unchanged'])
            self.assertFalse(proof['matches'])

    def test_writer_refuses_unaccounted_growth_before_appending_another_marker(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'log.txt'
            path.write_bytes(b'MEMORY_END\n')
            ledger = benchmark.AppendLedger(path)
            with path.open('ab') as stream:
                stream.write(b'FOREIGN_APPEND\n')
            with self.assertRaises(RuntimeError):
                ledger.append('LOG_FOLLOW_0001')


if __name__ == '__main__':
    unittest.main()
