package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Explicit two-field config transaction, published under the ordinary config.lock protocol. */
final class GitIdentity {
    private final GitProcess process;
    private final GitReadContext read;
    private final RepositorySnapshot snapshot;
    private final Path root;
    private final long deadline;
    private final BooleanSupplier cancelled;
    GitIdentity(GitProcess process, RepositorySnapshot snapshot, long timeout, BooleanSupplier cancelled) {
        this.process = process; this.snapshot = snapshot; this.cancelled = cancelled;
        root = Path.of(URI.create(snapshot.location().workTree())); deadline = System.nanoTime() + timeout;
        read = new GitReadContext(process, timeout, snapshot.location(), cancelled);
    }
    RepositoryIdentity.Snapshot read(RepositoryIdentity.Scope scope) throws IOException, InterruptedException {
        read.verifyLocation();
        Path file = configFile(scope); byte[] bytes = GitConfigFile.read(file);
        String name = value(scope, "user.name"), email = value(scope, "user.email");
        String effectiveName = value(null, "user.name"), effectiveEmail = value(null, "user.email");
        if (!Arrays.equals(bytes, GitConfigFile.read(configFile(scope))) || !file.equals(configFile(scope))) throw GitReadContext.changed("Git identity changed while reading");
        return new RepositoryIdentity.Snapshot(snapshot.location(), snapshot.head(), scope, name, email, effectiveName, effectiveEmail,
            token(file, bytes, effectiveName, effectiveEmail));
    }
    void apply(RepositoryIdentity.Change change, RepositoryOperation.Monitor monitor) throws IOException, InterruptedException {
        if (!change.valid()) throw GitReadContext.invalid("Enter a name and email without control characters");
        var before = read(change.before().scope());
        if (!before.version().equals(change.before().version())) throw GitReadContext.changed("Git identity changed; reload before applying");
        Path file = configFile(before.scope()); Files.createDirectories(file.getParent());
        GitWriteCoordinator.run(file.getParent(), deadline, cancelled, () -> {
            try (var transaction = new GitConfigFile(configPath(before.scope()))) {
                if (!read(before.scope()).version().equals(before.version())) throw GitReadContext.changed("Git config changed; reload identity");
                monitor.phase(RepositoryOperation.Phase.RUNNING);
                config(transaction.candidate, "user.name", change.name(), monitor);
                config(transaction.candidate, "user.email", change.email(), monitor);
                transaction.publish(() -> {
                    GitWriteCoordinator.check(deadline, cancelled);
                    if (!read(before.scope()).version().equals(before.version())) throw GitReadContext.changed("Git config changed before publication");
                    read.verifyLocation(); monitor.phase(RepositoryOperation.Phase.PUBLISHING);
                });
            } catch (FileAlreadyExistsException busy) { throw new GitProcess.Failure(RepositoryService.Problem.COMMAND_FAILED, "Git config is locked; retry after the other operation"); }
            return null;
        });
    }
    private void config(Path file, String key, String value, RepositoryOperation.Monitor monitor) throws IOException, InterruptedException {
        var output = process.write(root, List.of("config", "--file", file.toString(), "--replace-all", key, value), new byte[0], null, deadline, cancelled, monitor);
        if (output.exitCode() != 0) throw new GitProcess.Failure(RepositoryService.Problem.COMMAND_FAILED, "Cannot prepare Git identity: " + GitPath.display(GitReadContext.utf8(output.stderr())));
    }
    private String value(RepositoryIdentity.Scope scope, String key) throws IOException, InterruptedException {
        var args = new ArrayList<String>(List.of("config"));
        if (scope != null) args.add(scope == RepositoryIdentity.Scope.GLOBAL ? "--global" : "--local");
        args.addAll(List.of("--null", "--get", key));
        var output = read.run(true, args.toArray(String[]::new));
        if (output.exitCode() == 1) return "";
        if (output.exitCode() != 0 || output.stdout().length > 4096) throw GitReadContext.invalid("Cannot read Git identity");
        String value = GitReadContext.utf8(output.stdout()); return value.endsWith("\0") ? value.substring(0, value.length() - 1) : value;
    }
    private Path configFile(RepositoryIdentity.Scope scope) throws IOException {
        return GitConfigFile.resolve(configPath(scope));
    }
    private Path configPath(RepositoryIdentity.Scope scope) throws IOException {
        Path file;
        if (scope == RepositoryIdentity.Scope.REPOSITORY) file = Path.of(URI.create(snapshot.location().commonDirectory())).resolve("config");
        else {
            var env = process.environment();
            String configured = env.get("GIT_CONFIG_GLOBAL");
            if (configured != null) {
                if (configured.isEmpty()) throw GitReadContext.invalid("GIT_CONFIG_GLOBAL must name a configuration file");
                // Git resolves a relative override against its working directory, not the JVM's.
                file = root.resolve(configured);
            } else {
                String home = env.getOrDefault("HOME", System.getProperty("user.home"));
                file = Path.of(home).resolve(".gitconfig");
                Path xdg = Path.of(env.getOrDefault("XDG_CONFIG_HOME", Path.of(home).resolve(".config").toString())).resolve("git/config");
                if (!Files.exists(file) && Files.exists(xdg)) file = xdg;
            }
        }
        return file.toAbsolutePath();
    }
    private static String token(Path file, byte[] bytes, String name, String email) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            digest.update(file.toString().getBytes(StandardCharsets.UTF_8)); digest.update((byte) 0);
            digest.update(bytes == null ? new byte[]{0} : bytes); digest.update((byte) 0);
            digest.update(name.getBytes(StandardCharsets.UTF_8)); digest.update((byte) 0); digest.update(email.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException absent) { throw new AssertionError(absent); }
    }
}
