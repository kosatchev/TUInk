package dev.tuink.notes;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.lowlevel.Compose;
import org.snakeyaml.engine.v2.nodes.MappingNode;
import org.snakeyaml.engine.v2.nodes.Node;
import org.snakeyaml.engine.v2.nodes.NodeTuple;
import org.snakeyaml.engine.v2.nodes.ScalarNode;
import org.snakeyaml.engine.v2.nodes.SequenceNode;
import org.snakeyaml.engine.v2.nodes.Tag;
import org.snakeyaml.engine.v2.schema.CoreSchema;

/** Bounded frontmatter decoding and surgical edits; the original body and unknown fields are retained. */
public final class NoteDocument {
    public static final int MAX_FRONTMATTER_UNITS = 64 * 1024;
    private static final int MAX_NODES = 8_192, MAX_DEPTH = 64;
    private static final List<String> FIELDS = List.of("title", "tags", "created", "modified", "favorited", "deleted", "attachments");
    private static final DateTimeFormatter DATE = new DateTimeFormatterBuilder().appendInstant(3).toFormatter();

    /** Half-open UTF-16 offsets in the full original document, including any initial BOM. */
    public record Span(int start, int end) {
        public Span {
            if (start < 0 || end < start) throw new IllegalArgumentException("Invalid note span");
        }
    }
    private record Line(int start, int end, int next) {}
    private record Property(Span key, Span value) {}
    private record Heading(String value, Span span) {}
    private final String raw, newline;
    private final NoteMetadata metadata;
    private final List<String> warnings;
    private final boolean editable;
    private final int bom, yamlStart, yamlEnd, bodyStart, bodyStartLine;
    private final Span frontmatter;
    private final Map<String, Property> properties;
    private final Heading heading;
    private final TitleProjection title;

    private NoteDocument(String raw, String fileName) {
        this.raw = Objects.requireNonNull(raw, "raw");
        Objects.requireNonNull(fileName, "fileName");
        bom = raw.startsWith("\uFEFF") ? 1 : 0;
        newline = newline(raw);
        var warnings = new ArrayList<String>();
        var properties = new LinkedHashMap<String, Property>();
        NoteMetadata metadata = NoteMetadata.empty();
        int yamlStart = -1, yamlEnd = -1, bodyStart = bom, bodyLine = 0;
        Span frontmatter = null;
        boolean editable = true;
        if (raw.startsWith("---", bom) && (raw.length() == bom + 3 || raw.charAt(bom + 3) == '\r' || raw.charAt(bom + 3) == '\n')) {
            Line first = line(raw, bom);
            yamlStart = first.next();
            Line closing = null;
            int offset = first.next(), lines = 1;
            while (offset < raw.length() && offset - yamlStart <= MAX_FRONTMATTER_UNITS) {
                Line current = line(raw, offset, Math.min(raw.length(), yamlStart + MAX_FRONTMATTER_UNITS + 4));
                if (current.end() - yamlStart > MAX_FRONTMATTER_UNITS + 3) break;
                if (raw.substring(current.start(), current.end()).equals("---")) { closing = current; break; }
                if (current.next() == offset) break;
                offset = current.next(); lines++;
            }
            if (closing == null || closing.start() - yamlStart > MAX_FRONTMATTER_UNITS) {
                editable = false;
                warnings.add("Frontmatter is unclosed or exceeds the 64 Ki UTF-16 metadata limit; automatic edits are disabled");
            } else {
                yamlEnd = closing.start(); bodyStart = closing.next();
                bodyLine = lines + (closing.next() > closing.end() ? 1 : 0);
                frontmatter = new Span(bom, bodyStart);
                String yaml = raw.substring(yamlStart, yamlEnd);
                try {
                    var settings = LoadSettings.builder().setUseMarks(true).setAllowDuplicateKeys(false)
                        .setMaxAliasesForCollections(0).setCodePointLimit(MAX_FRONTMATTER_UNITS).setSchema(new CoreSchema()).build();
                    Optional<Node> composed = new Compose(settings).composeString(yaml);
                    if (composed.isPresent()) {
                        if (!(composed.get() instanceof MappingNode mapping))
                            throw new IllegalArgumentException("Frontmatter must be a mapping");
                        validateTree(mapping, new IdentityHashMap<>(), 0, new int[1]);
                        var values = new LinkedHashMap<String, Node>();
                        for (NodeTuple entry : mapping.getValue()) {
                            ScalarNode key = (ScalarNode) entry.getKeyNode();
                            Node value = entry.getValueNode();
                            String name = key.getValue();
                            values.put(name, value);
                            int valueEnd = value instanceof SequenceNode sequence && !sequence.getValue().isEmpty()
                                && raw.charAt(yamlStart + utf16(yaml, value.getStartMark().orElseThrow().getIndex())) == '-'
                                ? sequence.getValue().get(sequence.getValue().size() - 1).getEndMark().orElseThrow().getIndex()
                                : value.getEndMark().orElseThrow().getIndex();
                            int start = yamlStart + utf16(yaml, value.getStartMark().orElseThrow().getIndex());
                            properties.put(name, new Property(
                                new Span(yamlStart + utf16(yaml, key.getStartMark().orElseThrow().getIndex()),
                                    yamlStart + utf16(yaml, key.getEndMark().orElseThrow().getIndex())),
                                new Span(start, yamlStart + utf16(yaml, valueEnd))));
                        }
                        metadata = decode(values, warnings);
                        if (!warnings.isEmpty()) editable = false;
                        if (yaml.stripLeading().startsWith("{")) {
                            editable = false;
                            warnings.add("Flow-style frontmatter mappings require manual editing");
                        }
                    }
                } catch (RuntimeException | StackOverflowError invalid) {
                    editable = false; properties.clear();
                    warnings.add("Invalid or unsupported YAML frontmatter; automatic edits are disabled");
                }
            }
        }
        this.yamlStart = yamlStart; this.yamlEnd = yamlEnd;
        this.bodyStart = bodyStart; bodyStartLine = bodyLine;
        this.frontmatter = frontmatter;
        this.metadata = metadata;
        this.warnings = List.copyOf(warnings); this.properties = Map.copyOf(properties);
        this.editable = editable;
        heading = firstHeading(raw, bodyStart);
        if (metadata.title() != null && !metadata.title().isBlank()) {
            Property property = properties.get("title");
            title = new TitleProjection(metadata.title().strip(), TitleProjection.Origin.YAML,
                property == null ? Optional.empty() : Optional.of(property.value()));
        } else if (heading != null) {
            title = new TitleProjection(heading.value(), TitleProjection.Origin.H1, Optional.of(heading.span()));
        } else {
            String name = fileName.replace('\\', '/');
            name = name.substring(name.lastIndexOf('/') + 1);
            int extension = name.lastIndexOf('.');
            if (extension > 0) name = name.substring(0, extension);
            title = new TitleProjection(name.isBlank() ? "Untitled" : name, TitleProjection.Origin.FILE, Optional.empty());
        }
    }

