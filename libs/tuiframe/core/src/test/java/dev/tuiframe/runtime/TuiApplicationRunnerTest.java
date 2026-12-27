package dev.tuiframe.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongUnaryOperator;
import org.junit.jupiter.api.Test;

class TuiApplicationRunnerTest {
    @Test
    void idlePollsKeepTheOriginalDeadlineAndStillDeliverAllResults() throws Exception {
        var clock = new AtomicLong(Long.MAX_VALUE - 1);
        var timeouts = new ArrayList<Long>();
        var frontend = new RecordingFrontend<String>();
        frontend.canWait = true;
        var queries = new AtomicInteger();
        frontend.nanosUntilWakeup = now -> queries.getAndIncrement() == 0 ? 123_000_000L : -1L;
        var loop = new TuiEventLoop<String>(timeout -> {
            timeouts.add(timeout);
            clock.addAndGet(timeout * 1_000_000L);
            return timeouts.size() < 4 ? TuiEventLoop.Read.idle() : TuiEventLoop.Read.end();
        }, clock::get);
        new TuiApplicationRunner<>(loop).run(frontend);
        assertEquals(List.of(50L, 50L, 23L, 16L), timeouts);
        assertEquals(2, queries.get());
        assertEquals(2, frontend.prepareCount);
        assertEquals(4, frontend.polls.size());
        assertEquals(1, frontend.frames.size());
    }

    @Test
    void idleWaitStopsForInputWorkRedrawResizeAndStopEvenWithoutATimer() throws Exception {
        var frontend = new RecordingFrontend<String>();
        frontend.canWait = true;
        var reads = new AtomicInteger();
        var prepared = new ArrayList<Integer>();
        var loop = new TuiEventLoop<String>(timeout -> {
            prepared.add(frontend.prepareCount);
            return reads.incrementAndGet() == 3 ? TuiEventLoop.Read.event("Escape") : TuiEventLoop.Read.idle();
        });
        frontend.onPoll = poll -> {
            switch (reads.get()) {
                case 2 -> loop.requestTurn();
                case 4 -> loop.invalidate();
                case 5 -> loop.requestResize();
                case 7 -> loop.requestStop();
                default -> assertTrue(reads.get() < 7);
            }
        };
        new TuiApplicationRunner<>(loop).run(frontend);
        assertEquals(List.of(1, 1, 2, 3, 4, 5, 6), prepared);
        assertEquals("Escape", frontend.polls.get(2).event());
        assertTrue(frontend.polls.get(5).resized());
        assertEquals(List.of(true, false, false, true), fullRedrawFlags(frontend.frames));
    }

    @Test
    void idleWaitChecksLocalWorkAndBackpressureBeforeReadingAgain() throws Exception {
        var frontend = new RecordingFrontend<String>();
        frontend.canWait = true;
        var reads = new AtomicInteger();
        var waits = new AtomicInteger();
        var loop = new TuiEventLoop<String>(timeout -> {
            assertTrue(frontend.acceptsInput);
            return reads.incrementAndGet() == 3 ? TuiEventLoop.Read.end() : TuiEventLoop.Read.idle();
        });
        frontend.hasImmediateWork = () -> reads.get() == 1 && frontend.prepareCount == 1;
        frontend.onPoll = poll -> {
            if (reads.get() == 2) frontend.acceptsInput = false;
        };
        new TuiApplicationRunner<>(loop, nanos -> {
            waits.incrementAndGet();
            frontend.acceptsInput = true;
        }).run(frontend);
        assertEquals(1, waits.get());
        assertEquals(4, frontend.prepareCount);
    }

    @Test
    void workPublishedDuringRenderingRequestsOneMoreTurnWithoutAnotherFrame() throws Exception {
        var frontend = new RecordingFrontend<String>();
        var loop = new TuiEventLoop<String>(timeout -> {
            assertEquals(2, frontend.prepareCount);
            return TuiEventLoop.Read.end();
        });
        frontend.onRender = ticket -> {
            loop.requestTurn();
            loop.requestTurn();
            return true;
        };
        new TuiApplicationRunner<>(loop, nanos -> {}, () -> 0L).run(frontend);
        assertEquals(1, frontend.frames.size());
    }

    @Test
    void repeatedWorkSignalsUseTheSameFairnessBudgetAsImmediateWork() throws Exception {
        var frontend = new RecordingFrontend<String>();
        var loop = new TuiEventLoop<String>(timeout -> TuiEventLoop.Read.end());
        frontend.onPrepare = loop::requestTurn;
        new TuiApplicationRunner<>(loop, nanos -> {}, () -> 0L).run(frontend);
        assertEquals(8, frontend.prepareCount);
        assertEquals(1, frontend.frames.size());
    }

