package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.editor.diff.TextComparison;

import dev.tuink.project.git.*;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.widget.WidgetStyleRole;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** A bounded, window-local file accordion. Reads are queued for the repository worker. */
final class GitDiffFiles {
    static final int MAX_LOADED_FILES = 16, MAX_ROWS = 40000, MAX_CHARACTERS = 8 * 1024 * 1024;
    sealed interface Input permits Commit, Branch, Direct, Captured, Trees, Stash {
        GitPath path();
        String label();
        char marker();
    }
    record Stash(RepositoryStash.FileRequest request) implements Input {
        public GitPath path(){return request.change().path();}
        public String label(){return request.section().part().label()+UiSymbols.drawing(" · ")+pathLabel(request.change());}
        public char marker(){return changeMarker(request.change().kind());}
    }
    record Trees(RepositoryInspect.TreeFile request) implements Input {
        public GitPath path(){return request.change().path();}
        public String label(){return pathLabel(request.change());}
        public char marker(){return changeMarker(request.change().kind());}
    }
    record Commit(RepositoryHistory.FileRequest request) implements Input {
        public GitPath path() { return request.change().path(); }
        public String label() { return pathLabel(request.change()); }
        public char marker() { return changeMarker(request.change().kind()); }
    }
    record Branch(RepositoryBranches.FileRequest request) implements Input {
        public GitPath path() { return request.change().path(); }
        public String label() { return pathLabel(request.change()); }
        public char marker() { return changeMarker(request.change().kind()); }
    }
    record Direct(RepositoryDiff diff) implements Input {
        public GitPath path() { return diff.path(); }
        public String label() {
            if(diff instanceof RepositoryPatchTransfer.FileDiff patch&&patch.originalPath()!=null&&!patch.originalPath().equals(patch.path()))
                return patch.originalPath().label()+UiSymbols.drawing(" → ")+patch.path().label();
            if (diff instanceof RepositoryFileHistory.Diff history && history.request().mode() == RepositoryFileHistory.CompareMode.PREVIOUS)
                return pathLabel(history.request().selected().entry().change());
            return path().label();
        }
        public char marker() {
            if(diff instanceof RepositoryPatchTransfer.FileDiff patch)return patch.marker();
            if (diff instanceof RepositoryComparison.Snapshot saved) {
                var entry = saved.request().entry();
                var change = saved.request().kind() == RepositoryComparison.Kind.STAGED ? entry.index() : entry.workTree();
                return change == RepositorySnapshot.Change.UNTRACKED ? 'A' : change == RepositorySnapshot.Change.NONE ? 'M' : change.name().charAt(0);
            }
            if (diff instanceof RepositoryFileHistory.Diff history && history.request().mode() == RepositoryFileHistory.CompareMode.PREVIOUS)
                return changeMarker(history.request().selected().entry().change().kind());
            return 'M';
        }
    }
    record Captured(DiffContent content, GitPath path) implements Input {
        public String label() { return path.label(); }
        public char marker() { return 'M'; }
    }
    enum Kind { TITLE, SUMMARY, SEPARATOR, FILE, COLUMNS, DIFF, MESSAGE }
    record Row(String key, Kind kind, int file, int sourceRow, int secondaryRow, String text, WidgetStyleRole style) {
        Row(String key, Kind kind, int file, int sourceRow, String text, WidgetStyleRole style) {
            this(key, kind, file, sourceRow, -1, text, style);
        }
    }
    record Load(int file, long revision, Input input) {}
    private static final class File {
        final Input input;
        boolean expanded, loading;
        long revision, touched;
        DiffContent diff;
        GitTextContent unified, before, after;
        int[] sourceToView;
        int beforeDigits = 5, afterDigits = 5;
        void closeText() {
            if (unified != null) unified.close();
            if (before != null) before.close();
            if (after != null) after.close();
            unified = before = after = null;
        }
        int added = -1, removed = -1;
        String error = "";
        File(Input input) { this.input = input; }
    }
    private final Supplier<List<String>> titles;
    private final List<File> files;
    private List<Row> rows = List.of();
    private UiSymbols rowSymbols;
    private Consumer<List<Row>> changed = ignored -> {};
    private long clock;
    private int width = 80;
    private dev.tuink.tui.flow.DiffLayout mode = dev.tuink.tui.flow.DiffLayout.UNIFIED;
    private boolean beforeSelected;
    private boolean lineNumbers = true;
    void lineNumbers(boolean value) { if (lineNumbers != value) { lineNumbers = value; rebuild(); } }
    dev.tuink.tui.flow.DiffLayout mode() { return mode; }
    void mode(dev.tuink.tui.flow.DiffLayout value) {
        if (mode != value) { closeText(); mode = Objects.requireNonNull(value); rebuild(); }
    }
    boolean parallel() { return mode == dev.tuink.tui.flow.DiffLayout.PARALLEL && width >= 41; }
    int width() { return width; }
    boolean beforeSelected() { return beforeSelected; }
    void selectBefore(boolean before) { beforeSelected = before; }
    DiffContent fileDiff(int file) { return file >= 0 && file < files.size() ? files.get(file).diff : null; }
    boolean expanded(int file) { return file >= 0 && file < files.size() && files.get(file).expanded; }
    GitTextContent textContent(int row, boolean before, dev.tuiframe.memory.RenderMemoryBudget budget) {
        var value = row(row);
        if (value == null || value.file() < 0 || textSource(row, before) < 0) return null;
        var file = files.get(value.file());
        GitTextContent content = !parallel() ? file.unified : before ? file.before : file.after;
        if (content == null) {
            content = new GitTextContent(file.diff, value.file(), parallel(), before, budget);
            if (!parallel()) file.unified = content;
            else if (before) file.before = content;
            else file.after = content;
        }
        return content;
    }
    void closeText() { for (var file : files) file.closeText(); }
    int textSource(int index, boolean before) {
        var value = row(index);
        if (value == null || value.kind() != Kind.DIFF) return -1;
        var primary = content(index);
        if (primary == null || primary.marker() != '+' && primary.marker() != '-' && primary.marker() != ' ') return -1;
        return !parallelRow(index) ? value.sourceRow() : before
            ? primary.marker() == '+' ? value.secondaryRow() : value.sourceRow()
            : primary.marker() == '-' ? value.secondaryRow() : value.sourceRow();
    }

