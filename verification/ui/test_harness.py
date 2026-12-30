from contextlib import contextmanager
import errno
import hashlib
import io
import menus
import os
from pathlib import Path
import signal
import sys
import tempfile
import termios
import time
import unittest
import test_monochrome_theme
import test_search_paint
from unittest.mock import patch

from run import SCENARIOS, expect_field_line, parse_arguments, recovery_snapshot_present
from terminal import Session, startup_ready
from vt import Screen
from markdown_preview import (EDITING_CLASSES, editing_instance_counts, paired_captions_present,
                              rendered_preview_present, preview_selected, source_selected, single_presentation,
                              source_offers_preview)
from search_unification import PaintScreen, painted_token_cells, result_preview_selected
from reordering import _palette_order, _tab_order


class KeyboardProtocolTest(unittest.TestCase):
    def test_keyboard_negotiation_has_no_visible_effect(self):
        screen = Screen(4, 20)
        screen.feed(b"a\x1b[?u\x1b[?4m\x1b[c\x1b[>1u\x1b[<u\x1b[>4;1m\x1b[>4mb")
        self.assertIn("ab", screen.text)
        self.assertFalse(screen.unknown)


class ScenarioArgumentsTest(unittest.TestCase):
    @staticmethod
    def arguments(*values):
        return parse_arguments(Path("/checkout"), list(values))[1]

    def test_no_scenarios_selects_the_default_suite(self):
        args = self.arguments()
        self.assertEqual([], args.scenarios)
        self.assertEqual(SCENARIOS, args.scenarios or SCENARIOS)

    def test_gradle_options_without_scenarios_select_the_default_suite(self):
        args = self.arguments("--java", "/sdk/bin/java", "--classpath", "/install/lib/*",
                              "--output-root", "/reports/ui")
        self.assertEqual(SCENARIOS, args.scenarios or SCENARIOS)
        self.assertEqual("/sdk/bin/java", args.java)
        self.assertEqual("/install/lib/*", args.classpath)
        self.assertEqual(Path("/reports/ui"), args.output_root)

    def test_each_supported_scenario_can_be_selected_on_its_own(self):
        for name in SCENARIOS + ("git-network-ssh",):
            with self.subTest(scenario=name):
                self.assertEqual([name], self.arguments(name).scenarios)

    def test_explicit_subset_preserves_order_and_native_option(self):
        args = self.arguments("--binary", "/install/tuink", "focus", "reading", "git-network-ssh")
        self.assertEqual(["focus", "reading", "git-network-ssh"], args.scenarios)
        self.assertEqual(Path("/install/tuink"), args.binary)

    def test_unknown_scenarios_are_rejected_before_running_the_editor(self):
        for values in (("typo",), ("reading", "typo"), ("first-typo", "second-typo")):
            with self.subTest(arguments=values), patch("sys.stderr", new_callable=io.StringIO) as error:
                with self.assertRaises(SystemExit) as raised:
                    self.arguments(*values)
                self.assertEqual(2, raised.exception.code)
                self.assertIn("Unknown scenario:", error.getvalue())
                for name in values:
                    if name != "reading":
                        self.assertIn(name, error.getvalue())

    def test_help_does_not_require_java_or_built_jars(self):
        with patch("sys.stdout", new_callable=io.StringIO) as output:
            with self.assertRaises(SystemExit) as raised:
                self.arguments("--help")
        self.assertEqual(0, raised.exception.code)
        self.assertIn("omit to run the default suite", output.getvalue())


class StartupObservationTest(unittest.TestCase):
    @staticmethod
    def screen(*rows):
        screen = Screen(5, 120)
        for index, row in enumerate(rows):
            screen.feed((f"\x1b[{index + 1};1H" + row).encode("utf-8"))
        return screen

    def test_cli_file_waits_past_the_initial_unnamed_frame_and_loading(self):
        for header, footer in (("File | --no name--", "Ln 1/1, Col 1/0"),
                               ("File | --no name--", "Opening document: 0 MiB"),
                               ("File | /tmp/large.txt", "Opening document: 10 MiB"),
                               ("File | --n…me-- READ", "Ln 1/1, Col 1/0"),
                               ("File | --n…me-- READ", "Предпросмотр · начало · только чтение · UTF-8?"),
                               ("File | /tmp/large.txt", "Подготовка файла: 10 МиБ · Esc — отмена"),
                               ("File | ", "Ln 1/1, Col 1/0")):
            with self.subTest(header=header, footer=footer):
                self.assertFalse(startup_ready(self.screen(header, "large.txt body text", footer), "/tmp/large.txt"))
        self.assertTrue(startup_ready(self.screen("File | /tmp/large.txt", "Ln 1/100, Col 1/0"), "/tmp/large.txt"))

    def test_named_empty_new_file_and_preview_are_admitted_by_the_resource_caption(self):
        self.assertTrue(startup_ready(self.screen("File | ?/tmp/new.txt", "Ln 1/1, Col 1/0"), "/tmp/new.txt"))
        self.assertTrue(startup_ready(self.screen("File | /tmp/note.md · Preview", "Preview (live)"), "/tmp/note.md"))
        self.assertTrue(startup_ready(self.screen("File | /tmp/--no name--", "Ln 1/1, Col 1/0"), "/tmp/--no name--"))

    def test_explicit_open_failure_and_no_document_keep_their_startup_contract(self):
        self.assertTrue(startup_ready(self.screen("File | --no name--", "Open failed: invalid input"), "/tmp/bad.txt"))
        self.assertTrue(startup_ready(self.screen("File | --no name--", "Ln 1/1, Col 1/0")))
        self.assertFalse(startup_ready(self.screen("File | --no name--")))

    def test_cli_directory_requires_its_open_sidebar_instead_of_a_blank_document(self):
        self.assertFalse(startup_ready(self.screen("File | --no name--", "Ln 1/1, Col 1/0"), "/tmp/project", True))
        self.assertFalse(startup_ready(self.screen("File | --no name--", "▼ Files", "▾ another/"), "/tmp/project", True))
        self.assertTrue(startup_ready(self.screen("File | --no name--", "▼ Files", "▾ project/"), "/tmp/project", True))

    def test_cli_directory_git_badges_preserve_the_requested_root_identity(self):
        for badge in ("[?]", "[M]", "[M?]"):
            with self.subTest(badge=badge):
                self.assertTrue(startup_ready(self.screen("File | --no name--", "▼ Files",
                    "▾ " + badge + " project/"), "/tmp/project", True))
                self.assertFalse(startup_ready(self.screen("File | --no name--", "▼ Files",
                    "▾ " + badge + " another/"), "/tmp/project", True))

    def test_cli_directory_still_requires_a_complete_root_name(self):
        self.assertFalse(startup_ready(self.screen("File | --no name--", "▼ Files",
            "▾ [?] palette-scrollbars-proj█"), "/tmp/palette-scrollbars-project", True))

    def test_cli_directory_keeps_literal_brackets_in_the_root_name(self):
        self.assertTrue(startup_ready(self.screen("File | --no name--", "▼ Files",
            "▾ [?] project/"), "/tmp/[?] project", True))