    @Test
    void readyLocalWorkPreparesAndRendersBeforeAnotherPhysicalPoll() throws Exception {
        AtomicInteger ready = new AtomicInteger(2);
        RecordingFrontend<String> frontend = new RecordingFrontend<>();
        TuiEventLoop<String> loop = new TuiEventLoop<>(timeout -> {
            assertEquals(0, ready.get(), "Ready local work must be collected before an input read can block");
            return TuiEventLoop.Read.end();
        });
        frontend.hasImmediateWork = () -> ready.get() > 0;
        frontend.onPrepare = () -> { ready.decrementAndGet(); loop.invalidate(); };

        new TuiApplicationRunner<>(loop, nanos -> { }, () -> 0L).run(frontend);

        assertEquals(2, frontend.prepareCount);
        assertEquals(2, frontend.frames.size());
        assertEquals(1, frontend.polls.size());
    }

    @Test
    void immediateWorkStillPollsPhysicalInputEveryEightTurnsAndResetsItsBudget() throws Exception {
        RecordingFrontend<String> frontend = new RecordingFrontend<>();
        List<Integer> turnsAtPoll = new ArrayList<>();
        TuiEventLoop<String> loop = new TuiEventLoop<>(timeout -> {
            turnsAtPoll.add(frontend.prepareCount);
            return turnsAtPoll.size() == 1 ? TuiEventLoop.Read.event("Escape") : TuiEventLoop.Read.end();
        });
        frontend.hasImmediateWork = () -> true;
        frontend.onPrepare = loop::invalidate;

        new TuiApplicationRunner<>(loop, nanos -> { }, () -> 0L).run(frontend);

        assertEquals(List.of(8, 16), turnsAtPoll);
        assertEquals(16, frontend.frames.size(), "Each ready turn must still complete its frame");
        assertEquals("Escape", frontend.polls.getFirst().event());
    }

    @Test
    void immediateWorkTimeBudgetIncludesPreparationAndResetsAfterPhysicalPoll() throws Exception {
        AtomicLong clock = new AtomicLong();
        RecordingFrontend<String> frontend = new RecordingFrontend<>();
        List<Integer> turnsAtPoll = new ArrayList<>();
        List<Long> timesAtPoll = new ArrayList<>();
        TuiEventLoop<String> loop = new TuiEventLoop<>(timeout -> {
            turnsAtPoll.add(frontend.prepareCount);
            timesAtPoll.add(clock.get());
            return turnsAtPoll.size() == 1 ? TuiEventLoop.Read.event("Escape") : TuiEventLoop.Read.end();
        });
        frontend.hasImmediateWork = () -> true;
        frontend.onPrepare = () -> { clock.addAndGet(4_000_000L); loop.invalidate(); };

        new TuiApplicationRunner<>(loop, nanos -> { }, clock::get).run(frontend);

        assertEquals(List.of(2, 4), turnsAtPoll, "An expensive ready turn must reach input before the count limit");
        assertEquals(List.of(8_000_000L, 16_000_000L), timesAtPoll);
        assertEquals(4, frontend.frames.size());
    }

    @Test
    void inputBackpressureKeepsPreparingAndStopsWithoutConsumingPhysicalInput() throws Exception {
        AtomicInteger polls = new AtomicInteger();
        TuiEventLoop<String> loop = new TuiEventLoop<>(timeout -> {
            polls.incrementAndGet(); return TuiEventLoop.Read.event("must stay queued");
        });
        RecordingFrontend<String> frontend = new RecordingFrontend<>();
        frontend.acceptsInput = false;
        frontend.onPrepare = () -> { if (frontend.prepareCount == 4) loop.requestStop(); };
        List<Long> waits = new ArrayList<>();

        new TuiApplicationRunner<>(loop, waits::add).run(frontend);

        assertEquals(0, polls.get());
        assertEquals(4, frontend.prepareCount);
        assertEquals(3, waits.size());
        assertTrue(waits.stream().allMatch(nanos -> nanos > 0 && nanos <= 16_000_000L));
        assertEquals(1, frontend.frames.size());
    }

