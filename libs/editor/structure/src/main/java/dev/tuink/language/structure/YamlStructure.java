package dev.tuink.language.structure;

import dev.tuink.editor.document.*;
import dev.tuink.editor.language.IndentationAssessment;
import java.io.IOException;
import java.util.*;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.lowlevel.Compose;
import org.snakeyaml.engine.v2.api.lowlevel.Parse;
import org.snakeyaml.engine.v2.common.FlowStyle;
import org.snakeyaml.engine.v2.nodes.*;

/** YAML owns its collection columns and scalar values; no Python indentation heuristic is used as proof. */
final class YamlStructure {
    private final DocumentSnapshot source;
    private final TextReadOperation operation;
    private final Map<Integer, IndentationAssessment.PrefixAnchor> prefixes = new HashMap<>();
    private final IdentityHashMap<Node, Integer> seen = new IdentityHashMap<>();
    private final ArrayList<Object> events = new ArrayList<>();

    private YamlStructure(DocumentSnapshot source, TextReadOperation operation) { this.source = source; this.operation = operation; }
    static IndentationAssessment assess(ImmutableLineSource source, TextReadOperation operation) throws IOException {
        var parsed = read(source, operation);
        var expected = List.copyOf(parsed.events);
        return IndentationAssessment.complete(parsed.prefixes, (candidate, stop) -> {
            var result = read(candidate, stop);
            if (!expected.equals(result.events)) throw new IOException("YAML structure or scalar values would change; indentation was kept");
        });
    }
    private static YamlStructure read(ImmutableLineSource lines, TextReadOperation operation) throws IOException {
        var source = StructureInput.capture(lines, operation);
        var result = new YamlStructure(source, operation);
        var text = new StringBuilder();
        for (int row = 0; row < source.lineCount(); row++) {
            operation.checkCancelled(); if (row > 0) text.append('\n'); text.append(source.lineText(row));
        }
        var settings = LoadSettings.builder().setUseMarks(true).setAllowDuplicateKeys(false)
            .setMaxAliasesForCollections(64).setCodePointLimit(StructureInput.MAX_UNITS).build();
        String input = text.toString();
        try {
            // The streaming pass admits node/depth allocation before Compose builds its object graph.
            int nodes = 0, depth = 0;
            for (var event : new Parse(settings).parseString(input)) {
                operation.checkCancelled();
                switch (event.getEventId()) {
                    case MappingStart, SequenceStart -> {
                        if (++depth > StructureInput.MAX_DEPTH || ++nodes > StructureInput.MAX_NODES)
                            throw new StructureInput.Limit("YAML structure analysis exceeds its depth or node limit");
                    }
                    case MappingEnd, SequenceEnd -> depth--;
                    case Scalar, Alias -> {
                        if (++nodes > StructureInput.MAX_NODES)
                            throw new StructureInput.Limit("YAML structure analysis exceeds its node limit");
                    }
                    default -> { }
                }
            }
            for (Node root : new Compose(settings).composeAllFromString(input)) {
                result.events.add("document"); result.visit(root, 0);
            }
        } catch (org.snakeyaml.engine.v2.exceptions.YamlEngineException failure) {
            operation.checkCancelled();
            throw new StructureInput.Invalid("Cannot establish complete YAML structure: " + failure.getMessage(), failure);
        }
        operation.checkCancelled(); return result;
    }
    private void visit(Node node, int depth) throws IOException {
        operation.checkCancelled();
        if (depth > StructureInput.MAX_DEPTH || seen.size() >= StructureInput.MAX_NODES)
            throw new StructureInput.Limit("YAML structure analysis exceeds its depth or node limit");
        Integer earlier = seen.get(node);
        if (earlier != null) { events.add(List.of("alias", earlier)); return; }
        seen.put(node, seen.size());
        events.add(node.getTag().getValue());
        if (node instanceof ScalarNode scalar) events.add(List.of("scalar", scalar.getValue()));
        else if (node instanceof SequenceNode sequence) {
            events.add(List.of("sequence", sequence.getValue().size()));
            for (Node child : sequence.getValue()) {
                if (sequence.getFlowStyle() == FlowStyle.BLOCK) anchor(sequence, child, true);
                visit(child, depth + 1);
            }
        } else if (node instanceof MappingNode mapping) {
            events.add(List.of("mapping", mapping.getValue().size()));
            for (NodeTuple pair : mapping.getValue()) {
                if (mapping.getFlowStyle() == FlowStyle.BLOCK) anchor(mapping, pair.getKeyNode(), false);
                visit(pair.getKeyNode(), depth + 1); visit(pair.getValueNode(), depth + 1);
            }
        } else throw new StructureInput.Unsupported("Unsupported YAML node prevents indentation conversion");
    }
    private void anchor(Node collection, Node entry, boolean sequence) {
        var start = collection.getStartMark().orElseThrow(); var position = entry.getStartMark().orElseThrow();
        int row = position.getLine(), prefix = StructureInput.prefix(source, row);
        int column = start.getColumn();
        if (column != prefix || row <= start.getLine()) return;
        var line = source.lineText(row);
        if (sequence && (prefix >= line.length() || line.charAt(prefix) != '-')) return;
        if (!sequence && position.getColumn() != prefix) return;
        prefixes.put(row, new IndentationAssessment.PrefixAnchor(start.getLine(), column - StructureInput.prefix(source, start.getLine())));
    }
}
