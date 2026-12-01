package dev.tuink.markdown;

import dev.tuink.editor.document.TextPosition;
import java.util.List;
import java.util.Objects;

/** Complete edit semantics, kept separately from the deliberately smaller display projection. */
public record MarkdownEditStructure(List<Node> nodes, List<Container> containers) {
    public MarkdownEditStructure { nodes = List.copyOf(nodes); containers = List.copyOf(containers); }
    /** Preorder with explicit child counts retains ownership, including invisible reference definitions. */
    public record Node(String kind, List<Value> attributes, int children) {
        public Node { Objects.requireNonNull(kind); attributes = List.copyOf(attributes); if (children < 0) throw new IllegalArgumentException(); }
    }
    /** Absent and explicitly empty attributes remain different. */
    public record Value(String text) {}
    /** These are lexical marker columns, not the enclosing block's source range. Tabs use CommonMark's four columns. */
    public record Marker(TextPosition position, int column, int prefixColumns, int prefixUnits) {
        public Marker {
            Objects.requireNonNull(position);
            if (column < prefixColumns || prefixColumns < 0 || prefixUnits < 0) throw new IllegalArgumentException("Invalid Markdown marker");
        }
    }
    public record Container(List<Marker> items) { public Container { items = List.copyOf(items); } }
}
