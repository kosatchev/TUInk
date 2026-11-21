package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryBranches.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;

/** NUL fields carry identities; display strings never become refs or operation paths. */
final class GitBranchRecords {
    static Catalog catalog(Request request, byte[] bytes, int limit) throws IOException {
        var cursor = new Cursor(bytes); var refs = new ArrayList<Ref>(); int records = 0, omitted = 0;
        while (cursor.more()) {
            byte[][] fields = new byte[8][];
            for (int i = 0; i < fields.length; i++) fields[i] = cursor.field();
            cursor.newline(); records++;
            String name = GitReadContext.utf8(fields[0]), oid = ascii(fields[1]), type = ascii(fields[2]);
            if (!GitReadContext.utf8(fields[3]).isEmpty()) continue; // remote HEAD aliases are not branch choices.
            if (!type.equals("commit")) { omitted++; continue; }
            Scope scope = name.startsWith("refs/heads/") ? Scope.LOCAL : name.startsWith("refs/remotes/") ? Scope.REMOTE : null;
            if (scope == null) throw GitReadContext.invalid("Unexpected branch namespace");
            String upstream = GitReadContext.utf8(fields[4]), track = ascii(fields[5]);
            Tracking tracking = upstream.isEmpty() ? Tracking.NONE : track.equals("[gone]") ? Tracking.GONE : Tracking.KNOWN;
            long ahead = 0, behind = 0;
            if (!track.isEmpty() && !track.equals("[gone]")) {
                var match = java.util.regex.Pattern.compile("\\[(?:ahead ([0-9]+))?(?:, )?(?:behind ([0-9]+))?\\]").matcher(track);
                if (!match.matches() || match.group(1) == null && match.group(2) == null) throw GitReadContext.invalid("Invalid upstream counts");
                ahead = match.group(1) == null ? 0 : Long.parseLong(match.group(1));
                behind = match.group(2) == null ? 0 : Long.parseLong(match.group(2));
            }
            if (refs.size() < limit) refs.add(new Ref(name, name.substring(scope == Scope.LOCAL ? 11 : 13), oid, scope,
                new String(fields[7], StandardCharsets.UTF_8), new String(fields[6], StandardCharsets.UTF_8), upstream, tracking, ahead, behind));
        }
        return new Catalog(request, refs, records > limit, omitted);
    }
    static Comparison changes(ComparisonRequest request, String base, String target, byte[] bytes, int limit) throws IOException {
        var parsed = changes(bytes, limit);
        return new Comparison(request, base, target, parsed.changes(), parsed.truncated());
    }
    record Changes(java.util.List<Change> changes, boolean truncated) {}
    static Changes changes(byte[] bytes, int limit) throws IOException {
        var cursor = new Cursor(bytes); var changes = new ArrayList<Change>(); boolean truncated = false;
        while (cursor.more()) {
            String[] header = ascii(cursor.field()).split(" ", -1);
            if (header.length != 5 || !header[0].startsWith(":")) throw GitReadContext.invalid("Invalid tree change header");
            String beforeMode = header[0].substring(1), afterMode = header[1];
            for (String mode : new String[]{beforeMode, afterMode})
                if (!mode.matches("000000|100[0-7]{3}|120000|160000|040000")) throw GitReadContext.invalid("Unsupported tree entry mode");
            for (String oid : new String[]{header[2], header[3]})
                if (!oid.matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw GitReadContext.invalid("Invalid tree object identity");
            if (!header[4].matches("[AMDRCT](?:[0-9]{1,3})?")) throw GitReadContext.invalid("Unsupported tree change");
            char status = header[4].charAt(0);
            if (header[4].length() > 1 && ("RCM".indexOf(status) < 0 || Integer.parseInt(header[4].substring(1)) > 100)
                || "RC".indexOf(status) >= 0 && header[4].length() == 1)
                throw GitReadContext.invalid("Invalid tree change score");
            if (beforeMode.equals("000000") != header[2].matches("0+") || afterMode.equals("000000") != header[3].matches("0+")
                || beforeMode.equals("000000") != (status == 'A') || afterMode.equals("000000") != (status == 'D'))
                throw GitReadContext.invalid("Inconsistent tree change identity");
            GitPath first = new GitPath(cursor.field()), second = null;
            if (status == 'R' || status == 'C') second = new GitPath(cursor.field());
            ChangeKind kind = switch (status) {
                case 'A' -> ChangeKind.ADDED; case 'D' -> ChangeKind.DELETED; case 'R' -> ChangeKind.RENAMED;
                case 'C' -> ChangeKind.COPIED; case 'T' -> ChangeKind.TYPE_CHANGED; default -> ChangeKind.MODIFIED;
            };
            if (changes.size() < limit) changes.add(new Change(kind, status == 'A' ? null : first,
                status == 'D' ? null : second == null ? first : second, beforeMode, afterMode,
                header[2].matches("0+") ? "" : header[2], header[3].matches("0+") ? "" : header[3]));
            else truncated = true;
        }
        return new Changes(java.util.List.copyOf(changes), truncated);
    }
    private static String ascii(byte[] bytes) throws IOException {
        for (byte b : bytes) if (b < 0 || b == 0) throw GitReadContext.invalid("Invalid ASCII Git metadata");
        return new String(bytes, StandardCharsets.US_ASCII);
    }
    private static final class Cursor {
        private final byte[] bytes; private int at;
        Cursor(byte[] bytes) { this.bytes = bytes; }
        boolean more() { return at < bytes.length; }
        byte[] field() throws IOException {
            int start = at; while (at < bytes.length && bytes[at] != 0) at++;
            if (at == bytes.length) throw GitReadContext.invalid("Incomplete NUL-delimited Git response");
            return Arrays.copyOfRange(bytes, start, at++);
        }
        void newline() throws IOException { if (at >= bytes.length || bytes[at++] != '\n') throw GitReadContext.invalid("Invalid ref record terminator"); }
    }
}