    @Test
    void acceptingInputAfterBackpressureRetainsItsOriginalOrder() throws Exception {
        ScriptedInput<String> input = new ScriptedInput<>(TuiEventLoop.Read.event("first"),
            TuiEventLoop.Read.event("second"), TuiEventLoop.Read.end());
        TuiEventLoop<String> loop = new TuiEventLoop<>(input);
        RecordingFrontend<String> frontend = new RecordingFrontend<>();
        frontend.acceptsInput = false;
        AtomicInteger waits = new AtomicInteger();
        new TuiApplicationRunner<>(loop, nanos -> {
            if (waits.incrementAndGet() == 2) frontend.acceptsInput = true;
        }).run(frontend);
        assertEquals(List.of("first", "second"), frontend.polls.stream()
            .map(TuiEventLoop.Poll::event).filter(java.util.Objects::nonNull).toList());
        assertEquals(2, waits.get());
    }

    @Test
    void rendersInitialFullFrameThenEventFrameAndDeliversEndOfInput() throws Exception {
        ScriptedInput<String> input = new ScriptedInput<>(
            TuiEventLoop.Read.event("key"),
            TuiEventLoop.Read.end()
        );
        TuiEventLoop<String> loop = new TuiEventLoop<>(input);
        RecordingFrontend<String> frontend = new RecordingFrontend<>();
        List<String> trace = new ArrayList<>();
        frontend.onPrepare = () -> trace.add("prepare");
        frontend.onRender = ticket -> {
            trace.add("render:" + ticket.sequence() + ":" + ticket.fullRedraw());
            return true;
        };
        frontend.onFrameEnded = rendered -> trace.add("ended:" + rendered);
        frontend.onPoll = poll -> trace.add(
            "poll:" + poll.event() + ":" + poll.endOfInput()
        );

        new TuiApplicationRunner<>(loop).run(frontend);

        assertEquals(
            List.of(
                "prepare",
                "render:1:true",
                "ended:true",
                "poll:key:false",
                "prepare",
                "render:2:false",
                "ended:true",
                "poll:null:true"
            ),
            trace
        );
        assertFalse(loop.running());
    }

    @Test
    void idleReevaluatesDeadlineWithoutDispatchingInputOrRenderingAnotherFrame() throws Exception {
        ScriptedInput<String> input = new ScriptedInput<>(
            TuiEventLoop.Read.idle(),
            TuiEventLoop.Read.end()
        );
        TuiEventLoop<String> loop = new TuiEventLoop<>(input, () -> 42L);
        RecordingFrontend<String> frontend = new RecordingFrontend<>();
        AtomicInteger deadlines = new AtomicInteger();
        frontend.nanosUntilWakeup = now -> deadlines.getAndIncrement() == 0
            ? 1_000_001L
            : 0L;

        new TuiApplicationRunner<>(loop).run(frontend);

        assertEquals(2, frontend.prepareCount);
        assertEquals(1, frontend.frames.size());
        assertTrue(frontend.frames.get(0).fullRedraw());
        assertEquals(List.of(2L, 1L), input.timeouts);
        assertEquals(2, deadlines.get());
        assertEquals(2, frontend.polls.size());
        assertEquals(null, frontend.polls.get(0).event());
        assertFalse(frontend.polls.get(0).endOfInput());
        assertTrue(frontend.polls.get(1).endOfInput());
    }

    @Test
    void nonRenderedFrameRetriesWithItsFullRedrawRequirement() throws Exception {
        ScriptedInput<String> input = new ScriptedInput<>(
            TuiEventLoop.Read.idle(),
            TuiEventLoop.Read.end()
        );
        TuiEventLoop<String> loop = new TuiEventLoop<>(input);
        RecordingFrontend<String> frontend = new RecordingFrontend<>();
        AtomicInteger renders = new AtomicInteger();
        frontend.onRender = ticket -> renders.getAndIncrement() > 0;

        new TuiApplicationRunner<>(loop).run(frontend);

        assertEquals(List.of(true, true), fullRedrawFlags(frontend.frames));
        assertEquals(List.of(false, true), frontend.endedFrames);
    }

    @Test
    void invalidationDuringRenderSchedulesAnotherNonFullFrame() throws Exception {
        ScriptedInput<String> input = new ScriptedInput<>(
            TuiEventLoop.Read.idle(),
            TuiEventLoop.Read.end()
        );
        TuiEventLoop<String> loop = new TuiEventLoop<>(input);
        RecordingFrontend<String> frontend = new RecordingFrontend<>();
        AtomicInteger renders = new AtomicInteger();
        frontend.onRender = ticket -> {
            if (renders.getAndIncrement() == 0) {
                loop.invalidate();
            }
            return true;
        };

        new TuiApplicationRunner<>(loop).run(frontend);

        assertEquals(List.of(true, false), fullRedrawFlags(frontend.frames));
        assertEquals(List.of(true, true), frontend.endedFrames);
    }