class StashObservationTest(unittest.TestCase):
    def test_completion_waits_for_dialog_before_querying_stash_reference(self):
        import subprocess
        from git_stash import _apply

        case = self
        observations = []

        class ScreenState:
            text = "┌─Drop stash"

        class PendingSession:
            screen = ScreenState()
            sent = []

            def send(self, value):
                self.sent.append(value)

            def expect(self, predicate, message, timeout):
                case.assertFalse(predicate())
                self.screen.text = "Git Changes"
                case.assertTrue(predicate())

        session = PendingSession()

        def stash_removed():
            pending = "┌─Drop stash" in session.screen.text
            observations.append(pending)
            if pending:
                raise subprocess.CalledProcessError(128, ["git", "stash", "list"])
            return True

        _apply(session, stash_removed, "Drop stash")
        self.assertEqual([False], observations)
        self.assertEqual([b"\r"], session.sent)


class GitSourceReadinessTest(unittest.TestCase):
    @staticmethod
    def session(blocked=0, position=(1, 25, 1, 15)):
        from types import SimpleNamespace
        from terminal import Session

        class PendingSource:
            def __init__(self):
                self.sent = []
                self.navigation = 0
                self.position = position
                self.status = None
                self.waits = []
                self.screen = SimpleNamespace(lines=[""])
                self.paint()

            def paint(self):
                self.screen.lines[-1] = ("Git operation details" if self.position is None else
                    "Ln %d/%d, Col %d/%d" % self.position)

            def send(self, key, wait=0.18):
                self.sent.append(key)
                if key in (b"\x1b[1;5H", b"\x1b[1;5F"):
                    self.navigation += 1
                    if self.navigation > blocked:
                        self.position = ((1, 25, 1, 15) if key.endswith(b"H") else (25, 25, 1, 0))
                        self.paint()
                elif key == b"\x11" and (self.position is None or self.navigation >= blocked):
                    self.status = 0

            def poll(self):
                return self.status

            def expect_source_after_git(self):
                Session.expect_source_after_git(self)

            def expect(self, predicate, message, timeout=3):
                self.waits.append((message, timeout))
                for _ in range(6):
                    if predicate():
                        return
                raise AssertionError(message)

        return PendingSource()

    def test_disk_completion_does_not_acknowledge_blocked_source_input(self):
        from terminal import Session
        session = self.session(blocked=3)
        Session.expect_source_after_git(session)
        self.assertGreater(session.navigation, 3)
        self.assertEqual({b"\x1b[1;5H", b"\x1b[1;5F"}, set(session.sent))
        self.assertEqual("Ln 1/25, Col 1/15", session.screen.lines[-1])

    def test_source_that_never_accepts_input_is_a_failure(self):
        from terminal import Session
        session = self.session(blocked=100)
        with self.assertRaisesRegex(AssertionError, "Source accepts End"):
            Session.expect_source_after_git(session)
        self.assertNotIn(b"\x11", session.sent)

    def test_an_eof_cursor_still_requires_routed_navigation(self):
        from terminal import Session
        session = self.session(blocked=2, position=(25, 25, 1, 0))
        Session.expect_source_after_git(session)
        self.assertEqual([b"\x1b[1;5H"] * 3 + [b"\x1b[1;5F", b"\x1b[1;5H"], session.sent)
        self.assertEqual("Ln 1/25, Col 1/15", session.screen.lines[-1])

    def test_git_finish_waits_then_sends_quit_once_with_the_original_timeout(self):
        from terminal import Session
        session = self.session(blocked=3)
        Session.finish(session, after_git=True)
        self.assertEqual(1, session.sent.count(b"\x11"))
        self.assertEqual(b"\x11", session.sent[-1])
        self.assertEqual(("normal Ctrl+Q exit", 5), session.waits[-1])

    def test_git_catalog_and_regular_exits_do_not_probe_a_source(self):
        from terminal import Session
        for session, after_git in ((self.session(position=None), True), (self.session(), False)):
            with self.subTest(after_git=after_git):
                Session.finish(session, after_git=after_git)
                self.assertEqual([b"\x11"], session.sent)

    def test_an_empty_source_cannot_supply_a_navigation_acknowledgement(self):
        from terminal import Session
        session = self.session(position=(1, 1, 1, 0))
        with self.assertRaisesRegex(AssertionError, "nonempty Source"):
            Session.expect_source_after_git(session)
        self.assertEqual([], session.sent)


