package dev.tuink.core;

import dev.tuink.language.IndentationLexer;

import dev.tuink.language.LanguageProfiles;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.format.DocumentFormatSpec;
import dev.tuink.editor.format.IndentationPolicy;
import dev.tuink.editor.language.LanguageId;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.unicode.GraphemeText;
import java.io.IOException;
import dev.tuink.language.LanguageModules;
import java.util.ArrayList;
import java.util.List;

/** Converts leading ASCII indentation on the format worker, retaining untouched text pieces. */
final class IndentationConversion {
    private IndentationConversion() {}

    /** Logical lines alone cannot prove boundaries in LF-sensitive comments and heredocs. */
    private static void validatePhysicalLines(LanguageId language,DocumentFormatSpec spec,
            dev.tuink.editor.storage.DocumentFileMetadata metadata,StorageOperation operation)throws IOException {
        if(spec.indentation()==IndentationPolicy.KEEP)return;
        boolean shell=language==LanguageId.SHELL;
        boolean lfBoundaries=shell||switch(language){case SQL,GO,RUST,PROTO,DOCKERFILE,TOML->true;default->false;};
        if(!lfBoundaries)return;
        if(!metadata.lineSeparators().isEmpty()&&(spec.lineEndings()==dev.tuink.editor.format.LineEndingPolicy.CR
            ||shell&&spec.lineEndings()==dev.tuink.editor.format.LineEndingPolicy.CRLF))
            throw new IOException("Requested line endings need a physical-line parser before "+language+" indentation conversion");
        for(int row=0;row<metadata.lineSeparators().size();row++) {
            operation.checkCancelled();
            String separator=dev.tuink.editor.storage.LineSeparatorSequence.read(metadata.lineSeparators(),row,operation);
            if(separator.equals("\r")||shell&&!separator.equals("\n"))
                throw new IOException(language+" indentation needs supported physical line boundaries on line "+(row+1)+"; CR may be literal data");
        }
    }

    record Result(ImmutableLineSource source, int inputTabWidth, int outputTabWidth, String description) {
        Result(ImmutableLineSource source, int inputTabWidth, int outputTabWidth) { this(source, inputTabWidth, outputTabWidth, ""); }
    }