    @Test
    void typedResizeDuringPollIsDeliveredAndForcesAFullFrame() throws Exception {
        AtomicReference<TuiEventLoop<String>> loopReference = new AtomicReference<>();
        AtomicInteger reads = new AtomicInteger();
        TuiEventLoop<String> loop = new TuiEventLoop<>(timeout -> {
            if (reads.getAndIncrement() == 0) {
                loopReference.get().requestResize("40x120");
                return TuiEventLoop.Read.idle();
            }
            return TuiEventLoop.Read.end();
        });
        loopReference.set(loop);
        RecordingFrontend<String> frontend = new RecordingFrontend<>();

        new TuiApplicationRunner<>(loop).run(frontend);

        assertEquals(List.of(true, true), fullRedrawFlags(frontend.frames));
        assertEquals("40x120", frontend.polls.get(0).event());
        assertTrue(frontend.polls.get(0).resized());
        assertFalse(frontend.polls.get(0).endOfInput());
        assertTrue(frontend.polls.get(1).endOfInput());
    }

    @Test
    void interruptDuringPollDeliversTheCurrentEventThenStops() throws Exception {
        AtomicReference<TuiEventLoop<String>> loopReference = new AtomicReference<>();
        TuiEventLoop<String> loop = new TuiEventLoop<>(timeout -> {
            loopReference.get().requestStop();
            return TuiEventLoop.Read.event("last");
        });
        loopReference.set(loop);
        RecordingFrontend<String> frontend = new RecordingFrontend<>();

        new TuiApplicationRunner<>(loop).run(frontend);

        assertEquals(1, frontend.prepareCount);
        assertEquals(1, frontend.frames.size());
        assertEquals(1, frontend.polls.size());
        assertEquals("last", frontend.polls.get(0).event());
        assertFalse(loop.running());
    }

    @Test
    void stoppedLoopDoesNotInvokeFrontendCallbacks() throws Exception {
        TuiEventLoop<String> loop = new TuiEventLoop<>(timeout -> {
            throw new AssertionError("input must not be polled");
        });
        loop.requestStop();
        RecordingFrontend<String> frontend = new RecordingFrontend<>();

        new TuiApplicationRunner<>(loop).run(frontend);

        assertEquals(0, frontend.runningChecks);
        assertEquals(0, frontend.prepareCount);
        assertEquals(List.of(), frontend.frames);
        assertEquals(List.of(), frontend.polls);
    }

    @Test
    void stoppingDuringPreparationSkipsRenderingAndLeavesQueuedInputUnread() throws Exception {
        for (boolean stopRuntime : List.of(false, true)) {
            ScriptedInput<String> input = new ScriptedInput<>(TuiEventLoop.Read.event("late edit"));
            TuiEventLoop<String> loop = new TuiEventLoop<>(input);
            RecordingFrontend<String> frontend = new RecordingFrontend<>();
            frontend.onPrepare = () -> {
                if (stopRuntime) loop.requestStop();
                else frontend.running = false;
            };

            new TuiApplicationRunner<>(loop).run(frontend);

            assertEquals(1, frontend.prepareCount);
            assertEquals(List.of(), frontend.frames);
            assertEquals(List.of(), frontend.endedFrames);
            assertEquals(List.of(), frontend.polls);
            assertEquals(List.of(), input.timeouts);
        }
    }

    @Test
    void stoppingDuringAFrameCompletesItAndLeavesQueuedInputUnread() throws Exception {
        for (boolean duringRender : List.of(false, true)) {
            ScriptedInput<String> input = new ScriptedInput<>(TuiEventLoop.Read.event("late edit"));
            TuiEventLoop<String> loop = new TuiEventLoop<>(input);
            RecordingFrontend<String> frontend = new RecordingFrontend<>();
            frontend.onRender = ticket -> {
                if (duringRender) frontend.running = false;
                return true;
            };
            frontend.onFrameEnded = rendered -> {
                if (!duringRender) loop.requestStop();
            };

            new TuiApplicationRunner<>(loop).run(frontend);

            assertEquals(1, frontend.prepareCount);
            assertEquals(1, frontend.frames.size());
            assertEquals(List.of(true), frontend.endedFrames);
            assertEquals(List.of(), frontend.polls);
            assertEquals(List.of(), input.timeouts);
        }
    }

