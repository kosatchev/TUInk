package dev.tuink.tui;

import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PasteEvent;
import dev.tuiframe.input.TextInput;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.text.UiSymbols;
import dev.tuiframe.widget.TextField;
import dev.tuink.core.EditorClipboard;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.log.LogByteAccess;
import dev.tuink.editor.storage.log.LogFrame;
import dev.tuink.editor.storage.log.LogTailReader;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.workbench.concurrent.DocumentIoController;

/** An independent bounded viewport. Polling and the paused display retain their own lifetimes. */
final class LogBrowser implements AutoCloseable {
    static final int INPUT_MAX_UTF16 = 4096;
    private static final String INPUT_LIMIT = "Лимит поля — " + INPUT_MAX_UTF16 + " единиц UTF-16. Текст не изменён";
    enum Prompt { OFFSET, FIND }
    private final DocumentIoController jobs = new DocumentIoController();
    private final Runnable wakeup;
    private final Runnable pageOpened;
    final TextField field = new TextField(TextField.PastePolicy.PRESERVE_TABS);
    private Prompt prompt;
    private StorageOperation operation;
    private LogByteAccess access;
    private LogFrame latest;
    private long prefixRevision;
    private LogByteAccess.Page page;
    private OpeningPreviewView viewport;
    private PageSource source;
    private String message, previous = "";
    private String rejectedInput;
    private long previousHit = -1;

    /** Retain the text boundaries of the captured file without pinning an entire tail frame. */
    private record PageSource(long prefixRevision, int firstTextByte, long bytes) {}

    LogBrowser(Runnable wakeup, Runnable pageOpened) {
        this.wakeup = wakeup;
        this.pageOpened = pageOpened;
    }

    void attach(LogTailReader reader) { access = reader.byteAccess().orElse(null); }

    void collect(LogFrame frame, long revision) {
        if (access == null) return;
        if (latest != null && (frame == null || prefixRevision != revision)) {
            cancel();
            previousHit = -1;
        }
        latest = frame;
        prefixRevision = revision;
        jobs.collect();
        if (viewport != null && viewport.collect()) wakeup.run();
    }

    boolean busy() { return jobs.busy() || viewport != null && (viewport.busy() || viewport.pendingSearchWork()); }
    boolean prompting() { return prompt != null; }
    boolean reading() { return jobs.busy(); }
    boolean promptingOrReading() { return prompting() || reading(); }
    boolean browsing() { return viewport != null; }
    TabContent.Window window() {
        if (!browsing()) return TabContent.Window.NONE;
        if (!current()) return TabContent.Window.PREVIOUS;
        return atTextStart() && page.end() == latest.endByteOffset()
            ? TabContent.Window.NONE : TabContent.Window.CURRENT;
    }

    private boolean atTextStart() { return page.start() == source.firstTextByte(); }

    OpeningPreviewView viewOr(OpeningPreviewView live) { return viewport == null ? live : viewport; }
    boolean available() { return access != null; }

    void highlight() {
        int row = previousHit >= 0 && viewport.canHighlightPageTarget() ? page.row() : -1;
        viewport.searchHighlight("", dev.tuink.editor.search.SearchOptions.DEFAULT,
            row, page.column(), page.column() + previous.length());
    }

    String label() { return prompt == Prompt.OFFSET ? "Byte: " : "Find: "; }
    String hint() { return prompt == Prompt.OFFSET ? "Байт или % · Enter" : "Точный текст · Enter"; }

    String status(String primary, boolean searching) {
        if (prompt != null && rejectedInput != null) return rejectedInput;
        if (prompt != null) return message != null ? message : prompt == Prompt.OFFSET
            ? "Байт от 0 до " + latest.endByteOffset() + " или 0–100% · Esc отмена"
            : "Поиск вперёд с байта " + start(field.text()) + " · с учётом регистра · Esc отмена";
        if (jobs.busy()) {
            var progress = operation.snapshot();
            return "Чтение " + progress.completedBytes() + (progress.totalBytes() < 0 ? "" : " / " + progress.totalBytes())
                + UiSymbols.label(" · Esc отмена");
        }
        if (searching) return browsing()
            ? primary + UiSymbols.label(current() ? " · в окне" : " · снимок окна") : primary;
        if (message != null) return message + UiSymbols.label(" · ") + primary;
        if (page == null) return primary;
        boolean current = current();
        String label = current ? "Лог · пауза · байт "
            : latest == null ? "Лог · снимок · байт " : "Файл изменился · снимок · байт ";
        return UiSymbols.label(label) + position() + " / " + (current ? latest.endByteOffset() : source.bytes())
            + (page.firstLine() == 0 ? UiSymbols.label(" · строки окна") : "")
            + (page.leadingPartial() || page.trailingPartial() ? UiSymbols.label(" · фрагмент") : "")
            + UiSymbols.label(" · Ctrl+End к хвосту");
    }