class ReorderingObservationTest(unittest.TestCase):
    @staticmethod
    def session(*lines):
        from types import SimpleNamespace
        return SimpleNamespace(screen=SimpleNamespace(lines=lines))

    def test_palette_order_uses_real_headers_for_files_and_notes(self):
        files = self.session("File", "▼ Files  ⋮", "    Search.txt", "▼ File Search  ⋮")
        notes = self.session("File", "▼ Note Search  ⋮", "    Files note", "▼ Notes  ⋮")
        self.assertEqual(("Files", "File Search"), _palette_order(files))
        self.assertEqual(("Note Search", "Notes"), _palette_order(notes, "Notes"))
        self.assertIsNone(_palette_order(notes))

    def test_collapsed_search_status_keeps_order_but_document_labels_are_not_headers(self):
        session = self.session("File", "▶ File Search · stopped  ⋮", "body Files and Search", "▼ Files  ⋮")
        self.assertEqual(("File Search", "Files"), _palette_order(session))
        self.assertIsNone(_palette_order(self.session("File", "    ▼ Files", "    ▼ File Search")))

    def test_tab_order_requires_both_names_in_the_actual_strip(self):
        session = self.session("File | bravo.txt", "[bravo.txt] [alpha.txt]", "alpha.txt bravo.txt")
        self.assertEqual(("bravo.txt", "alpha.txt"), _tab_order(session))
        self.assertIsNone(_tab_order(self.session("File", "[alpha.txt]", "bravo.txt")))


class SearchResultPaintObservationTest(unittest.TestCase):
    def test_document_match_color_survives_fragmented_sgr_and_caret_emphasis(self):
        screen = PaintScreen(6, 100)
        payload = b"\x1b[3;61H\x1b[30;103mnee\x1b[1;4mdle\x1b[0m after"
        for byte in payload:
            screen.feed(bytes([byte]))
        self.assertEqual([(2, 60)], painted_token_cells(screen, "needle"))
        self.assertFalse(screen.unknown)

    def test_sidebar_query_snippet_or_plain_document_text_cannot_acknowledge_a_hit(self):
        screen = PaintScreen(6, 100)
        screen.feed(b"\x1b[3;4H\x1b[30;103mneedle\x1b[4;61H\x1b[0mneedle")
        self.assertEqual([], painted_token_cells(screen, "needle"))
        self.assertEqual([(2, 3)], painted_token_cells(screen, "needle", min_column=0))

    def test_current_frame_overwrite_clear_and_scroll_retire_old_color_evidence(self):
        screen = PaintScreen(7, 100)
        screen.feed(b"\x1b[3;61H\x1b[30;103mneedle")
        self.assertTrue(painted_token_cells(screen, "needle"))
        screen.feed(b"\x1b[3;61H\x1b[0mneedle")
        self.assertEqual([], painted_token_cells(screen, "needle"))
        screen.feed(b"\x1b[4;61H\x1b[48;5;11mneedle\x1b[3;6r\x1b[1S")
        self.assertEqual([(2, 60)], painted_token_cells(screen, "needle"))
        screen.feed(b"\x1b[2J")
        self.assertEqual([], painted_token_cells(screen, "needle"))

    def test_reversed_colors_use_effective_background_and_resets_are_honored(self):
        screen = PaintScreen(6, 100)
        screen.feed(b"\x1b[3;61H\x1b[93;40;7mneedle\x1b[4;61H\x1b[27mneedle")
        self.assertEqual([(2, 60)], painted_token_cells(screen, "needle"))
        screen.feed(b"\x1b[3;61H\x1b[mneedle")
        self.assertEqual([], painted_token_cells(screen, "needle"))

    def test_partial_or_separated_colored_text_is_not_a_selected_literal_match(self):
        screen = PaintScreen(6, 100)
        screen.feed(b"\x1b[3;61H\x1b[103mnee\x1b[49mdle\x1b[4;61H\x1b[103mnee\x1b[4;70Hdle")
        self.assertEqual([], painted_token_cells(screen, "needle"))

    def test_geometry_oracle_terminal_queries_do_not_become_color_parameters(self):
        screen = PaintScreen(6, 100)
        screen.feed(b"\x1b[>0c\x1b[3;61H\x1b[103mneedle")
        self.assertEqual([(2, 60)], painted_token_cells(screen, "needle"))
        self.assertFalse(screen.unknown)

    def test_preview_acknowledgement_accepts_real_snapshot_and_live_footers_only(self):
        for mode in ("live", "snapshot"):
            self.assertTrue(result_preview_selected("File\nbody\nPreview (" + mode + ") · Ctrl+P: source"))
        self.assertFalse(result_preview_selected("File\nPreview (snapshot) · Ctrl+P: source\nLn 6/9, Col 14/19"))


