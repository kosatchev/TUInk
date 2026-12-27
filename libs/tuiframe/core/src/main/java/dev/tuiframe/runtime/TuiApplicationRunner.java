package dev.tuiframe.runtime;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Runs one terminal frontend on a {@link TuiEventLoop}.
 *
 * <p>All frontend callbacks execute sequentially on the calling thread. The
 * frontend therefore remains the owner of its application state, while this
 * runner owns only the ordering of turn preparation, frame scheduling and
 * input polling. Terminal resource lifecycle remains the caller's
 * responsibility.</p>
 *
 * @param <E> physical input event type
 */
public final class TuiApplicationRunner<E> {
    private static final long INPUT_BACKPRESSURE_WAIT_NANOS = 8_000_000L;
    private static final int MAX_IMMEDIATE_TURNS = 8;
    private static final long MAX_IMMEDIATE_NANOS = 8_000_000L;
    private final TuiEventLoop<E> eventLoop;
    private final BackpressureWait backpressureWait;
    private final TuiEventLoop.NanoClock clock;

    public TuiApplicationRunner(TuiEventLoop<E> eventLoop) {
        this(eventLoop, TuiApplicationRunner::waitForInputCapacity);
    }

    TuiApplicationRunner(TuiEventLoop<E> eventLoop, BackpressureWait backpressureWait) {
        this(eventLoop, backpressureWait, System::nanoTime);
    }

    TuiApplicationRunner(TuiEventLoop<E> eventLoop, BackpressureWait backpressureWait, TuiEventLoop.NanoClock clock) {
        this.eventLoop = Objects.requireNonNull(eventLoop, "eventLoop");
        this.backpressureWait = Objects.requireNonNull(backpressureWait, "backpressure wait");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Runs turns until either the frontend or event loop stops.
     *
     * <p>Each turn prepares frontend state, claims and completes a pending
     * frame, then polls using the current frontend deadline and delivers the
     * complete poll result. Ready local work can request more preparation and
     * rendering before polling, bounded to eight turns or eight milliseconds
     * between input polls. Idle and end-of-input results are delivered too.
     * Frontends may opt into additional idle polls against the same deadline
     * while there is no work, input, resize, redraw or stop request.
     * A stop during preparation skips the frame and input poll; a stop during
     * rendering completes the frame before returning without polling input.
     * If rendering fails, the active frame is completed as not rendered before
     * the failure propagates, and {@link Frontend#frameEnded(boolean)} is not
     * called.</p>
     *
     * @throws IOException when input polling fails
     */
    public void run(Frontend<E> frontend) throws IOException {
        Objects.requireNonNull(frontend, "frontend");
        TurnDeadline deadline = new TurnDeadline(frontend);
        int immediateTurns = 0;
        long immediateStarted = 0L;

        while (eventLoop.running() && frontend.running()) {
            long turnStarted = immediateTurns == 0 ? clock.nanoTime() : immediateStarted;
            eventLoop.beginTurn();
            frontend.prepareTurn();
            if (!eventLoop.running() || !frontend.running()) {
                break;
            }

            TuiEventLoop.FrameTicket frameTicket = eventLoop.beginFrame();
            if (frameTicket != null) {
                boolean rendered = false;
                boolean renderCompleted = false;
                try {
                    rendered = frontend.renderFrame(frameTicket);
                    renderCompleted = true;
                } finally {
                    eventLoop.endFrame(frameTicket, renderCompleted && rendered);
                }
                frontend.frameEnded(rendered);
            }

            if (!eventLoop.running() || !frontend.running()) {
                break;
            }
            if (frontend.hasImmediateWork() || eventLoop.turnRequested()) {
                if (immediateTurns == 0) immediateStarted = turnStarted;
                if (++immediateTurns < MAX_IMMEDIATE_TURNS
                    && clock.nanoTime() - immediateStarted < MAX_IMMEDIATE_NANOS) continue;
            }
            if (!frontend.acceptsInput()) {
                backpressureWait.pause(INPUT_BACKPRESSURE_WAIT_NANOS);
                continue;
            }
            immediateTurns = 0;
            deadline.reset();
            do {
                var poll = eventLoop.poll(deadline);
                frontend.handlePoll(poll);
                if (poll.event() != null || poll.resized() || poll.endOfInput()) break;
            } while (eventLoop.running() && frontend.canWaitForWakeup() && frontend.running() && frontend.acceptsInput()
                && !frontend.hasImmediateWork() && eventLoop.canContinuePolling(deadline));
        }
    }

    /** Anchor the delay at the first timed read. Short idle polls must never restart it. */
    private static final class TurnDeadline implements TuiEventLoop.Deadline {
        private final Frontend<?> frontend;
        private boolean initialized;
        private long started;
        private long delay;

        TurnDeadline(Frontend<?> frontend) { this.frontend = frontend; }
        void reset() { initialized = false; }

        @Override public long nanosUntil(long now) {
            if (!initialized) {
                started = now;
                delay = frontend.nanosUntilWakeup(now);
                initialized = true;
            }
            return delay < 0L ? -1L : Math.max(0L, delay - (now - started));
        }
    }

    private static void waitForInputCapacity(long nanos) throws IOException {
        try {
            TimeUnit.NANOSECONDS.sleep(nanos);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            var failure = new InterruptedIOException("Input backpressure wait was interrupted");
            failure.initCause(interrupted);
            throw failure;
        }
    }

    @FunctionalInterface
    interface BackpressureWait { void pause(long nanos) throws IOException; }

    /**
     * Owner-thread callbacks for one terminal application frontend.
     *
     * <p>The runner never invokes callbacks concurrently. Implementations may
     * retain ordinary mutable owner-thread state, but must not close terminal
     * resources from an implicit runner lifecycle: {@link #run(Frontend)} does
     * not own those resources.</p>
     */
    public interface Frontend<E> {
        /** Returns whether the application wants another turn. */
        boolean running();

        /** False keeps physical input queued while preparation/rendering and stop checks continue. */
        default boolean acceptsInput() { return true; }

        /** True only for ready local work; pending asynchronous work must wait for a poll deadline. */
        default boolean hasImmediateWork() { return false; }

        /**
         * Called after an idle result. Opt in only when all outstanding work
         * has a deadline, a signal or a readiness check in hasImmediateWork.
         * The default retains one preparation per physical poll.
         */
        default boolean canWaitForWakeup() { return false; }

        /** Prepares application state before the current turn claims a frame. */
        void prepareTurn();

        /**
         * Renders the claimed frame and returns whether it completed
         * successfully.
         */
        boolean renderFrame(TuiEventLoop.FrameTicket frameTicket);

        /** Runs after a normally completed frame has been returned to the scheduler. */
        default void frameEnded(boolean rendered) {
        }

        /** Returns nanoseconds until the next wakeup, or a negative value for no deadline. */
        long nanosUntilWakeup(long nowNanos);

        /** Handles one complete poll result, including idle and end-of-input results. */
        void handlePoll(TuiEventLoop.Poll<E> poll);
    }
}
