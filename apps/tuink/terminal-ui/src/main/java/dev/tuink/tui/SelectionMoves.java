package dev.tuink.tui;

import dev.tuink.tui.command.TuinkCommand;
import java.util.ArrayDeque;
import java.util.function.Predicate;

/** Bounded owner-thread input waiting for line geometry. */
final class SelectionMoves {
    private static final int CAPACITY = 256;
    private static final int MOVES_PER_TURN = 32;

    private static final class Run {
        final TuinkCommand command;
        int remaining;
        Run(TuinkCommand command) { this.command = command; }
    }

    private final ArrayDeque<Run> runs = new ArrayDeque<>();
    private int size;

    int size() { return size; }
    boolean pending() { return size > 0; }
    boolean acceptsInput() { return size < CAPACITY; }

    void add(TuinkCommand command) {
        assert acceptsInput();
        if (runs.isEmpty() || runs.getLast().command != command) runs.addLast(new Run(command));
        runs.getLast().remaining++;
        size++;
    }

    int drain(int limit, Predicate<TuinkCommand> move) {
        int initial = size;
        int budget = Math.min(limit, MOVES_PER_TURN);
        while (pending() && initial - size < budget) {
            Run run = runs.getFirst();
            if (!move.test(run.command)) break;
            if (--run.remaining == 0) runs.removeFirst();
            size--;
        }
        return initial - size;
    }

    void clear() {
        runs.clear();
        size = 0;
    }
}
