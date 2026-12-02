package dev.tuink.workbench.context;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class ProjectContextTest {
    @Test void reopeningTheSameResourceRevokesOldWorkAndClosingRevokesTheCurrentProject() {
        var context = new ProjectContext<String>();
        context.open("memory:project");
        var first = context.capture();
        assertTrue(context.current(first));
        context.open("memory:project");
        assertFalse(context.current(first));
        var second = context.capture();
        assertTrue(context.current(second));
        context.close();
        assertFalse(context.current(second));
        assertNull(context.root());
    }
}