    GitDiffFiles(List<String> titles, List<? extends Input> inputs) {
        var fixedTitles = List.copyOf(titles);
        this.titles = () -> fixedTitles;
        files = inputs.stream().map(File::new).toList();
        rebuild();
    }
    private GitDiffFiles(Supplier<List<String>> titles, List<? extends Input> inputs) {
        this.titles = titles;
        files = inputs.stream().map(File::new).toList();
        rebuild();
    }
    static GitDiffFiles commit(RepositoryHistory.CommitFiles value) {
        return new GitDiffFiles(() -> {
            var titles = new ArrayList<String>();
            titles.add("Commit: " + value.request().commit().objectId());
            titles.add(GitPath.display(value.request().commit().subject()));
            titles.add(GitPath.display(value.request().commit().author()) + UiSymbols.label(" · ") + GitPath.display(value.request().commit().authoredAt()));
            titles.add(value.parents().isEmpty() ? UiSymbols.label("Root commit → empty-tree comparison") : "Parent: " + value.baseObject());
            if (value.parents().size() > 1) titles.add("Merge commit: comparison with first parent of " + value.parents().size());
            if (value.truncated()) titles.add("File list limited");
            return titles;
        }, value.changes().stream().map(change -> new Commit(new RepositoryHistory.FileRequest(value, change))).toList());
    }
    static GitDiffFiles branches(RepositoryBranches.Comparison value) {
        return new GitDiffFiles(() -> {
            var titles = new ArrayList<>(List.of(branchLabel(value.request()),
                "Base: " + value.baseObject() + UiSymbols.label(" → ") + value.targetObject()));
            if (value.truncated()) titles.add("File list limited");
            return titles;
        }, value.changes().stream().map(change -> new Branch(new RepositoryBranches.FileRequest(value, change))).toList());
    }
    static GitDiffFiles single(RepositoryDiff diff) {
        return new GitDiffFiles(() -> List.of(displayLabel(diff)), List.of(new Direct(diff)));
    }
    static String displayLabel(RepositoryDiff diff) {
        if (diff instanceof RepositoryBranches.FileDiff branch) return branchLabel(branch.request().comparison().request());
        if (diff instanceof RepositoryComparison.Snapshot || diff instanceof RepositoryFileHistory.Diff
                || diff instanceof RepositoryInspect.FileDiff || diff instanceof RepositoryHistory.FileDiff
                || diff instanceof RepositoryStash.FileDiff) return UiSymbols.label(diff.label());
        return diff.label();
    }
    private static String branchLabel(RepositoryBranches.ComparisonRequest request) {
        return request.context().head().label() + UiSymbols.label(" → ") + GitPath.display(request.selected().name())
            + UiSymbols.label(" · ") + request.mode().label();
    }
    static GitDiffFiles stash(RepositoryStash.View value) {
        var titles=new ArrayList<>(List.of(value.entry().selector()+UiSymbols.drawing(" · ")+GitPath.display(value.entry().message()),
            "Created: "+java.time.Instant.ofEpochSecond(value.entry().timestamp())+UiSymbols.drawing(" · branch: ")+GitPath.display(value.entry().branch()),
            "OID: "+value.entry().objectId(),"Base: "+value.base()+UiSymbols.drawing(" · Index: ")+value.index()));
        var inputs=new ArrayList<Input>();
        for(var section:value.sections()) {
            titles.add(section.part().label()+": "+section.changes().size()+" file(s)"+(section.truncated()?UiSymbols.drawing(" · limited"):""));
            for(var change:section.changes())inputs.add(new Stash(new RepositoryStash.FileRequest(value,section,change)));
        }
        return new GitDiffFiles(titles,inputs);
    }
    static GitDiffFiles trees(RepositoryInspect.Trees value) {
        var titles=new ArrayList<>(List.of(UiSymbols.drawing("Commit trees · ")+value.label(),"Before: "+(value.before()==null?"empty tree":value.before().commitId()),"After: "+value.after().commitId()));
        if(value.truncated())titles.add("File list limited");
        return new GitDiffFiles(titles,value.changes().stream().map(c->new Trees(new RepositoryInspect.TreeFile(value,c))).toList());
    }
    static GitDiffFiles captured(DiffContent content, GitPath path) {
        var value = new GitDiffFiles(List.of(content.label()), List.of(new Captured(content, path)));
        var file = value.files.getFirst(); file.expanded = file.loading = true;
        value.acceptContent(new Load(0, file.revision, file.input), content);
        return value;
    }
    void onChanged(Consumer<List<Row>> callback) { changed = callback; }
    List<Row> rows() { return rows; }
    int size() { return rows.size(); }
    Row row(int index) { return index >= 0 && index < rows.size() ? rows.get(index) : null; }
    int firstFile() { for (int i = 0; i < rows.size(); i++) if (rows.get(i).kind() == Kind.FILE) return i; return 0; }
    int header(int file) { for (int i = 0; i < rows.size(); i++) if (rows.get(i).kind() == Kind.FILE && rows.get(i).file() == file) return i; return firstFile(); }
    Input input(int row) { var value = row(row); return value == null || value.file() < 0 ? null : files.get(value.file()).input; }
    DiffContent diff(int row) { var value = row(row); return value == null || value.file() < 0 ? null : files.get(value.file()).diff; }
    TextComparison.Row content(int row) {
        var value = row(row); var diff = diff(row);
        return value == null || value.sourceRow() < 0 || diff == null ? null : diff.rows().get(value.sourceRow());
    }
    TextComparison.Row selectedContent(int index) {
        if (!parallelRow(index)) return content(index);
        var before = side(index, true); var after = side(index, false);
        return beforeSelected ? before == null ? after : before : after == null ? before : after;
    }
    void pointerSide(int index, int column) { if (parallelRow(index)) beforeSelected = column < (width - 1) / 2; }
    private TextComparison.Row side(int index, boolean before) {
        var row = rows.get(index); var primary = content(index);
        int source = before ? primary.marker() == '+' ? row.secondaryRow() : row.sourceRow()
            : primary.marker() == '-' ? row.secondaryRow() : row.sourceRow();
        return source < 0 ? null : diff(index).rows().get(source);
    }
    boolean parallelRow(int index) {
        var row = row(index);
        if (!parallel() || row == null || row.kind() != Kind.DIFF) return false;
        var value = content(index); return value != null && (value.marker() == ' ' || value.marker() == '+' || value.marker() == '-');
    }
    String gutter(int index) {
        var file = files.get(rows.get(index).file());
        if (parallelRow(index)) {
            int split = (width - 1) / 2, right = width - split - 1;
            return CellText.fit(panePrefix(side(index, true), true, file.beforeDigits), split) + UiSymbols.cell('│')
                + CellText.fit(panePrefix(side(index, false), false, file.afterDigits), right);
        }
        var value = content(index);
        return value == null ? "" : prefix(value, file);
    }
    dev.tuiframe.geometry.Rect textPane(int fileIndex, boolean before) {
        var file = files.get(fileIndex);
        int split = (width - 1) / 2;
        int start = parallel() ? (before ? 0 : split + 1) + (lineNumbers ? (before ? file.beforeDigits : file.afterDigits) + 3 : 2)
            : lineNumbers ? file.beforeDigits + file.afterDigits + 4 : 2;
        int end = parallel() && before ? split : width;
        return new dev.tuiframe.geometry.Rect(start, 0, Math.max(0, end - start), 1);
    }
    private String prefix(TextComparison.Row value, File file) {
        if (!lineNumbers) return value.marker() + " ";
        return String.format("%" + file.beforeDigits + "s %" + file.afterDigits + "s %c ",
            value.before() < 0 ? "" : value.before() + 1, value.after() < 0 ? "" : value.after() + 1, value.marker());
    }
    private String panePrefix(TextComparison.Row value, boolean before, int digits) {
        if (value == null) return "";
        if (!lineNumbers) return (value.marker() == ' ' ? ' ' : before ? '-' : '+') + " ";
        int number = before ? value.before() : value.after();
        return String.format("%" + digits + "s %c ", number < 0 ? "" : number + 1, value.marker() == ' ' ? ' ' : before ? '-' : '+');
    }
    String displayChrome(int index, int left, int cells) {
        var row = rows.get(index);
        if (row.kind() == Kind.COLUMNS) {
            int split = (width - 1) / 2, right = width - split - 1;
            return CellText.clip(CellText.fit("Before", split) + UiSymbols.cell('│') + CellText.fit("After", right), 0, cells);
        }
        return CellText.clip(row.text(), left, cells);
    }
    List<GitTextTab.StyleSpan> spans(int index) {
        if (!parallelRow(index)) return List.of();
        int split = (width - 1) / 2; var result = new ArrayList<GitTextTab.StyleSpan>();
        var before = side(index, true); var after = side(index, false);
        if (before != null && before.marker() == '-') result.add(new GitTextTab.StyleSpan(0, split, GitDiffStyles.DELETION));
        if (after != null && after.marker() == '+') result.add(new GitTextTab.StyleSpan(split + 1, width - split - 1, GitDiffStyles.ADDITION));
        return result;
    }
    WidgetStyleRole styleAt(int index, int column) {
        for (var span : spans(index)) if (column >= span.column() && column < span.column() + span.width()) return span.role();
        return rows.get(index).style();
    }
    boolean selectable(int row) { var value = row(row); return value != null && (value.kind() == Kind.FILE || value.kind() == Kind.DIFF || value.kind() == Kind.MESSAGE); }
    String text(int row) {
        if (parallelRow(row)) {
            var before = side(row, true); var after = side(row, false);
            return (before == null ? "" : before.label()) + UiSymbols.drawing(" │ ") + (after == null ? "" : after.label());
        }
        var value = content(row);
        return value == null ? rows.get(row).text() : value.label();
    }
    String copyAll() {
        var result = new ArrayList<String>(titles.get());
        for (var file : files) {
            result.add(file.input.marker() + " " + file.input.label());
            if (file.expanded && file.diff != null) for (var row : file.diff.rows()) result.add(row.label());
            else if (file.expanded && !file.error.isEmpty()) result.add(file.error);
        }
        return String.join("\n", result);
    }
    String status(int index) {
        var row = row(index); if (row == null || row.file() < 0) return "Select a file";
        var file = files.get(row.file());
        return !file.error.isEmpty() ? file.error : file.loading ? UiSymbols.drawing("Reading Diff · ") + file.input.label()
            : file.input.label() + (parallelRow(index) ? beforeSelected ? UiSymbols.drawing(" · Before side") : UiSymbols.drawing(" · After side") : "")
                + UiSymbols.drawing(" · Enter expand/collapse · R retry · Alt+↑/↓ change");
    }
    int index(String key, int fallbackFile) {
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            if (row.key().equals(key) || row.secondaryRow() >= 0 && key.equals("file:" + row.file() + ":row:" + row.secondaryRow())) return i;
        }
        return fallbackFile < 0 ? firstFile() : header(fallbackFile);
    }
    int sourceIndex(int file, int source) {
        var indices = files.get(file).sourceToView;
        return indices == null || source < 0 || source >= indices.length || indices[source] < 0 ? header(file) : indices[source];
    }
    void width(int value) {
        value = Math.max(0, Math.min(65536, value));
        if (width != value || rowSymbols != UiSymbols.current()) {
            boolean previous = parallel(); width = value;
            if (previous != parallel()) closeText();
            rebuild();
        }
    }
    void toggle(int index, boolean current) {
        var row = row(index); if (row == null || row.kind() != Kind.FILE) return;
        var file = files.get(row.file()); file.expanded = !file.expanded; file.revision++; file.loading = false; file.error = "";
        if (!file.expanded) file.closeText();
        file.touched = ++clock;
        if (file.expanded && file.diff == null && !current) file.error = "Repository context changed; reopen comparison";
        rebuild();
    }
    boolean collapse(int index) {
        var row = row(index); if (row == null || row.file() < 0 || !files.get(row.file()).expanded) return false;
        toggle(header(row.file()), true); return true;
    }
    void expand(int index, boolean current) {
        var row = row(index); if (row != null && row.kind() == Kind.FILE && !files.get(row.file()).expanded) toggle(index, current);
    }
    void retry(int index, boolean current) {
        var row = row(index); if (row == null || row.file() < 0) return; var file = files.get(row.file());
        if (!current) { file.error = "Repository context changed; reopen comparison"; rebuild(); return; }
        file.expanded = true; file.loading = false; file.error = ""; file.revision++; rebuild();
    }
    boolean requested() { return files.stream().anyMatch(file -> file.expanded && file.diff == null && file.error.isEmpty() && !file.loading); }
    Load takeRequest() {
        for (int i = 0; i < files.size(); i++) {
            var file = files.get(i);
            if (file.expanded && file.diff == null && file.error.isEmpty() && !file.loading) {
                file.loading = true; rebuild(); return new Load(i, file.revision, file.input);
            }
        }
        return null;
    }
    boolean current(Load request) {
        return request.file() >= 0 && request.file() < files.size() && files.get(request.file()).revision == request.revision()
            && files.get(request.file()).expanded && files.get(request.file()).loading && files.get(request.file()).input == request.input();
    }
    void accept(Load request, RepositoryDiff diff) {
        if (!current(request)) return;
        var file = files.get(request.file());
        if (!diff.path().equals(file.input.path())) { file.loading = false; file.error = "Diff file identity changed; reopen comparison"; rebuild(); return; }
        acceptContent(request, DiffContent.of(diff));
    }
    void acceptCaptured(Load request, DiffContent diff) { acceptContent(request, diff); }
    private void acceptContent(Load request, DiffContent diff) {
        if (!current(request)) return;
        var file = files.get(request.file()); file.loading = false;
        long chars = characters(diff); int count = diff.rows().size();
        while (true) {
            int loaded = 0, rows = count; long total = chars; File oldest = null;
            for (var other : files) if (other != file && other.diff != null) {
                loaded++; rows += other.diff.rows().size(); total += characters(other.diff);
                if (!other.expanded && (oldest == null || other.touched < oldest.touched)) oldest = other;
            }
            if (loaded < MAX_LOADED_FILES && rows <= MAX_ROWS && total <= MAX_CHARACTERS) break;
            if (oldest == null) { file.error = "Diff view limit; collapse some files and press R to retry"; rebuild(); return; }
            oldest.closeText(); oldest.diff = null;
        }
        file.closeText(); file.diff = diff; file.error = ""; file.touched = ++clock;
        file.beforeDigits = file.afterDigits = 5;
        for (var row : diff.rows()) {
            if (row.before() >= 0) file.beforeDigits = Math.max(file.beforeDigits, Long.toString((long) row.before() + 1).length());
            if (row.after() >= 0) file.afterDigits = Math.max(file.afterDigits, Long.toString((long) row.after() + 1).length());
        }
        file.added = (int) diff.rows().stream().filter(row -> row.marker() == '+').count();
        file.removed = (int) diff.rows().stream().filter(row -> row.marker() == '-').count();
        rebuild();
    }
    void failure(Load request, String message) { if (current(request)) { var file = files.get(request.file()); file.loading = false; file.error = message; rebuild(); } }
    void cancelled(Load request) { failure(request, "Read cancelled; press R to retry"); }
    int initial(RepositoryDiff diff) {
        for (int i = 0; i < files.size(); i++) {
            var file = files.get(i);
            if (file.input.path().equals(diff.path())) {
                file.expanded = true; file.loading = true;
                accept(new Load(i, file.revision, file.input), diff); return header(i);
            }
        }
        throw new IllegalArgumentException("Initial Diff is outside this file list");
    }
    List<GitTextTab.DecorationCell> decorations(int index) {
        var row = rows.get(index); var result = new ArrayList<GitTextTab.DecorationCell>();
        if (parallelRow(index)) {
            int split = (width - 1) / 2;
            result.add(new GitTextTab.DecorationCell(split, UiSymbols.cell('│'), GitDiffStyles.MUTED));
            if (lineNumbers) for (int start : new int[] {0, split + 1}) {
                var value = side(index, start == 0); if (value == null) continue;
                int number = start == 0 ? value.before() : value.after();
                var file = files.get(row.file());
                String label = String.format("%" + (start == 0 ? file.beforeDigits : file.afterDigits) + "s", number < 0 ? "" : number + 1);
                for (int x = 0; x < label.length(); x++) if (label.charAt(x) != ' ')
                    result.add(new GitTextTab.DecorationCell(start + x, String.valueOf(label.charAt(x)), GitDiffStyles.MUTED));
            }
        } else if (row.kind() == Kind.FILE) {
            var file = files.get(row.file()); String label = row.text();
            result.add(new GitTextTab.DecorationCell(2, String.valueOf(file.input.marker()), GitDiffStyles.marker(file.input.marker())));
            if (file.added >= 0) {
                int start = label.lastIndexOf(" +" + file.added + UiSymbols.drawing(" −") + file.removed);
                if (start >= 0) {
                    int plus = start + 1, minus = plus + String.valueOf(file.added).length() + 2;
                    for (int x = plus; x < label.length(); x++) if (label.charAt(x) != ' ')
                        result.add(new GitTextTab.DecorationCell(CellText.width(label.substring(0, x)), String.valueOf(label.charAt(x)),
                            x < minus ? GitDiffStyles.ADDED : GitDiffStyles.REMOVED));
                }
            }
        } else if (lineNumbers && row.kind() == Kind.DIFF && row.sourceRow() >= 0) {
            var value = content(index);
            if (value.marker() == '+' || value.marker() == '-' || value.marker() == ' ')
                for (int x = 0; x < Math.min(files.get(row.file()).beforeDigits + files.get(row.file()).afterDigits + 1, gutter(index).length()); x++) if (gutter(index).charAt(x) != ' ')
                    result.add(new GitTextTab.DecorationCell(x, String.valueOf(gutter(index).charAt(x)), GitDiffStyles.MUTED));
        }
        return List.copyOf(result);
    }
    List<dev.tuiframe.geometry.Rect> numberRanges(int index) {
        if (!lineNumbers || content(index) == null) return List.of();
        var file = files.get(rows.get(index).file());
        var result = new ArrayList<dev.tuiframe.geometry.Rect>();
        if (parallelRow(index)) {
            int split = (width - 1) / 2;
            if (side(index, true) != null && side(index, true).before() >= 0)
                result.add(new dev.tuiframe.geometry.Rect(0, 0, file.beforeDigits, 1));
            if (side(index, false) != null && side(index, false).after() >= 0)
                result.add(new dev.tuiframe.geometry.Rect(split + 1, 0, file.afterDigits, 1));
        } else {
            if (content(index).before() >= 0) result.add(new dev.tuiframe.geometry.Rect(0, 0, file.beforeDigits, 1));
            if (content(index).after() >= 0) result.add(new dev.tuiframe.geometry.Rect(file.beforeDigits + 1, 0, file.afterDigits, 1));
        }
        return List.copyOf(result);
    }

    private void rebuild() {
        rowSymbols = UiSymbols.current();
        var previous = rows; var next = new ArrayList<Row>();
        String separator = UiSymbols.cell('─').repeat(Math.max(0, width));
        var currentTitles = titles.get();
        for (int i = 0; i < currentTitles.size(); i++) next.add(new Row("title:" + i, Kind.TITLE, -1, -1, currentTitles.get(i), i == 0 ? GitDiffStyles.TITLE : GitDiffStyles.MUTED));
        int known = 0, added = 0, removed = 0;
        for (var file : files) if (file.added >= 0) { known++; added += file.added; removed += file.removed; }
        next.add(new Row("summary", Kind.SUMMARY, -1, -1, files.size() + " files"
            + (known == 0 ? "" : UiSymbols.drawing(" · ") + (known < files.size() ? known + UiSymbols.drawing(" loaded · ") : "") + "+" + added + UiSymbols.drawing(" −") + removed), GitDiffStyles.MUTED));
        if (mode == dev.tuink.tui.flow.DiffLayout.PARALLEL && !parallel())
            next.add(new Row("narrow", Kind.SUMMARY, -1, -1, UiSymbols.drawing("Parallel needs 41 columns · showing Unified"), GitDiffStyles.MUTED));
        for (int i = 0; i < files.size(); i++) {
            var file = files.get(i); String key = "file:" + i;
            next.add(new Row(key + ":separator", Kind.SEPARATOR, i, -1, separator, GitDiffStyles.MUTED));
            String label = (file.expanded ? UiSymbols.drawing("▾ ") : UiSymbols.drawing("▸ ")) + file.input.marker() + " " + file.input.label();
            String counts = file.added < 0 ? "" : " +" + file.added + UiSymbols.drawing(" −") + file.removed;
            if (!counts.isEmpty()) label += " ".repeat(Math.max(1, width - CellText.width(label) - counts.length())) + counts;
            next.add(new Row(key, Kind.FILE, i, -1, label, GitDiffStyles.FILE));
            if (!file.expanded) continue;
            if (!file.error.isEmpty()) next.add(new Row(key + ":error", Kind.MESSAGE, i, -1, "  " + GitPath.display(file.error), GitDiffStyles.REMOVED));
            else if (file.diff == null) next.add(new Row(key + ":loading", Kind.MESSAGE, i, -1, UiSymbols.drawing("  Reading Diff…"), GitDiffStyles.MUTED));
            else {
                if (parallel() && file.diff.rows().stream().anyMatch(row -> row.marker() == '+' || row.marker() == '-' || row.marker() == ' '))
                    next.add(new Row(key + ":columns", Kind.COLUMNS, i, -1, UiSymbols.drawing("Before │ After"), GitDiffStyles.MUTED));
                for (int r = 0; r < file.diff.rows().size(); r++) {
                    var value = file.diff.rows().get(r);
                    if (value.marker() == 'h' && (value.text().startsWith("--- ") || value.text().startsWith("+++ "))) continue;
                    if (parallel() && (value.marker() == '-' || value.marker() == '+')) {
                        var before = new ArrayList<Integer>(); var after = new ArrayList<Integer>(); int end = r;
                        while (end < file.diff.rows().size()) {
                            char marker = file.diff.rows().get(end).marker();
                            if (marker == '-') before.add(end); else if (marker == '+') after.add(end); else break;
                            end++;
                        }
                        for (int n = 0; n < Math.max(before.size(), after.size()); n++) {
                            int old = n < before.size() ? before.get(n) : -1, fresh = n < after.size() ? after.get(n) : -1;
                            int primary = fresh >= 0 ? fresh : old, secondary = fresh >= 0 ? old : -1;
                            next.add(new Row(key + ":row:" + primary, Kind.DIFF, i, primary, secondary, "", null));
                        }
                        r = end - 1; continue;
                    }
                    WidgetStyleRole style = switch (value.marker()) {
                        case '+' -> GitDiffStyles.ADDITION; case '-' -> GitDiffStyles.DELETION; case '@' -> GitDiffStyles.HUNK;
                        case 'h' -> GitDiffStyles.MUTED; default -> null;
                    };
                    String rowLabel = value.marker() == '+' || value.marker() == '-' || value.marker() == ' '
                        ? prefix(value, file) : value.text();
                    next.add(new Row(key + ":row:" + r, Kind.DIFF, i, r, rowLabel, style));
                }
            }
        }
        if (files.isEmpty()) next.add(new Row("empty", Kind.MESSAGE, -1, -1, "No changed files", GitDiffStyles.MUTED));
        for (var file : files) {
            file.sourceToView = file.diff == null || !file.expanded ? null : new int[file.diff.rows().size()];
            if (file.sourceToView != null) Arrays.fill(file.sourceToView, -1);
        }
        for (int index = 0; index < next.size(); index++) {
            var row = next.get(index);
            if (row.file() < 0 || row.sourceRow() < 0) continue;
            var indices = files.get(row.file()).sourceToView;
            indices[row.sourceRow()] = index;
            if (row.secondaryRow() >= 0) indices[row.secondaryRow()] = index;
        }
        rows = List.copyOf(next); changed.accept(previous);
    }
    private static long characters(DiffContent diff) {
        long result = 0; for (var row : diff.rows()) result += row.text().length(); return result;
    }
    private static char changeMarker(RepositoryBranches.ChangeKind kind) { return kind.name().charAt(0); }
    private static String pathLabel(RepositoryBranches.Change change) {
        return change.beforePath() != null && change.afterPath() != null && !change.beforePath().equals(change.afterPath())
            ? change.beforePath().label() + UiSymbols.drawing(" → ") + change.afterPath().label() : change.path().label();
    }
}