    static Result convert(ImmutableLineSource source, DocumentFormatSpec spec, int tabWidth,
                          String fileName,dev.tuink.editor.storage.DocumentFileMetadata metadata, StorageOperation operation) throws IOException {
        var policy = spec.indentation();
        if (policy == IndentationPolicy.KEEP) return new Result(source, tabWidth, tabWidth);
        var module = LanguageModules.detect(fileName, source.readLine(0, operation));
        if(!metadata.isCompatibleWithLineCount(source.lineCount()))throw new IOException("Physical line metadata differs from the captured source");
        validatePhysicalLines(module.language(),spec,metadata,operation);
        var capabilities = module.indentationCapabilities();
        boolean formatting = spec.indentationAction() == dev.tuink.editor.format.IndentationAction.AUTOFORMAT;
        boolean columns = spec.indentationAction() == dev.tuink.editor.format.IndentationAction.KEEP_COLUMNS;
        if (formatting && !capabilities.autoformat() || !columns && !formatting && !capabilities.levels())
            throw new IOException("Structural indentation conversion is unavailable: " + capabilities.restriction());
        int displayTabWidth = spec.tabColumns() > 0 ? spec.tabColumns() : tabWidth;
        int inputTabWidth = module.tabColumns(displayTabWidth);
        int outputTabWidth = inputTabWidth;
        dev.tuink.editor.language.IndentationSummary summary = null;
        if (formatting || !columns && spec.sourceIndentStep() == 0)
            summary = dev.tuink.language.IndentationAnalyzer.complete(module, source.lineCount(), row -> source.readLine(row, operation), inputTabWidth, operation);
        else if (columns && policy == IndentationPolicy.TABS)
            summary = dev.tuink.language.IndentationAnalyzer.sample(module, source.lineCount(), row -> source.readLine(row, operation), inputTabWidth, operation);
        if (formatting) policy = summary.predominantStyle() == dev.tuink.editor.language.IndentationSummary.Style.TABS
            && capabilities.tabs() ? IndentationPolicy.TABS : IndentationPolicy.SPACES;
        if (!module.supportsIndentation(policy)) throw new IOException("This indentation conversion is unavailable: " + capabilities.restriction());
        var assessment = module.assessIndentation(source, operation);
        assessment.requireComplete();
        int sourceStep = spec.sourceIndentStep() > 0 ? spec.sourceIndentStep()
            : summary != null && summary.confidentStep() > 0 ? summary.confidentStep() : inputTabWidth;
        if (!columns && spec.sourceIndentStep() == 0 && (summary.limited() || summary.confidentStep() == 0
                && summary.style() != dev.tuink.editor.language.IndentationSummary.Style.NONE || !formatting && summary.mixedSteps()))
            throw new IOException("Cannot infer one source indentation step: " + summary.explanation() + ". Select Source step explicitly");
        if (columns && policy == IndentationPolicy.TABS && module.language() == LanguageId.PYTHON
            && summary.confidentStep() > 0 && summary.confidentStep() % inputTabWidth != 0)
            throw new IOException("Python tabs use 8 columns; keeping a " + summary.confidentStep()
                + "-column step would create ambiguous indentation. Change the structural step to 8 before selecting Tabs");
        int targetStep = columns ? sourceStep : spec.targetIndentStep() == 0
            ? policy == IndentationPolicy.TABS ? outputTabWidth : sourceStep : spec.targetIndentStep();
        var peers = columns ? null : dev.tuink.language.IndentationAlignmentPlan.prepare(module, source.lineCount(),
            row -> source.readLine(row, operation), inputTabWidth, displayTabWidth, operation);
        var canonicalOwners = new java.util.HashMap<Integer, Long>();
        var proof = module.indentation();
        var layout = module.indentation();
        PersistentLineBuffer edited = null;
        var budget = DocumentEditBudget.currentHeap(0);
        long copiedUnits = 0;
        int changedLines = 0;
        for (int index = 0; index < source.lineCount(); index++) {
            operation.checkCancelled();
            var line = source.readLine(index, operation);
            int end = endOfIndent(line, operation);
            long width = indentWidth(line, end, inputTabWidth, operation);
            var facts = proof.read(line, end, width, width, index);
            var relation = facts.relation();
            if (facts.preserve()) { layout.read(line, end, width, width, index); continue; }
            long levels = width / sourceStep;
            long remainder = width % sourceStep;
            if (!columns && inputTabWidth != sourceStep && end > 0 && line.charAt(0) == '\t') {
                levels = width / inputTabWidth;
                remainder = width % inputTabWidth;
            }
            long structural = levels * targetStep;
            long convertedWidth = columns ? width : structural + remainder;
            long canonicalWidth = width;
            int localStep = summary == null ? sourceStep : summary.regionSteps().getOrDefault(relation.region(), sourceStep);
            long oldBlockBase = (long) relation.depth() * localStep;
            long newBlockBase = (long) relation.depth() * targetStep;
            if (!columns && relation.certain() && relation.ownerLine() >= 0 && relation.ownerLine() < index && relation.ownerDepth() >= 0) {
                var originalOwner = source.readLine(relation.ownerLine(), operation);
                var convertedOwner = edited == null ? originalOwner : edited.snapshot().readLine(relation.ownerLine(), operation);
                int relativeDepth = relation.depth() - relation.ownerDepth();
                oldBlockBase = canonicalOwners.getOrDefault(relation.ownerLine(), indentWidth(originalOwner, endOfIndent(originalOwner, operation), inputTabWidth, operation))
                    + (long) relativeDepth * localStep;
                newBlockBase = indentWidth(convertedOwner, endOfIndent(convertedOwner, operation), outputTabWidth, operation)
                    + (long) relativeDepth * targetStep;
                structural = Math.max(0, newBlockBase);
                convertedWidth = Math.max(0, structural + width - oldBlockBase);
            }
            if (formatting) {
                if (!relation.certain() || relation.depth() < 0) {
                    if (facts.hasCode()) throw new IOException("Cannot establish a formatting relationship on line " + (index + 1));
                    continue;
                }
                long extra = relation.role() == dev.tuink.editor.language.IndentationRole.OFFSET
                    || relation.role() == dev.tuink.editor.language.IndentationRole.COMMENT ? width - oldBlockBase : 0;
                structural = Math.max(0, newBlockBase);
                convertedWidth = Math.max(0, structural + extra);
            }
            if (!columns && relation.certain() && relation.depth() >= 0 && (!capabilities.semantic() || formatting)
                && relation.role() != dev.tuink.editor.language.IndentationRole.ANCHOR) {
                int outdent = peers.outdentedBranch(facts, width, oldBlockBase, localStep) ? -1 : 0;
                long extra = relation.role() == dev.tuink.editor.language.IndentationRole.COMMENT ? Math.max(0, width - oldBlockBase)
                    : peers.offset(facts, line, width, oldBlockBase, displayTabWidth) ? Math.max(0, width - oldBlockBase) : 0;
                structural = Math.max(0, newBlockBase + (long) outdent * targetStep);
                convertedWidth = structural + extra;
                canonicalWidth = Math.max(0, oldBlockBase + (long) outdent * localStep) + extra;
            }
            boolean literalIndent = false;
            int literalSuffix = -1;
            long literalBaseColumns = 0;
            var prefixAnchor = assessment.prefixes().get(index);
            if (!columns && prefixAnchor != null && prefixAnchor.ownerLine() < index) {
                var owner = edited == null ? source.readLine(prefixAnchor.ownerLine(), operation)
                    : edited.snapshot().readLine(prefixAnchor.ownerLine(), operation);
                convertedWidth = indentWidth(owner, endOfIndent(owner, operation), outputTabWidth, operation) + prefixAnchor.columns();
                structural = convertedWidth;
            }
            if (layout != null) {
                var context = layout.read(line, end, width, convertedWidth, index);
                if (context.preserve()) continue;
                if (context.anchor() != null) {
                    var anchor = context.anchor();
                    convertedWidth = Math.max(0, anchor.after() + width - anchor.before());
                    structural = Math.min(convertedWidth, anchor.after());
                    literalIndent = context.literalIndent();
                    if (literalIndent) {
                        literalSuffix = prefixBoundary(line, end, anchor.before(), inputTabWidth, index, operation);
                        literalBaseColumns = anchor.after();
                        if (module.language() == LanguageId.MARKDOWN && anchor.before() % 4 != anchor.after() % 4
                            && line.subSequence(literalSuffix, end).toString().indexOf('\t') >= 0)
                            throw new IOException("A Markdown content tab changes meaning when its container moves on line " + (index + 1));
                    }
                } else if (!columns && !formatting && remainder > 0 && module.requiresWholeLevels(sourceStep, targetStep) && context.hasCode()) {
                    throw new IOException("Indent on line " + (index + 1) + " is not a multiple of the source step");
                }
                if (module.language() == LanguageId.YAML && !literalIndent && line.subSequence(0, end).toString().indexOf('\t') >= 0)
                    throw new IOException("A tab occurs in YAML structural indentation on line " + (index + 1));
            }
            if (facts.anchor() != null && relation.ownerLine() >= 0 && relation.ownerLine() < index && relation.anchorUtf16() >= 0) {
                var originalOwner = source.readLine(relation.ownerLine(), operation);
                var convertedOwner = edited == null ? originalOwner : edited.snapshot().readLine(relation.ownerLine(), operation);
                long desiredDisplay = Math.max(0, indentWidth(line, end, displayTabWidth, operation)
                    + anchorDelta(originalOwner, convertedOwner, relation.anchorUtf16(), displayTabWidth,
                        displayTabWidth, relation.ownerLine(), operation));
                long ownerTabs = 0;
                if (policy == IndentationPolicy.TABS) while (ownerTabs < convertedOwner.length() && convertedOwner.charAt((int) ownerTabs) == '\t') ownerTabs++;
                long alignedTabs = Math.min(ownerTabs, desiredDisplay / displayTabWidth);
                structural = alignedTabs * outputTabWidth;
                convertedWidth = structural + desiredDisplay - alignedTabs * displayTabWidth;
                if (!columns && facts.alignment() != null) {
                    var aligned = IndentationAnchorLayout.resolve(facts, peers, line, width, end, originalOwner, convertedOwner,
                        canonicalOwners.getOrDefault(relation.ownerLine(), indentWidth(originalOwner, endOfIndent(originalOwner, operation), inputTabWidth, operation)),
                        localStep, targetStep, inputTabWidth, outputTabWidth, displayTabWidth, policy, index, operation);
                    convertedWidth = aligned.width(); structural = aligned.structural(); canonicalWidth = aligned.sourceWidth();
                }
            }
            if (!columns) {
                var active = proof.activeOwners();
                canonicalOwners.keySet().retainAll(active);
                if (active.contains(index)) canonicalOwners.put(index, canonicalWidth);
            }
            structural = Math.min(structural, convertedWidth);
            long tabs = policy == IndentationPolicy.TABS && !literalIndent ? structural / outputTabWidth : 0;
            long spaces = convertedWidth - tabs * outputTabWidth;
            if (literalSuffix >= 0) spaces = literalBaseColumns;
            long newEnd = tabs + spaces + (literalSuffix >= 0 ? end - literalSuffix : 0);
            if (literalSuffix >= 0 ? literalSuffix == tabs + spaces && alreadyCanonical(line, literalSuffix, tabs, operation)
                : end == newEnd && alreadyCanonical(line, end, tabs, operation)) continue;
            copiedUnits = DocumentEditBudget.add(copiedUnits, newEnd + Math.min(line.length(), 2L * LineText.BLOCK_SIZE));
            budget.requireLineReplacements(copiedUnits, ++changedLines, line.length() - end + newEnd);
            if (edited == null) edited = new PersistentLineBuffer(source);
            String indent = "\t".repeat(Math.toIntExact(tabs)) + " ".repeat(Math.toIntExact(spaces))
                + (literalSuffix >= 0 ? line.subSequence(literalSuffix, end) : "");
            edited.setLineText(index, LineText.of(line).replace(0, end, indent));
        }
        if (formatting) { proof.finishFormatting(); layout.finishFormatting(); }
        else if (layout != null) layout.finish();
        var result = edited == null ? source : edited.snapshot();
        if (result != source) assessment.validate(result, operation);
        if ((formatting || module.language() == LanguageId.PYTHON) && result != source)
            validateStructure(source, result, module, inputTabWidth, outputTabWidth, formatting, operation);
        return new Result(result, inputTabWidth, outputTabWidth, policy.label() + ", " + targetStep + "/level");
    }