    boolean input(TuiInputEvent event) {
        if (latest == null) return false;
        if (event instanceof KeyStroke key) {
            if (key.equals(KeyStroke.of(KeyStroke.Key.ESCAPE)) && (promptingOrReading() || message != null)) {
                cancel();
                return true;
            }
            if (key.equals(KeyStroke.of(KeyStroke.Key.L, KeyStroke.Modifier.CTRL))
                || key.equals(KeyStroke.of(KeyStroke.Key.T, KeyStroke.Modifier.CTRL))) {
                cancel();
                prompt = key.key() == KeyStroke.Key.L ? Prompt.OFFSET : Prompt.FIND;
                field.set(prompt == Prompt.FIND ? previous : "");
                field.selectAll();
                return true;
            }
            if (prompt == null) return false;
            switch (key.key()) {
                case ENTER -> {
                    // Enter can already be queued behind a clipboard read. Keep the old value for editing.
                    if (rejectedInput == null) submit();
                    return true;
                }
                case ESCAPE -> cancel();
                case BACKSPACE -> field.backspace();
                case DELETE -> field.deleteForward();
                case HOME, END, ARROW_LEFT, ARROW_RIGHT -> field.navigate(key.key(),
                    key.has(KeyStroke.Modifier.CTRL), key.has(KeyStroke.Modifier.SHIFT));
                case A -> { if (key.has(KeyStroke.Modifier.CTRL)) field.selectAll(); }
                default -> { return false; }
            }
            clearFeedback();
            return true;
        }
        if (prompt == null) return false;
        if (event instanceof TextInput text) insert(text.text());
        else if (event instanceof PasteEvent paste) {
            if (paste.truncated()) rejectedInput = "Терминал передал неполный текст. Поле не изменено";
            else insert(paste.text());
        } else return false;
        return true;
    }

    private void insert(String value) {
        clearFeedback();
        if (FieldInputDispatcher.exceeds(field, value, INPUT_MAX_UTF16)) rejectedInput = INPUT_LIMIT;
        else if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) rejectedInput = "Нужна одна строка";
        else if (!field.paste(value)) rejectedInput = "Не удалось вставить текст";
    }

    void clipboard(TuinkCommand command, EditorClipboard clipboard) {
        if (command == TuinkCommand.EDIT_PASTE) {
            insert(clipboard.text());
            return;
        }
        if (FieldInputDispatcher.command(command, field, clipboard, INPUT_MAX_UTF16)
            instanceof FieldInputDispatcher.Applied applied) {
            if (applied.inputRejected()) rejectedInput = "Не удалось выполнить операцию с буфером обмена";
            else if (applied.valueChanged()) clearFeedback();
        }
    }

    private void clearFeedback() {
        rejectedInput = null;
        message = null;
    }

    static long offset(String text, long limit) {
        String value = text.trim();
        boolean percent = value.endsWith("%");
        if (percent) value = value.substring(0, value.length() - 1);
        long number = Long.parseLong(value);
        if (number < 0 || number > (percent ? 100 : limit)) throw new NumberFormatException();
        return percent ? limit / 100 * number + limit % 100 * number / 100 : number;
    }

    private long start(String query) {
        if (page == null || !current()) return 0;
        if (query.equals(previous) && previousHit >= 0 && viewport.atPageTarget())
            return Math.min(previousHit + 1, latest.endByteOffset());
        return position();
    }

    private long position() {
        return viewport.atPageTarget() ? page.target() : page.offsets().get(viewport.first());
    }

    private boolean current() {
        return latest != null && source.prefixRevision() == prefixRevision;
    }

    private void submit() {
        if (prompt == Prompt.OFFSET) {
            try { request(offset(field.text(), latest.endByteOffset()), "", false); }
            catch (NumberFormatException invalid) { message = "Укажите байт в пределах файла или целый процент от 0 до 100"; }
        } else if (field.text().indexOf('\n') >= 0 || field.text().indexOf('\r') >= 0) message = "Нужна одна строка";
        else if (field.isEmpty()) message = "Введите текст для поиска";
        else request(start(field.text()), field.text(), false);
    }

    boolean navigate(TuinkCommand command, boolean limited) {
        if (latest == null) return false;
        if (command == TuinkCommand.CURSOR_DOCUMENT_START && (limited || browsing())) {
            request(0, "", false);
            return true;
        }
        if (!browsing()) return false;
        boolean up = command == TuinkCommand.CURSOR_UP || command == TuinkCommand.CURSOR_PAGE_UP;
        boolean down = command == TuinkCommand.CURSOR_DOWN || command == TuinkCommand.CURSOR_PAGE_DOWN;
        if (!up && !down) return false;
        if (!current() || jobs.busy()) return false;
        if (up && viewport.first() == 0 && !atTextStart()) {
            request(page.start() - 1, "", true);
            return true;
        }
        if (down && viewport.atEnd() && page.end() < latest.endByteOffset()) {
            request(page.end(), "", false);
            return true;
        }
        return false;
    }

    private void request(long offset, String literal, boolean backwards) {
        cancel();
        LogFrame captured = latest;
        var requested = new PageSource(prefixRevision, captured.bomKind().byteLength(), captured.endByteOffset());
        StorageOperation read = new StorageOperation(StorageOperation.Phase.STAGING);
        operation = read;
        var provider = access;
        jobs.submit(() -> provider.locate(captured, offset, literal, read), completion -> {
            operation = null;
            if (!completion.succeeded()) message = "Ошибка чтения · " + completion.failure().getMessage();
            else if (completion.value().isEmpty()) message = "До конца файла совпадений нет";
            else {
                if (viewport != null) viewport.close();
                page = completion.value().get();
                source = requested;
                viewport = new OpeningPreviewView();
                viewport.wakeup(wakeup);
                viewport.showPage(page, captured, backwards);
                previousHit = literal.isEmpty() ? -1 : page.target();
                pageOpened.run();
            }
            wakeup.run();
        });
        if (!literal.isEmpty()) {
            if (!previous.equals(literal)) previousHit = -1;
            previous = literal;
        }
    }

    private void cancel() {
        if (operation != null) operation.requestCancellation();
        jobs.cancelRead();
        operation = null;
        prompt = null;
        clearFeedback();
    }

    void follow() {
        cancel();
        if (viewport != null) viewport.close();
        viewport = null;
        page = null;
        source = null;
        previousHit = -1;
    }

    @Override public void close() {
        follow();
        jobs.close();
    }
}
