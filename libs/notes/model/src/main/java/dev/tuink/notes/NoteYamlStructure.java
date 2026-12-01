package dev.tuink.notes;

import java.time.Instant;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;
import org.snakeyaml.engine.v2.common.FlowStyle;
import org.snakeyaml.engine.v2.nodes.*;

/** Semantic postconditions for surgical edits, including fields unknown to the Notes schema. */
final class NoteYamlStructure {
    private sealed interface Value permits Scalar, Sequence, Mapping {}
    private record Scalar(String tag, String text) implements Value {}
    private record Sequence(String tag, List<Value> values) implements Value {}
    private record Pair(Value key, Value value) {}
    private record Mapping(String tag, List<Pair> values) implements Value {}

    record Metadata(String tag, Map<String, Value> fields) {
        Metadata { fields = Map.copyOf(fields); }
        Metadata changed(Map<String, Object> changes) {
            var result = new LinkedHashMap<>(fields);
            changes.forEach((key, value) -> {
                if (value == null) result.remove(key);
                else result.put(key, intended(value));
            });
            return new Metadata(tag, result);
        }
    }

    private NoteYamlStructure() {}
    static Metadata empty() { return new Metadata(Tag.MAP.getValue(), Map.of()); }
    static boolean editable(MappingNode root) {
        return root.getFlowStyle() == FlowStyle.BLOCK && root.getTag().equals(Tag.MAP);
    }
    static Metadata capture(MappingNode root) {
        var fields = new LinkedHashMap<String, Value>();
        for (var entry : root.getValue())
            fields.put(((ScalarNode) entry.getKeyNode()).getValue(), value(entry.getValueNode()));
        return new Metadata(root.getTag().getValue(), fields);
    }
    private static Value value(Node node) {
        String tag = node.getTag().getValue();
        if (node instanceof ScalarNode scalar) return new Scalar(tag, scalar.getValue());
        if (node instanceof SequenceNode sequence)
            return new Sequence(tag, sequence.getValue().stream().map(NoteYamlStructure::value).toList());
        if (node instanceof MappingNode mapping)
            return new Mapping(tag, mapping.getValue().stream()
                .map(pair -> new Pair(value(pair.getKeyNode()), value(pair.getValueNode()))).toList());
        throw new IllegalArgumentException("Unsupported YAML value");
    }
    private static Value intended(Object value) {
        if (value instanceof String text) return new Scalar(Tag.STR.getValue(), text);
        if (value instanceof Boolean flag) return new Scalar(Tag.BOOL.getValue(), flag.toString());
        if (value instanceof Instant instant) return new Scalar(Tag.STR.getValue(),
            new DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(instant));
        if (value instanceof List<?> items)
            return new Sequence(Tag.SEQ.getValue(), items.stream().map(NoteYamlStructure::intended).toList());
        throw new IllegalArgumentException("Unsupported metadata value");
    }
}
