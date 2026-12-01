package dev.tuink.notes.jvm;

import dev.tuiframe.explorer.file.ExplorerFileService;
import dev.tuiframe.explorer.file.ExplorerOperations;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.DocumentSave;
import dev.tuink.editor.storage.SaveAuthorization;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.SavedDocument;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NoteMetadata;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Detached note creation and adapters to the same guarded file receipts used by Files. */
public final class VaultFiles {
    private static final int MAX_NAME_ATTEMPTS = 10_000;
    private final ExplorerFileService files;
    private final ExplorerOperations operations;
    public VaultFiles(ExplorerFileService files) { this.files = Objects.requireNonNull(files); this.operations = null; }
    public VaultFiles(ExplorerOperations operations) { this.operations = Objects.requireNonNull(operations); this.files = null; }

    /** Allocated before publication; its receipt is assigned once, before this result leaves the worker. */
    public static final class Created {
        private final Path path; private SavedDocument receipt;
        private Created(Path path) { this.path = path; }
        public Path path() { return path; }
        public SavedDocument receipt() { return receipt; }
    }

    /** Keeps partial/failed copy information intact; metadata is changed by the owner only after a successful receipt. */
    public static final class AttachmentReceipt {
        private final String name; private final Path path; private ExplorerFileService.Result result;
        private AttachmentReceipt(String name, Path path) { this.name = name; this.path = path; }
        public String name() { return name; }
        public Path path() { return path; }
        public ExplorerFileService.Result result() { return result; }
    }