    public static NoteDocument parse(String raw, String fileName) { return new NoteDocument(raw, fileName); }
    public String raw() { return raw; }
    public NoteMetadata metadata() { return metadata; }
    public String effectiveTitle() { return title.value(); }
    public TitleProjection titleProjection() { return title; }
    public List<String> warnings() { return warnings; }
    public boolean editableMetadata() { return editable; }
    public Optional<Span> frontmatterRange() { return Optional.ofNullable(frontmatter); }
    public int bodyStart() { return bodyStart; }
    public int bodyStartLine() { return bodyStartLine; }
    public Span bodyRange() { return new Span(bodyStart, raw.length()); }

    /** Only changed known values are replaced; unchanged presentation and unknown properties stay byte-for-byte. */
    public NotePatch patch(NoteMetadata desired) {
        Objects.requireNonNull(desired, "desired");
        if (!editable) throw new IllegalStateException("Cannot automatically edit invalid or unsupported frontmatter");
        var changes = new LinkedHashMap<String, Object>();
        if (!Objects.equals(metadata.title(), desired.title())) changes.put("title", desired.title());
        if (!metadata.tags().equals(desired.tags())) changes.put("tags", desired.tags());
        if (!sameDate(metadata.created(), desired.created())) changes.put("created", desired.created());
        if (!sameDate(metadata.modified(), desired.modified())) changes.put("modified", desired.modified());
        if (metadata.favorited() != desired.favorited()) changes.put("favorited", desired.favorited());
        if (metadata.deleted() != desired.deleted()) changes.put("deleted", desired.deleted());
        if (!metadata.attachments().equals(desired.attachments())) changes.put("attachments", desired.attachments());
        var edits = new ArrayList<NotePatch.Edit>();
        var additions = new StringBuilder();
        for (String name : FIELDS) {
            if (!changes.containsKey(name)) continue;
            Object value = changes.get(name);
            Property property = properties.get(name);
            if (property == null) {
                if (value != null) additions.append(name).append(": ").append(render(value)).append(newline);
            } else if (value == null) {
                int end = property.value().end();
                if (end > 0 && (raw.charAt(end - 1) == '\n' || raw.charAt(end - 1) == '\r')) end--;
                edits.add(new NotePatch.Edit(lineStart(raw, property.key().start()), line(raw, end).next(), ""));
            } else {
                String replacement = render(value);
                if (property.value().end() > property.value().start()
                    && (raw.charAt(property.value().end() - 1) == '\n' || raw.charAt(property.value().end() - 1) == '\r'))
                    replacement += newline;
                if (property.value().start() == property.value().end() && property.value().start() > 0
                    && raw.charAt(property.value().start() - 1) == ':') replacement = " " + replacement;
                edits.add(new NotePatch.Edit(property.value().start(), property.value().end(), replacement));
            }
        }
        if (!additions.isEmpty()) {
            if (frontmatter == null) edits.add(new NotePatch.Edit(bom, bom, "---" + newline + additions + "---" + newline));
            else edits.add(new NotePatch.Edit(yamlEnd, yamlEnd, additions.toString()));
        }
        if (changes.containsKey("title") && desired.title() != null && !desired.title().isBlank()
            && desired.title().indexOf('\n') < 0 && desired.title().indexOf('\r') < 0
            && heading != null && heading.value().equals(effectiveTitle())) {
            String replacement = desired.title().strip();
            for (int index = 0; index < edits.size(); index++) {
                NotePatch.Edit edit = edits.get(index);
                if (edit.start() == heading.span().start() && edit.start() == edit.end()) {
                    replacement = edit.text() + replacement;
                    edits.remove(index); break;
                }
            }
            edits.add(new NotePatch.Edit(heading.span().start(), heading.span().end(), replacement));
        }
        return new NotePatch(edits);
    }

