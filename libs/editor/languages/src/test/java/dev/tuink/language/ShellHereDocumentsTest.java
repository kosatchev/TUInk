package dev.tuink.language;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class ShellHereDocumentsTest {
    @Test void partialPaintingDoesNotRelaxTheAdmissionRequiredForTextTransformations() {
        for (String text : List.of("value=$(case x in x) printf x ;; esac)", "value=${x:-\"$y\"}")) {
            assertFalse(ShellHereDocuments.scan(text, null).problem().isEmpty(), text);
            assertEquals("", ShellHereDocuments.scanForDisplay(text, null).problem(), text);
        }
    }

    @Test void substitutionsSuspendOuterHeredocsUntilTheirOwnBodiesAndClosersFinish() {
        for (String opening : List.of("\"$(cat <<IN", "<(cat <<IN", ">(cat <<IN", "\"`cat <<IN")) {
            var state = ShellHereDocuments.scan("cat <<OUT " + opening, null).state();
            assertEquals("IN", state.pending().getFirst().text(), opening);
            assertEquals("OUT", state.commands().getFirst().pending().getFirst().text());
            assertTrue(state.weight() >= 9, "Suspended delimiters belong to the retained-state budget");
            state = ShellHereDocuments.scan("OUT", state).state();
            assertEquals("IN", state.pending().getFirst().text());
            state = ShellHereDocuments.scan("IN", state).state();
            assertTrue(state.pending().isEmpty());
            assertFalse(state.reading());
            String closing = opening.contains("`") ? "`\"" : opening.startsWith("\"") ? ")\"" : ")";
            var result = ShellHereDocuments.scan(closing, state);
            assertEquals("", result.problem(), opening);
            state = result.state();
            assertTrue(state.commands().isEmpty());
            assertEquals("OUT", state.pending().getFirst().text());
            assertTrue(state.reading());
            state = ShellHereDocuments.scan("IN", state).state();
            assertEquals("OUT", state.pending().getFirst().text());
            assertTrue(ShellHereDocuments.scan("OUT", state).state().pending().isEmpty());
        }
    }

    @Test void aSubstitutionRestoresItsCallersArithmeticAndSharesTheTotalHeredocLimit() {
        var opened = ShellHereDocuments.scan("n=$((1 + $(cat <<IN", null);
        assertEquals("", opened.problem());
        assertTrue(opened.state().reading());
        var state = ShellHereDocuments.scan("IN", opened.state()).state();
        var closed = ShellHereDocuments.scan(")))", state);
        assertEquals("", closed.problem());
        assertEquals(0, closed.state().arithmetic());
        assertTrue(closed.state().commands().isEmpty());
        String outer = "cat " + "<<OUT ".repeat(128) + "$(cat <<IN";
        assertFalse(ShellHereDocuments.scan(outer, null).problem().isEmpty());
        assertFalse(ShellHereDocuments.scan("cat <<OUT $(cat <<IN)", null).problem().isEmpty());
    }

    @Test void delimiterQuoteRemovalKeepsLiteralBackslashesAndMixedWordFragments() {
        var words = java.util.Map.of(
            "\"E\\OF\"", "E\\OF", "'E\\OF'", "E\\OF", "E\\OF", "EOF",
            "E'OF'", "EOF", "\"E\\$OF\"", "E$OF", "\"E\\\"OF\"", "E\"OF",
            "\"E\\\\OF\"", "E\\OF", "''", "");
        for (var word : words.entrySet()) {
            var opened = ShellHereDocuments.scan("cat <<" + word.getKey(), null);
            assertEquals("", opened.problem(), word.getKey());
            assertEquals(word.getValue(), opened.state().pending().getFirst().text(), word.getKey());
            if (!word.getValue().equals("EOF"))
                assertFalse(ShellHereDocuments.scan("EOF", opened.state()).state().pending().isEmpty());
            assertTrue(ShellHereDocuments.scan(word.getValue(), opened.state()).state().pending().isEmpty());
        }
    }

    @Test void unsupportedDelimiterDialectsCannotAuthorizeAnEditableBody() {
        for (var word : List.of("$'E\\117F'", "$\"EOF\"", "$(echo EOF)", "`echo EOF`", "'EOF", "EOF\\",
                "${unset:-BEGIN END}", "${unset:-BEGIN;END}", "${unset:-BEGIN|END}"))
            assertFalse(ShellHereDocuments.scan("cat <<" + word, null).problem().isEmpty(), word);
    }

    @Test void queuesQuotedAndTabStrippedBodiesAndKeepsShiftAndHereStringAsCode() {
        var state = ShellHereDocuments.State.EMPTY;
        for (var line : List.of("n=$((1 << 3))", "(( n <<= 2 ))", "cat <<< \"value\"")) {
            var result = ShellHereDocuments.scan(line, state);
            assertTrue(result.state().pending().isEmpty(), line);
            state = result.state();
        }
        state = ShellHereDocuments.scan("cat <<'A' <<-B", state).state();
        for (String line : List.of("  literal ) {", "A", "\tother", "\tB")) {
            var result = ShellHereDocuments.scan(line, state);
            assertTrue(result.body(), line);
            assertEquals("", result.problem());
            state = result.state();
        }
        assertTrue(state.pending().isEmpty());
    }

    @Test void continuedCommandsAndJoinedDelimiterLinesKeepTheirState() {
        var state = ShellHereDocuments.scan("cat <<E'OF' \\", null).state();
        assertFalse(state.reading());
        state = ShellHereDocuments.scan("  >result", state).state();
        assertTrue(state.reading());
        state = ShellHereDocuments.scan("EOF", state).state();
        assertTrue(state.pending().isEmpty());
        state = ShellHereDocuments.scan("cat <<EOF", null).state();
        state = ShellHereDocuments.scan("EO\\", state).state();
        state = ShellHereDocuments.scan("F", state).state();
        assertTrue(state.pending().isEmpty());
    }
}
