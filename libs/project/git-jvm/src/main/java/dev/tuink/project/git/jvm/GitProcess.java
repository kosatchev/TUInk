package dev.tuink.project.git.jvm;

import dev.tuink.project.git.RepositoryService.Problem;
import dev.tuink.project.git.RepositoryOperation;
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
    enum Mode { READ, WRITE, NETWORK }
    record Output(int exitCode, byte[] stdout, byte[] stderr, boolean stdoutTruncated, boolean stderrTruncated) {
        Output(int exitCode, byte[] stdout, byte[] stderr) { this(exitCode, stdout, stderr, false, false); }
    }
    private record Drain(byte[] bytes, boolean truncated) {}
    static final class Failure extends IOException {
        final Problem problem;
        Failure(Problem problem, String message) { super(message); this.problem = problem; }
    }
    private final String executable;
    private final Map<String, String> environment;
    private final int stdoutLimit, stderrLimit;
    private Map<String,String> fixedGitEnvironment=Map.of();
    GitProcess(String executable, Map<String, String> environment, int stdoutLimit, int stderrLimit) {
        if (stdoutLimit < 1 || stderrLimit < 1) throw new IllegalArgumentException("Invalid Git output limits");
        this.executable = java.util.Objects.requireNonNull(executable); this.environment = Map.copyOf(environment);
        this.stdoutLimit = stdoutLimit; this.stderrLimit = stderrLimit;
    }
    GitProcess isolated(Path sourceObjects) {
        var fork=new GitProcess(executable,environment,stdoutLimit,stderrLimit);
        String alternate="\""+sourceObjects.toString().replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n").replace("\r","\\r").replace("\t","\\t")+"\"";
        fork.fixedGitEnvironment=Map.of("GIT_ALTERNATE_OBJECT_DIRECTORIES",alternate,"GIT_CONFIG_NOSYSTEM","1",
            "GIT_CONFIG_GLOBAL",java.io.File.separatorChar=='/'?"/dev/null":"NUL","GIT_CONFIG_SYSTEM",java.io.File.separatorChar=='/'?"/dev/null":"NUL",
            "GIT_ATTR_NOSYSTEM","1","GIT_NO_LAZY_FETCH","1");
        return fork;
    }
    Path defaultAttributes() {
        String xdg=environment.get("XDG_CONFIG_HOME"),home=environment.get("HOME");
        return xdg!=null&&!xdg.isEmpty()?Path.of(xdg).resolve("git/attributes"):home==null?null:Path.of(home).resolve(".config/git/attributes");
    }
    Output run(Path directory, List<String> arguments, long deadline, BooleanSupplier cancelled) throws IOException, InterruptedException {
        return run(directory, arguments, deadline, cancelled, null, stdoutLimit, Mode.READ, null, null, RepositoryOperation.Monitor.NONE);
    }
    Output readIndex(Path directory, List<String> arguments, Path indexFile, long deadline, BooleanSupplier cancelled) throws IOException, InterruptedException {
        return run(directory, arguments, deadline, cancelled, null, stdoutLimit, Mode.READ, null,
            java.util.Objects.requireNonNull(indexFile), RepositoryOperation.Monitor.NONE);
    }
    Output write(Path directory, List<String> arguments, byte[] input, Path indexFile,
                 long deadline, BooleanSupplier cancelled) throws IOException, InterruptedException {
        requireMetadataWrite(arguments);
        return run(directory, arguments, deadline, cancelled, null, stdoutLimit, Mode.WRITE,
            java.util.Objects.requireNonNull(input), indexFile, RepositoryOperation.Monitor.NONE);
    }
    Output write(Path directory, List<String> arguments, byte[] input, Path indexFile, long deadline,
                 BooleanSupplier cancelled, RepositoryOperation.Monitor monitor) throws IOException, InterruptedException {
        requireMetadataWrite(arguments);
        return run(directory, arguments, deadline, cancelled, null, stdoutLimit, Mode.WRITE,
            java.util.Objects.requireNonNull(input), indexFile, java.util.Objects.requireNonNull(monitor));
    }
    /** Only operation-owned directory artifacts may use native checkout without the live-file publisher. */
    Output ownedWrite(Path directory,List<String> arguments,byte[] input,Path index,long deadline,BooleanSupplier cancelled,
                      RepositoryOperation.Monitor monitor)throws IOException,InterruptedException {
        if(command(arguments).equals("worktree")&&(subcommand(arguments,"worktree","remove")||subcommand(arguments,"worktree","prune")))
            throw GitReadContext.invalid("Worktree administration must be retired intact, never deleted by native cleanup");
        return run(directory,arguments,deadline,cancelled,null,stdoutLimit,Mode.WRITE,input,index,monitor);
    }
    private void requireMetadataWrite(List<String> arguments)throws IOException {
        if(!fixedGitEnvironment.isEmpty())return; // Independent preparation repository, never the live checkout.
        String command=command(arguments);
        int separator=arguments.indexOf("--");var options=separator<0?arguments:arguments.subList(0,separator);
        if(java.util.Set.of("switch","checkout","reset","merge","rebase","cherry-pick","revert","am","bisect","restore","checkout-index","worktree","init","lfs","clone","pull","clean","mv","stash","sparse-checkout").contains(command)
                || command.equals("submodule")&&!subcommand(arguments,"submodule","init")
                || command.equals("apply")&&!options.contains("--cached")
                || command.equals("rm")&&!options.contains("--cached")
                || command.equals("read-tree")&&options.stream().anyMatch(arg->arg.equals("--update")||arg.matches("-[^-]*u[^-]*")))
            throw GitReadContext.invalid("Worktree-changing Git commands require protected checkout or an owned directory");
    }
    private static String command(List<String> arguments){
        for(int at=0;at<arguments.size();at++){String arg=arguments.get(at);if(arg.equals("-c")||arg.equals("-C")||arg.equals("--git-dir")||arg.equals("--work-tree")){at++;continue;}if(!arg.startsWith("-"))return arg;}return "";
    }
    private static boolean subcommand(List<String> arguments,String command,String expected){int at=arguments.indexOf(command);return at>=0&&at+1<arguments.size()&&arguments.get(at+1).equals(expected);}
    Output checkout(GitReadContext read, java.util.Collection<dev.tuink.project.git.GitPath> scope,
                    GitChangeExecutor.Revalidate validate, List<String> arguments, byte[] input,
                    long deadline, BooleanSupplier cancelled, RepositoryOperation.Monitor monitor) throws IOException, InterruptedException {
        return GitNativeCheckout.run(this,read,scope,validate,false,"Git "+command(arguments),deadline,cancelled,monitor,
            (work,index)->checkoutIndex(read,work,index,input,arguments,deadline,cancelled,monitor));
    }
    Output checkoutIndex(GitReadContext read, Path worktree, Path index, byte[] input, List<String> arguments,
                         long deadline, BooleanSupplier cancelled, RepositoryOperation.Monitor monitor) throws IOException, InterruptedException {
        var args=checkoutArguments(read,worktree);
        for(String argument:arguments)if(!argument.startsWith("--work-tree="))args.add(argument);
        return run(worktree,args,deadline,cancelled,null,stdoutLimit,Mode.WRITE,input,index,monitor,
            Map.of("GIT_DIR",read.gitDirectory().toString(),"GIT_WORK_TREE",worktree.toString(),"GIT_INDEX_FILE",index.toString()));
    }
    private ArrayList<String> checkoutArguments(GitReadContext read,Path worktree)throws IOException,InterruptedException {
        var args=new ArrayList<String>();args.add("--git-dir="+read.gitDirectory());args.add("--work-tree="+worktree);args.add("--no-replace-objects");
        args.addAll(List.of("-c","submodule.recurse=false","-c","core.splitIndex=false","-c","core.hooksPath="+GitChangeSandbox.hooks(read)));
        for(String key:List.of("core.attributesFile","core.excludesFile")){
            var configured=read.run(true,"config","--path","--get",key);if(configured.exitCode()==0)args.addAll(List.of("-c",key+"="+read.root().resolve(GitReadContext.utf8(configured.stdout()).replaceFirst("\n$",""))));
            else if(configured.exitCode()!=1)throw GitReadContext.invalid("Cannot resolve checkout configuration");
        }
        return args;
    }
    Output readInput(Path directory, List<String> arguments, byte[] input,
                     long deadline, BooleanSupplier cancelled) throws IOException, InterruptedException {
        return run(directory, arguments, deadline, cancelled, null, stdoutLimit, Mode.READ,
            java.util.Objects.requireNonNull(input), null, RepositoryOperation.Monitor.NONE);
    }
    Output readIndexInput(Path directory, List<String> arguments, byte[] input, Path indexFile,
                          long deadline, BooleanSupplier cancelled) throws IOException, InterruptedException {
        return run(directory, arguments, deadline, cancelled, null, stdoutLimit, Mode.READ,
            java.util.Objects.requireNonNull(input), java.util.Objects.requireNonNull(indexFile), RepositoryOperation.Monitor.NONE);
    }
    Output readSnapshotInput(Path directory, List<String> arguments, byte[] input, Path indexFile, Path objects, Path sourceObjects,
                             long deadline, BooleanSupplier cancelled) throws IOException, InterruptedException {
        String alternate = "\"" + sourceObjects.toString().replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
        return run(directory, arguments, deadline, cancelled, null, stdoutLimit, Mode.READ, input, indexFile,
            RepositoryOperation.Monitor.NONE, Map.of("GIT_OBJECT_DIRECTORY", objects.toString(), "GIT_ALTERNATE_OBJECT_DIRECTORIES", alternate));
    }
    Output runTo(Path directory, List<String> arguments, long deadline, BooleanSupplier cancelled,
                 java.io.OutputStream destination, long maximumBytes) throws IOException, InterruptedException {
        return run(directory, arguments, deadline, cancelled, java.util.Objects.requireNonNull(destination), maximumBytes,
            Mode.READ, null, null, RepositoryOperation.Monitor.NONE);
    }
    Output runToInput(Path directory,List<String> arguments,byte[] input,long deadline,BooleanSupplier cancelled,
                      java.io.OutputStream destination,long maximum)throws IOException,InterruptedException {
        return run(directory,arguments,deadline,cancelled,destination,maximum,Mode.READ,input,null,RepositoryOperation.Monitor.NONE);
    }
    private Output run(Path directory, List<String> arguments, long deadline, BooleanSupplier cancelled,
                       java.io.OutputStream destination, long maximumBytes, Mode mode, byte[] input, Path indexFile,
                       RepositoryOperation.Monitor monitor)
            throws IOException, InterruptedException {
        return run(directory, arguments, deadline, cancelled, destination, maximumBytes, mode, input, indexFile, monitor, Map.of());
    }
    private Output run(Path directory, List<String> arguments, long deadline, BooleanSupplier cancelled,
                       java.io.OutputStream destination, long maximumBytes, Mode mode, byte[] input, Path indexFile,
                       RepositoryOperation.Monitor monitor, Map<String,String> snapshotEnvironment)
            throws IOException, InterruptedException {
        check(deadline, cancelled);
        var command = new ArrayList<String>(); command.add(executable);
        if (mode == Mode.READ) command.add("--no-optional-locks");
        command.addAll(List.of("--no-pager", "-c", "core.fsmonitor=false"));
        command.addAll(arguments);
        var builder = new ProcessBuilder(command).directory(directory.toFile());
        builder.environment().clear(); builder.environment().putAll(environment);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_") && !java.util.Set.of("GIT_CONFIG_GLOBAL","GIT_CONFIG_SYSTEM","GIT_CONFIG_NOSYSTEM").contains(name));
        builder.environment().putAll(Map.of("LC_ALL", "C", "GIT_TERMINAL_PROMPT", "0",
            "GIT_OPTIONAL_LOCKS", mode == Mode.READ ? "0" : "1"));
        if (indexFile != null) builder.environment().put("GIT_INDEX_FILE", indexFile.toString());
        builder.environment().putAll(fixedGitEnvironment);
        builder.environment().putAll(snapshotEnvironment);
        return execute(builder, deadline, cancelled, destination, maximumBytes, mode, input, monitor);
    }
    Output hook(Path directory, Path executable, List<String> arguments, Map<String, String> gitEnvironment,
            long deadline, BooleanSupplier cancelled, RepositoryOperation.Monitor monitor) throws IOException, InterruptedException {
        check(deadline, cancelled);
        var command = new ArrayList<String>(); command.add(executable.toString()); command.addAll(arguments);
        var builder = new ProcessBuilder(command).directory(directory.toFile());
        builder.environment().clear(); builder.environment().putAll(environment);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_") && !java.util.Set.of("GIT_CONFIG_GLOBAL","GIT_CONFIG_SYSTEM","GIT_CONFIG_NOSYSTEM").contains(name));
        builder.environment().putAll(gitEnvironment);
        builder.environment().putAll(Map.of("LC_ALL", "C", "GIT_TERMINAL_PROMPT", "0", "GIT_OPTIONAL_LOCKS", "1"));
        return execute(builder, deadline, cancelled, null, stdoutLimit, Mode.WRITE, new byte[0], monitor);
    }
    /** Native verify transaction holds the ref's real backend lock until this lease is aborted. */
    RefLease lockRef(Path root,Path gitDirectory,String ref,String expected,Path noHooks,long deadline,BooleanSupplier cancelled)throws IOException,InterruptedException {
        var command=new ArrayList<String>();command.add(executable);command.addAll(List.of("--no-pager","--git-dir="+gitDirectory,"-c","core.hooksPath="+noHooks,"update-ref","--stdin"));
        var builder=new ProcessBuilder(command).directory(root.toFile());builder.environment().clear();builder.environment().putAll(environment);
        builder.environment().keySet().removeIf(name->name.startsWith("GIT_")&&!java.util.Set.of("GIT_CONFIG_GLOBAL","GIT_CONFIG_SYSTEM","GIT_CONFIG_NOSYSTEM").contains(name));
        builder.environment().putAll(Map.of("LC_ALL","C","GIT_TERMINAL_PROMPT","0"));
        var lease=new RefLease(builder.start(),deadline,cancelled);
        try{lease.exchange("start\n","start: ok");lease.writer.write("verify "+ref+" "+expected+"\n");lease.exchange("prepare\n","prepare: ok");return lease;}
        catch(IOException|InterruptedException|RuntimeException failure){lease.close();throw failure;}
    }
    static final class RefLease implements AutoCloseable {
        private final Process process;private final java.io.BufferedWriter writer;private final java.io.BufferedReader reader;
        private final long deadline;private final BooleanSupplier cancelled;
        private final FutureTask<Drain> errors;
        RefLease(Process process,long deadline,BooleanSupplier cancelled){
            this.process=process;this.deadline=deadline;this.cancelled=cancelled;
            writer=new java.io.BufferedWriter(new java.io.OutputStreamWriter(process.getOutputStream(),java.nio.charset.StandardCharsets.UTF_8));
            reader=new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream(),java.nio.charset.StandardCharsets.UTF_8));
            errors=reader(process.getErrorStream(),65536,"ref-lock stderr",null,Mode.READ,RepositoryOperation.Monitor.NONE,RepositoryOperation.Stream.STDERR);
        }
        private void exchange(String command,String expected)throws IOException,InterruptedException {
            writer.write(command);writer.flush();var response=new FutureTask<String>(reader::readLine);var thread=new Thread(response,"tuink-git-ref-lock");thread.setDaemon(true);thread.start();
            try {
                while(!response.isDone()){check(deadline,cancelled);try{response.get(50,TimeUnit.MILLISECONDS);}catch(TimeoutException pending){}catch(ExecutionException failed){throw new IOException("Cannot lock Git reference",failed.getCause());}}
                String line=response.get();if(!expected.equals(line))throw GitReadContext.changed("Cannot acquire the native Git ref transaction; retry after Refresh");
            }catch(ExecutionException failed){throw new IOException("Cannot read Git ref transaction",failed.getCause());}
        }
        @Override public void close(){
            try{writer.write("abort\n");writer.flush();writer.close();if(!process.waitFor(1000,TimeUnit.MILLISECONDS))process.destroyForcibly();}
            catch(IOException|InterruptedException stopped){process.destroyForcibly();if(stopped instanceof InterruptedException)Thread.currentThread().interrupt();}
            finally{try{reader.close();}catch(IOException ignored){}errors.cancel(true);}
        }
    }
    Output network(Path directory,List<String> arguments,long deadline,BooleanSupplier cancelled,
            RepositoryOperation.Monitor monitor,GitNetworkSecrets secrets,GitAskpass.Session authentication)throws IOException,InterruptedException {
        String command=command(arguments);
        if(!java.util.Set.of("fetch","push","ls-remote").contains(command)&&!subcommand(arguments,"lfs","fetch"))
            throw GitReadContext.invalid("Network checkout requires protected checkout or an owned directory");
        return networkAt(directory,arguments,deadline,cancelled,monitor,secrets,authentication,Map.of());
    }
    Output ownedNetwork(Path directory,List<String> arguments,long deadline,BooleanSupplier cancelled,
            RepositoryOperation.Monitor monitor,GitNetworkSecrets secrets,GitAskpass.Session authentication)throws IOException,InterruptedException {
        return networkAt(directory,arguments,deadline,cancelled,monitor,secrets,authentication,Map.of());
    }
    Output networkCheckout(GitReadContext read,java.util.Collection<dev.tuink.project.git.GitPath> paths,
            GitChangeExecutor.Revalidate validate,boolean editUntracked,List<String> arguments,long deadline,BooleanSupplier cancelled,
            RepositoryOperation.Monitor monitor,GitNetworkSecrets secrets,GitAskpass.Session authentication)throws IOException,InterruptedException {
        return GitNativeCheckout.run(this,read,paths,validate,editUntracked,"Git extension checkout",deadline,cancelled,monitor,(work,index)->{
            var args=checkoutArguments(read,work);args.addAll(arguments);
            return networkAt(work,args,deadline,cancelled,monitor,secrets,authentication,
                Map.of("GIT_DIR",read.gitDirectory().toString(),"GIT_WORK_TREE",work.toString(),"GIT_INDEX_FILE",index.toString()));
        });
    }
    private Output networkAt(Path directory,List<String> arguments,long deadline,BooleanSupplier cancelled,
            RepositoryOperation.Monitor monitor,GitNetworkSecrets secrets,GitAskpass.Session authentication,Map<String,String> checkoutEnvironment)throws IOException,InterruptedException {
        check(deadline,cancelled);var command=new ArrayList<String>();
        if(java.nio.file.Files.isExecutable(Path.of("/usr/bin/setsid")))command.addAll(List.of("/usr/bin/setsid","--wait"));
        command.add(executable);command.addAll(List.of("--no-pager","-c","core.fsmonitor=false"));command.addAll(arguments);
        var builder=new ProcessBuilder(command).directory(directory.toFile());builder.environment().clear();builder.environment().putAll(environment);
        builder.environment().keySet().removeIf(name->name.startsWith("GIT_")&&!java.util.Set.of("GIT_CONFIG_GLOBAL","GIT_CONFIG_SYSTEM","GIT_CONFIG_NOSYSTEM","GIT_SSH","GIT_SSH_COMMAND","GIT_SSH_VARIANT","GIT_SSL_CAINFO","GIT_SSL_CAPATH","GIT_SSL_CERT","GIT_SSL_KEY","GIT_SSL_VERSION").contains(name));
        builder.environment().putAll(Map.of("LC_ALL","C","GIT_TERMINAL_PROMPT","0","GIT_OPTIONAL_LOCKS","1"));builder.environment().remove("GPG_TTY");builder.environment().putAll(authentication.environment());builder.environment().putAll(checkoutEnvironment);
        var output=execute(builder,deadline,cancelled,null,stdoutLimit,Mode.NETWORK,new byte[0],RepositoryOperation.Monitor.NONE);
        for(var stream:RepositoryOperation.Stream.values()) {
            byte[] safe=secrets.safe(new String(stream==RepositoryOperation.Stream.STDOUT?output.stdout():output.stderr(),java.nio.charset.StandardCharsets.UTF_8)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            monitor.output(stream,safe,0,safe.length);
        }
        return output;
    }
    String executable() { return executable; }
    Map<String, String> environment() { return environment; }
    Output test(Path directory,String command,long deadline,BooleanSupplier cancelled,RepositoryOperation.Monitor monitor)
            throws IOException,InterruptedException {
        if(!java.nio.file.Files.isExecutable(Path.of("/usr/bin/setsid")))throw new Failure(Problem.COMMAND_FAILED,"Automatic Bisect requires setsid for owned test-process cancellation");
        return hook(directory,Path.of("/usr/bin/setsid"),List.of("--wait","/bin/sh","-c",command),Map.of(),deadline,cancelled,monitor);
    }
    private Output execute(ProcessBuilder builder, long deadline, BooleanSupplier cancelled,
            java.io.OutputStream destination, long maximumBytes, Mode mode, byte[] input, RepositoryOperation.Monitor monitor)
            throws IOException, InterruptedException {
        Process process;
        try { process = builder.start(); }
        catch (IOException missing) { throw new Failure(Problem.MISSING_GIT, "Cannot start Git; install Git 2.31 or newer"); }
        var stdout = reader(process.getInputStream(), maximumBytes, "stdout", destination, mode, monitor, RepositoryOperation.Stream.STDOUT);
        var stderr = reader(process.getErrorStream(), stderrLimit, "stderr", null, mode, monitor, RepositoryOperation.Stream.STDERR);
        FutureTask<Void> stdin = null;
        boolean finished = false;
        try {
            if (input == null || input.length == 0) process.getOutputStream().close();
            else stdin = writer(process.getOutputStream(), input);
            while (!process.waitFor(50, TimeUnit.MILLISECONDS)) {
                check(deadline, cancelled);
                if (stdout.isDone()) value(stdout, deadline);
                if (stderr.isDone()) value(stderr, deadline);
            }
            check(deadline, cancelled);
            var out = value(stdout, deadline); var err = value(stderr, deadline);
            var result = new Output(process.exitValue(), out.bytes(), err.bytes(), out.truncated(), err.truncated());
            // An early Git refusal may close stdin before consuming it. Preserve its exit/stderr;
            // only a successful exit must prove that the complete input was delivered.
            if (stdin != null && result.exitCode() == 0) value(stdin, deadline);
            finished = true;
            return result;
        } finally {
            try {
                if(builder.command().getFirst().equals("/usr/bin/setsid"))terminateGroup(process.pid());
                if (!finished) terminate(process);
            } finally {
                stdout.cancel(true); stderr.cancel(true);
                if (stdin != null) stdin.cancel(true);
                close(process.getInputStream()); close(process.getErrorStream()); close(process.getOutputStream());
            }
        }
    }
    /** The PID is allocated to our setsid launcher; a negative PID addresses only its group. */
    private static void terminateGroup(long pid) {
        boolean interrupted=Thread.interrupted();
        try {
            var killer=new ProcessBuilder("/bin/kill","-KILL","--","-"+pid).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if(!killer.waitFor(2,TimeUnit.SECONDS))killer.destroyForcibly();
        }catch(IOException ignored){}catch(InterruptedException stop){interrupted=true;}
        finally{if(interrupted)Thread.currentThread().interrupt();}
    }
    /** Do not start result verification while the interrupted child is still running. */
    private static void terminate(Process process) throws Failure {
        boolean interrupted = Thread.interrupted();
        try {
            var children = process.descendants().toList();
            children.forEach(child -> { try { child.destroyForcibly(); } catch (RuntimeException ignored) {} });
            process.destroyForcibly();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (process.isAlive() && System.nanoTime() - until < 0) {
                try { process.waitFor(20, TimeUnit.MILLISECONDS); }
                catch (InterruptedException stop) { interrupted = true; }
            }
            if (process.isAlive()) throw new Failure(Problem.COMMAND_FAILED, "Git process exit could not be confirmed");
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
    private static FutureTask<Void> writer(java.io.OutputStream stream, byte[] bytes) {
        var task = new FutureTask<Void>(() -> {
            try (stream) { stream.write(bytes); }
            return null;
        });
        var thread = new Thread(task, "tuink-git-stdin"); thread.setDaemon(true); thread.start(); return task;
    }
    private static FutureTask<Drain> reader(InputStream stream, long limit, String name, java.io.OutputStream destination,
            Mode mode, RepositoryOperation.Monitor monitor, RepositoryOperation.Stream channel) {
        var task = new FutureTask<Drain>(() -> {
            var bytes = destination == null ? new ByteArrayOutputStream((int) Math.min(limit, 8192)) : null;
            var output = destination == null ? bytes : destination;
            long total = 0;
            byte[] buffer = new byte[8192];
            for (int count; (count = stream.read(buffer)) != -1;) {
                if (mode == Mode.READ && count > limit - total)
                    throw new Failure(Problem.OUTPUT_LIMIT, "Git " + name + " exceeds the output limit");
                if (mode != Mode.READ) monitor.output(channel, buffer, 0, count);
                int retained = (int) Math.min(count, Math.max(0, limit - total));
                if (retained > 0) output.write(buffer, 0, retained);
                total = Math.min(Long.MAX_VALUE - count, total) + count;
            }
            return new Drain(bytes == null ? new byte[0] : bytes.toByteArray(), total > limit);
        });
        var thread = new Thread(task, "tuink-git-" + name); thread.setDaemon(true); thread.start(); return task;
    }
    private static <T> T value(FutureTask<T> task, long deadline) throws IOException, InterruptedException {
        try { return task.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
        catch (TimeoutException timeout) { throw new Failure(Problem.TIMEOUT, "Git operation timed out"); }
        catch (ExecutionException failed) {
            if (failed.getCause() instanceof IOException io) throw io;
            throw new IOException("Could not transfer Git input/output", failed.getCause());
        }
    }
    private static void check(long deadline, BooleanSupplier cancelled) throws InterruptedException, Failure {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new InterruptedException("Git operation cancelled");
        if (System.nanoTime() - deadline >= 0) throw new Failure(Problem.TIMEOUT, "Git operation timed out");
    }
    private static void close(java.io.Closeable stream) { try { stream.close(); } catch (IOException ignored) { } }
}
