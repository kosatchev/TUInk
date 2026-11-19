package dev.tuink.notes.jvm;

import com.github.openjson.JSONObject;
import com.github.openjson.JSONTokener;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.DocumentSave;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.editor.storage.SaveAuthorization;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.SavedDocument;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.storage.jvm.FileBaseline;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Exact current-schema configuration. Invalid or foreign files are never repaired implicitly. */
public record VaultConfiguration(Path root, String notesDirectory, String attachmentsDirectory, boolean automatic) {
    public static final int FORMAT = 1;
    public static final int MAX_CONFIGURATION_BYTES = 16 * 1024;
    private static final Set<String> KEYS = Set.of("format", "notesDirectory", "attachmentsDirectory", "automatic");

    public VaultConfiguration {
        root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        notesDirectory = relative(notesDirectory, true);
        attachmentsDirectory = relative(attachmentsDirectory, false);
        if (Path.of(notesDirectory).startsWith(Path.of(attachmentsDirectory)))
            throw new IllegalArgumentException("The notes directory cannot be inside the attachments directory");
    }

    public static VaultConfiguration defaults(Path root) { return new VaultConfiguration(root, "notes", "attachments", true); }
    public Path notesRoot() { return root.resolve(notesDirectory).normalize(); }
    public Path attachmentsRoot() { return root.resolve(attachmentsDirectory).normalize(); }
    public Path configurationPath() { return root.resolve(".tuink/vault.json"); }

    /** Filled on the detached worker before return; callers cannot mutate a published observation. */
    public static final class Loaded {
        private final VaultConfiguration configuration;
        private FileBaseline version;
        private Object fileKey;
        private FileTime modifiedTime;
        private Loaded(VaultConfiguration configuration, FileBaseline version, Object fileKey, FileTime modifiedTime) {
            this.configuration = Objects.requireNonNull(configuration); this.version = Objects.requireNonNull(version);
            this.fileKey = fileKey; this.modifiedTime = Objects.requireNonNull(modifiedTime);
        }
        public VaultConfiguration configuration() { return configuration; }
        public FileBaseline version() { return version; }
        public Object fileKey() { return fileKey; }
        public FileTime modifiedTime() { return modifiedTime; }
    }

    public static Loaded read(Path root) throws IOException { return read(root, StorageOperation.untracked()); }

