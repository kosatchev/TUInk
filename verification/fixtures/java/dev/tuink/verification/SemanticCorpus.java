package dev.tuink.verification;

import java.util.*;

/** Deterministic grammar combinations shared by independent preservation checks. */
public final class SemanticCorpus {
    public record Case(String id, String text) {}
    private SemanticCorpus() {}
    public static List<Case> yaml() {
        var cases=new ArrayList<Case>();
        cases.add(new Case("simple-map","root:\n  a: 1\n  b: 2"));
        cases.add(new Case("nested-map","root:\n  parent:\n    a: 1\n    b: 2\n  tail: end"));
        cases.add(new Case("list-map","- a: 1\n  b: 2"));
        cases.add(new Case("list-map-nested","root:\n  - a: 1\n    b: 2"));
        cases.add(new Case("list-map-key-nested","root:\n  - key:\n      child: 1\n    b: 2"));
        cases.add(new Case("list-map-empty-first","- a:\n  b: 2"));
        cases.add(new Case("list-map-several","- a: 1\n  b: 2\n- a: 3\n  b: 4"));
        cases.add(new Case("list-explicit-map","-\n  a: 1\n  b: 2"));
        cases.add(new Case("nested-lists","- - one\n  - two\n- - three\n  - four"));
        cases.add(new Case("mapping-indentless-list","root:\n- one\n- two\ntail: end"));
        cases.add(new Case("nested-indentless-list","root:\n  items:\n  - one\n  - two\n  tail: end"));
        cases.add(new Case("flow-list","root: [\n  one,\n  two\n]"));
        cases.add(new Case("flow-map","root: {\n  a: 1,\n  b: 2\n}"));
        cases.add(new Case("flow-nested-in-list","- a: {\n    b: 1,\n    c: 2\n  }\n  d: 3"));
        cases.add(new Case("plain-multiline","root:\n  message: alpha\n    beta\n    gamma\n  tail: end"));
        cases.add(new Case("single-quoted-multiline","root:\n  message: 'alpha\n    beta\n\n    gamma'\n  tail: end"));
        cases.add(new Case("double-quoted-multiline","root:\n  message: \"alpha\n    beta\n\n    gamma\"\n  tail: end"));
        cases.add(new Case("double-quoted-escaped-newline","root:\n  message: \"alpha\\\n    beta\"\n  tail: end"));
        cases.add(new Case("explicit-map-key","? key\n: value\n? other\n: second"));
        cases.add(new Case("complex-map-key","?\n  - a\n  - b\n:\n  value: yes"));
        cases.add(new Case("aliases","root:\n  defaults: &base\n    a: 1\n    b: 2\n  copy: *base"));
        cases.add(new Case("documents","---\nroot:\n  a: 1\n..."));
        cases.add(new Case("comments-and-blanks","root:\n  # comment\n\n  a: 1\n  b: 2"));
        cases.add(new Case("tab-in-literal","root:\n  text: |\n    \tliteral\n    tail\n  after: end"));
        cases.add(new Case("tab-in-quoted-fold","root:\n  text: 'first\n    \tliteral\n    last'\n  after: end"));
        for(String marker:List.of("|",">","|-",">-","|+",">+","|2",">2","|2-",">2+")) {
            cases.add(new Case("scalar-"+marker,"root:\n  text: "+marker+"\n    first\n      indented\n\n    last\n  after: end\n"));
            cases.add(new Case("list-scalar-"+marker,"- text: "+marker+"\n    first\n      indented\n\n    last\n  after: end\n"));
        }
        for(int depth=1;depth<=4;depth++) {
            String prefix="";for(int level=0;level<depth;level++)prefix+="  ".repeat(level)+"root"+level+":\n";
            String nested="  ".repeat(depth);
            cases.add(new Case("generated-list-map-depth-"+depth,prefix+nested+"- a: 1\n"+nested+"  b: 2\n"+nested+"- a: 3\n"+nested+"  b: 4"));
        }
        return List.copyOf(cases);
    }
    public static List<Case> markdownNavigation() {
        var cases=new ArrayList<Case>();
        String[] paragraphs={"", "paragraph\n", "paragraph\n\n", "> paragraph\n", "- paragraph\n"};
        for(String prefix:paragraphs)for(String marker:List.of("- ","+ ","* ","1. ","2. ","10) ","123. ","> ","- > ","> - ")) {
            cases.add(new Case("container-"+cases.size(),prefix+marker+"# Heading\n\n# Tail"));
            cases.add(new Case("setext-container-"+cases.size(),prefix+marker+"First\n"+" ".repeat(marker.length())+"second\n"+" ".repeat(marker.length())+"===\n\n# Tail"));
        }
        for(String tag:List.of("div","pre","script","style","textarea","table","span")) {
            cases.add(new Case("html-"+tag,"<"+tag+">\n# Hidden\n[x](hidden.md)\n</"+tag+">\n\n# Visible"));
            cases.add(new Case("html-quote-"+tag,"> <"+tag+">\n> # Hidden\n> [x](hidden.md)\n> </"+tag+">\n\n# Visible"));
        }
        for(String opening:List.of("```","````","~~~","~~~~","```java","```a`b"))for(String closing:List.of("```","````","~~~","    ```","``` trailing")) {
            cases.add(new Case("fence-"+cases.size(),opening+"\n# Hidden\n[x](hidden.md)\n"+closing+"\n# Visible\n\n# Tail"));
            cases.add(new Case("list-fence-"+cases.size(),"- "+opening+"\n  # Hidden\n  [x](hidden.md)\n  "+closing+"\n  # Visible\n\n# Tail"));
        }
        for(String text:List.of("", "Heading", "**Bold** and _emphasis_", "[a](bad destination)", "[a](<bad)",
            "[a](path.md \"title) rest\")", "A<!--hidden-->B", "<span>Visible</span>", "`a_b`", "\\`a_b`", "\\_raw\\_",
            "_a *b* c_", "__a_b__", "_a_ _b_", "a__b__c", "_a__b_", "___a__ b_", "[a `]` b](file.md)",
            "[a](file.md) and ![b](img.png)", "[x][known]", "[x][missing]", "[outer [inner](in.md)](out.md)",
            "[![alt](img.png)](outer.md)", "&#128; &#0; &#xD800;", "&NewLine;", "a\u00a0b", "[a](a\\(b\\).md)")) {
            cases.add(new Case("heading-inline-"+cases.size(),"# "+text+"\n# "+text+"\n# Tail\n\n[known]: known.md"));
        }
        for(String text:List.of("[go](\n target.md#part\n)", "[go\n now](target.md)", "[go][label]\n\n[label]:\n target.md",
            "[go][label]\n\n[label]: target.md\n \"title\"", "[go][Straße]\n\n[STRASSE]: target.md",
            "[go][Σ]\n\n[ς]: target.md", "[go][a\\]b]\n\n[a\\]b]: target.md",
            "[go](file.md#part)", "[go](<file with spaces.md>)", "[go](file.md \"a title\")", "[go](file.md (a title))",
            "[outer [inner](in.md)](out.md)", "[![alt](img.png)](outer.md)", "[a `]` b](file.md)",
            "`[hidden](no.md)` [visible](yes.md)", "\\[hidden](no.md)", "<!-- [hidden](no.md) --> [visible](yes.md)",
            "<a title=\"[hidden](no.md)\">text</a> [visible](yes.md)", "[go]()", "[go](#part)",
            "[go](file.md \"unclosed)", "[one][x] [x][] [x]\n\n[x]: target.md", "[go] [label]\n\n[label]: target.md",
            "![alt](image.png)", "[empty]()", "[](target.md)", "[x](target.md \"[title](fake.md)\")")) {
            cases.add(new Case("link-"+cases.size(),"# Start\n\n"+text));
        }
        cases.add(new Case("setext-comment","First<!-- x -->Second\n===\n# Tail"));
        cases.add(new Case("setext-inline-code","First `a\n b`\n===\n# Tail"));
        cases.add(new Case("setext-indented-continuation","First\n    second\n===\n# Tail"));
        cases.add(new Case("quote-lazy-heading","> first\nlazy\n===\n# Tail"));
        cases.add(new Case("list-lazy-heading","- first\nlazy\n===\n# Tail"));
        cases.add(new Case("frontmatter-dot-close","---\ntitle: Hi\n...\n# Tail"));
        cases.add(new Case("frontmatter-bom","\ufeff---\ntitle: Hi\n---\n# Tail"));
        cases.add(new Case("frontmatter-no-close","---\n\n# Tail"));
        return List.copyOf(cases);
    }
    public static List<Case> markdownIndentation() {
        var cases=new ArrayList<Case>();
        cases.add(new Case("different-list-prefixes", "  - root\n- tail"));
        cases.add(new Case("reference-owned-by-parent", "- root\n   - child\n\n    [label]: <target.md>"));
        cases.add(new Case("unused-reference-title", "- root\n  - child\n\n    [label]: target.md \"first\n      next\"\n\n- end"));
        cases.add(new Case("table-in-list", "- root\n  - child\n\n    | a | b |\n    | - | - |\n    | c | d |\n\n- end"));
        cases.add(new Case("task-in-list", "- root\n  - [x] child\n    - [ ] next\n- end"));
        cases.add(new Case("simple-list","- root\n  - child\n    continued\n- tail"));
        cases.add(new Case("compact-nested-list","- - one\n  - two\n- tail"));
        cases.add(new Case("ordered-list","10. root\n    - child\n      continued\n11. tail"));
        cases.add(new Case("ordered-nested-list","- root\n  10. child\n      continued\n  11. tail"));
        cases.add(new Case("list-loose","- root\n\n  - child\n\n    paragraph\n\n- tail"));
        cases.add(new Case("thematic-break","- root\n  - child\n\n    ---\n\n    tail"));
        cases.add(new Case("child-heading","- root\n  - # Child\n\n    para\n\n- tail"));
        cases.add(new Case("lazy-paragraph","- root\n  - child\ncontinued\n\n- tail"));
        cases.add(new Case("quote-in-list","- root\n  - child\n    > quote\n    > next\n\n- tail"));
        cases.add(new Case("list-in-quote","> - root\n>   - child\n>     next\n\n# tail"));
        cases.add(new Case("html-in-list","- root\n  - child\n    <pre>\n      literal\n    </pre>\n\n- tail"));
        cases.add(new Case("reference-definition","- root\n  - child\n\n    [label]: target.md\n\n    [go][label]\n\n- tail"));
        cases.add(new Case("line-break","- root\n  - child  \n    continued\n\n- tail"));
        cases.add(new Case("unclosed-fence","- root\n  - child\n    ```\n      literal\n- tail"));
        cases.add(new Case("invalid-fence-info","- root\n  - child\n    ```a`b\n      content\n    ```\n- tail"));
        cases.add(new Case("tab-content","- root\n  - child\n    \tliteral\n\n- tail"));
        for(String kind:List.of("```","~~~","````"))for(String body:List.of("      literal", "    literal", "        leading\n    last", "    > quote\n    - literal", "    \tliteral"))
            cases.add(new Case("fenced-"+cases.size(),"- root\n  - child\n    "+kind+"text\n"+body+"\n    "+kind+"\n    tail\n\n- end"));
        for(int indent:List.of(4,5,6,8,10))cases.add(new Case("indented-code-"+indent,"- root\n  - child\n\n"+" ".repeat(indent)+"literal\n\n    tail\n\n- end"));
        return List.copyOf(cases);
    }
}
