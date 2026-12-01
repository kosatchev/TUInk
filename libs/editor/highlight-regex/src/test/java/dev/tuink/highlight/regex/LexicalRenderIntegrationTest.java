package dev.tuink.highlight.regex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuink.core.EditorState;
import dev.tuink.core.Position;
import dev.tuink.core.SimpleLineBuffer;
import dev.tuink.core.TextModel;
import dev.tuink.render.Color;
import dev.tuink.render.RenderPlan;
import dev.tuink.render.RenderPlanBuilder;
import dev.tuink.render.SemanticHighlighterAdapter;
import dev.tuink.render.Style;
import dev.tuink.render.StyleSpan;
import dev.tuink.render.TerminalEditorTextLayout;
import java.util.List;
import org.junit.jupiter.api.Test;

class LexicalRenderIntegrationTest {
    private static final Style MATCH = new Style(Color.GREEN, Color.RED, true, true);
    private static final Style QUOTE = new Style(Color.BLUE, Color.RED, true, true);
    private static final Style UNMATCHED = new Style(Color.RED, Color.BLUE, true, true);

    @Test
    void actualLanguageScannersProtectBracketMatchingWhenSyntaxColorsAreDisabledOrEnabled() {
        for (LexicalScannerTest.LiteralCase example : LexicalScannerTest.literalCases()) {
            for (boolean syntax : List.of(false, true)) {
                TextModel model = model(example.lines());
                RenderPlanBuilder builder = builder(model, example.fileName(), syntax);
                EditorState state = new EditorState();
                state.setCursor(new Position(1, 0));
                RenderPlan inside = builder.build(model, state, 12, 80, "", "");
                assertTrue(inside.lines().stream().flatMap(line -> line.spans().stream())
                    .noneMatch(span -> decoration(span.style())), example.fileName());

                state.setCursor(new Position(example.lines().size() - 1, 0));
                RenderPlan outside = builder.build(model, state, 12, 80, "", "");
                assertTrue(outside.lines().get(example.lines().size() - 1).spans().stream()
                    .anyMatch(span -> span.style().equals(MATCH)), example.fileName());
            }
        }
    }

    @Test
    void ordinaryQuoteMatchingStillUsesTheRealLanguageScannerWithoutSyntaxColors() {
        TextModel model = model(List.of("\"a\\\"b\""));
        RenderPlanBuilder builder = builder(model, "test.java", false);
        RenderPlan plan = builder.build(model, new EditorState(), 8, 80, "", "");
        assertEquals(List.of(new StyleSpan(0, 1, QUOTE), new StyleSpan(5, 6, QUOTE)),
            plan.lines().getFirst().spans());
    }

    @Test
    void shellCaseArmsDoNotBreakFunctionBracesOrOtherBracketPairs() {
        var lines = """
            check_stopped() {
                local old_unit="$1" old_socket="$2" state
                if has_dep systemctl && systemctl --user show-environment >/dev/null 2>&1; then
                    state=$(systemctl --user show -p ActiveState --value "$old_unit" 2>/dev/null) || state=unknown
                    case "$state" in inactive|failed) ;; *) fail "Stop or inspect $old_unit first (state: $state)." ;; esac
                fi
                [[ ! -e "$old_socket" && ! -L "$old_socket" ]] || fail "Existing socket: $old_socket. Stop Weston or inspect stale socket manually."
            }
            """.lines().toList();
        for (boolean syntax : List.of(false, true)) {
            TextModel model = model(lines);
            RenderPlanBuilder builder = builder(model, "check_stopped.sh", syntax);
            assertPair(model, builder, 0, lines.getFirst().indexOf('{'), 7, 0);
            assertPair(model, builder, 3, lines.get(3).indexOf('('), 3, lines.get(3).indexOf(')'));
            assertPair(model, builder, 6, lines.get(6).indexOf('['), 6, lines.get(6).lastIndexOf(']'));
            var state = new EditorState();
            state.setCursor(new Position(0, lines.getFirst().indexOf('{')));
            var rendered = builder.build(model, state, 12, 128, "", "");
            assertTrue(rendered.lines().stream().flatMap(line -> line.spans().stream())
                .noneMatch(span -> span.style().equals(UNMATCHED)));
        }
    }

    @Test
    void shellCaseBracketsHandleNestedArmsAndPreserveExplicitPairs() {
        var lines = List.of("f(){ case in", "in", "  (ready|done) case \"$x\"", "    in",
            "      \"quoted)\"|\\)) echo \\{ ;;&", "      @(a|b)) echo \\] ;;",
            "    esac ;&", "  *) echo case \"$mode\" in ;;", "esac; }",
            "value=$(echo case \"$mode\" in)", ")");
        TextModel model = model(lines);
        RenderPlanBuilder builder = builder(model, "example.sh", true);
        assertPair(model, builder, 0, lines.getFirst().indexOf('{'), 8, 6);
        assertPair(model, builder, 2, lines.get(2).indexOf('('), 2, lines.get(2).indexOf(')'));
        assertPair(model, builder, 5, lines.get(5).indexOf('('), 5, lines.get(5).indexOf(')'));
        assertPair(model, builder, 9, lines.get(9).indexOf('('), 9, lines.get(9).indexOf(')'));
        assertNull(builder.matchingBracket(model, new Position(10, 0)));
        var rendered = builder.build(model, new EditorState(), 14, 80, "", "");
        assertEquals(List.of(new StyleSpan(0, 1, UNMATCHED)), rendered.lines().get(10).spans().stream()
            .filter(span -> span.style().equals(UNMATCHED)).toList());
        assertTrue(rendered.lines().subList(0, 10).stream().flatMap(line -> line.spans().stream())
            .noneMatch(span -> span.style().equals(UNMATCHED)));
    }

