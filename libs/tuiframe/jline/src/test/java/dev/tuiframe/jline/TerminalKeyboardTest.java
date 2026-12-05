package dev.tuiframe.jline;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TerminalKeyboardTest {
    @ParameterizedTest
    @ValueSource(strings = {"xterm", "tmux-256color", "screen-256color"})
    void deviceAttributesFinishTheProbeWithoutLateModeChanges(String term) {
        for (String level : new String[] {"0", "1", "2", ""}) {
            StringBuilder output = new StringBuilder();
            var keyboard = new TerminalKeyboard(output::append);
            keyboard.start("auto", term);
            assertEquals("\033[?u\033[?4m\033[c", output.toString());
            output.setLength(0);
            if (!level.isEmpty()) assertTrue(keyboard.reply(">4;" + level + "m"));
            assertFalse(keyboard.reply("9;5u"));
            assertFalse(keyboard.reply("?9;1u"));
            assertTrue(keyboard.reply("?1;2c"));
            assertTrue(keyboard.reply("?1u"));
            assertEquals(level.equals("0") ? "\033[>4;1m" : "", output.toString());
            assertEquals(level.equals("0") ? "\033[>4;0m" : "", keyboard.restore());
            assertEquals("", keyboard.restore());
        }
    }

    @Test void legacyAndUnsupportedTerminalsStayUntouched() {
        var keyboard = new TerminalKeyboard(sequence -> fail(sequence));
        keyboard.start("legacy", "tmux");
        keyboard.start("auto", "linux");
        assertFalse(keyboard.reply("?0u"));
        assertEquals("", keyboard.restore());
    }

    @Test void forcedXtermModeExplicitlyTakesOwnershipOfAnUnreportingPane() {
        var output = new StringBuilder();
        var keyboard = new TerminalKeyboard(output::append);
        keyboard.start("xterm", "tmux-256color");
        assertEquals("\033[>4;1m", output.toString());
        assertEquals("\033[>4m", keyboard.restore());
    }
}
