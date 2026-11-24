package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Native commit and native hooks/signing, with a guard before user pre-commit hooks see the approved index. */
final class GitCommit {
    private final GitProcess process;
    private final RepositoryCommit.Request request;
    private final BooleanSupplier stopped;
    private final RepositoryOperation.Monitor monitor;
    private final Path root, admin;
    private final GitReadContext read;
    private final long deadline;
    GitCommit(GitProcess process, RepositoryCommit.Request request, long timeout, BooleanSupplier stopped, RepositoryOperation.Monitor monitor) {
        this.process = process; this.request = request; this.stopped = stopped; this.monitor = monitor;
        root = Path.of(URI.create(request.location().workTree())); admin = Path.of(URI.create(request.location().gitDirectory()));
        read = new GitReadContext(process, timeout, request.location(), stopped); deadline = System.nanoTime() + timeout;
    }
    record Receipt(GitProcess.Output output, String objectId) {}
    Receipt run() throws IOException, InterruptedException {
        if (request.message().isBlank() || request.message().getBytes(StandardCharsets.UTF_8).length > 65536 || request.message().indexOf('\0') >= 0)
            throw GitReadContext.invalid("Commit message must be non-empty and at most 64 KiB");
        if (!request.available()) throw GitReadContext.invalid("Review staged files and repository state before committing");
        monitor.phase(RepositoryOperation.Phase.PREPARING); read.verify(request.head());
        if (!manifest(read).equals(request.preview().indexManifest())) throw GitReadContext.changed("Index changed; refresh the commit contents");
        if(!request.preview().operationVersion().isEmpty()&&!request.preview().operationVersion().equals(GitMerge.metadataVersion(read)))throw GitReadContext.changed("Git operation changed; refresh Commit");
        if(!request.preview().mergeHeads().isEmpty()&&request.mode()!=RepositoryCommit.Mode.NORMAL)throw GitReadContext.invalid("Finish Merge with an ordinary Commit");
        if(request.amend()&&request.head().objectId().isEmpty())throw GitReadContext.invalid("No HEAD commit to amend");
        if(request.mode()==RepositoryCommit.Mode.FIXUP) {
            if(!request.fixupTarget().location().equals(request.location())||!request.fixupTarget().head().equals(request.head()))throw GitReadContext.changed("Fixup target belongs to another context");
            new GitInspect(read,5000).verify(request.fixupTarget());
        }
        String approved=request.messageOnly()?GitMutations.treeManifest(read.query(true,"ls-tree","-r","-z","--full-tree",request.head().objectId())):request.preview().indexManifest();
        Path hooks = Files.createTempDirectory(admin, "tuink-commit-");
        try {
            Path metadata = Files.createDirectory(hooks.resolve(".tuink"));
            Path expected = metadata.resolve("approved-index"), actual = metadata.resolve("observed-index");
            Files.write(expected, Base64.getDecoder().decode(approved));
            StringBuilder operationGuard=new StringBuilder();int operationIndex=0;
            if(!request.preview().operationVersion().isEmpty()){
                for(String key:GitMerge.METADATA){Path source=admin.resolve(key);Path captured=metadata.resolve("operation-"+(operationIndex++));
                    if(Files.isRegularFile(source)){Files.copy(source,captured);operationGuard.append("cmp -s ").append(quote(captured.toString())).append(" ").append(quote(source.toString())).append(" || { printf '%s\\n' 'Operation changed; refresh Commit' >&2; exit 1; }\n");}
                    else operationGuard.append("test ! -e ").append(quote(source.toString())).append(" || { printf '%s\\n' 'Operation changed; refresh Commit' >&2; exit 1; }\n");
                }
                for(String directory:List.of("rebase-merge","rebase-apply","sequencer"))operationGuard.append("test ! -e ").append(quote(admin.resolve(directory).toString())).append(" || exit 1\n");
            }
            Path original = hooksDirectory(read, root);
            String git = quote(process.executable());
            String verifyHead = "test \"$(" + git + " rev-parse --verify HEAD 2>/dev/null || :)\" = " + quote(request.head().objectId())
                + " && test \"$(" + git + " symbolic-ref -q HEAD || :)\" = "
                + quote(request.head().kind() == RepositorySnapshot.HeadKind.DETACHED ? "" : "refs/heads/" + request.head().name())
                + " || { printf '%s\\n' 'HEAD changed; refresh Commit' >&2; exit 1; }\n";
            if(request.mode()==RepositoryCommit.Mode.FIXUP&&!request.fixupTarget().ref().isEmpty())verifyHead +=
                "test \"$("+git+" rev-parse --verify --end-of-options "+quote(request.fixupTarget().ref())+")\" = "+quote(request.fixupTarget().objectId())
                +" || { printf '%s\\n' 'Fixup target changed' >&2; exit 1; }\n";
            var names = new java.util.LinkedHashSet<>(List.of("pre-commit", "prepare-commit-msg", "commit-msg", "post-commit", "post-index-change"));
            if (Files.isDirectory(original)) try (var entries = Files.list(original)) {
                var files = entries.limit(257).toList();
                if (files.size() > 256) throw GitReadContext.invalid("Hooks directory exceeds 256 entries");
                for (var entry : files) if (Files.isExecutable(entry) && !Files.isDirectory(entry) && !entry.getFileName().toString().startsWith(".")) names.add(entry.getFileName().toString());
            }
            Path receipt = metadata.resolve("commit-receipt");
            for (String name : names) {
                String guard = name.equals("pre-commit") ? verifyHead + git + " --no-optional-locks ls-files --stage -z > " + quote(actual.toString())
                    + " || exit 1\ncmp -s " + quote(expected.toString()) + " " + quote(actual.toString())
                    + " || { printf '%s\\n' 'Index changed; refresh Commit' >&2; exit 1; }\n" : "";
                if (name.equals("post-commit")) guard = git + " rev-parse --verify HEAD > " + quote(receipt.toString()) + " || exit 1\n";
                if(name.equals("pre-commit")||name.equals("prepare-commit-msg")||name.equals("commit-msg"))guard+=operationGuard;
                String after = name.equals("commit-msg") ? verifyHead+operationGuard : "";
                if(request.messageOnly()&&(name.equals("pre-commit")||name.equals("prepare-commit-msg")||name.equals("commit-msg"))) after +=
                    git+" --no-optional-locks ls-files --stage -z > "+quote(actual.toString())+" || exit 1\n"
                    +"cmp -s "+quote(expected.toString())+" "+quote(actual.toString())+" || { printf '%s\\n' 'Message only: hook changed the commit tree' >&2; exit 1; }\n";
                Path hook = hooks.resolve(name), delegate = original.resolve(name);
                String body = "#!/bin/sh\n" + guard + "if test -x " + quote(delegate.toString()) + "; then\n  "
                    + quote(delegate.toString()) + " \"$@\"\n  tuink_hook_status=$?\n  if test $tuink_hook_status -ne 0; then exit $tuink_hook_status; fi\nfi\n" + after;
                Files.writeString(hook, body, StandardCharsets.UTF_8);
                if (!hook.toFile().setExecutable(true, true)) throw new IOException("Cannot prepare commit hook guard");
            }
            read.verify(request.head());
            if (!manifest(read).equals(request.preview().indexManifest())) throw GitReadContext.changed("Index changed before Commit");
            monitor.phase(RepositoryOperation.Phase.RUNNING);
            // Git invokes the forwarding hooks against the real index and inherits its configured signing policy.
            var arguments=new ArrayList<String>(List.of("--literal-pathspecs","--git-dir="+admin,"--work-tree="+root,"-c","core.hooksPath="+hooks,"commit","--no-status"));
            if(request.signing().policy()==RepositorySigning.Policy.SIGN)arguments.add(request.signing().key().isBlank()?"--gpg-sign":"--gpg-sign="+request.signing().key());
            if(request.signing().policy()==RepositorySigning.Policy.UNSIGNED)arguments.add("--no-gpg-sign");
            if(request.amend())arguments.add("--amend");
            if(request.messageOnly())arguments.add("--only");
            if(request.mode()==RepositoryCommit.Mode.FIXUP) {arguments.add("--fixup="+request.fixupTarget().commitId());arguments.add("--no-edit");}
            else arguments.add("--file=-");
            var output=process.write(root,arguments,request.mode()==RepositoryCommit.Mode.FIXUP?new byte[0]:request.message().getBytes(StandardCharsets.UTF_8),null,deadline,stopped,monitor);
            String oid = Files.exists(receipt) ? Files.readString(receipt, StandardCharsets.US_ASCII).strip() : "";
            if (!oid.isEmpty() && !oid.matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw GitReadContext.invalid("Cannot verify the created commit OID");
            return new Receipt(output, oid);
        } finally {
            try (var files = Files.walk(hooks)) {
                for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
    }
    static String manifest(GitReadContext read) throws IOException, InterruptedException {
        return Base64.getEncoder().encodeToString(read.query(true, "ls-files", "--stage", "-z"));
    }
    static Path hooksDirectory(GitReadContext read, Path root) throws IOException, InterruptedException {
        var configured = read.run(true, "config", "--path", "--get", "core.hooksPath");
        if (configured.exitCode() == 0) return root.resolve(GitReadContext.utf8(configured.stdout()).replaceFirst("\\n$", "")).normalize();
        if (configured.exitCode() != 1) throw GitReadContext.invalid("Cannot read Git hooks configuration");
        Path path = Path.of(GitReadContext.utf8(read.query(true, "rev-parse", "--git-path", "hooks")).replaceFirst("\\n$", ""));
        return path.isAbsolute() ? path : root.resolve(path);
    }
    private static String quote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }
}
