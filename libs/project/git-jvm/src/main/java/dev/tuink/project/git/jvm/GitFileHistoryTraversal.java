package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryFileHistory.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Bounded per-branch rename walks; immutable results are shared by subsequent pages. */
final class GitFileHistoryTraversal {
    private static final int MAX_NAMES = 128, MAX_CANDIDATES = 65536, MAX_BYTES = 32 * 1024 * 1024;
    @FunctionalInterface interface Walker {
        List<Entry> read(String object, GitPath path, int count, boolean renamesOnly) throws IOException, InterruptedException;
    }
    private record Tip(String name, String object) {}
    private record State(String version, List<Tip> tips) {}
    private record Data(List<Entry> entries, boolean more, List<String> absent) {}
    private record Cached(Target target, String version, int limit, Data data) {}
    static final class Cache {
        private volatile Cached last;
        Data get(Target target, String version, int limit) {
            var value = last;
            return value != null && value.target().equals(target) && value.version().equals(version) && value.limit() == limit ? value.data() : null;
        }
        void put(Target target, String version, int limit, Data data) { last = new Cached(target, version, limit, data); }
    }
    private static final class Candidate {
        final Entry entry;
        final SortedSet<String> branches = new TreeSet<>();
        Candidate(Entry entry) { this.entry = entry; }
        Entry result() { return new Entry(entry.commit(), entry.change(), List.copyOf(branches)); }
    }
    /** The graph can be large; retain only a bounded set of selected file commits and one current OID. */
    private static final class TopologicalOrder extends java.io.OutputStream {
        private final Map<String, Candidate> candidates;
        private final int limit;
        private final byte[] object = new byte[64];
        private int length;
        final List<Candidate> values = new ArrayList<>();
        TopologicalOrder(Map<String, Candidate> candidates, int limit) { this.candidates = candidates; this.limit = limit; }
        @Override public void write(int value) throws IOException {
            if (value == '\n') {
                if (length != 40 && length != 64) throw GitReadContext.invalid("Invalid history graph object identity");
                if (values.size() < limit) {
                    var candidate = candidates.get(new String(object, 0, length, StandardCharsets.US_ASCII));
                    if (candidate != null) values.add(candidate);
                }
                length = 0;
            } else {
                if (length == object.length || !(value >= '0' && value <= '9' || value >= 'a' && value <= 'f'))
                    throw GitReadContext.invalid("Invalid history graph object identity");
                object[length++] = (byte) value;
            }
        }
        @Override public void write(byte[] bytes, int offset, int count) throws IOException {
            Objects.checkFromIndexSize(offset, count, bytes.length);
            for (int end = offset + count; offset < end; offset++) write(bytes[offset] & 255);
        }
        void finish() throws IOException {
            if (length != 0) throw GitReadContext.invalid("Incomplete history graph object identity");
        }
    }
    private final GitReadContext read;
    private final Cache cache;
    private final Walker walker;
    GitFileHistoryTraversal(GitReadContext read, Cache cache, Walker walker) {
        this.read = read; this.cache = cache; this.walker = walker;
    }

    Page page(PageRequest request) throws IOException, InterruptedException {
        int available = Math.min(request.size(), read.limits.historyCommits() - request.offset());
        if (available < 1) throw new GitProcess.Failure(RepositoryService.Problem.OUTPUT_LIMIT, "History limit: " + read.limits.historyCommits() + " commits");
        Target target = request.target();
        State before = state(target);
        if (!request.traversalVersion().isEmpty() && !before.version().equals(request.traversalVersion())) throw changed();
        Data data;
        if (target.view() == View.CURRENT) {
            data = new Data(walker.read(target.context().head().objectId(), target.path(), target.filters().active()?read.limits.historyCommits()+1:request.offset() + available + 1, false), false, List.of());
        } else {
            data = cache.get(target, before.version(), read.limits.historyCommits());
            if (data == null) {
                data = collect(target, before.tips());
                if (!before.equals(state(target))) throw changed();
                cache.put(target, before.version(), read.limits.historyCommits(), data);
            }
        }
        if (!before.equals(state(target))) throw changed();
        boolean filterLimited=false;
        if(target.filters().active()) {
            filterLimited=data.more()||data.entries().size()>read.limits.historyCommits();
            String path=target.filters().path();
            var filtered=data.entries().stream().limit(read.limits.historyCommits()).filter(e->target.filters().matches(e.commit()))
                .filter(e->path.isEmpty()||pathMatches(e.change().beforePath(),path)||pathMatches(e.change().afterPath(),path)).toList();
            data=new Data(filtered,false,data.absent());
        }
        int first = Math.min(request.offset(), data.entries().size());
        int end = Math.min(first + available, data.entries().size());
        return new Page(request, data.entries().subList(first, end), data.more() || end < data.entries().size(), before.version(),
            request.offset() == 0 ? data.absent() : List.of(),filterLimited);
    }

