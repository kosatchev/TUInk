package dev.tuiframe.jline;

import dev.tuiframe.capability.ColorDepth;
import dev.tuiframe.capability.TerminalCapabilities;
import dev.tuiframe.input.ResizeEvent;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.jline.presentation.ScreenPresenter;
import dev.tuiframe.jline.presentation.TerminalPalette;
import dev.tuiframe.runtime.TuiEventLoop;
import java.io.IOException;
import java.util.Objects;

/**
 * Owns the reusable JLine runtime objects for one terminal application.
 *
 * <p>The runtime wires physical input decoding, resize and interrupt signals,
 * frame scheduling, and ANSI presentation around one {@link TerminalSession}.
 * The application remains responsible only for updating its model, painting
 * frames, and deciding when to stop.</p>
 */
public final class TerminalRuntime implements AutoCloseable {
    private final TerminalSession session;
    private final TerminalCapabilities capabilities;
    private final TuiEventLoop<TuiInputEvent> eventLoop;
    private final ScreenPresenter screenPresenter;
    private final TerminalPalette palette = new TerminalPalette();

    private TerminalRuntime(TerminalSession session, boolean colorEnabled) {
        this.session = Objects.requireNonNull(session, "session");
        this.capabilities = session.capabilities().withColorEnabled(colorEnabled);
        boolean queryColors = capabilities.colorDepth() == ColorDepth.ANSI_256
            || capabilities.colorDepth() == ColorDepth.TRUECOLOR;
        KeyDecoder decoder = queryColors
            ? new KeyDecoder(session.reader(), session.backspaceSendsCtrlH(), session.keyMap(), this::acceptColorResponse)
            : new KeyDecoder(session.reader(), session.backspaceSendsCtrlH(), session.keyMap());
        decoder.keyboard(session.keyboard());
        decoder.escapeTimeoutMillis(session.escapeTimeoutMillis());
        this.eventLoop = new TuiEventLoop<>(timeoutMillis -> {
            KeyDecoder.ReadResult result = decoder.read(timeoutMillis);
            return switch (result.status()) {
                case EVENT -> TuiEventLoop.Read.event(result.event());
                case IDLE -> TuiEventLoop.Read.idle();
                case END -> TuiEventLoop.Read.end();
            };
        });
        this.screenPresenter = new ScreenPresenter(session.writer(), capabilities, palette);
        session.onResize(() -> {
            TerminalSession.Dimensions observed = session.dimensions();
            eventLoop.requestResize(new ResizeEvent(
                Math.max(1, observed.rows()), Math.max(1, observed.columns())));
        });
        session.onInterrupt(eventLoop::requestStop);
        session.negotiateKeyboard();
        if (queryColors) {
            session.writer().print(TerminalPalette.query());
            session.writer().flush();
            if (session.writer().checkError()) throw new IllegalStateException("Terminal palette query write failed");
        }
    }

    private void acceptColorResponse(String payload) {
        if (palette.acceptOsc(payload)) eventLoop.invalidate();
    }

    public static TerminalRuntime open(TerminalSession.Options options, boolean colorEnabled) throws IOException {
        return attach(TerminalSession.open(options), colorEnabled);
    }

    static TerminalRuntime start(
        TerminalSession.Options options,
        TerminalSession.Backend backend,
        TerminalSession.ShutdownHooks shutdownHooks,
        boolean colorEnabled
    ) throws IOException {
        return attach(TerminalSession.start(options, backend, shutdownHooks), colorEnabled);
    }

    private static TerminalRuntime attach(TerminalSession session, boolean colorEnabled) throws IOException {
        try {
            return new TerminalRuntime(session, colorEnabled);
        } catch (RuntimeException | Error failure) {
            try {
                session.close();
            } catch (IOException | RuntimeException | Error cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    public TerminalCapabilities capabilities() {
        return capabilities;
    }

    public TuiEventLoop<TuiInputEvent> eventLoop() {
        return eventLoop;
    }

    public ScreenPresenter screenPresenter() {
        return screenPresenter;
    }

    /** Returns the current terminal height, normalized to at least one row. */
    public int height() {
        return Math.max(1, session.height());
    }

    /** Returns the current terminal width, normalized to at least one column. */
    public int width() {
        return Math.max(1, session.width());
    }

    public void setMouseTracking(boolean enabled) {
        session.setMouseTracking(enabled);
    }

    @Override
    public void close() throws IOException {
        eventLoop.requestStop();
        session.close();
    }
}
