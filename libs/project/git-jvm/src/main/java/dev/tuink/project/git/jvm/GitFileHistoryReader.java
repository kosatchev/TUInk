package dev.tuink.project.git.jvm;

import dev.tuink.editor.diff.TextComparison;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryFileHistory.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** One literal path. Replay the bounded prefix because Git --skip can lose rename tracking. */
final class GitFileHistoryReader {
    private final GitReadContext read;
    private final GitFileHistoryTraversal.Cache cache;
    private java.util.Set<String> shallow;
    private boolean filtered;
    GitFileHistoryReader(GitReadContext read, GitFileHistoryTraversal.Cache cache) { this.read = read; this.cache = cache; }

    Page page(PageRequest request) throws IOException, InterruptedException {
        filtered=request.target().filters().active();
        return new GitFileHistoryTraversal(read, cache, this::history).page(request);
    }

    private List<Entry> history(String object, GitPath file, int count, boolean renamesOnly) throws IOException, InterruptedException {
        if (object.isEmpty()) return List.of();
        String path = file.utf8().orElseThrow(() -> GitReadContext.invalid("This platform cannot read this historical file name"));
        var arguments = new ArrayList<>(List.of("log", "-z", "--follow", "--topo-order", "--raw", "--no-abbrev",
            "--no-show-signature", "--no-notes", "--no-decorate", "--no-color", "--encoding=UTF-8",
            "--no-ext-diff", "--no-textconv", "--diff-merges=first-parent", "--find-renames=50%", "-l1000",
            filtered?"--format=%H%x00%P%x00%an%x00%ae%x00%aI%x00%B%x00":"--format=%H%x00%P%x00%an%x00%aI%x00%s%x00", "--max-count=" + count));
        if (renamesOnly) arguments.add("--diff-filter=R");
        arguments.addAll(List.of(object, "--", path));
        byte[] bytes = read.query(true, arguments.toArray(String[]::new));
        if (shallow == null) shallow = read.shallowRoots();
        var cursor = new Cursor(bytes); var entries = new ArrayList<Entry>();
        while (cursor.more()) {
            cursor.separators(); if (!cursor.more()) break;
            String oid = cursor.text(64), parents = cursor.text(65536), author = cursor.text(4096),
                email=filtered?cursor.text(4096):"", date = cursor.text(128), message = cursor.text(filtered?128*1024:16384), subject=message.split("\n",2)[0];
            var raw = new ByteArrayOutputStream(); cursor.separators();
            while (cursor.more() && cursor.peek() == ':') {
                byte[] header = cursor.field(256); raw.writeBytes(header); raw.write(0);
                String token = GitBranchRecords.ascii(header);
                raw.writeBytes(cursor.field(65536)); raw.write(0);
                String status = token.substring(token.lastIndexOf(' ') + 1);
                if (status.startsWith("R") || status.startsWith("C")) { raw.writeBytes(cursor.field(65536)); raw.write(0); }
                cursor.separators();
            }
            var changes = GitBranchRecords.changes(raw.toByteArray(), 2);
            if (changes.truncated() || changes.changes().size() != 1) throw GitReadContext.invalid("Ambiguous file history change");
            var commit = new RepositoryHistory.Commit(oid, parents.isEmpty() ? List.of() : List.of(parents.split(" ")),
                author, date, subject, shallow.contains(oid),message,email);
            entries.add(new Entry(commit, changes.changes().getFirst()));
            if (entries.size() > count) throw GitReadContext.invalid("Oversized file history metadata");
        }
        return List.copyOf(entries);
    }

    Content content(ContentRequest request) throws IOException, InterruptedException {
        verify(request.selected());
        var entry = request.selected().entry(); var change = entry.change();
        String object = change.afterObject(), mode = change.afterMode();
        String label = "Commit @" + entry.commit().objectId().substring(0, 7);
        if (request.previous()) {
            if (entry.commit().shallowBoundary()) throw GitReadContext.invalid("Previous version is unavailable at a shallow history boundary");
            var parents = GitHistoryRecords.parents(read.object("commit", entry.commit().objectId(), 128 * 1024));
            String parent = parents.isEmpty() ? "" : parents.getFirst();
            if (!parent.isEmpty() && read.run(true, "cat-file", "-e", parent + "^{commit}").exitCode() != 0)
                throw GitReadContext.invalid("Previous version is unavailable (shallow history or missing parent)");
            object = change.beforeObject(); mode = change.beforeMode();
            label = parent.isEmpty() ? "Empty file" : "Parent @" + parent.substring(0, 7);
        }
        if (mode.equals("160000") || mode.equals("040000")) throw GitReadContext.invalid("Non-blob historical entry: text comparison is unavailable");
        byte[] bytes = read.blob(object);
        verify(request.selected());
        return new Content(bytes, object, label);
    }
    boolean current(EntryRequest request) throws IOException, InterruptedException { verify(request); return true; }

