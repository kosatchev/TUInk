package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.WhitespaceMode;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IndentationAnalysisIntegrationTest {
    @TempDir Path directory;
    @Test void simplifiedGuidesExcludeAlignmentAndHeredocData() throws Exception {
        try (var window = new EditorWindowFixture(directory, "f.sh", false, List.of("f() {", "    local x", "    case \"$x\" in",
            "         one) echo one ;;", "        *) echo other ;;", "    esac", "    cat <<'EOF'", "       literal", "EOF", "}"))) {
            window.ui.whitespaceModeSetting = WhitespaceMode.SIMPLIFIED;
            window.frame();
            String branch = row(window, "one)");
            String data = row(window, "literal");
            assertEquals(2, markers(branch.substring(0, branch.indexOf("one)"))));
            assertEquals(0, markers(data.substring(0, data.indexOf("literal"))));
            assertEquals(4, window.active().tabSession().model().spaceIndentStep());
        }
    }
    private static long markers(String prefix) { return prefix.chars().filter(c -> c == '│' || c == '|').count(); }
    private static String row(EditorWindowFixture window, String text) {
        for (int i = 0; i < window.height; i++) if (window.screenRow(i).contains(text)) return window.screenRow(i);
        fail("Missing text: " + text); return "";
    }
}
