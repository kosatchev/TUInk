package dev.tuink.tui;

import dev.tuink.editor.language.LanguageNavigation.Symbol;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** Searchable document-local symbol choices use the existing read-only list presentation. */
final class LanguageSymbolsTab extends GitTextTab {
    private final Path path;
    private final List<Symbol> symbols;
    private final Consumer<Symbol> navigate;
    private final boolean limited;

    LanguageSymbolsTab(Path path, List<Symbol> symbols, boolean limited, Consumer<String> copy, Consumer<Symbol> navigate) {
        super(-1, copy);
        this.path = path; this.symbols = List.copyOf(symbols); this.navigate = navigate; this.limited = limited;
    }
    @Override public String qualifier() { return "Document symbols"; }
    @Override public Path captionPath() { return path; }
    @Override int rowCount() { return symbols.size(); }
    @Override String rowLabel(int index) {
        var symbol = symbols.get(index);
        return (symbol.position().line() + 1) + "  " + symbol.kind() + "  " + symbol.name();
    }
    @Override String status() { return dev.tuiframe.text.UiSymbols.label("Enter Go to symbol · Ctrl+F Find" + (limited ? " · Analysis limit reached" : "")); }
    @Override boolean canActivate() { return !symbols.isEmpty(); }
    @Override void activate(int index) { if (index >= 0 && index < symbols.size()) navigate.accept(symbols.get(index)); }
}