    Diff diff(CompareRequest request) throws IOException, InterruptedException {
        verify(request.selected());
        var entry = request.selected().entry(); var commit = entry.commit(); var change = entry.change();
        String selected = "Commit @" + commit.objectId().substring(0, 7);
        TextComparison text;
        if (request.mode() == CompareMode.PREVIOUS) {
            if (commit.shallowBoundary()) throw GitReadContext.invalid("Previous version is unavailable at a shallow history boundary");
            var parents = GitHistoryRecords.parents(read.object("commit", commit.objectId(), 128 * 1024));
            String base = parents.isEmpty() ? "" : parents.getFirst();
            if (!base.isEmpty() && read.run(true, "cat-file", "-e", base + "^{commit}").exitCode() != 0)
                throw GitReadContext.invalid("Previous version is unavailable (shallow history or missing parent)");
            text = GitTreeReader.text(read, change, base.isEmpty() ? "Empty file" : "Parent @" + base.substring(0, 7), selected);
        } else {
            String left = selected + ": " + (change.afterPath() == null ? "∅" : change.afterPath().label());
            String right;
            List<String> after;
            if (request.after() instanceof dev.tuink.project.git.RepositoryFileHistory.Revision revision) {
                verify(revision.entry());
                if (!revision.entry().target().context().location().equals(request.selected().target().context().location()))
                    throw GitReadContext.invalid("File versions belong to different repositories");
                after = GitComparison.lines(read.blob(revision.entry().entry().change().afterObject()));
                right = "Commit @" + revision.entry().entry().commit().objectId().substring(0, 7);
            } else {
                var buffer = (dev.tuink.project.git.RepositoryFileHistory.Buffer) request.after();
                after = buffer.lines(); right = buffer.label();
                long bytes = 0;
                for (String line : after) {
                    bytes += line.getBytes(StandardCharsets.UTF_8).length;
                    if (bytes > read.limits.diffBytes()) throw new GitProcess.Failure(RepositoryService.Problem.OUTPUT_LIMIT,
                        "Git Diff limit: " + read.limits.diffBytes() + " bytes per input");
                }
            }
            if (change.afterMode().equals("160000") || change.afterMode().equals("040000"))
                text = summary(left, right, "Non-blob historical entry: text comparison is unavailable");
            else {
                var before = GitComparison.lines(read.blob(change.afterObject()));
                text = before == null || after == null ? summary(left, right, "Binary or non-UTF-8 content: text comparison is unavailable")
                    : request.reversed() ? UnifiedComparison.render(right, left, after, before, read.cancelled)
                    : UnifiedComparison.render(left, right, before, after, read.cancelled);
            }
        }
        verify(request.selected());
        if (request.after() instanceof dev.tuink.project.git.RepositoryFileHistory.Revision revision) verify(revision.entry());
        return new Diff(request, text);
    }
    private void verify(EntryRequest selected) throws IOException, InterruptedException {
        new GitFileHistoryTraversal(read, cache, this::history).verify(selected);
    }
    private static TextComparison summary(String left, String right, String notice) {
        return new TextComparison(List.of(new TextComparison.Row('h', -1, -1, -1, "--- " + left),
            new TextComparison.Row('h', -1, -1, -1, "+++ " + right),
            new TextComparison.Row('h', -1, -1, -1, notice)), List.of(), false, notice);
    }
    private static final class Cursor {
        private final byte[] bytes;
        private int at;
        Cursor(byte[] bytes) { this.bytes = bytes; }
        boolean more() { return at < bytes.length; }
        byte peek() { return bytes[at]; }
        void separators() { while (more() && (bytes[at] == 0 || bytes[at] == '\n')) at++; }
        String text(int limit) throws IOException { return new String(field(limit), StandardCharsets.UTF_8); }
        byte[] field(int limit) throws IOException {
            int start = at; while (at < bytes.length && bytes[at] != 0) at++;
            if (at == bytes.length || at - start > limit) throw GitReadContext.invalid("Incomplete or oversized file history metadata");
            return Arrays.copyOfRange(bytes, start, at++);
        }
    }
}