    /** One explicit Create intent captures time once, even if another creator wins a candidate filename. */
    public static Created createNote(VaultConfiguration configuration, String title, List<String> tags,
                                     boolean favorited, Instant instant, StorageOperation operation) throws IOException {
        Objects.requireNonNull(configuration); Objects.requireNonNull(title); Objects.requireNonNull(tags);
        Objects.requireNonNull(instant); Objects.requireNonNull(operation).checkCancelled();
        if (title.length() > 4096 || title.codePoints().anyMatch(value -> Character.isISOControl(value) || value >= 0xD800 && value <= 0xDFFF))
            throw new IOException("A note title must fit on one line (at most 4096 characters)");
        configuration.validatePaths(false);
        VaultPaths.directory(configuration.root(), configuration.notesRoot(), true);
        String requestedTitle = title.strip(); boolean untitled = requestedTitle.isEmpty();
        String baseTitle = untitled ? "Untitled" : requestedTitle;
        String baseName = safeName(baseTitle, 120);
        Instant captured = instant.truncatedTo(ChronoUnit.MILLIS);
        for (int attempt = 1; attempt <= MAX_NAME_ATTEMPTS; attempt++) {
            operation.checkCancelled();
            String suffix = attempt == 1 ? "" : " (" + attempt + ")";
            String name = baseName + suffix + ".md";
            Path path = configuration.notesRoot().resolve(name);
            VaultPaths.checked(configuration.root(), path, true);
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) continue;
            String noteTitle = untitled ? baseTitle + suffix : requestedTitle;
            String body = "# " + NoteDocument.escapeHeading(noteTitle) + "\n";
            String raw = NoteDocument.parse(body, name).patch(new NoteMetadata(noteTitle, tags, captured, captured,
                favorited, false, List.of())).applyTo(body);
            List<String> lines = List.of(raw.split("\n", -1));
            var resource = JvmDocumentStorage.resource(path);
            var request = DocumentSave.fromSource(resource, ImmutableLineSources.fromStrings(lines),
                DocumentFileMetadata.newDocument(lines.size()), null, SaveDisposition.CREATE_NEW);
            var created = new Created(path);
            try {
                created.receipt = resource.storage().write(request, new SaveAuthorization.Current(), operation);
                return created;
            } catch (FileAlreadyExistsException collision) {
                // A confirmed exclusive-create collision did not publish; the next attempt remains cancellable.
                operation.resumePreparation();
            }
        }
        throw new IOException("Cannot find a free note filename after " + MAX_NAME_ATTEMPTS + " attempts");
    }

    public AttachmentReceipt importAttachment(VaultConfiguration configuration, Path source, StorageOperation operation) throws IOException {
        Objects.requireNonNull(configuration); Objects.requireNonNull(source); Objects.requireNonNull(operation).checkCancelled();
        configuration.validatePaths(false);
        VaultPaths.directory(configuration.root(), configuration.attachmentsRoot(), true);
        Path normalized = source.toAbsolutePath().normalize();
        BasicFileAttributes attributes = Files.readAttributes(normalized, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.isSymbolicLink()) throw new IOException("Choose a regular attachment file");
        var target = operations == null ? files.inspect(normalized) : operations.inspect(normalized);
        if (target.directory() || target.link() || !Objects.equals(attributes.fileKey(), target.key())
            || attributes.size() != target.size() || !attributes.lastModifiedTime().equals(target.modified()))
            throw new IOException("Attachment changed while it was selected");
        String original = safeName(normalized.getFileName().toString(), 160);
        int dot = original.lastIndexOf('.');
        String stem = dot > 0 ? original.substring(0, dot) : original;
        String extension = dot > 0 ? original.substring(dot) : "";
        for (int attempt = 1; attempt <= MAX_NAME_ATTEMPTS; attempt++) {
            operation.checkCancelled();
            String name = stem + (attempt == 1 ? "" : " (" + attempt + ")") + extension;
            Path destination = configuration.attachmentsRoot().resolve(name);
            VaultPaths.checked(configuration.root(), destination, true);
            if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) continue;
            var receipt = new AttachmentReceipt(name, destination);
            // The existing file service does not expose a cancellable staging boundary. Conservatively drain its real result.
            operation.beginPublication();
            receipt.result = operations == null ? files.copyTo(target, destination) : operations.copyTo(target, destination);
            return receipt;
        }
        throw new IOException("Cannot find a free attachment filename");
    }

    /** Only a captured Trash member can be removed, and only while its exact disk identity/version is still present. */
    public ExplorerFileService.Result delete(VaultConfiguration configuration, VaultScanner.Entry expected,
                                            StorageOperation operation) throws IOException {
        Objects.requireNonNull(expected); Objects.requireNonNull(operation).checkCancelled();
        if (!expected.metadata().deleted()) throw new IOException("Only notes in Trash can be permanently deleted");
        VaultScanner.loadEntry(configuration, expected, VaultScanner.Limits.defaults(), operation);
        var target = operations == null ? files.inspect(expected.path()) : operations.inspect(expected.path());
        if (target.directory() || target.link() || !Objects.equals(target.key(), expected.fileKey())
            || target.size() != expected.version().byteSize() || !target.modified().equals(expected.modifiedTime()))
            throw new IOException("The selected note changed before deletion");
        operation.beginPublication();
        return operations == null ? files.delete(target) : operations.perform(ExplorerFileService.Action.DELETE, target, null, "");
    }

    private static String safeName(String text, int maximumBytes) {
        var result = new StringBuilder(); int bytes = 0;
        for (int offset = 0; offset < text.length();) {
            int value = text.codePointAt(offset); offset += Character.charCount(value);
            if (Character.isISOControl(value) || "<>:\"/\\|?*".indexOf(value) >= 0) value = '_';
            String character = new String(Character.toChars(value));
            int encoded = character.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + encoded > maximumBytes) break;
            result.append(character); bytes += encoded;
        }
        String name = result.toString().strip().replaceAll("[. ]+$", "");
        while (name.startsWith(".")) name = "_" + name.substring(1);
        if (name.isEmpty()) name = "Untitled";
        String device = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
        if (device.toUpperCase(Locale.ROOT).matches("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")) name = "_" + name;
        return name;
    }
}
