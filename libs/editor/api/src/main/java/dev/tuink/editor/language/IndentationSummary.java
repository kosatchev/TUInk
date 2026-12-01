package dev.tuink.editor.language;

import java.util.List;
import java.util.Map;

/** Bounded immutable evidence for one snapshot and one tab-column interpretation. */
public record IndentationSummary(Style style, Style predominantStyle, int step, Confidence confidence, boolean limited,
                                  boolean mixedSteps, String explanation, List<Line> lines,
                                  Map<Integer, Integer> regionSteps) {
    public enum Style { NONE, SPACES, TABS, MIXED, UNKNOWN }
    public enum Confidence { NONE, LOW, HIGH }
    public record Line(int number, int columns, int prefixLength, LanguageModule.LineIndent indent) {}
    public IndentationSummary { lines = List.copyOf(lines); regionSteps = Map.copyOf(regionSteps); }
    public int confidentStep() { return confidence == Confidence.HIGH ? step : 0; }
    public Line line(int number) { return number >= 0 && number < lines.size() && lines.get(number).number() == number ? lines.get(number) : null; }
}
