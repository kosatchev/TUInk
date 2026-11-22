package dev.tuink.unicode;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class WordBoundariesTest {
    private static String word(String text, int offset) {
        var index = GraphemeText.of(text);
        var range = WordBoundaries.at(text, offset, index::floorBoundary, index::previousBoundary, index::nextBoundary);
        return text.substring(range.start(), range.end());
    }
    @Test void identifiersCombiningMarksAndAstralLettersUseCompleteGraphemes() {
        for (String value : new String[] {"слово_42", "cafe\u0301", "𐐀name", "👩‍💻"}) {
            String text = "(" + value + " tail";
            // Punctuation and emoji share the editor's existing punctuation-run policy.
            int start = value.equals("👩‍💻") ? 0 : 1;
            for (int offset = 1; offset < value.length() + 1; offset++)
                assertEquals(text.substring(start, value.length() + 1), word(text, offset));
        }
    }
    @Test void whitespaceAndPunctuationStayInTheirRunsWithoutCrossingLineBreaks() {
        assertEquals("  \t", word("one  \ttwo", 4));
        assertEquals("++", word("a++ b", 1));
        assertEquals("tail", word("one\ntail", 100));
        assertEquals(" ", word("one \n tail", 3));
        assertEquals(" ", word("one \n tail", 5));
        assertEquals("", word("", 0));
        assertEquals("", word("one\ntail", 3));
    }
}