class ScreenTest(unittest.TestCase):
    def test_fragmented_utf8_and_cursor_sequence(self):
        screen = Screen(3, 10)
        data = "\x1b[2;3H中e\u0301!".encode("utf-8")
        for byte in data:
            screen.feed(bytes([byte]))
        self.assertEqual([" ", " ", "中", "", "e\u0301", "!", " ", " ", " ", " "], screen.cells[1])
        self.assertEqual((1, 6), (screen.row, screen.col))
        self.assertFalse(screen.unknown)

    def test_scroll_hints_are_limited_to_region(self):
        screen = Screen(5, 4)
        screen.feed(b"\x1b[1;1H1111\x1b[2;1H2222\x1b[3;1H3333\x1b[4;1H4444\x1b[5;1H5555")
        screen.feed(b"\x1b[2;4r\x1b[1S")
        self.assertEqual(["1111", "3333", "4444", "    ", "5555"], screen.lines)
        screen.feed(b"\x1b[2T")
        self.assertEqual(["1111", "    ", "    ", "3333", "5555"], screen.lines)

    def test_wide_overwrite_and_no_autowrap(self):
        screen = Screen(2, 5)
        screen.feed("中ab".encode("utf-8"))
        screen.feed(b"\x1b[1;2HX\x1b[?7l\x1b[1;5Hyz")
        self.assertEqual(" Xabz", screen.lines[0])
        self.assertEqual("     ", screen.lines[1])

    def test_clear_resize_and_osc(self):
        screen = Screen(2, 5)
        screen.feed(b"hello\x1b[1;3H\x1b[K\x1b]0;title")
        screen.feed(b"\x1b\\\x1b[2;1Hok")
        self.assertEqual(["he   ", "ok   "], screen.lines)
        screen.resize(1, 3)
        self.assertEqual(["   "], screen.lines)
        self.assertEqual((0, 0, 0, 0), (screen.row, screen.col, screen.top, screen.bottom))
        self.assertFalse(screen.unknown)

    def test_cursor_visibility_handles_fragmented_modes_and_survives_resize(self):
        screen = Screen()
        self.assertTrue(screen.cursor_visible)
        screen.feed(b"\x1b[?25")
        self.assertTrue(screen.cursor_visible)
        screen.feed(b"l")
        self.assertFalse(screen.cursor_visible)
        screen.resize(10, 40)
        self.assertFalse(screen.cursor_visible)
        screen.feed(b"\x1b[?7;25h")
        self.assertTrue(screen.cursor_visible)
        self.assertTrue(screen.autowrap)
        screen.feed(b"\x1b[?25;7l")
        self.assertFalse(screen.cursor_visible)
        self.assertFalse(screen.autowrap)
        self.assertFalse(screen.unknown)

    def test_unknown_sequences_are_reported(self):
        screen = Screen()
        screen.feed(b"\x1b[42z\x1b[?9999h")
        self.assertEqual({("42", "", "z"), ("?9999", "", "h")}, screen.unknown)