    @Test
    void shellCaseKeywordsRespectExpressionsAndCommandSubstitutions() {
        var lines = List.of("f(){",
            "  value=$( [[ -n \"$1\" || case == in ]]; printf x )",
            "  if [[ $(case \"$1\" in x) printf x ;; esac) == x ]]; then",
            "    case $(case \"$1\" in x) printf x ;; esac) in x) printf x ;; esac",
            "    value=$(( total || case == in ))",
            "  fi",
            "}");
        TextModel model = model(lines);
        RenderPlanBuilder builder = builder(model, "example.sh", true);
        assertPair(model, builder, 0, lines.getFirst().indexOf('{'), 6, 0);
        for (int line : List.of(1, 2, 3)) {
            assertPair(model, builder, line, lines.get(line).indexOf("$(") + 1,
                line, line == 1 ? lines.get(line).lastIndexOf(')') : lines.get(line).indexOf("esac)") + 4);
        }
        assertPair(model, builder, 4, lines.get(4).indexOf('('), 4, lines.get(4).lastIndexOf(')'));
    }

    @Test
    void shellExtendedGlobsKeepCharacterClassesAndCaseSeparatorsOutOfBracketMatching() {
        var lines = List.of("f() {", "  case \"$x\" in", "    (*([\\)]|?(a))) echo ok ;;", "  esac",
            "  [[ $x == +([()]|@(b|!(c))) ]]", "  value=$(printf '%s' *(", "    [\\)]|?(a)))",
            "  printf '%s' *($(printf '%s' foo))", "}");
        int arm = 2;
        for (boolean syntax : List.of(false, true)) {
            var model = model(lines);
            var builder = builder(model, "extended.bash", syntax);
            assertPair(model, builder, 0, lines.getFirst().indexOf('{'), 8, 0);
            String pattern = lines.get(arm);
            int groupEnd = pattern.indexOf(") echo");
            assertPair(model, builder, arm, pattern.indexOf('('), arm, groupEnd);
            assertPair(model, builder, arm, pattern.indexOf("*(") + 1, arm, groupEnd - 1);
            assertNull(builder.matchingBracket(model, new Position(arm, pattern.indexOf("\\)") + 1)));
            String test = lines.get(4);
            for (String operator : List.of("+(", "@(", "!(")) {
                int closing = test.lastIndexOf(')') - List.of("+(", "@(", "!(").indexOf(operator);
                assertPair(model, builder, 4, test.indexOf(operator) + 1, 4, closing);
            }
            assertPair(model, builder, 5, lines.get(5).indexOf("$(") + 1, 6, lines.get(6).lastIndexOf(')'));
            assertPair(model, builder, 5, lines.get(5).indexOf("*(") + 1, 6, lines.get(6).lastIndexOf(')') - 1);
            assertPair(model, builder, 7, lines.get(7).indexOf("$(") + 1, 7, lines.get(7).lastIndexOf(')') - 1);
            assertPair(model, builder, 7, lines.get(7).indexOf("*(") + 1, 7, lines.get(7).lastIndexOf(')'));
        }
    }

    private static void assertPair(TextModel model, RenderPlanBuilder builder,
        int openingLine, int openingColumn, int closingLine, int closingColumn) {
        var opening = new Position(openingLine, openingColumn);
        var closing = new Position(closingLine, closingColumn);
        assertEquals(closing, builder.matchingBracket(model, opening));
        assertEquals(opening, builder.matchingBracket(model, closing));
    }

    private static boolean decoration(Style style) {
        return style.equals(MATCH) || style.equals(QUOTE) || style.equals(UNMATCHED);
    }

    private static TextModel model(List<String> lines) {
        TextModel model = new TextModel(new SimpleLineBuffer());
        model.replaceLines(lines);
        return model;
    }

    private static RenderPlanBuilder builder(TextModel model, String fileName, boolean syntax) {
        RenderPlanBuilder builder = RenderPlanBuilder.standalone(
            new SemanticHighlighterAdapter(RegexHighlighter.forFileName(fileName)), new TerminalEditorTextLayout(model));
        builder.setSyntaxHighlightingEnabled(syntax);
        builder.setRainbowBracketsEnabled(false);
        builder.setDecorationStyles(Style.DEFAULT, Style.DEFAULT, Style.DEFAULT, MATCH, QUOTE, UNMATCHED,
            List.of(Style.DEFAULT));
        return builder;
    }
}
