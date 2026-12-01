package dev.tuink.highlight.regex;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.core.Position;
import dev.tuink.render.text.ReadOnlyBracketMatcher;
import java.util.List;
import org.junit.jupiter.api.Test;

class LanguageProjectionBracketTest {
    @Test void readOnlyBashProjectionUsesShellPairsAndMasksHeredocData() {
        var lines = List.of("f() {", "  case x in *) : ;; esac", "  cat <<EOF", "  unmatched } )", "EOF", "}");
        try (var matcher = new ReadOnlyBracketMatcher()) {
            matcher.bindFile(lines, 0, lines.size(), lines::get, "f.sh");
            assertEquals(new Position(5, 0), matcher.partner(0, 4));
            assertNull(matcher.partner(3, 12));
        }
    }

    @Test void sqlDollarQuotedDataIsExcludedFromBracketMatching() {
        var lines = List.of("SELECT ($tag$", " } ] )", "$tag$);");
        try (var matcher = new ReadOnlyBracketMatcher()) {
            matcher.bindFile(lines, 0, lines.size(), lines::get, "f.sql");
            assertEquals(new Position(2, 5), matcher.partner(0, 7));
            assertNull(matcher.partner(1, 1));
        }
    }
}
