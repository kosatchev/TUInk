package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.util.function.BooleanSupplier;

/** Exact escaped rules are proposals for the ordinary editor, never direct config/file writes. */
final class GitIgnore {
    static RepositoryIgnore.Rule prepare(GitProcess process,long timeout,RepositoryBranches.Request context,GitPath selected,String rulesFile,BooleanSupplier stop)throws IOException,InterruptedException {
        var read=new GitReadContext(process,timeout,context.location(),stop);read.verify(context.head());Path path=GitLocalOperation.path(read,selected),rules=GitLocalOperation.external(rulesFile);
        if(!rules.startsWith(read.root())||!rules.getFileName().toString().equals(".gitignore")||rules.getParent()==null||!path.startsWith(rules.getParent())||path.equals(rules.getParent()))throw GitReadContext.invalid("Choose .gitignore in the selected path's folder or an ancestor within this worktree");
        GitLocalOperation.path(read,GitPaths.relative(read.root(),rules));
        String selectedName=selected.utf8().orElseThrow(()->GitReadContext.invalid("A literal ignore rule requires a UTF-8 path; edit a rule manually"));
        if(Files.isSymbolicLink(rules)||Files.exists(rules)&&!Files.isRegularFile(rules,LinkOption.NOFOLLOW_LINKS))throw GitReadContext.invalid("Choose an ordinary .gitignore document");
        if(!Files.isDirectory(rules.getParent()))throw GitReadContext.invalid("The rules folder does not exist");
        String name=rules.getParent().relativize(path).toString().replace(java.io.File.separatorChar,'/');StringBuilder pattern=new StringBuilder("/");
        for(int at=0;at<name.length();at++){char c=name.charAt(at);if(c<32&&c!='\t'||c==127)throw GitReadContext.invalid("A literal ignore rule cannot represent this control character; edit a rule manually");if(c=='\t'||"\\!#*?[] ".indexOf(c)>=0)pattern.append('\\');pattern.append(c);}
        boolean directory=Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS);if(directory)pattern.append('/');
        boolean tracked=read.run(true,"--literal-pathspecs","ls-files","--error-unmatch","--",selectedName).exitCode()==0;
        read.verify(context.head());return new RepositoryIgnore.Rule(context,selected,rules.toUri().toString(),pattern.toString(),"Relative to "+GitPath.display(rules.getParent().toString())+" · "+(directory?"this directory and its untracked descendants":"this exact path"),directory,tracked);
    }
}