    public NotePatch patchModified(Instant modified) {
        return patch(metadata.withModified(Objects.requireNonNull(modified, "modified")));
    }

    private static NoteMetadata decode(Map<String, Node> values, List<String> warnings) {
        return new NoteMetadata(string(values.get("title"), "title", warnings),
            strings(values.get("tags"), "tags", warnings), date(values.get("created"), "created", warnings),
            date(values.get("modified"), "modified", warnings), bool(values.get("favorited"), "favorited", warnings),
            bool(values.get("deleted"), "deleted", warnings), strings(values.get("attachments"), "attachments", warnings));
    }

    private static String string(Node node, String field, List<String> warnings) {
        if (node == null || node.getTag().equals(Tag.NULL)) return null;
        if (node instanceof ScalarNode scalar && node.getTag().equals(Tag.STR)) return scalar.getValue();
        warnings.add("Property '" + field + "' must be a string"); return null;
    }
    private static List<String> strings(Node node, String field, List<String> warnings) {
        if (node == null || node.getTag().equals(Tag.NULL)) return List.of();
        if (node instanceof SequenceNode sequence) {
            var strings = new ArrayList<String>();
            for (Node value : sequence.getValue()) {
                if (!(value instanceof ScalarNode scalar) || !value.getTag().equals(Tag.STR)) {
                    warnings.add("Property '" + field + "' must contain only strings"); return List.of();
                }
                if (field.equals("tags") && !NoteMetadata.validTagDepth(scalar.getValue())) {
                    warnings.add("Property 'tags' must not exceed " + NoteMetadata.MAX_TAG_LEVELS + " slash-separated levels");
                    return List.of();
                }
                strings.add(scalar.getValue());
            }
            return List.copyOf(strings);
        }
        warnings.add("Property '" + field + "' must be a string list"); return List.of();
    }
    private static Instant date(Node node, String field, List<String> warnings) {
        String value = string(node, field, warnings);
        if (value == null) return null;
        try { return Instant.parse(value); }
        catch (RuntimeException invalid) { warnings.add("Property '" + field + "' must be an ISO 8601 timestamp"); return null; }
    }
    private static boolean bool(Node node, String field, List<String> warnings) {
        if (node == null || node.getTag().equals(Tag.NULL)) return false;
        if (node instanceof ScalarNode scalar && node.getTag().equals(Tag.BOOL))
            return Boolean.parseBoolean(scalar.getValue());
        warnings.add("Property '" + field + "' must be a boolean"); return false;
    }