class MarkdownPreviewObservationTest(unittest.TestCase):
    def test_source_shortcut_follows_the_tab_count_in_full_and_compact_footers(self):
        for prompt in ('Ctrl+P: Preview', 'Ctrl+P'):
            self.assertTrue(source_offers_preview(f' Ln 4/4, Col 1/0  Tab 1/1  {prompt}    RW', '1/1'))
        for footer in ('Tab 1/2  Ctrl+P', 'Tab 1/1  Ctrl+PgUp', 'Tab 1/1  Ctrl+P: Source', 'Ctrl+P'):
            self.assertFalse(source_offers_preview(footer, '1/1'))

    def test_submenu_with_only_disabled_items_opens_without_moving_the_caret(self):
        class Menu:
            screen = Screen(6, 48)

            def send(self, key):
                case.assertEqual(b"\x1b[C", key)
                self.screen.feed("\x1b[4;1H│ Preview   Ctrl+P │".encode())

            def expect(self, condition, message):
                case.assertTrue(condition(), message)

        case = self
        session = Menu()
        session.screen.feed(" File  View\r\n┌──────────────┐\r\n│› Markdown  ▶ │".encode())
        self.assertEqual((3, 2, False), menus.open_path(session, None, "Markdown", "Preview"))

    def test_preview_identity_comes_from_the_status_row_not_document_text(self):
        footer = ' Preview (live) | Ctrl+P: source | Row 1/10 Col 1'
        self.assertTrue(preview_selected('File\nbody\n' + footer))
        self.assertFalse(preview_selected('File\n' + footer + '\n Ln 1/10, Col 1'))
        self.assertFalse(preview_selected('File\nbody\n' + footer + ' | updating…'))
        self.assertTrue(source_selected('File\nMarkdown preview\n Ln 1/10, Col 1'))

    def test_compact_status_identifies_the_surface_without_matching_source_hints(self):
        for mode in ('live', 'snapshot'):
            footer = f' 1:1  Tab 2/2  Ctrl+P   MD:{mode}'
            self.assertTrue(preview_selected('File\nbody\n' + footer, mode))
            self.assertFalse(source_selected('File\nbody\n' + footer))
            self.assertFalse(preview_selected('File\n' + footer + '\n Ln 1/10, Col 1', mode))
        for footer in (' Ln 1/10, Col 1  Tab 1/2  Ctrl+P: Preview',
                       ' 1:1  Tab 1/2  Ctrl+P  RW | INS'):
            self.assertTrue(source_selected('File\nMD:live\n' + footer))
            self.assertFalse(preview_selected('File\nMD:live\n' + footer))

    def test_physical_pair_requires_one_source_then_one_preview_in_the_tab_strip(self):
        self.assertTrue(paired_captions_present('File\n[preview.md · Source] [preview.md · Preview]\nMarkdown preview'))
        for frame in ('File\n[preview.md · Preview] [preview.md · Source]',
                      'File\n[preview.md]\nSource · Source and diagram · Preview',
                      'File\n[a · Source] [a · Preview] [a · Preview]'):
            with self.subTest(frame=frame):
                self.assertFalse(paired_captions_present(frame))

    def test_single_presentation_uses_the_footer_and_rejects_a_still_visible_pair(self):
        for footer in (' Ln 1/3, Col 1/6  Tab 1/1  Ctrl+P: Preview',
                       ' Preview (live) | Tab 1/1 | Ctrl+P: source | Row 1/3 Col 1'):
            with self.subTest(footer=footer):
                self.assertTrue(single_presentation('File\n[document.md]\nbody\n' + footer))
                self.assertFalse(single_presentation('File\n[document.md · Source] [document.md · Preview]\n' + footer))
        self.assertFalse(single_presentation('File\nbody mentions Tab 1/1\n Ln 1/3, Col 1/6  Tab 1/2'))
        self.assertFalse(single_presentation('File\n[document.md]\n Ln 1/3, Col 1/6  Tab 11/11'))

    def test_editing_histogram_counts_exact_classes_with_optional_module_annotations(self):
        histogram = ("12345:\n num     #instances         #bytes  class name (module)\n"
                     "  1:            2            176  dev.tuink.core.EditorEngine\n"
                     "  2:            3            144  dev.tuink.tui.TuiDocumentSession (tuink.app@0.17.0)\n"
                     "  3:            4            288  dev.tuink.editor.session.document.EditorDocumentSession\n"
                     "  4:            5            320  dev.tuink.core.EditorState (tuink.core)\n"
                     "  5:            7            560  dev.tuink.core.EditorEngine$PreparedSave\n"
                     "  6:            8            640  [Ldev.tuink.tui.TuiDocumentSession;\n")
        self.assertEqual(dict(zip(EDITING_CLASSES, (2, 3, 4, 5))), editing_instance_counts(histogram))

    def test_missing_editing_histogram_classes_have_zero_instances(self):
        self.assertEqual(dict.fromkeys(EDITING_CLASSES, 0), editing_instance_counts(
            "  1:        150           6000  [B (java.base@25.0.1)\nTotal       150           6000\n"))

    def test_rendered_nodes_arrow_and_integral_acknowledge_preview(self):
        frame = ("⌠\n⎮ e⁻ˣ² dx = √π / 2\n⌡\n"
                 "┌────────┐      ┌─────────┐\n"
                 "│ Editor │─────→│ Preview │\n"
                 "└────────┘      └─────────┘\n"
                 " Preview (live) | Ctrl+P: source | Row 1/10 Col 1")
        self.assertTrue(rendered_preview_present(frame))

    def test_raw_mermaid_cannot_acknowledge_preview_even_beside_rendered_math(self):
        fence = chr(96) * 3
        frame = (" Markdown preview [Ctrl+P: source]\n∫ e⁻ˣ² dx = √π / 2\n"
                 + fence + "mermaid\nflowchart LR\n A[Editor] --> B[Preview]\n" + fence)
        self.assertFalse(rendered_preview_present(frame))

    def test_partial_frames_and_source_fallback_do_not_acknowledge_completion(self):
        for frame in (
                "Markdown preview",
                "Markdown preview\n∫ Editor Preview",
                "Markdown preview\n┌Editor┐ → ┌Preview┐",
                "Markdown preview\n∫ ┌Editor┐ → ┌Preview┐\n\\frac{x}{y}",
                "Markdown preview\n∫ ┌Editor┐ → ┌Preview┐\n[Mermaid: unsupported]"):
            with self.subTest(frame=frame):
                self.assertFalse(rendered_preview_present(frame))


