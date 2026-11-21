package dev.tuink.project.git.jvm;

import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositorySnapshot.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;

/** Strict porcelain v2 -z records; rename sources consume their own NUL-delimited field. */
final class PorcelainStatus {
    private PorcelainStatus() {}
    static RepositorySnapshot parse(Location location, byte[] bytes, int maximumEntries) {
        if (maximumEntries < 1) throw new IllegalArgumentException("Invalid status row limit");
        String oid = null, branch = null, upstream = "";
        long ahead = 0, behind = 0;
        var entries = new ArrayList<Entry>();
        boolean truncated = false;
        int offset = 0;
        while (offset < bytes.length) {
            int end = end(bytes, offset);
            byte[] record = Arrays.copyOfRange(bytes, offset, end);
            offset = end + 1;
            if (record.length == 0) throw invalid();
            if (record[0] == '#') {
                String header = new String(record, StandardCharsets.UTF_8);
                if (header.startsWith("# branch.oid ")) oid = header.substring(13);
                else if (header.startsWith("# branch.head ")) branch = header.substring(14);
                else if (header.startsWith("# branch.upstream ")) upstream = header.substring(18);
                else if (header.startsWith("# branch.ab ")) {
                    var values = header.substring(12).split(" ", -1);
                    if (values.length != 2 || !values[0].matches("\\+[0-9]+") || !values[1].matches("-[0-9]+")) throw invalid();
                    ahead = Long.parseLong(values[0].substring(1)); behind = Long.parseLong(values[1].substring(1));
                }
                continue;
            }
            Entry entry;
            if (record[0] == '?') {
                if (record.length < 3 || record[1] != ' ') throw invalid();
                entry = new Entry(new GitPath(Arrays.copyOfRange(record, 2, record.length)), null,
                    Change.NONE, Change.UNTRACKED, false, Submodule.NONE);
            } else {
                int fields = switch (record[0]) { case '1' -> 8; case '2' -> 9; case 'u' -> 10; default -> throw invalid(); };
                byte[][] parts = split(record, fields);
                String xy = ascii(parts[1]), sub = ascii(parts[2]);
                if (xy.length() != 2 || sub.length() != 4 || !(sub.equals("N...") || sub.matches("S[.C][.M][.U]"))) throw invalid();
                GitPath original = null;
                if (record[0] == '2') {
                    if (!ascii(parts[8]).matches("[RC][0-9]{1,3}")) throw invalid();
                    int originalEnd = end(bytes, offset);
                    original = new GitPath(Arrays.copyOfRange(bytes, offset, originalEnd)); offset = originalEnd + 1;
                }
                entry = new Entry(new GitPath(parts[fields]), original, change(xy.charAt(0)), change(xy.charAt(1)),
                    record[0] == 'u', sub.equals("N...") ? Submodule.NONE
                        : new Submodule(true, sub.charAt(1) == 'C', sub.charAt(2) == 'M', sub.charAt(3) == 'U'));
            }
            if (entries.size() < maximumEntries) entries.add(entry); else truncated = true;
        }
        if (oid == null || branch == null || branch.isEmpty() || !(oid.equals("(initial)") || oid.matches("[0-9a-f]{40}|[0-9a-f]{64}"))) throw invalid();
        HeadKind kind = oid.equals("(initial)") ? HeadKind.UNBORN : branch.equals("(detached)") ? HeadKind.DETACHED : HeadKind.BRANCH;
        return new RepositorySnapshot(location, new Head(kind, kind == HeadKind.DETACHED ? "" : branch,
            kind == HeadKind.UNBORN ? "" : oid, upstream, ahead, behind), entries, truncated);
    }
    private static int end(byte[] bytes, int start) {
        for (int index = start; index < bytes.length; index++) if (bytes[index] == 0) return index;
        throw invalid();
    }
    private static byte[][] split(byte[] bytes, int fields) {
        byte[][] result = new byte[fields + 1][];
        int start = 0;
        for (int part = 0; part < fields; part++) {
            int end = start;
            while (end < bytes.length && bytes[end] != ' ') end++;
            if (end == start || end == bytes.length) throw invalid();
            result[part] = Arrays.copyOfRange(bytes, start, end); start = end + 1;
        }
        result[fields] = Arrays.copyOfRange(bytes, start, bytes.length);
        return result;
    }
    private static String ascii(byte[] bytes) {
        for (byte value : bytes) if (value < 0 || value == 0) throw invalid();
        return new String(bytes, StandardCharsets.US_ASCII);
    }
    private static Change change(char value) {
        return switch (value) {
            case '.' -> Change.NONE; case 'A' -> Change.ADDED; case 'M' -> Change.MODIFIED; case 'D' -> Change.DELETED;
            case 'R' -> Change.RENAMED; case 'C' -> Change.COPIED; case 'T' -> Change.TYPE_CHANGED; case 'U' -> Change.UNMERGED;
            default -> throw invalid();
        };
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid Git porcelain v2 response"); }
}