    private static void validateTree(Node node, IdentityHashMap<Node, Boolean> visited, int depth, int[] nodes) {
        if (depth > MAX_DEPTH || ++nodes[0] > MAX_NODES || visited.put(node, Boolean.TRUE) != null
            || node.getAnchor().isPresent()) throw new IllegalArgumentException("Unsupported YAML structure");
        if (node instanceof MappingNode mapping) {
            Set<String> keys = new HashSet<>();
            for (NodeTuple entry : mapping.getValue()) {
                if (!(entry.getKeyNode() instanceof ScalarNode key) || !key.getTag().equals(Tag.STR)
                    || !keys.add(key.getValue())) throw new IllegalArgumentException("Invalid or duplicate mapping key");
                validateTree(entry.getValueNode(), visited, depth + 1, nodes);
            }
        } else if (node instanceof SequenceNode sequence) {
            for (Node child : sequence.getValue()) validateTree(child, visited, depth + 1, nodes);
        }
    }

    private static boolean sameDate(Instant left, Instant right) {
        return left == null || right == null ? left == right
            : left.truncatedTo(ChronoUnit.MILLIS).equals(right.truncatedTo(ChronoUnit.MILLIS));
    }

    private static String render(Object value) {
        if (value instanceof String text) return quote(text);
        if (value instanceof Instant instant) return quote(DATE.format(instant));
        if (value instanceof Boolean bool) return bool.toString();
        if (value instanceof List<?> list) return "[" + String.join(", ", list.stream().map(item -> quote((String) item)).toList()) + "]";
        throw new IllegalArgumentException("Unsupported note value");
    }
    private static String quote(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (character < 32 || character == 127) out.append(String.format("\\u%04x", (int) character));
                    else out.append(character);
                }
            }
        }
        return out.append('"').toString();
    }

    /** SnakeYAML marks count Unicode code points; document edits use Java UTF-16 offsets. */
    private static int utf16(String yaml, int codePoints) { return yaml.offsetByCodePoints(0, codePoints); }
    private static String newline(String raw) {
        for (int index = 0; index < raw.length(); index++) {
            if (raw.charAt(index) == '\r') return index + 1 < raw.length() && raw.charAt(index + 1) == '\n' ? "\r\n" : "\r";
            if (raw.charAt(index) == '\n') return "\n";
        }
        return "\n";
    }
    private static Line line(String raw, int start) {
        return line(raw, start, raw.length());
    }
    private static Line line(String raw, int start, int limit) {
        int end = start;
        while (end < limit && raw.charAt(end) != '\r' && raw.charAt(end) != '\n') end++;
        int next = end;
        if (next < limit && raw.charAt(next++) == '\r' && next < limit && raw.charAt(next) == '\n') next++;
        return new Line(start, end, next);
    }
    private static int lineStart(String raw, int offset) {
        while (offset > 0 && raw.charAt(offset - 1) != '\n' && raw.charAt(offset - 1) != '\r') offset--;
        return offset;
    }

    private static Heading firstHeading(String raw, int bodyStart) {
        char fence = 0;
        int fenceLength = 0;
        Heading previous = null;
        for (int offset = bodyStart; offset < raw.length();) {
            Line line = line(raw, offset); offset = line.next();
            String text = raw.substring(line.start(), line.end());
            int indent = 0;
            while (indent < text.length() && text.charAt(indent) == ' ') indent++;
            String content = text.substring(indent);
            if (indent >= 4 || content.startsWith("\t")) { previous = null; continue; }
            char marker = content.isEmpty() ? 0 : content.charAt(0);
            int run = 0;
            while (run < content.length() && content.charAt(run) == marker) run++;
            if ((marker == '`' || marker == '~') && run >= 3) {
                if (fence == 0) { fence = marker; fenceLength = run; }
                else if (marker == fence && run >= fenceLength && content.substring(run).isBlank()) fence = 0;
                previous = null; continue;
            }
            if (fence != 0) continue;
            if (content.startsWith("#") && (content.length() == 1 || Character.isWhitespace(content.charAt(1)))) {
                int start = indent + 1;
                while (start < text.length() && Character.isWhitespace(text.charAt(start))) start++;
                int end = text.length();
                while (end > start && Character.isWhitespace(text.charAt(end - 1))) end--;
                int hash = end;
                while (hash > start && text.charAt(hash - 1) == '#') hash--;
                if (hash > start && hash < end && Character.isWhitespace(text.charAt(hash - 1))) {
                    end = hash;
                    while (end > start && Character.isWhitespace(text.charAt(end - 1))) end--;
                }
                if (end > start) return new Heading(text.substring(start, end), new Span(line.start() + start, line.start() + end));
            }
            if (previous != null && content.matches("=+[ \\t]*")) return previous;
            previous = content.isBlank() ? null : new Heading(content.strip(),
                new Span(line.start() + indent, line.end() - (content.length() - content.stripTrailing().length())));
        }
        return null;
    }
}