    private static int prefixBoundary(CharSequence line, int end, long boundary, int tabWidth,
                                      int row, StorageOperation operation) throws IOException {
        long column = 0;
        for (int index = 0; index <= end; index++) {
            if ((index & 4095) == 0) operation.checkCancelled();
            if (column == boundary) return index;
            if (index == end || column > boundary) break;
            column = advance(column, line.charAt(index), tabWidth);
        }
        throw new IOException("A tab crosses a protected content boundary on line " + (row + 1));
    }

    private static void validateStructure(ImmutableLineSource before, ImmutableLineSource after,
            dev.tuink.editor.language.LanguageModule module, int inputTabs, int outputTabs, boolean formatting, StorageOperation operation) throws IOException {
        var original = module.indentation(); var converted = module.indentation();
        for (int row = 0; row < before.lineCount(); row++) {
            operation.checkCancelled();
            var first = before.readLine(row, operation); var second = after.readLine(row, operation);
            int firstPrefix = endOfIndent(first, operation), secondPrefix = endOfIndent(second, operation);
            long firstWidth = indentWidth(first, firstPrefix, inputTabs, operation), secondWidth = indentWidth(second, secondPrefix, outputTabs, operation);
            var oldFacts = original.read(first, firstPrefix, firstWidth, firstWidth, row);
            var newFacts = converted.read(second, secondPrefix, secondWidth, secondWidth, row);
            var oldRelation = oldFacts.relation(); var newRelation = newFacts.relation();
            if (oldFacts.hasCode() != newFacts.hasCode() || oldFacts.preserve() != newFacts.preserve()
                || oldRelation.depth() != newRelation.depth() || oldRelation.certain() != newRelation.certain()
                || formatting && (oldRelation.role() != newRelation.role() || oldRelation.ownerLine() != newRelation.ownerLine()
                    || oldRelation.ownerDepth() != newRelation.ownerDepth() || oldRelation.region() != newRelation.region())
                || oldFacts.hasCode() && oldRelation.role() == dev.tuink.editor.language.IndentationRole.BLOCK
                    && (!oldRelation.certain() || !newRelation.certain()))
                throw new IOException("Indentation structure cannot be preserved on line " + (row + 1));
        }
        if (formatting) { original.finishFormatting(); converted.finishFormatting(); }
        else { original.finish(); converted.finish(); }
    }

