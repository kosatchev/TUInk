package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.format.*;
import dev.tuink.verification.SemanticCorpus;
import dev.tuink.verification.Counterexamples;
import java.io.IOException;
import java.util.*;
import org.commonmark.node.*;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.junit.jupiter.api.Test;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

/** Independent oracles: these checks never use the converter's lexical/relationship validator. */
class SemanticIndentationCorpusTest {
    private static final List<org.commonmark.Extension> EXTENSIONS = List.of(TablesExtension.create(), StrikethroughExtension.create(), TaskListItemsExtension.create());
    private static DocumentFormatSpec spec(int source, int target) {
        return new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, source, target);
    }
    @Test void yamlValuesSurviveEveryAdmittedConversion() throws Exception {
        var yaml = new Load(LoadSettings.builder().build()); int accepted = 0;
        for (var sample : SemanticCorpus.yaml()) for (int source : List.of(0, 2)) for (int target : List.of(1, 2, 3, 4, 8)) {
            Object before = yaml.loadFromString(sample.text());
            List<String> after;
            try { after = IndentationActionsTest.apply("data.yaml", List.of(sample.text().split("\n", -1)), spec(source, target)); }
            catch (IOException restricted) { continue; }
            accepted++;
            Object actual = assertDoesNotThrow(() -> yaml.loadFromString(String.join("\n", after)), sample.id());
            assertEquals(before, actual, sample.id() + " · " + source + " -> " + target + "\n" + String.join("\n", after));
        }
        assertTrue(accepted >= 400, "Known supported YAML must remain usable; refusing everything is not preservation");
    }
    @Test void compactYamlContainersKeepTheirFixedMarkerOffsets() throws Exception {
        assertEquals(List.of("- a:", "  b: 2"), IndentationActionsTest.apply("data.yaml", List.of("- a:", "  b: 2"), spec(2, 4)));
        assertEquals(List.of("root:", "    - a: 1", "      b: 2"),
            IndentationActionsTest.apply("data.yaml", List.of("root:", "  - a: 1", "    b: 2"), spec(2, 4)));
        assertEquals(List.of("- - one", "  - two"), IndentationActionsTest.apply("data.yaml", List.of("- - one", "  - two"), spec(2, 4)));
    }
    @Test void seededContainerCombinationsPreserveYamlValues() throws Exception {
        long seed = Long.getLong("tuink.structure.seed", 0x5455494e4bL);
        var random = new Random(seed); var yaml = new Load(LoadSettings.builder().build());
        var templates = SemanticCorpus.yaml().stream().filter(sample -> !sample.id().equals("documents")).toList();
        int accepted = 0;
        for (int variant = 0; variant < 128; variant++) {
            var template = templates.get(random.nextInt(templates.size()));
            String text = template.text();
            for (int depth = random.nextInt(4); depth > 0; depth--)
                text = "wrapper" + depth + ":\n  " + text.replace("\n", "\n  ");
            var lines = List.of(text.split("\n", -1));
            Object expected = yaml.loadFromString(text);
            int target = List.of(1, 3, 4, 8).get(random.nextInt(4)); List<String> result;
            try { result = IndentationActionsTest.apply("data.yaml", lines, spec(2, target)); }
            catch (IOException restricted) { continue; }
            accepted++;
            Object actual;
            try { actual = yaml.loadFromString(String.join("\n", result)); }
            catch (RuntimeException invalid) { fail(counterexample(yaml, lines, target, seed, variant), invalid); return; }
            if (!Objects.equals(expected, actual)) fail(counterexample(yaml, lines, target, seed, variant));
        }
        assertTrue(accepted >= 80, "Generated supported inputs must remain usable · seed=" + seed);
    }
    private static String counterexample(Load yaml, List<String> lines, int target, long seed, int variant) {
        var reduced = Counterexamples.minimize(lines, candidate -> {
            Object expected;
            try { expected = yaml.loadFromString(String.join("\n", candidate)); }
            catch (RuntimeException invalidInput) { return false; }
            List<String> result;
            try { result = IndentationActionsTest.apply("data.yaml", candidate, spec(2, target)); }
            catch (Exception refused) { return false; }
            try { return !Objects.equals(expected, yaml.loadFromString(String.join("\n", result))); }
            catch (RuntimeException invalidOutput) { return true; }
        });
        return "seed=" + seed + " variant=" + variant + " target=" + target + "\nMinimal counterexample:\n" + String.join("\n", reduced);
    }
    @Test void markdownBlockTreesSurviveEveryAdmittedConversion() throws Exception {
        int accepted = 0;
        for (var sample : SemanticCorpus.markdownIndentation()) for (int target : List.of(1, 2, 3, 4, 8)) {
            var expected = markdown(sample.text()); List<String> after;
            try { after = IndentationActionsTest.apply("note.md", List.of(sample.text().split("\n", -1)), spec(2, target)); }
            catch (IOException restricted) { continue; }
            accepted++;
            assertEquals(expected, markdown(String.join("\n", after)), sample.id() + " · 2 -> " + target);
        }
        assertTrue(accepted >= 90, "Supported Markdown transformations must remain admitted");
    }
    @Test void markdownQuotesFollowTheirContainerAndCompactListsKeepSiblings() throws Exception {
        assertEquals(List.of("- - one", "  - two"), IndentationActionsTest.apply("note.md", List.of("- - one", "  - two"), spec(2, 4)));
        assertEquals(List.of("- root", "    - child", "      > quote", "      > next"),
            IndentationActionsTest.apply("note.md", List.of("- root", "  - child", "    > quote", "    > next"), spec(2, 4)));
    }
    @Test void sourceRangesAreNotTreatedAsListMarkerColumns() throws Exception {
        var before = List.of("  - root", "- tail");
        var after = IndentationActionsTest.apply("note.md", before, spec(2, 1));
        assertEquals(markdown(String.join("\n", before)), markdown(String.join("\n", after)));
    }
    @Test void movingAnInvisibleDefinitionCannotChangeListTightness() {
        assertThrows(IOException.class, () -> IndentationActionsTest.apply("note.md",
            List.of("- root", "   - child", "", "    [label]: <target.md>"), spec(2, 1)));
    }
    @Test void oracleDetectsChangesToPropertiesThatDoNotAppearInVisibleText() {
        assertNotEquals(markdown("- a\n- b"), markdown("- a\n\n- b"));
        assertNotEquals(markdown("[unused]: first.md"), markdown("[unused]: second.md"));
        assertNotEquals(markdown("- [ ] task"), markdown("- [x] task"));
        assertNotEquals(markdown("| a |\n| :- |"), markdown("| a |\n| -: |"));
    }
    @Test void seededMarkdownPrefixesPreserveHtmlAndCompleteReferenceDefinitions() throws Exception {
        long seed = Long.getLong("tuink.structure.seed", 0x5455494e4bL);
        int variants = Integer.getInteger("tuink.structure.variants", 6);
        assertTrue(variants >= 1 && variants <= 100);
        var random = new Random(seed); int accepted = 0;
        for (var sample : SemanticCorpus.markdownIndentation()) for (int variant = 0; variant < variants; variant++) {
            var lines = new ArrayList<>(List.of(sample.text().split("\n", -1)));
            if (variant > 0) for (int edits = 1 + random.nextInt(3); edits > 0; edits--) {
                int row = random.nextInt(lines.size()); String line = lines.get(row); int end = 0;
                while (end < line.length() && line.charAt(end) == ' ') end++;
                lines.set(row, " ".repeat(random.nextInt(11)) + line.substring(end));
            }
            var expected = markdown(String.join("\n", lines));
            for (int target : List.of(1, 2, 3, 4, 8)) {
                List<String> after;
                try { after = IndentationActionsTest.apply("note.md", lines, spec(2, target)); }
                catch (IOException unsupported) { continue; }
                accepted++;
                if (!expected.equals(markdown(String.join("\n", after)))) {
                    var reduced = Counterexamples.minimize(lines, candidate -> {
                        try { return !markdown(String.join("\n", candidate)).equals(markdown(String.join("\n", IndentationActionsTest.apply("note.md", candidate, spec(2, target))))); }
                        catch (IOException unsupported) { return false; } catch (Exception failure) { throw new AssertionError(failure); }
                    });
                    fail("seed=" + seed + " sample=" + sample.id() + " variant=" + variant + " target=" + target + "\n" + String.join("\n", reduced));
                }
            }
        }
        assertTrue(accepted >= 80, "Known supported Markdown must stay usable; seed=" + seed);
    }
    private static List<Object> markdown(String text) {
        var result = new ArrayList<Object>(); Node root = Parser.builder().extensions(EXTENSIONS).build().parse(text);
        result.add(HtmlRenderer.builder().extensions(EXTENSIONS).build().render(root));
        for (Node node = root; node != null;) {
            result.add(node.getClass().getSimpleName());
            if (node instanceof Text t) result.add(t.getLiteral());
            else if (node instanceof Code c) result.add(c.getLiteral());
            else if (node instanceof FencedCodeBlock c) result.add(List.of(c.getInfo(), c.getLiteral()));
            else if (node instanceof IndentedCodeBlock c) result.add(c.getLiteral());
            else if (node instanceof HtmlBlock h) result.add(h.getLiteral());
            else if (node instanceof HtmlInline h) result.add(h.getLiteral());
            else if (node instanceof Link l) result.add(List.of(l.getDestination(), Objects.toString(l.getTitle(), "")));
            else if (node instanceof Image i) result.add(List.of(i.getDestination(), Objects.toString(i.getTitle(), "")));
            else if (node instanceof Heading h) result.add(h.getLevel());
            else if (node instanceof OrderedList l) result.add(l.getStartNumber());
            else if (node instanceof LinkReferenceDefinition d) result.add(List.of(d.getLabel(), d.getDestination(), Objects.toString(d.getTitle(), "")));
            if (node instanceof org.commonmark.node.ListBlock list) result.add(list.isTight());
            if (node.getFirstChild() != null) node = node.getFirstChild();
            else {
                while (node != null && node.getNext() == null) { result.add("end"); node = node.getParent(); }
                if (node != null) { result.add("end"); node = node.getNext(); }
            }
        }
        return result;
    }
}