    @Test
    void renderFailureEndsTicketAsFailedAndPropagates() {
        TuiEventLoop<String> loop = new TuiEventLoop<>(timeout -> {
            throw new AssertionError("input must not be polled");
        });
        RecordingFrontend<String> frontend = new RecordingFrontend<>();
        frontend.onRender = ticket -> {
            throw new IllegalStateException("render failed");
        };

        IllegalStateException error = assertThrows(
            IllegalStateException.class,
            () -> new TuiApplicationRunner<>(loop).run(frontend)
        );

        assertEquals("render failed", error.getMessage());
        assertEquals(List.of(), frontend.endedFrames);
        assertEquals(List.of(), frontend.polls);
        TuiEventLoop.FrameTicket retry = loop.beginFrame();
        assertTrue(retry.fullRedraw());
        loop.endFrame(retry, true);
    }

    @Test
    void pollingFailurePropagates() {
        TuiEventLoop<String> loop = new TuiEventLoop<>(timeout -> {
            throw new IOException("read failed");
        });
        RecordingFrontend<String> frontend = new RecordingFrontend<>();

        IOException error = assertThrows(
            IOException.class,
            () -> new TuiApplicationRunner<>(loop).run(frontend)
        );

        assertEquals("read failed", error.getMessage());
        assertEquals(1, frontend.frames.size());
        assertEquals(List.of(true), frontend.endedFrames);
        assertEquals(List.of(), frontend.polls);
    }

    @Test
    void pollHandlerFailurePropagates() {
        TuiEventLoop<String> loop = new TuiEventLoop<>(
            timeout -> TuiEventLoop.Read.event("key")
        );
        RecordingFrontend<String> frontend = new RecordingFrontend<>();
        frontend.onPoll = poll -> {
            throw new IllegalArgumentException("input failed");
        };

        IllegalArgumentException error = assertThrows(
            IllegalArgumentException.class,
            () -> new TuiApplicationRunner<>(loop).run(frontend)
        );

        assertEquals("input failed", error.getMessage());
        assertEquals(1, frontend.polls.size());
        TuiEventLoop.FrameTicket pending = loop.beginFrame();
        assertFalse(pending.fullRedraw());
        loop.endFrame(pending, true);
    }

    private static List<Boolean> fullRedrawFlags(List<TuiEventLoop.FrameTicket> frames) {
        return frames.stream().map(TuiEventLoop.FrameTicket::fullRedraw).toList();
    }

    private static final class RecordingFrontend<E> implements TuiApplicationRunner.Frontend<E> {
        private int runningChecks;
        private int prepareCount;
        private final List<TuiEventLoop.FrameTicket> frames = new ArrayList<>();
        private final List<Boolean> endedFrames = new ArrayList<>();
        private final List<TuiEventLoop.Poll<E>> polls = new ArrayList<>();
        private boolean running = true;
        private boolean acceptsInput = true;
        private boolean canWait;
        private BooleanSupplier hasImmediateWork = () -> false;
        private Runnable onPrepare = () -> { };
        private Function<TuiEventLoop.FrameTicket, Boolean> onRender = ticket -> true;
        private Consumer<Boolean> onFrameEnded = rendered -> { };
        private LongUnaryOperator nanosUntilWakeup = now -> -1L;
        private Consumer<TuiEventLoop.Poll<E>> onPoll = poll -> { };

        @Override
        public boolean running() {
            runningChecks++;
            return running;
        }

        @Override public boolean acceptsInput() { return acceptsInput; }
        @Override public boolean canWaitForWakeup() { return canWait; }

        @Override public boolean hasImmediateWork() { return hasImmediateWork.getAsBoolean(); }

        @Override
        public void prepareTurn() {
            prepareCount++;
            onPrepare.run();
        }

        @Override
        public boolean renderFrame(TuiEventLoop.FrameTicket frameTicket) {
            frames.add(frameTicket);
            return onRender.apply(frameTicket);
        }

        @Override
        public void frameEnded(boolean rendered) {
            endedFrames.add(rendered);
            onFrameEnded.accept(rendered);
        }

        @Override
        public long nanosUntilWakeup(long nowNanos) {
            return nanosUntilWakeup.applyAsLong(nowNanos);
        }

        @Override
        public void handlePoll(TuiEventLoop.Poll<E> poll) {
            polls.add(poll);
            onPoll.accept(poll);
        }
    }

    private static final class ScriptedInput<E> implements TuiEventLoop.TimedInput<E> {
        private final Queue<TuiEventLoop.Read<E>> reads = new ArrayDeque<>();
        private final List<Long> timeouts = new ArrayList<>();

        @SafeVarargs
        private ScriptedInput(TuiEventLoop.Read<E>... reads) {
            this.reads.addAll(List.of(reads));
        }

        @Override
        public TuiEventLoop.Read<E> poll(long timeoutMillis) {
            timeouts.add(timeoutMillis);
            return reads.remove();
        }
    }
}
