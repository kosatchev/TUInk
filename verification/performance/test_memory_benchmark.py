"""Validate memory-probe inputs without launching an editor or native SDK."""

from pathlib import Path
import tempfile
import unittest

import memory_benchmark as benchmark


class MemoryFixtureTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(prefix="tuink-memory-fixture-test-")
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)

    def create(self, size, kind, name=None):
        path = self.root / (name or f"{kind}-{size}.txt")
        benchmark.create_fixture(path, size, kind)
        return path.read_bytes()

    def assert_readiness_and_navigation(self, data, size):
        self.assertEqual(size, len(data))
        text = data.decode("utf-8", errors="strict")
        self.assertTrue(text.startswith("MEMORY_BEGIN\n"))
        self.assertTrue(text.endswith("MEMORY_END\n"))
        self.assertEqual(1, text.count("MEMORY_BEGIN"))
        self.assertEqual(1, text.count("MEMORY_END"))
        # The probe acknowledges individual Down presses through logical line 31.
        self.assertGreaterEqual(text.count("\n") + 1, 31)
        self.assertNotIn("\r", text)
        return text

    def test_exact_sizes_and_unique_sentinels_for_supported_fixture_matrix(self):
        for kind in ("ascii", "unicode", "long-lines"):
            sizes = (4096, 4097, (1 << 20) + 17) if kind != "long-lines" else (1 << 20, (1 << 20) + 17)
            for size in sizes:
                with self.subTest(kind=kind, size=size):
                    data = self.create(size, kind)
                    self.assert_readiness_and_navigation(data, size)
                    if kind == "ascii":
                        self.assertTrue(data.isascii())

    def test_unicode_keeps_combining_supplementary_and_cjk_text_at_padding_boundaries(self):
        seed = self.create(4096, "unicode")
        row_bytes = len(seed.split(b"\n")[1]) + 1
        sentinel_bytes = len(b"MEMORY_BEGIN\nMEMORY_END\n")
        for remainder in range(6):
            size = sentinel_bytes + 100 * row_bytes + remainder
            with self.subTest(remainder=remainder):
                data = self.create(size, "unicode")
                text = self.assert_readiness_and_navigation(data, size)
                self.assertIn("e\u0301", text)
                self.assertTrue(any(ord(character) > 0xFFFF for character in text))
                self.assertTrue(any("\u4e00" <= character <= "\u9fff" for character in text))
                self.assertTrue(any("\u0400" <= character <= "\u04ff" for character in text))
                self.assertEqual(data, text.encode("utf-8"))

    def test_long_rows_remain_sixteen_kibibytes_without_wrapping_or_truncation(self):
        size = (1 << 20) + 7
        data = self.create(size, "long-lines")
        self.assert_readiness_and_navigation(data, size)
        body = data.split(b"\n")[1:-2]
        expected_rows = (size - len(b"MEMORY_BEGIN\nMEMORY_END\n")) // 16384
        long_rows = [row for row in body if row.startswith(b"x")]
        self.assertEqual(expected_rows, len(long_rows))
        self.assertGreaterEqual(len(long_rows), 31)
        for row in long_rows:
            self.assertEqual(b"x" * 16383, row)
        for row in body[len(long_rows):]:
            self.assertEqual(b"." * len(row), row)
            self.assertLess(len(row), 16384)

    def test_identical_parameters_generate_identical_files(self):
        for kind, size in (("ascii", 4096), ("unicode", 4096), ("long-lines", 1 << 20)):
            with self.subTest(kind=kind):
                first = self.create(size, kind, "first.txt")
                second = self.create(size, kind, "second.txt")
                self.assertEqual(first, second)

    def test_too_small_input_is_rejected_before_creating_a_file(self):
        minimum = len(b"MEMORY_BEGIN\nMEMORY_END\n")
        for size in (-1, 0, minimum - 1):
            with self.subTest(size=size):
                path = self.root / "rejected.txt"
                with self.assertRaises(ValueError):
                    benchmark.create_fixture(path, size, "ascii")
                self.assertFalse(path.exists())


if __name__ == "__main__":
    unittest.main()