    public static Loaded read(Path root, StorageOperation operation) throws IOException {
        Objects.requireNonNull(operation).checkCancelled();
        Path normalized = VaultPaths.root(root);
        Path path = VaultPaths.checked(normalized, normalized.resolve(".tuink/vault.json"), false);
        BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile() || before.size() > MAX_CONFIGURATION_BYTES)
            throw new IOException("Vault configuration must be a regular JSON file of at most 16 KiB: " + path);
        byte[] bytes;
        try (InputStream input = Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(MAX_CONFIGURATION_BYTES + 1);
        }
        operation.checkCancelled();
        if (bytes.length > MAX_CONFIGURATION_BYTES) throw new IOException("Vault configuration exceeds 16 KiB");
        BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!VaultPaths.same(before, after)) throw new IOException("Vault configuration changed while reading it");
        VaultConfiguration configuration;
        try {
            String json = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            Map<String, Object> values = new StrictObject(json).read();
            if (!values.keySet().equals(KEYS) || !Integer.valueOf(FORMAT).equals(values.get("format"))
                || !(values.get("notesDirectory") instanceof String notes)
                || !(values.get("attachmentsDirectory") instanceof String attachments)
                || !(values.get("automatic") instanceof Boolean automatic))
                throw new IllegalArgumentException("Expected exact vault format 1 fields");
            configuration = new VaultConfiguration(normalized, notes, attachments, automatic);
            configuration.validatePaths(false);
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid or unsupported vault configuration; file was preserved: " + path, invalid);
        }
        return new Loaded(configuration, FileBaseline.fromBytes(path, bytes), after.fileKey(), after.lastModifiedTime());
    }

    /** First configuration publication is exclusive, including when another process wins the filename. */
    public static Loaded create(VaultConfiguration configuration, StorageOperation operation) throws IOException {
        Objects.requireNonNull(configuration); Objects.requireNonNull(operation).checkCancelled();
        Path path = configuration.configurationPath();
        VaultPaths.checked(configuration.root(), path, true);
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) throw new java.nio.file.FileAlreadyExistsException(path.toString());
        configuration.validatePaths(true);
        VaultPaths.directory(configuration.root(), path.getParent(), true);
        return publish(configuration, null, operation);
    }

    /** A caller supplies the exact valid observation it confirmed; corrupt or changed files cannot be replaced. */
    public static Loaded replace(Loaded expected, VaultConfiguration configuration, StorageOperation operation) throws IOException {
        Objects.requireNonNull(expected); Objects.requireNonNull(configuration); Objects.requireNonNull(operation).checkCancelled();
        if (!expected.configuration().root().equals(configuration.root())) throw new IOException("Vault root changed");
        Loaded current = read(configuration.root(), operation);
        if (!current.version().equals(expected.version()) || !Objects.equals(current.fileKey(), expected.fileKey())
            || !current.modifiedTime().equals(expected.modifiedTime()))
            throw new IOException("Vault configuration changed; refresh it before confirming new settings");
        configuration.validatePaths(true);
        return publish(configuration, expected.version(), operation);
    }

    public void validatePaths(boolean create) throws IOException {
        VaultPaths.root(root);
        // Reading configuration does not create directories; absent configured paths are valid until first use.
        if (create) {
            VaultPaths.directory(root, notesRoot(), true);
            VaultPaths.directory(root, attachmentsRoot(), true);
        } else {
            VaultPaths.checked(root, notesRoot(), true);
            VaultPaths.checked(root, attachmentsRoot(), true);
            if (Files.exists(notesRoot(), LinkOption.NOFOLLOW_LINKS)) VaultPaths.directory(root, notesRoot(), false);
            if (Files.exists(attachmentsRoot(), LinkOption.NOFOLLOW_LINKS)) VaultPaths.directory(root, attachmentsRoot(), false);
        }
    }

    private static Loaded publish(VaultConfiguration configuration, FileBaseline expected, StorageOperation operation) throws IOException {
        String json = new JSONObject().put("format", FORMAT).put("notesDirectory", configuration.notesDirectory())
            .put("attachmentsDirectory", configuration.attachmentsDirectory()).put("automatic", configuration.automatic()).toString(2) + "\n";
        byte[] encoded = json.getBytes(StandardCharsets.UTF_8);
        if (encoded.length > MAX_CONFIGURATION_BYTES) throw new IOException("Vault configuration exceeds 16 KiB");
        List<String> lines = List.of(json.split("\n", -1));
        var resource = JvmDocumentStorage.resource(configuration.configurationPath());
        var request = DocumentSave.fromSource(resource, ImmutableLineSources.fromStrings(lines),
            DocumentFileMetadata.newDocument(lines.size()), expected,
            expected == null ? SaveDisposition.CREATE_NEW : SaveDisposition.REPLACE_EXISTING);
        var confirmed = new Loaded(configuration, FileBaseline.fromBytes(configuration.configurationPath(), encoded),
            null, FileTime.fromMillis(0));
        SaveAuthorization authorization = expected == null ? new SaveAuthorization.Current()
            : new SaveAuthorization.Approved(resource.storage().inspect(resource,
                new ResourceBinding(resource, SaveDisposition.REPLACE_EXISTING, expected), operation));
        SavedDocument saved = resource.storage().write(request, authorization, operation);
        // The confirmed receipt, rather than a new read, is the result even if a later actor changes the file.
        confirmed.version = JvmDocumentStorage.baselineOf(saved.baseline());
        try {
            var attributes = Files.readAttributes(configuration.configurationPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attributes.isRegularFile() && !attributes.isSymbolicLink()) {
                confirmed.fileKey = attributes.fileKey(); confirmed.modifiedTime = attributes.lastModifiedTime();
            }
        } catch (IOException | RuntimeException | OutOfMemoryError unavailable) {
            // Creation/replacement already succeeded. An unavailable observation requires a fresh read before replacing again.
        }
        return confirmed;
    }

    private static String relative(String value, boolean rootAllowed) {
        Objects.requireNonNull(value, "directory");
        if (rootAllowed && value.equals(".")) return value;
        if (value.isBlank() || value.startsWith("/") || value.indexOf('\\') >= 0 || value.indexOf(':') >= 0 || value.indexOf('\0') >= 0)
            throw new IllegalArgumentException("Vault directories must be relative paths");
        Path path = Path.of(value);
        if (path.isAbsolute() || !path.normalize().equals(path)) throw new IllegalArgumentException("Unsafe vault directory");
        for (Path component : path) {
            String name = component.toString();
            if (name.equals(".") || name.equals("..") || name.startsWith("."))
                throw new IllegalArgumentException("Hidden or escaping vault directory");
        }
        if (!path.toString().replace('\\', '/').equals(value)) throw new IllegalArgumentException("Non-canonical vault directory");
        return value;
    }

    /** OpenJSON intentionally accepts JavaScript extensions; this small flat schema accepts only strict JSON tokens. */
    private static final class StrictObject {
        private final String text; private int at;
        StrictObject(String text) { this.text = text; }
        Map<String, Object> read() {
            var result = new HashMap<String, Object>(); expect('{');
            if (!take('}')) {
                do {
                    String key = string(); expect(':'); Object value;
                    whitespace();
                    if (at < text.length() && text.charAt(at) == '"') value = string();
                    else if (literal("true")) value = true;
                    else if (literal("false")) value = false;
                    else {
                        int start = at;
                        if (at < text.length() && text.charAt(at) == '-') at++;
                        if (at < text.length() && text.charAt(at) == '0') at++;
                        else while (at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9') at++;
                        if (start == at) throw new IllegalArgumentException("Invalid JSON value");
                        value = Integer.valueOf(text.substring(start, at));
                    }
                    if (result.putIfAbsent(key, value) != null) throw new IllegalArgumentException("Duplicate JSON field: " + key);
                } while (take(','));
                expect('}');
            }
            whitespace(); if (at != text.length()) throw new IllegalArgumentException("Trailing JSON content");
            return result;
        }
        private String string() {
            whitespace(); int start = at; expect('"');
            boolean closed = false;
            while (at < text.length()) {
                char value = text.charAt(at++);
                if (value == '"') { closed = true; break; }
                if (value < 32) throw new IllegalArgumentException("Control character in JSON string");
                if (value == '\\') {
                    if (at >= text.length()) throw new IllegalArgumentException("Incomplete JSON escape");
                    char escape = text.charAt(at++);
                    if (escape == 'u') {
                        for (int i = 0; i < 4; i++) if (at >= text.length() || "0123456789abcdefABCDEF".indexOf(text.charAt(at++)) < 0)
                            throw new IllegalArgumentException("Invalid JSON Unicode escape");
                    } else if ("\"\\/bfnrt".indexOf(escape) < 0) throw new IllegalArgumentException("Invalid JSON escape");
                }
            }
            if (!closed) throw new IllegalArgumentException("Unclosed JSON string");
            return (String) new JSONTokener(text.substring(start, at)).nextValue();
        }
        private boolean literal(String literal) {
            if (!text.startsWith(literal, at)) return false;
            at += literal.length(); return true;
        }
        private void whitespace() { while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) at++; }
        private boolean take(char value) {
            whitespace(); if (at >= text.length() || text.charAt(at) != value) return false;
            at++; return true;
        }
        private void expect(char value) { if (!take(value)) throw new IllegalArgumentException("Expected JSON token " + value); }
    }
}
