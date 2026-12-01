package dev.tuink.notes;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NoteDocumentTest {
    private static final Instant CREATED = Instant.parse("2019-11-03T19:34:20.783Z");

    @ParameterizedTest @ValueSource(strings = {"", "# metadata comment\n", "\n# comment\n\n", "!!map "})
    void rootFlowMappingsAreReadOnlyRegardlessOfCommentsOrTags(String prefix) {
        String raw = "---\n" + prefix + "{title: Old, tags: [keep], custom: valuable}\n---\n# Old\n";
        var note = NoteDocument.parse(raw, "note.md");
        assertEquals("Old", note.metadata().title());
        assertEquals(List.of("keep"), note.metadata().tags());
        assertFalse(note.editableMetadata());
        assertThrows(IllegalStateException.class, () -> note.patchModified(CREATED));
        assertThrows(IllegalStateException.class, () -> note.patch(title(note.metadata(), null)));
        assertEquals(raw, note.raw());
    }

    @Test void patchPostconditionsKeepNestedUnknownValuesAndTheCompleteBody() {
        String raw = "---\n# metadata\ncustom: {nested: [true, {key: '🙂'}], count: 3}\n"
            + "title: Old\ntags: [keep]\n---\n# Old\nbody  \n";
        var note = NoteDocument.parse(raw, "note.md");
        String removed = note.patch(title(note.metadata(), null)).applyTo(raw);
        assertEquals(raw.replace("title: Old\n", ""), removed);
        var desired = new NoteMetadata("New", List.of("one", "two"), CREATED, CREATED, true, false, List.of("a.png"));
        String updated = note.patch(desired).applyTo(raw);
        assertEquals(desired, NoteDocument.parse(updated, "note.md").metadata());
        assertTrue(updated.contains("custom: {nested: [true, {key: '🙂'}], count: 3}"));
        assertTrue(updated.endsWith("# New\nbody  \n"));
    }

    @Test void aLayoutWhoseInsertionWouldChangeItsStructureRefusesBeforeReturningAPatch() {
        String raw = "---\n  title: Kept\n  custom: valuable\n---\nbody\n";
        var note = NoteDocument.parse(raw, "note.md");
        assertThrows(IllegalStateException.class, () -> note.patchModified(CREATED));
        assertEquals(raw, note.raw());
    }

    @Test void titlesAndRenameShareMarkdownHtmlAndContainerRules() {
        String hidden = "<pre>\n# Hidden\n</pre>\n\n";
        String raw = hidden + "> # Visible\n";
        var note = NoteDocument.parse(raw, "fallback.md");
        assertEquals("Visible", note.effectiveTitle());
        var span = note.titleProjection().rawSpan().orElseThrow(); assertEquals("Visible", raw.substring(span.start(), span.end()));
        assertTrue(note.patch(title(note.metadata(), "Renamed")).applyTo(raw).endsWith(hidden + "> # Renamed\n"));
    }

    @ParameterizedTest @ValueSource(strings={"\n","\r\n","\r"})
    void titleAndRenameIgnoreHeadingsAndFencesInsideHtmlComments(String newline) {
        String comment=String.join(newline,"<!--","# Hidden","```","-->","");
        String raw=comment+"# Visible"+newline+"body"+newline;
        var note=NoteDocument.parse(raw,"note.md");
        assertEquals("Visible",note.effectiveTitle());
        assertEquals("Visible",raw.substring(note.titleProjection().rawSpan().orElseThrow().start(),
            note.titleProjection().rawSpan().orElseThrow().end()));
        String renamed=note.patch(title(note.metadata(),"Renamed")).applyTo(raw);
        assertTrue(renamed.endsWith(comment+"# Renamed"+newline+"body"+newline),renamed);
    }

    @Test void commentedSetextTitlesAndUnclosedCommentsCannotSupplyANoteTitle() {
        for(String body:List.of("<!--\nHidden\n===\n-->\n","<!--\n# Hidden\n")) {
            var note=NoteDocument.parse(body,"Fallback.md");
            assertEquals("Fallback",note.effectiveTitle());assertEquals(TitleProjection.Origin.FILE,note.titleProjection().origin());
            assertTrue(note.patch(title(note.metadata(),"Renamed")).applyTo(body).endsWith(body));
        }
        var note=NoteDocument.parse("<!-- # hidden -->\nReal\n====\n","note.md");
        assertEquals("Real",note.effectiveTitle());
    }

    @Test void decodesKnownMetadataAndBothStringListPresentationsWithoutChangingSource() {
        String raw = "---\ntitle: Java Maven\ntags: [Обучение, 'Java']\nattachments:\n"
            + "  - 150x100.png\n  - 'two files.png'\nfavorited: true\ndeleted: false\n"
            + "created: '2019-11-03T19:34:20.783Z'\nmodified: 2020-01-26T11:00:40.328Z\n---\n# Other\n";
        NoteDocument document = NoteDocument.parse(raw, "ignored.md");
        assertEquals(new NoteMetadata("Java Maven", List.of("Обучение", "Java"), CREATED,
            Instant.parse("2020-01-26T11:00:40.328Z"), true, false,
            List.of("150x100.png", "two files.png")), document.metadata());
        assertEquals("Java Maven", document.effectiveTitle());
        assertEquals(TitleProjection.Origin.YAML, document.titleProjection().origin());
        assertTrue(document.warnings().isEmpty());
        assertTrue(document.patch(document.metadata()).isEmpty());
        assertEquals(raw, document.raw());
    }

    @ParameterizedTest @ValueSource(strings = {"\n", "\r\n", "\r"})
    void modifiedPatchPreservesBomUnknownFieldsCommentsAndBodyExactly(String newline) {
        String raw = String.join(newline, "\uFEFF---", "# owner comment", "custom: {owner: '🙂', n: 3}",
            "title: \"Keep original quote\" # title comment", "tags:", "  - Java # tag comment",
            "modified: '2020-01-26T11:00:40.328Z' # date comment", "---", "", "# Keep body",
            "<?php echo '<xml/> '; ?>", "```html", "<b>trailing  </b>", "```", "");
        NoteDocument document = NoteDocument.parse(raw, "note.md");
        NotePatch patch = document.patchModified(Instant.parse("2026-11-13T10:11:12.123Z"));
        assertEquals(1, patch.edits().size());
        assertEquals(raw.replace("'2020-01-26T11:00:40.328Z'", "\"2026-11-13T10:11:12.123Z\""), patch.applyTo(raw));
        String changed = patch.applyTo(raw);
        NoteDocument parsed = NoteDocument.parse(changed, "note.md");
        assertTrue(parsed.editableMetadata());
        assertTrue(parsed.warnings().isEmpty());
        assertEquals(raw.substring(document.bodyStart()), changed.substring(parsed.bodyStart()));
    }

    @Test void editingBlockAndFlowListsPreservesOtherPropertiesAndProducesValidYaml() {
        String raw = "---\ntags: # list heading\n  - Old\n  - Other # final comment\n"
            + "attachments: [one.png, 'two.png'] # inline\ncustom: preserved\n---\nbody\n";
        NoteDocument document = NoteDocument.parse(raw, "note.md");
        NoteMetadata before = document.metadata();
        NoteMetadata desired = new NoteMetadata(before.title(), List.of("New tag", "🙂"), before.created(),
            before.modified(), before.favorited(), before.deleted(), List.of("three.png"));
        String changed = document.patch(desired).applyTo(raw);
        NoteDocument parsed = NoteDocument.parse(changed, "note.md");
        assertTrue(parsed.editableMetadata(), changed);
        assertEquals(desired, parsed.metadata());
        assertTrue(changed.contains("tags: # list heading\n"));
        assertTrue(changed.contains(" # final comment\n"));
        assertTrue(changed.contains(" # inline\ncustom: preserved\n---\nbody\n"));
    }

    @ParameterizedTest @ValueSource(strings = {
        "---\ntitle: [broken\n---\n# Body title\n",
        "---\ntitle: First\ntitle: Second\n---\n# Body title\n",
        "---\n- not a metadata mapping\n---\n# Body title\n",
        "---\ntitle: Unclosed\n# Body title\n",
        "---\ncustom: &anchor value\ntitle: *anchor\n---\n# Body title\n"
    })
    void malformedDuplicateUnclosedOrUnsupportedYamlCannotBeAutomaticallyPatched(String raw) {
        NoteDocument document = NoteDocument.parse(raw, "fallback.md");
        assertFalse(document.editableMetadata());
        assertFalse(document.warnings().isEmpty());
        assertEquals(raw, document.raw());
        assertThrows(IllegalStateException.class, () -> document.patchModified(Instant.now()));
    }

    @Test void oversizedMetadataPrefixIsBoundedAndItsRawTextRemainsAvailable() {
        String raw = "---\ncustom: " + "x".repeat(NoteDocument.MAX_FRONTMATTER_UNITS) + "\n---\nbody\n";
        NoteDocument document = NoteDocument.parse(raw, "note.md");
        assertFalse(document.editableMetadata());
        assertFalse(document.warnings().isEmpty());
        assertEquals(0, document.bodyStart(), "Unclosed/oversized metadata must not hide the whole document");
        assertEquals(raw, document.raw());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void flowAndBlockTagsAtTheDepthBoundaryRemainEditable(boolean block) {
        String tag = "Level/".repeat(NoteMetadata.MAX_TAG_LEVELS - 1) + "Leaf";
        String raw = "---\ntitle: Kept\ntags:" + (block ? "\n  - '" + tag + "'\n" : " ['" + tag + "']\n")
            + "---\nbody\n";
        NoteDocument document = NoteDocument.parse(raw, "note.md");
        assertEquals(List.of(tag), document.metadata().tags());
        assertTrue(document.editableMetadata()); assertTrue(document.warnings().isEmpty());
        assertEquals(raw, document.raw());
        assertTrue(document.patch(document.metadata()).isEmpty());
    }

    @ParameterizedTest @ValueSource(ints = {65, 4096})
    void unsupportedTagDepthWarnsWithoutDiscardingOtherMetadataOrChangingRawText(int levels) {
        String tag = "Level/".repeat(levels - 1) + "Leaf";
        String raw = "\uFEFF---\r\ntitle: Kept\r\ntags: ['Safe', '" + tag + "']\r\n"
            + "created: '2019-11-03T19:34:20.783Z'\r\nfavorited: true\r\nattachments: ['asset.png']\r\n"
            + "unknown: {keep: 'exact'} # untouched\r\n---\r\n# Body\r\nbody  \r\n";
        NoteDocument document = NoteDocument.parse(raw, "fallback.md");
        assertEquals("Kept", document.metadata().title());
        assertEquals(CREATED, document.metadata().created());
        assertTrue(document.metadata().favorited());
        assertEquals(List.of("asset.png"), document.metadata().attachments());
        assertTrue(document.metadata().tags().isEmpty(), "An unsupported known list must not expose a partial tag hierarchy");
        assertTrue(document.warnings().stream().anyMatch(warning -> warning.contains("tags") && warning.contains("64")));
        assertFalse(document.editableMetadata());
        assertEquals(raw, document.raw());
        assertEquals("# Body\r\nbody  \r\n", raw.substring(document.bodyStart()));
        assertThrows(IllegalStateException.class, () -> document.patchModified(CREATED));
        var groups = NoteGroups.build(List.of(new NoteGroups.Note("note", document.effectiveTitle(), document.metadata(), null)),
            NoteGroups.Sort.TITLE, false);
        assertTrue(groups.tags().isEmpty()); assertEquals(0, groups.tagCount());
        assertEquals(1, groups.members(new NoteGroups.Scope(NoteGroups.Group.FAVORITE, "")).size());
    }

    @Test void unicodeMarksRemainFullDocumentUtf16Offsets() {
        String raw = "\uFEFF---\ncustom: '🙂🙂'\ntitle: 'Old 🙂 title'\n---\n# Old 🙂 title\nbody🙂\n";
        NoteDocument document = NoteDocument.parse(raw, "note.md");
        NoteMetadata desired = title(document.metadata(), "New 🙂 title");
        String changed = document.patch(desired).applyTo(raw);
        assertEquals(raw.replace("'Old 🙂 title'", "\"New 🙂 title\"")
            .replace("# Old 🙂 title", "# New 🙂 title"), changed);
        assertEquals(raw.indexOf("# Old"), document.bodyStart());
        assertEquals(4, document.bodyStartLine());
        assertEquals(new NoteDocument.Span(raw.indexOf("---", 1), raw.indexOf("# Old")),
            document.frontmatterRange().orElseThrow());
    }

    @Test void titleChangeOnlyUpdatesAnExactlyMatchingHeading() {
        String raw = "---\ntitle: Old\n---\n# Custom heading\nbody\n";
        NoteDocument document = NoteDocument.parse(raw, "note.md");
        String changed = document.patch(title(document.metadata(), "New")).applyTo(raw);
        assertEquals(raw.replace("title: Old", "title: \"New\""), changed);
        assertTrue(changed.contains("# Custom heading\nbody\n"));
    }

    @Test void plainHeadingAndFileTitlesHaveAnExplicitProjectionAndNoFabricatedFileRange() {
        NoteDocument heading = NoteDocument.parse("```md\n# Wrong\n```\n# Right  ###\n", "filename.md");
        assertEquals("Right", heading.effectiveTitle());
        assertEquals(TitleProjection.Origin.H1, heading.titleProjection().origin());
        assertEquals("Right", heading.raw().substring(heading.titleProjection().rawSpan().orElseThrow().start(),
            heading.titleProjection().rawSpan().orElseThrow().end()));
        NoteDocument file = NoteDocument.parse("ordinary body", "folder/Filename.markdown");
        assertEquals("Filename", file.effectiveTitle());
        assertEquals(TitleProjection.Origin.FILE, file.titleProjection().origin());
        assertTrue(file.titleProjection().rawSpan().isEmpty());
    }

    @Test void addingFrontmatterPreservesBomNewlinesAndRenamesMatchingSetextHeading() {
        String raw = "\uFEFFOld title\r\n=========\r\nbody  \r\n";
        NoteDocument document = NoteDocument.parse(raw, "note.md");
        assertEquals("Old title", document.effectiveTitle());
        String changed = document.patch(title(document.metadata(), "New title")).applyTo(raw);
        assertEquals("\uFEFF---\r\ntitle: \"New title\"\r\n---\r\nNew title\r\n=========\r\nbody  \r\n", changed);
        NoteDocument parsed = NoteDocument.parse(changed, "note.md");
        assertTrue(parsed.editableMetadata());
        assertEquals("New title", parsed.effectiveTitle());
    }

    @ParameterizedTest @ValueSource(strings = {
        "1. New title", "# New title", "<!-- hidden -->", "[name](target.md)",
        "*bold* and _italic_", "&amp; 🙂 \\path", "Title ###", "---", "~~~~"
    })
    void renamedHeadingKeepsItsLevelAndDisplaysTheLiteralTitle(String title) {
        String rest = "\n\nBody text  \n";
        for (String heading : List.of("Old title\n=========", "# Old title", "# Old title ###", "> # Old title")) {
            String raw = heading + rest;
            var note = NoteDocument.parse(raw, "note.md");
            String changed = note.patch(title(note.metadata(), title)).applyTo(raw);
            var parsed = NoteDocument.parse(changed, "note.md");
            assertEquals(title, parsed.metadata().title());
            String body = changed.substring(parsed.bodyStart());
            var bodyNote = NoteDocument.parse(body, "note.md");
            assertEquals(TitleProjection.Origin.H1, bodyNote.titleProjection().origin(), changed);
            assertEquals(title, bodyNote.effectiveTitle(), changed);
            assertTrue(body.endsWith(rest), changed);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"Java / Tools", "C++ and C#", "What's new?", "snake_case", "1. Title"})
    void addingTitleMetadataDoesNotRewriteAnAlreadyMatchingHeading(String title) {
        String body = "# " + title + "\n\nBody text\n";
        var note = NoteDocument.parse(body, "note.md");
        String changed = note.patch(title(note.metadata(), title)).applyTo(body);
        var parsed = NoteDocument.parse(changed, "note.md");
        assertEquals(title, parsed.metadata().title());
        assertEquals(body, changed.substring(parsed.bodyStart()));
    }

    @Test void foldedTitleChangesDoNotJoinTheFollowingPropertyToItsReplacement() {
        String raw = "---\ntitle: >-\n  Old title\ncustom: preserved\n---\n# Old title\n";
        NoteDocument document = NoteDocument.parse(raw, "note.md");
        assertEquals("Old title", document.effectiveTitle());
        String changed = document.patch(title(document.metadata(), "New title")).applyTo(raw);
        assertEquals("---\ntitle: \"New title\"\ncustom: preserved\n---\n# New title\n", changed);
        assertEquals("New title", NoteDocument.parse(changed, "note.md").metadata().title());
    }

    @Test void modifiedWithinTheSameUtcMillisecondIsANoopAndMissingModifiedCanBeInserted() {
        String raw = "---\ncreated: '2019-11-03T19:34:20.783Z'\nmodified: '2026-11-13T10:11:12.123Z'\n---\nbody\n";
        NoteDocument document = NoteDocument.parse(raw, "note.md");
        assertTrue(document.patchModified(Instant.parse("2026-11-13T10:11:12.123999Z")).isEmpty());
        String missing = "---\ncustom: 'unchanged'\n---\nbody\n";
        NoteDocument empty = NoteDocument.parse(missing, "note.md");
        String changed = empty.patchModified(CREATED).applyTo(missing);
        assertEquals("---\ncustom: 'unchanged'\nmodified: \"2019-11-03T19:34:20.783Z\"\n---\nbody\n", changed);
        assertEquals(CREATED, NoteDocument.parse(changed, "note.md").metadata().modified());
    }

    @Test void anEmptyValueCanBeReplacedWithoutCreatingAnInvalidYamlKey() {
        String raw = "---\nfavorited:\n---\nbody";
        NoteDocument document = NoteDocument.parse(raw, "note.md");
        NoteMetadata before = document.metadata();
        NoteMetadata desired = new NoteMetadata(before.title(), before.tags(), before.created(), before.modified(),
            true, before.deleted(), before.attachments());
        String changed = document.patch(desired).applyTo(raw);
        assertTrue(NoteDocument.parse(changed, "note.md").metadata().favorited(), changed);
    }

    @Test void bodyStartAtAnEofDelimiterStaysOnTheLastPhysicalLine() {
        NoteDocument document = NoteDocument.parse("---\ntitle: Empty\n---", "note.md");
        assertEquals(document.raw().length(), document.bodyStart());
        assertEquals(2, document.bodyStartLine());
        assertEquals(document.bodyStart(), document.bodyRange().end());
    }

    private static NoteMetadata title(NoteMetadata metadata, String value) {
        return new NoteMetadata(value, metadata.tags(), metadata.created(), metadata.modified(),
            metadata.favorited(), metadata.deleted(), metadata.attachments());
    }
}