    private static long anchorDelta(CharSequence before, CharSequence after, int anchor, int inputTabs,
                                    int outputTabs, int row, StorageOperation operation) throws IOException {
        int oldPrefix = endOfIndent(before, operation), newPrefix = endOfIndent(after, operation);
        long oldColumn = indentWidth(before, oldPrefix, inputTabs, operation);
        long newColumn = indentWidth(after, newPrefix, outputTabs, operation);
        if (oldColumn == newColumn && inputTabs == outputTabs) return 0;
        boolean nonAscii = false;
        for (int index = oldPrefix; index < Math.min(anchor, before.length()); index++) {
            if ((index & 4095) == 0) operation.checkCancelled();
            char c = before.charAt(index);
            if (c == '\t' && nonAscii) throw new IOException("A tab after non-ASCII text makes the alignment column ambiguous on line " + (row + 1));
            if (c == '\t') { oldColumn = advance(oldColumn, c, inputTabs); newColumn = advance(newColumn, c, outputTabs); }
            else { oldColumn++; newColumn++; nonAscii |= c >= 128; }
        }
        return newColumn - oldColumn;
    }

    static List<EditorDocument.ViewPosition> project(List<EditorDocument.ViewPosition> views,
        ImmutableLineSource before, Result result, StorageOperation operation) throws IOException {
        var projected = new ArrayList<EditorDocument.ViewPosition>(views.size());
        for (var view : views) {
            projected.add(new EditorDocument.ViewPosition(view.viewId(), project(view.cursor(), before, result, operation),
                project(view.anchor(), before, result, operation)));
        }
        return List.copyOf(projected);
    }

