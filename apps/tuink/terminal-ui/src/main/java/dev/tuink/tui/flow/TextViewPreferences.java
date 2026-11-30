package dev.tuink.tui.flow;

import dev.tuiframe.text.UiSymbols;
import java.util.Objects;

/** Persisted text decorations, independent of a document or tab. */
public record TextViewPreferences(Options editor, Options markdown, Options diff, UiSymbols uiSymbols) {
    public TextViewPreferences(Options editor, Options markdown, Options diff) {
        this(editor, markdown, diff, UiSymbols.UNICODE);
    }
    public enum View {
        EDITOR("Editor"), MARKDOWN("Markdown"), DIFF("Diff");
        private final String label;
        View(String label) { this.label = label; }
        public String label() { return label; }
    }

    public enum Feature {
        BRACKET_PAIR("bracketPair", "Matching bracket"),
        SELECTION_MATCHES("selectionMatches", "Auto highlight selection"),
        CURSOR_COLUMN("cursorColumn", "Highlight cursor column"),
        ACTIVE_LINE_NUMBER("activeLineNumber", "Highlight current line number"),
        LINE_NUMBERS("lineNumbers", "Show line numbers");
        private final String key, label;
        Feature(String key, String label) { this.key = key; this.label = label; }
        public String key() { return key; }
        public String label() { return label; }
    }

    public record Options(boolean bracketPair, boolean selectionMatches, boolean cursorColumn,
                          boolean activeLineNumber, boolean lineNumbers) {
        public boolean enabled(Feature feature) {
            return switch (feature) {
                case BRACKET_PAIR -> bracketPair;
                case SELECTION_MATCHES -> selectionMatches;
                case CURSOR_COLUMN -> cursorColumn;
                case ACTIVE_LINE_NUMBER -> activeLineNumber;
                case LINE_NUMBERS -> lineNumbers;
            };
        }
        public boolean available(Feature feature) {
            return switch (feature) {
                case ACTIVE_LINE_NUMBER -> lineNumbers;
                case LINE_NUMBERS -> !activeLineNumber;
                default -> true;
            };
        }
        public Options toggle(Feature feature) {
            if (!available(feature)) return this;
            return with(feature, !enabled(feature));
        }
        public Options with(Feature feature, boolean enabled) {
            return new Options(feature == Feature.BRACKET_PAIR ? enabled : bracketPair,
                feature == Feature.SELECTION_MATCHES ? enabled : selectionMatches,
                feature == Feature.CURSOR_COLUMN ? enabled : cursorColumn,
                feature == Feature.ACTIVE_LINE_NUMBER ? enabled : activeLineNumber,
                feature == Feature.LINE_NUMBERS ? enabled : lineNumbers);
        }
        private Options validated(View view) {
            if (lineNumbers || !activeLineNumber) return this;
            var defaults = defaults(view);
            return new Options(bracketPair, selectionMatches, cursorColumn,
                defaults.activeLineNumber, defaults.lineNumbers);
        }
    }

    public TextViewPreferences {
        Objects.requireNonNull(uiSymbols);
        editor = Objects.requireNonNull(editor).validated(View.EDITOR);
        markdown = Objects.requireNonNull(markdown).validated(View.MARKDOWN);
        diff = Objects.requireNonNull(diff).validated(View.DIFF);
    }
    public Options forView(View view) {
        return switch (view) { case EDITOR -> editor; case MARKDOWN -> markdown; case DIFF -> diff; };
    }
    public TextViewPreferences with(View view, Options options) {
        return new TextViewPreferences(view == View.EDITOR ? options : editor,
            view == View.MARKDOWN ? options : markdown, view == View.DIFF ? options : diff, uiSymbols);
    }
    public TextViewPreferences withUiSymbols(UiSymbols symbols) {
        return new TextViewPreferences(editor, markdown, diff, symbols);
    }
    public static Options defaults(View view) {
        return switch (view) {
            case EDITOR -> new Options(true, true, false, true, true);
            case MARKDOWN -> new Options(false, false, false, false, false);
            case DIFF -> new Options(false, false, true, true, true);
        };
    }
    public static TextViewPreferences defaults() {
        return new TextViewPreferences(defaults(View.EDITOR), defaults(View.MARKDOWN), defaults(View.DIFF));
    }
    public static TextViewPreferences fromLegacy(boolean activeLineNumber, boolean selectionMatches) {
        return defaults().with(View.EDITOR, defaults(View.EDITOR)
            .with(Feature.ACTIVE_LINE_NUMBER, activeLineNumber).with(Feature.SELECTION_MATCHES, selectionMatches));
    }
}
