package dev.tuink.project.git;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

/** Repository-relative identity from a NUL-delimited Git response. Labels are never input paths. */
public final class GitPath {
    private final byte[] bytes;
    private final String label;

    public GitPath(byte[] bytes) {
        this.bytes = Objects.requireNonNull(bytes).clone();
        if (bytes.length == 0 || bytes[0] == '/') throw new IllegalArgumentException("Expected a relative Git path");
        int start = 0;
        for (int index = 0; index <= bytes.length; index++) {
            if (index < bytes.length && bytes[index] == 0) throw new IllegalArgumentException("NUL in Git path");
            if (index == bytes.length || bytes[index] == '/') {
                int length = index - start;
                if (length == 0 && index != bytes.length || length == 1 && bytes[start] == '.'
                    || length == 2 && bytes[start] == '.' && bytes[start + 1] == '.')
                    throw new IllegalArgumentException("Invalid Git path component");
                start = index + 1;
            }
        }
        label = display(new String(bytes, StandardCharsets.UTF_8));
    }

    public byte[] bytes() { return bytes.clone(); }
    public String label() { return label; }
    public Optional<String> utf8() {
        try {
            return Optional.of(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString());
        } catch (CharacterCodingException unsupported) { return Optional.empty(); }
    }
    public static String display(String text) {
        StringBuilder result = new StringBuilder();
        text.codePoints().forEach(value -> {
            switch (value) {
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                case '\\' -> result.append("\\\\");
                default -> {
                    if (Character.isISOControl(value) || value == 0x2028 || value == 0x2029)
                        result.append(String.format("\\u%04x", value));
                    else result.appendCodePoint(value);
                }
            }
        });
        return result.toString();
    }
    @Override public boolean equals(Object other) { return other instanceof GitPath path && Arrays.equals(bytes, path.bytes); }
    @Override public int hashCode() { return Arrays.hashCode(bytes); }
    @Override public String toString() { return label; }
}
