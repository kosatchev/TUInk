"""Real SGR match evidence remains strict around the single inverse caret cell."""

import unittest

from search_unification import PaintScreen, painted_token_cells


class SearchPaintTests(unittest.TestCase):
    def screen(self, glyphs):
        screen = PaintScreen(8, 80)
        screen.feed(b"\x1b[5;56H" + glyphs)
        self.assertFalse(screen.unknown)
        return screen

    def test_match_under_one_inverse_caret_is_observed_from_its_actual_sgr_style(self):
        screen = self.screen(b"\x1b[30;103;7mn\x1b[27meedle")
        self.assertEqual(("ansi", 0), screen.colors[4][55])
        self.assertEqual(("ansi", 11), screen.backgrounds[4][55])
        self.assertEqual([(4, 55)], painted_token_cells(screen, "needle"))

    def test_non_inverse_wrong_color_cannot_be_excused_as_a_caret(self):
        screen = self.screen(b"\x1b[30;40mn\x1b[30;103meedle")
        self.assertEqual(("ansi", 0), screen.colors[4][55])
        self.assertEqual([], painted_token_cells(screen, "needle"))

    def test_an_inverted_control_is_distinct_from_one_caret_over_a_match(self):
        screen = self.screen(b"\x1b[30;103;7mneedle\x1b[27m")
        self.assertEqual([], painted_token_cells(screen, "needle"))

    def test_scroll_and_erase_move_and_retire_the_caret_style_with_the_text(self):
        screen = self.screen(b"\x1b[30;103;7mn\x1b[27meedle")
        screen.feed(b"\x1b[S")
        self.assertEqual([(3, 55)], painted_token_cells(screen, "needle"))
        screen.feed(b"\x1b[2J")
        self.assertEqual([], painted_token_cells(screen, "needle"))
        self.assertTrue(all(not cell for row in screen.inversions for cell in row))


if __name__ == "__main__":
    unittest.main()