class RecoveryObservationTest(unittest.TestCase):
    def test_only_committed_generations_count_and_rotation_is_retried(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            old_generation, new_generation = "a" * 32, "b" * 32
            meta = root / "entry.meta.properties"
            old_text = root / ("entry." + old_generation + ".txt")
            new_text = root / ("entry." + new_generation + ".txt")
            new_text.write_text("complete draft", encoding="utf-8")
            self.assertFalse(recovery_snapshot_present(root, "complete draft"))
            old_text.write_text("old draft", encoding="utf-8")
            meta.write_text("textGeneration=" + old_generation + "\n", encoding="utf-8")
            original_read = Path.read_text

            def rotate_after_metadata_read(path, *args, **kwargs):
                result = original_read(path, *args, **kwargs)
                if path == meta:
                    meta.write_text("textGeneration=" + new_generation + "\n", encoding="utf-8")
                    old_text.unlink()
                return result

            with patch.object(Path, "read_text", rotate_after_metadata_read):
                self.assertFalse(recovery_snapshot_present(root, "complete draft"))
            self.assertTrue(recovery_snapshot_present(root, "complete draft"))
            self.assertFalse(recovery_snapshot_present(root, "incomplete draft"))


class SaveObservationTest(unittest.TestCase):
    @staticmethod
    def screen(session, header, notice):
        session.screen = Screen(3, 80)
        session.screen.feed((header + "\x1b[3;1H" + notice).encode("utf-8"))

    def test_published_bytes_require_a_clean_owner_acknowledgement(self):
        with tempfile.TemporaryDirectory() as directory:
            document = Path(directory) / "draft.txt"
            document.write_bytes(b"new draft")
            session = Session.__new__(Session)
            self.screen(session, "File draft.txt *", "Saved draft.txt")

            def observe(predicate, description, timeout):
                self.assertFalse(predicate(), "worker bytes and a stale Saved notice are insufficient")
                for notice in ("Checking save target", "Checking file changes", "Preparing save", "Finishing save"):
                    self.screen(session, "File draft.txt Saved previous.txt", notice + "…")
                    self.assertFalse(predicate(), "progress cannot acknowledge completion even beside old Saved text")
                self.screen(session, "File draft.txt", "Saved draft.txt")
                document.write_bytes(b"old draft")
                self.assertFalse(predicate(), "UI acknowledgement must match the expected bytes")
                document.write_bytes(b"new draft")
                self.assertTrue(predicate())

            with patch.object(session, "expect", side_effect=observe):
                session.expect_saved(document, "new draft")

    def test_previous_clean_saved_frame_cannot_acknowledge_the_next_request(self):
        with tempfile.TemporaryDirectory() as directory:
            document = Path(directory) / "draft.txt"
            document.write_bytes(b"old draft")
            session = Session.__new__(Session)
            self.screen(session, "File draft.txt", "Saved draft.txt")
            events = []

            def observe(predicate, description, timeout):
                self.assertFalse(predicate())
                if not events:
                    self.screen(session, "File draft.txt *", "Saved draft.txt")
                    events.append("dirty frame")
                else:
                    self.screen(session, "File draft.txt", "Saved draft.txt")
                    events.append("owner completion")
                self.assertTrue(predicate())

            def submit(data):
                self.assertEqual(["dirty frame"], events)
                self.assertEqual(b"\x13", data)
                document.write_bytes(b"new draft")
                events.append("worker publication")

            with patch.object(session, "expect", side_effect=observe), patch.object(session, "send", side_effect=submit):
                session.save(document, "new draft")
            self.assertEqual(["dirty frame", "worker publication", "owner completion"], events)


class FieldObservationTest(unittest.TestCase):
    @contextmanager
    def session(self, *, initial=(), frames=(), exit_at=None, deadline=10):
        clock = [0.0]
        pending = list(frames)
        session = Session.__new__(Session)
        session.screen = Screen(6, 80)
        session.deadline = deadline
        session.timeout = deadline
        session.status = None
        session.fd = -1
        session.drains = []
        session.writes = []

        def feed(rows):
            session.screen.feed(b"\x1b[2J\x1b[H")
            for row, text in enumerate(rows):
                session.screen.feed((f"\x1b[{row + 1};1H" + text).encode("utf-8"))

        def drain(seconds):
            session.drains.append(seconds)
            clock[0] = min(deadline, clock[0] + seconds)
            while pending and pending[0][0] <= clock[0]:
                _, rows = pending.pop(0)
                feed(rows)

        def poll():
            if exit_at is not None and clock[0] >= exit_at:
                session.status = 0
            return session.status

        def write(fd, data):
            self.assertEqual(-1, fd)
            session.writes.append(data)
            return len(data)

        session.drain, session.poll = drain, poll
        session._write_input = lambda data: write(session.fd, data)
        feed(initial)
        with patch("terminal.time.monotonic", side_effect=lambda: clock[0]):
            yield session, clock

    def test_delayed_find_and_replace_are_observed_after_the_send_drain_has_ended(self):
        for prefix in ("Find: ", "Replace:"):
            with self.subTest(prefix=prefix), self.session(
                initial=("File draft.txt",), frames=((0.40, ("File draft.txt", prefix + "needle")),)
            ) as (session, clock):
                session.send(b"\x06")
                session.send(b"needle")
                self.assertAlmostEqual(0.36, clock[0])

                row, line = expect_field_line(session, prefix, "delayed field", contains="needle")

                self.assertEqual(1, row)
                self.assertTrue(line.startswith(prefix + "needle"))
                self.assertGreaterEqual(clock[0], 0.40)
                self.assertEqual([b"\x06", b"needle"], session.writes)
                self.assertGreater(len(session.drains), 2)

    def test_an_existing_field_must_contain_the_expected_new_value(self):
        with self.session(initial=("File draft.txt", "Find: old"),
                          frames=((0.10, ("File draft.txt", "Find: new")),)) as (session, clock):
            _, line = expect_field_line(session, "Find: ", "updated field", contains="new")

            self.assertTrue(line.startswith("Find: new"))
            self.assertGreaterEqual(clock[0], 0.10)

    def test_save_as_content_cannot_be_acknowledged_by_document_text(self):
        initial = ("File draft.txt", "Save As: ", "aaaaaaaa in the document")
        with self.session(initial=initial,
                          frames=((0.10, (initial[0], "Save As: aaaaaaaa", initial[2])),)) as (session, clock):
            self.assertIn("Save As: ", session.screen.text)
            self.assertIn("aaaaaaaa", session.screen.text)

            row, line = expect_field_line(session, "Save As: ", "pasted filename", contains="aaaaaaaa")

            self.assertEqual(1, row)
            self.assertTrue(line.startswith("Save As: aaaaaaaa"))
            self.assertGreaterEqual(clock[0], 0.10)

    def test_a_missing_field_respects_both_local_and_scenario_deadlines(self):
        for timeout, deadline, limit in ((0.12, 10, 0.12), (3, 0.10, 0.10)):
            with self.subTest(timeout=timeout, deadline=deadline), self.session(deadline=deadline) as (session, clock):
                with self.assertRaisesRegex(AssertionError, "Timed out waiting for missing field"):
                    expect_field_line(session, "Find: ", "missing field", timeout=timeout)
                self.assertGreaterEqual(clock[0], limit)
                self.assertLessEqual(clock[0], limit + 0.05)

    def test_exit_before_readiness_stops_polling(self):
        with self.session(exit_at=0.10, frames=((0.40, ("Find: too late",)),)) as (session, clock):
            with self.assertRaisesRegex(AssertionError, "Timed out waiting for exited field"):
                expect_field_line(session, "Find: ", "exited field")
            self.assertEqual(0, session.status)
            self.assertAlmostEqual(0.10, clock[0])
            self.assertEqual(2, len(session.drains))

    def test_assertions_inside_a_predicate_still_propagate_immediately(self):
        with self.session() as (session, clock):
            def broken():
                raise AssertionError("broken predicate")

            with self.assertRaisesRegex(AssertionError, "broken predicate"):
                session.expect(broken, "a valid predicate")
            self.assertEqual([], session.drains)
            self.assertEqual(0, clock[0])


class BidirectionalInputTest(unittest.TestCase):
    @staticmethod
    def peer(root, payload_size, read_input=True):
        executable = root / "fake-bulk-terminal"
        executable.write_text(
            f"#!{sys.executable}\n"
            "import hashlib, os, signal, sys, time, tty\n"
            "tty.setraw(0)\n"
            "os.write(1, b'\\x1b[1;1HFile\\x1b[24;1HLn 1/1, Col 1/1')\n"
            "signal.alarm(5)\n"
            + ("while True: time.sleep(1)\n" if not read_input else
               "assert os.read(0, 1) == b'G'\n"
               # The peer deliberately fills its output queue before reading
               # more input, reproducing opposing PTY backpressure.
               "output = memoryview(b'\\x1b[2;1H' + b'R' * 131072)\n"
               "while output: output = output[os.write(1, output):]\n"
               "received = bytearray()\n"
               f"while len(received) < {payload_size}:\n"
               f"    received.extend(os.read(0, min(65536, {payload_size} - len(received))))\n"
               "os.write(1, b'\\x1b[3;1HRECEIVED=' + hashlib.sha256(received).hexdigest().encode())\n"
               "while os.read(0, 1) != b'\\x11': pass\n"), encoding="utf-8")
        executable.chmod(0o700)
        return executable

    def test_bulk_input_drains_output_before_the_peer_can_read_again(self):
        payload = b"bulk-input-0123456789" * 16384
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            executable = self.peer(root, len(payload))
            with Session(root / "session", executable, "unused", timeout=5) as session:
                session.send(b"G" + payload, wait=0)
                session.expect(lambda: "RECEIVED=" in session.screen.text, "bulk input acknowledgement")
                self.assertIn("RECEIVED=" + hashlib.sha256(payload).hexdigest(), session.screen.text)
                self.assertGreaterEqual(session.log.count(b"R"), 131072)
                self.assertTrue(os.get_blocking(session.fd), "send must restore descriptor mode")
                session.finish()

    def test_partial_and_temporarily_unavailable_writes_preserve_all_bytes(self):
        payload = b"partial-write-abcdef" * 8192
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            executable = self.peer(root, len(payload))
            with Session(root / "session", executable, "unused", timeout=5) as session:
                write = os.write
                attempts = []

                def limited_write(fd, data):
                    attempts.append(len(data))
                    if len(attempts) == 1:
                        raise BlockingIOError(errno.EAGAIN, "temporarily full")
                    if len(attempts) == 2:
                        raise InterruptedError(errno.EINTR, "interrupted")
                    return write(fd, data[:997])

                with patch("terminal.os.write", side_effect=limited_write):
                    session.send(b"G" + payload)
                session.expect(lambda: "RECEIVED=" in session.screen.text, "partial input acknowledgement")
                self.assertIn("RECEIVED=" + hashlib.sha256(payload).hexdigest(), session.screen.text)
                self.assertGreater(len(attempts), len(payload) // 997)
                self.assertGreater(max(attempts), 997)
                session.finish()

    def test_a_peer_that_never_reads_cannot_outlive_the_input_deadline(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            executable = self.peer(root, 0, read_input=False)
            with Session(root / "session", executable, "unused", timeout=5) as session:
                session.timeout = 0.15
                session.deadline = time.monotonic() + session.timeout
                started = time.monotonic()
                with self.assertRaisesRegex(TimeoutError, "scenario exceeded 0.15 seconds"):
                    session.send(b"x" * 1_048_576, wait=0)
                self.assertLess(time.monotonic() - started, 1)
                self.assertTrue(os.get_blocking(session.fd), "timeout must restore descriptor mode")


class LifecycleTest(unittest.TestCase):
    def test_native_session_honors_the_requested_heap_and_profile_before_app_arguments(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            executable = root / "fake-native"
            executable.write_text(f"#!{sys.executable}\nimport sys\nprint(' '.join(sys.argv[1:]))\n",
                                  encoding="utf-8")
            executable.chmod(0o700)
            with Session(root / "session", "missing-java", "unused", native_executable=executable,
                         max_heap_mb=64, options=["--read"], document="note.md", wait_for_startup=False) as session:
                session.expect(lambda: session.poll() is not None, "native arguments", timeout=2)
                session.drain(0.05)
                self.assertEqual(0, session.status)
                self.assertEqual(f"-Xmx64m -Duser.home={session.home} --read note.md",
                                 session.log.decode().strip())

    def test_expected_startup_failure_keeps_overrides_in_the_child_and_restores_the_terminal(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            executable = root / "fake-startup-failure"
            executable.write_text(
                f"#!{sys.executable}\n"
                "import os, sys\n"
                "print('CHILD_VALUE=' + os.environ.get('TUINK_PTY_TEST', 'missing'), flush=True)\n"
                "sys.exit(2)\n", encoding="utf-8")
            executable.chmod(0o700)
            parent_value = os.environ.get("TUINK_PTY_TEST")
            with Session(root / "session", executable, "unused", wait_for_startup=False,
                         env_overrides={"TUINK_PTY_TEST": "child"}, terminal_baud=termios.B19200) as session:
                session.expect(lambda: session.poll() is not None, "expected startup rejection", timeout=2)
                session.drain(0.05)
                self.assertEqual(2, session.status)
                self.assertIn(b"CHILD_VALUE=child", session.log)
                self.assertEqual(parent_value, os.environ.get("TUINK_PTY_TEST"))
                session.expect_terminal_restored()

    @staticmethod
    def terminal_editor(root, corrupt_speed=False):
        executable = root / "fake-terminal-editor"
        executable.write_text(
            f"#!{sys.executable}\n"
            "import os, sys, termios, tty\n"
            "original = termios.tcgetattr(0)\n"
            "tty.setraw(0)\n"
            "sys.stdout.write('\\x1b[1;1HFile\\x1b[24;1HLn 1/1, Col 1/1'); sys.stdout.flush()\n"
            "while os.read(0, 1) != b'\\x11': pass\n"
            + ("original[4] = original[5] = termios.B0\n" if corrupt_speed else "")
            + "termios.tcsetattr(0, termios.TCSANOW, original)\n", encoding="utf-8")
        executable.chmod(0o700)
        return executable

    def test_measured_terminal_survives_child_exit_with_its_original_attributes(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            executable = self.terminal_editor(root)
            for baud in (termios.B9600, termios.B38400):
                with self.subTest(baud=baud), Session(
                        root / str(baud), executable, "unused", terminal_baud=baud) as session:
                    self.assertEqual([baud, baud], session.original_terminal_attributes[4:6])
                    session.finish()
                    session.expect_terminal_restored()
                    self.assertTrue((session.root / "terminal-attributes.json").is_file())

    def test_terminal_comparison_detects_baud_loss_despite_restored_raw_flags(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            executable = self.terminal_editor(root, corrupt_speed=True)
            with Session(root / "session", executable, "unused", terminal_baud=termios.B9600) as session:
                session.finish()
                with self.assertRaisesRegex(AssertionError, "ispeed:.*ospeed:"):
                    session.expect_terminal_restored()

    def test_exit_predicate_is_rechecked_after_reaping(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            executable = root / "fake-editor"
            executable.write_text(
                f"#!{sys.executable}\n"
                "import sys, time\n"
                "sys.stdout.write('\\x1b[1;1HFile\\x1b[24;1HLn 1/1, Col 1/1'); sys.stdout.flush()\n"
                "while True: time.sleep(1)\n", encoding="utf-8")
            executable.chmod(0o700)
            with Session(root / "session", executable, "unused") as session:
                os.kill(session.pid, signal.SIGKILL)
                session.expect(lambda: session.poll() is not None, "child exit", timeout=1)
                self.assertEqual(-signal.SIGKILL, session.status)

    def test_failed_startup_is_reaped_and_saved(self):
        # A harmless executable that ignores Java arguments and exits immediately.
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with self.assertRaisesRegex(AssertionError, "editor startup"):
                Session(root, "/bin/false", "unused")
            self.assertTrue((root / "terminal.log").is_file())
            self.assertTrue((root / "final-screen.txt").is_file())
            with self.assertRaises(ChildProcessError):
                os.waitpid(-1, os.WNOHANG)

    def test_cleanup_kills_and_reaps_an_unresponsive_child(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            executable = root / "fake-editor"
            executable.write_text(
                f"#!{sys.executable}\n"
                "import signal, sys, time\n"
                "signal.signal(signal.SIGTERM, signal.SIG_IGN)\n"
                "sys.stdout.write('\\x1b[1;1HFile\\x1b[24;1HLn 1/1, Col 1/1'); sys.stdout.flush()\n"
                "while True: time.sleep(1)\n", encoding="utf-8")
            executable.chmod(0o700)
            session = Session(root / "session", executable, "unused", terminal_baud=termios.B9600)
            slave = session.terminal_slave_fd
            session.deadline = 0
            with self.assertRaises(TimeoutError):
                session.drain()
            session.close()
            self.assertEqual(-signal.SIGKILL, session.status)
            with self.assertRaises(OSError):
                os.fstat(slave)
            with self.assertRaises(ChildProcessError):
                os.waitpid(session.pid, os.WNOHANG)


def load_tests(loader, tests, pattern):
    tests.addTests(loader.loadTestsFromModule(test_monochrome_theme))
    tests.addTests(loader.loadTestsFromModule(test_search_paint))
    return tests


if __name__ == "__main__":
    unittest.main()