    void verify(EntryRequest selected) throws IOException, InterruptedException {
        State current = state(selected.target());
        if (!current.version().equals(selected.page().traversalVersion())) throw changed();
        if (current.tips().isEmpty()) throw changed();
        var arguments = new ArrayList<>(List.of("rev-list", "--max-count=1", selected.entry().commit().objectId(), "--not"));
        current.tips().stream().map(Tip::object).distinct().forEach(arguments::add);
        arguments.add("--");
        var reachable = read.run(true, arguments.toArray(String[]::new));
        if (reachable.exitCode() != 0 || reachable.stdout().length != 0)
            throw GitReadContext.changed("Commit is no longer available in this file history; refresh History");
    }

    private static boolean pathMatches(GitPath value,String path){return value!=null&&value.utf8().map(name->name.equals(path)||name.startsWith(path+"/")).orElse(false);}
    private State state(Target target) throws IOException, InterruptedException {
        read.verify(target.context().head());
        String boundary = read.historyVersion();
        if(target.filters().active())try {boundary=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((boundary+"\0"+target.filters()).getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        if (target.view() == View.CURRENT) {
            String oid = target.context().head().objectId();
            return new State(boundary, oid.isEmpty() ? List.of() : List.of(new Tip(target.context().head().name(), oid)));
        }
        byte[] bytes = read.query(true, "for-each-ref", "--sort=refname", "--count=" + (RepositoryHistory.MAX_REFS + 1),
            "--format=%(refname)%00%(objectname)%00", "refs/heads/");
        var cursor = new GitBranchRecords.Cursor(bytes); var tips = new ArrayList<Tip>();
        while (cursor.more()) {
            String name = GitReadContext.utf8(cursor.field()), object = GitBranchRecords.ascii(cursor.field()); cursor.newline();
            if (!name.startsWith("refs/heads/") || !object.matches("[0-9a-f]{40}|[0-9a-f]{64}"))
                throw GitReadContext.invalid("Invalid local branch reference");
            tips.add(new Tip(name.substring(11), object));
            if (tips.size() > RepositoryHistory.MAX_REFS) throw limit("File history supports at most 512 local branches");
        }
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(boundary.getBytes(StandardCharsets.US_ASCII)); digest.update(bytes);
            return new State(HexFormat.of().formatHex(digest.digest()), List.copyOf(tips));
        } catch (java.security.NoSuchAlgorithmException unavailable) { throw new AssertionError(unavailable); }
    }

    private Data collect(Target target, List<Tip> tips) throws IOException, InterruptedException {
        var aliases = new LinkedHashSet<GitPath>(); aliases.add(target.path());
        String head = target.context().head().objectId();
        for (var entry : walker.read(head, target.path(), MAX_NAMES + 1, true)) {
            if (entry.change().beforePath() != null) aliases.add(entry.change().beforePath());
            if (entry.change().afterPath() != null) aliases.add(entry.change().afterPath());
            if (aliases.size() > MAX_NAMES) throw limit("File rename history exceeds 128 names");
        }
        var candidates = new LinkedHashMap<String, Candidate>();
        var byRoot = new HashMap<String, List<Candidate>>(); var absent = new ArrayList<String>();
        long bytes = 0; boolean more = false;
        for (var tip : tips) {
            read.check();
            List<Candidate> branch = byRoot.get(tip.object());
            if (branch == null) {
                GitPath path = resolve(target, tip.object(), aliases);
                var entries = path == null ? List.<Entry>of() : walker.read(tip.object(), path,
                    target.view() == View.LATEST_LOCAL ? 1 : read.limits.historyCommits() + 1, false);
                more |= target.view() != View.LATEST_LOCAL && entries.size() > read.limits.historyCommits();
                var values = new ArrayList<Candidate>();
                for (var entry : entries) {
                    String id = entry.commit().objectId(); Candidate value = candidates.get(id);
                    if (value == null) {
                        bytes += estimate(entry);
                        if (candidates.size() >= MAX_CANDIDATES || bytes > MAX_BYTES) throw limit("File history traversal limit reached; choose Current branch");
                        value = new Candidate(entry); candidates.put(id, value);
                    } else if (!value.entry.change().equals(entry.change())) {
                        throw GitReadContext.invalid("Ambiguous file lineage across local branches");
                    }
                    values.add(value);
                }
                branch = List.copyOf(values); byRoot.put(tip.object(), branch);
            }
            if (branch.isEmpty()) absent.add(tip.name());
            else branch.getFirst().branches.add(tip.name());
        }
        List<Candidate> ordered;
        if (target.view() == View.LATEST_LOCAL) ordered = latest(candidates);
        else {
            ordered = new ArrayList<>();
            if (!candidates.isEmpty()) {
                var arguments = new ArrayList<>(List.of("rev-list", "--topo-order"));
                tips.stream().map(Tip::object).distinct().forEach(arguments::add); arguments.add("--");
                var order = new TopologicalOrder(candidates, read.limits.historyCommits() + 1);
                // Streaming bounds retained memory independently of unrelated commits.
                // The existing read deadline and cancellation still bound native traversal.
                read.queryTo(order, Long.MAX_VALUE, arguments.toArray(String[]::new));
                order.finish(); ordered = order.values;
            }
        }
        more |= ordered.size() > read.limits.historyCommits();
        return new Data(ordered.stream().map(Candidate::result).toList(), more, List.copyOf(absent));
    }

    private GitPath resolve(Target target, String object, Set<GitPath> aliases) throws IOException, InterruptedException {
        var arguments = new ArrayList<>(List.of("ls-tree", "-z", object, "--"));
        for (var alias : aliases) alias.utf8().ifPresent(arguments::add);
        var present = new LinkedHashSet<GitPath>();
        if (arguments.size() > 4) {
            byte[] tree = read.query(true, arguments.toArray(String[]::new));
            int start = 0;
            for (int i = 0; i < tree.length; i++) if (tree[i] == 0) {
                int tab = start; while (tab < i && tree[tab] != '\t') tab++;
                if (tab == i) throw GitReadContext.invalid("Invalid historical tree entry");
                var path = new GitPath(Arrays.copyOfRange(tree, tab + 1, i));
                if (aliases.contains(path)) present.add(path);
                start = i + 1;
            }
        }
        if (present.contains(target.path())) return target.path();
        if (present.size() == 1) return present.iterator().next();
        if (present.size() > 1) throw GitReadContext.invalid("Several historical file names exist in a branch");
        String head = target.context().head().objectId();
        if (!head.isEmpty() && !head.equals(object)) {
            var changes = GitTreeReader.changes(read, head, object, RepositoryHistory.MAX_COMMITS);
            if (changes.truncated()) throw limit("Rename comparison exceeds the file history limit");
            var renamed = new LinkedHashSet<GitPath>();
            for (var change : changes.changes()) if (change.beforePath() != null && aliases.contains(change.beforePath())
                && change.afterPath() != null && !change.beforePath().equals(change.afterPath())) renamed.add(change.afterPath());
            if (renamed.size() == 1) return renamed.iterator().next();
            if (renamed.size() > 1) throw GitReadContext.invalid("Ambiguous rename in another branch");
        }
        // A missing tree entry may be the result of a real deletion. Preserve
        // its historical event, rather than manufacturing an empty snapshot.
        for (var alias : aliases) if (alias.utf8().isPresent() && !walker.read(object, alias, 1, false).isEmpty()) return alias;
        return null;
    }

    private static List<Candidate> latest(Map<String, Candidate> values) {
        var children = new HashMap<String, Integer>();
        for (var value : values.values()) for (String parent : value.entry.commit().parents())
            if (values.containsKey(parent)) children.merge(parent, 1, Integer::sum);
        Comparator<Candidate> order = Comparator.<Candidate, java.time.Instant>comparing(
            v -> java.time.OffsetDateTime.parse(v.entry.commit().authoredAt()).toInstant()).reversed()
            .thenComparing(v -> v.entry.commit().objectId());
        var ready = new PriorityQueue<>(order);
        values.forEach((id, value) -> { if (!children.containsKey(id)) ready.add(value); });
        var result = new ArrayList<Candidate>();
        while (!ready.isEmpty()) {
            var value = ready.remove(); result.add(value);
            for (String parent : value.entry.commit().parents()) if (values.containsKey(parent)
                && children.computeIfPresent(parent, (key, count) -> count - 1) == 0) ready.add(values.get(parent));
        }
        return result;
    }
    private static long estimate(Entry value) {
        var c = value.commit(); var change = value.change();
        return 512L + 2L * (c.subject().length() + c.author().length() + c.parents().size() * 64L)
            + (change.beforePath() == null ? 0 : change.beforePath().bytes().length)
            + (change.afterPath() == null ? 0 : change.afterPath().bytes().length);
    }
    private static GitProcess.Failure changed() { return GitReadContext.changed("Local branches or history boundaries changed; refresh History"); }
    private static GitProcess.Failure limit(String message) { return new GitProcess.Failure(RepositoryService.Problem.OUTPUT_LIMIT, message); }
}
