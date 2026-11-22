package dev.tuink.project.git.jvm;

import dev.tuink.project.git.RepositoryService.Problem;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** Separate bounded drains prevent either pipe from blocking cancellation or process completion. */
final class GitProcess {
    record Output(int exitCode, byte[] stdout, byte[] stderr) {}
    static final class Failure extends IOException {
        final Problem problem;
        Failure(Problem problem, String message) { super(message); this.problem = problem; }
    }
    private final String executable;
    private final Map<String, String> environment;
    private final int stdoutLimit, stderrLimit;
    GitProcess(String executable, Map<String, String> environment, int stdoutLimit, int stderrLimit) {
        if (stdoutLimit < 1 || stderrLimit < 1) throw new IllegalArgumentException("Invalid Git output limits");
        this.executable = java.util.Objects.requireNonNull(executable); this.environment = Map.copyOf(environment);
        this.stdoutLimit = stdoutLimit; this.stderrLimit = stderrLimit;
    }
    Output run(Path directory, List<String> arguments, long deadline, BooleanSupplier cancelled) throws IOException, InterruptedException {
        return run(directory, arguments, deadline, cancelled, null, stdoutLimit);
    }
    Output runTo(Path directory, List<String> arguments, long deadline, BooleanSupplier cancelled,
                 java.io.OutputStream destination, long maximumBytes) throws IOException, InterruptedException {
        return run(directory, arguments, deadline, cancelled, java.util.Objects.requireNonNull(destination), maximumBytes);
    }
    private Output run(Path directory, List<String> arguments, long deadline, BooleanSupplier cancelled,
                       java.io.OutputStream destination, long maximumBytes) throws IOException, InterruptedException {
        check(deadline, cancelled);
        var command = new ArrayList<String>(); command.add(executable);
        command.addAll(List.of("--no-optional-locks", "--no-pager", "-c", "core.fsmonitor=false"));
        command.addAll(arguments);
        var builder = new ProcessBuilder(command).directory(directory.toFile());
        builder.environment().clear(); builder.environment().putAll(environment);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        builder.environment().putAll(Map.of("LC_ALL", "C", "GIT_TERMINAL_PROMPT", "0", "GIT_OPTIONAL_LOCKS", "0"));
        Process process;
        try { process = builder.start(); }
        catch (IOException missing) { throw new Failure(Problem.MISSING_GIT, "Cannot start Git; install Git 2.31 or newer"); }
        var stdout = reader(process.getInputStream(), maximumBytes, "stdout", destination);
        var stderr = reader(process.getErrorStream(), stderrLimit, "stderr", null);
        boolean finished = false;
        try {
            process.getOutputStream().close();
            while (!process.waitFor(50, TimeUnit.MILLISECONDS)) {
                check(deadline, cancelled);
                if (stdout.isDone()) value(stdout, deadline);
                if (stderr.isDone()) value(stderr, deadline);
            }
            check(deadline, cancelled);
            var result = new Output(process.exitValue(), value(stdout, deadline), value(stderr, deadline));
            finished = true;
            return result;
        } finally {
            if (!finished) {
                process.descendants().forEach(child -> { try { child.destroyForcibly(); } catch (RuntimeException ignored) { } });
                process.destroyForcibly();
            }
            stdout.cancel(true); stderr.cancel(true);
            close(process.getInputStream()); close(process.getErrorStream()); close(process.getOutputStream());
        }
    }
    private static FutureTask<byte[]> reader(InputStream stream, long limit, String name, java.io.OutputStream destination) {
        var task = new FutureTask<byte[]>(() -> {
            var bytes = destination == null ? new ByteArrayOutputStream((int) Math.min(limit, 8192)) : null;
            var output = destination == null ? bytes : destination;
            long total = 0;
            byte[] buffer = new byte[8192];
            for (int count; (count = stream.read(buffer)) != -1;) {
                if (count > limit - total) throw new Failure(Problem.OUTPUT_LIMIT, "Git " + name + " exceeds the output limit");
                output.write(buffer, 0, count); total += count;
            }
            return bytes == null ? new byte[0] : bytes.toByteArray();
        });
        var thread = new Thread(task, "tuink-git-" + name); thread.setDaemon(true); thread.start(); return task;
    }
    private static byte[] value(FutureTask<byte[]> task, long deadline) throws IOException, InterruptedException {
        try { return task.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
        catch (TimeoutException timeout) { throw new Failure(Problem.TIMEOUT, "Git query timed out"); }
        catch (ExecutionException failed) {
            if (failed.getCause() instanceof IOException io) throw io;
            throw new IOException("Could not read Git response", failed.getCause());
        }
    }
    private static void check(long deadline, BooleanSupplier cancelled) throws InterruptedException, Failure {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new InterruptedException("Git query cancelled");
        if (System.nanoTime() - deadline >= 0) throw new Failure(Problem.TIMEOUT, "Git query timed out");
    }
    private static void close(java.io.Closeable stream) { try { stream.close(); } catch (IOException ignored) { } }
}