    private static Position project(Position position, ImmutableLineSource before, Result result,
                                    StorageOperation operation) throws IOException {
        if (position == null) return null;
        int row = position.line();
        var oldLine = before.readLine(row, operation);
        var newLine = result.source().readLine(row, operation);
        if (oldLine == newLine) return position;
        int oldEnd = endOfIndent(oldLine, operation);
        int newEnd = oldEnd + (newLine.length() - oldLine.length());
        if (position.col() > oldEnd) return new Position(row, position.col() - oldEnd + newEnd);
        if (position.col() == oldEnd) return new Position(row, Math.min(newEnd, endOfIndent(newLine, operation)));
        long visual = indentWidth(oldLine, position.col(), result.inputTabWidth(), operation);
        long oldWidth = indentWidth(oldLine, oldEnd, result.inputTabWidth(), operation);
        long newWidth = indentWidth(newLine, newEnd, result.outputTabWidth(), operation);
        if (oldWidth > 0) visual = (long) (visual * ((double) newWidth / oldWidth));
        long column = 0;
        for (int index = 0; index < newEnd; index++) {
            if ((index & 4095) == 0) operation.checkCancelled();
            column = advance(column, newLine.charAt(index), result.outputTabWidth());
            if (column > visual) return new Position(row, index);
        }
        return new Position(row, newEnd);
    }

    private static int endOfIndent(CharSequence line, StorageOperation operation) throws IOException {
        int end = 0;
        while (end < line.length()) {
            if ((end & 4095) == 0) operation.checkCancelled();
            char character = line.charAt(end);
            if (character != ' ' && character != '\t') break;
            end++;
        }
        // A space/tab followed by a combining character belongs to the first text grapheme.
        if (end > 0 && end < line.length() && GraphemeText.of(line.subSequence(end - 1,
                end + Character.charCount(Character.codePointAt(line, end)))).floorBoundary(1) == 0) return end - 1;
        return end;
    }

    private static long indentWidth(CharSequence line, int end, int tabWidth, StorageOperation operation) throws IOException {
        long column = 0;
        for (int index = 0; index < end; index++) {
            if ((index & 4095) == 0) operation.checkCancelled();
            column = advance(column, line.charAt(index), tabWidth);
        }
        return column;
    }

    private static long advance(long column, char character, int tabWidth) {
        return column + (character == '\t' ? tabWidth - column % tabWidth : 1);
    }

    private static boolean alreadyCanonical(CharSequence line, int end, long tabs,
                                            StorageOperation operation) throws IOException {
        for (int index = 0; index < end; index++) {
            if ((index & 4095) == 0) operation.checkCancelled();
            if (line.charAt(index) != (index < tabs ? '\t' : ' ')) return false;
        }
        return true;
    }
}
