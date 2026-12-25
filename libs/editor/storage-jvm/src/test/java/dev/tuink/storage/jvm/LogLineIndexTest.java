package dev.tuink.storage.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class LogLineIndexTest {
    @Test
    void countsCrLfOnceAcrossBlocksAndIgnoresLineBreakBytesInsideUtf16Characters() {
        for (var charset : List.of(StandardCharsets.UTF_8, StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE)) {
            boolean wide = charset != StandardCharsets.UTF_8;
            boolean littleEndian = charset == StandardCharsets.UTF_16LE;
            int units = JvmLogByteAccess.BLOCK / (wide ? 2 : 1);
            byte[] first = ("a".repeat(units - 2) + "\r\r").getBytes(charset);
            byte[] second = "\n\u0a00\u010d\r\nx\ny\rz".getBytes(charset);
            var index = new LogLineIndex();
            index.visit(0, first, wide, littleEndian);

            assertEquals(3, index.lineAt(first.length, second, 0, wide, littleEndian));
            assertEquals(3, index.lineAt(first.length, second, wide ? 2 : 1, wide, littleEndian));
            assertEquals(6, index.lineAt(first.length, second, second.length, wide, littleEndian));
        }
    }
}
