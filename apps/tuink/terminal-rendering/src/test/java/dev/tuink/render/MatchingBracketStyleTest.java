package dev.tuink.render;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.core.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class MatchingBracketStyleTest {
    @Test void onlyThePartnerIsHighlightedFromEitherEndOrImmediatelyAfterTheBracket() {
        var model = new TextModel(new SimpleLineBuffer()); model.replaceLines(List.of("(text)"));
        var builder = RenderPlanBuilder.standalone(line -> List.of(), new TerminalEditorTextLayout(model));
        builder.setSyntaxHighlightingEnabled(false); builder.setRainbowBracketsEnabled(false);
        var match = Style.fg(Color.BRIGHT_YELLOW);
        builder.setDecorationStyles(Style.DEFAULT, Style.DEFAULT, Style.DEFAULT, match, match, Style.fg(Color.RED), List.of());
        var state = new EditorState();
        for (int cursor : new int[] {0, 1, 5, 6}) {
            state.setCursor(new Position(0, cursor));
            var plan = builder.build(model, state, 10, 80, "", "");
            int partner = cursor < 5 ? 5 : 0;
            assertEquals(List.of(new StyleSpan(partner, partner + 1, match)), plan.lines().getFirst().spans());
        }
    }
}
