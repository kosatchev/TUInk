package dev.tuink.project.git.jvm;

import dev.tuink.files.jvm.FileAccessAttributes;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.util.*;

/** Private directory artifacts are retained; only exclusive creations may publish into a destination. */
final class GitOwnedDirectory {
    private GitOwnedDirectory() {}
    static final class Destination {
        final Path path;
        final Object key;
        final FileAccessAttributes original;
        final boolean preserveRoot, keepExisting;
        private Destination(Path path, boolean preserveRoot, boolean keepExisting) throws IOException {
            this.path = path; this.preserveRoot = preserveRoot; this.keepExisting = keepExisting;
            key = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
            original = FileAccessAttributes.read(path);
        }
        FileAccessAttributes rootAttributes(Path source) throws IOException {
            return preserveRoot ? original : FileAccessAttributes.read(source);
        }
        void requireCurrent() throws IOException {
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                || !Objects.equals(key, Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey())
                || !original.equals(FileAccessAttributes.read(path)))
                throw GitReadContext.changed("Destination directory or its access policy changed; owned files retained");
        }
    }
    private record Directory(Path target, FileAccessAttributes access, FileTime modified, FileTime accessed) {
        void finish() throws IOException {
            GitChangeJournal.forceDirectory(target);
            Files.getFileAttributeView(target, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                .setTimes(modified, accessed, null);
            access.apply(target);
        }
    }
    static Destination reserve(Path target, boolean existingEmpty) throws IOException {
        if (!Files.isDirectory(target.getParent(), LinkOption.NOFOLLOW_LINKS) || !target.getParent().toRealPath().equals(target.getParent()))
            throw GitReadContext.invalid("Choose an existing physical destination parent");
        if (!existingEmpty) { FileAccessAttributes.createPrivateDirectory(target); return new Destination(target, false, false); }
        if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) throw GitReadContext.changed("Destination is no longer an ordinary empty directory");
        try (var list=Files.list(target)) { if(list.findAny().isPresent())throw GitReadContext.changed("Destination is no longer empty; its files were kept"); }
        return new Destination(target, true, false);
    }
    static Destination existingForInit(Path target) throws IOException {
        if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)
            || Files.exists(target.resolve(".git"), LinkOption.NOFOLLOW_LINKS))
            throw GitReadContext.changed("Init destination changed; existing files kept");
        return new Destination(target, true, true);
    }
    static void publish(Path source, Destination reservation, GitReadContext read) throws IOException, InterruptedException {
        reservation.requireCurrent();
        Path target = reservation.path;
        var sourceRootAccess = FileAccessAttributes.read(source);
        var rootAccess = reservation.rootAttributes(source);
        var paths = entries(source); long bytes=0;
        long attributeUnits=rootAccess.signature().length();
        var access = new HashMap<Path, FileAccessAttributes>();
        var directories = new ArrayList<Directory>();
        var rootTimes = Files.readAttributes(source, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!reservation.preserveRoot)
            directories.add(new Directory(target, rootAccess, rootTimes.lastModifiedTime(), rootTimes.lastAccessTime()));
        for(Path file:paths) {
            read.check();var attrs=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(!attrs.isDirectory()&&!attrs.isRegularFile()&&!attrs.isSymbolicLink())throw GitReadContext.invalid("Directory publication needs ordinary files or links");
            if((bytes+=attrs.size())>GitNativeCheckout.MAX_BYTES)throw GitReadContext.invalid("Directory publication exceeds 512 MiB; owned artifacts retained");
            if (!attrs.isSymbolicLink()) {
                var policy=FileAccessAttributes.read(file);
                if((attributeUnits+=policy.signature().length())>8L*1024*1024)
                    throw GitReadContext.invalid("Directory access metadata exceeds 8 MiB; owned artifacts retained");
                access.put(file,policy);
            }
            if (attrs.isDirectory()) directories.add(new Directory(target.resolve(source.relativize(file)), access.get(file),
                attrs.lastModifiedTime(), attrs.lastAccessTime()));
        }
        String expected=fingerprint(source, Set.of(), rootAccess);
        // Publish administration last: an incomplete clone must not look like a ready repository.
        paths.sort(Comparator.comparingInt((Path path)->source.relativize(path).getName(0).toString().equals(".git")?1:0)
            .thenComparingInt(Path::getNameCount));
        for(Path file:paths) {
            read.check();Path destination=target.resolve(source.relativize(file));
            for(Path parent=destination.getParent();parent!=null&&parent.startsWith(target);parent=parent.getParent())
                if(!Files.isDirectory(parent,LinkOption.NOFOLLOW_LINKS))throw GitReadContext.changed("Destination parent changed; owned files retained");
            if(Files.isDirectory(file,LinkOption.NOFOLLOW_LINKS))FileAccessAttributes.copyDirectory(file,destination);
            else {Files.copy(file,destination,LinkOption.NOFOLLOW_LINKS,StandardCopyOption.COPY_ATTRIBUTES);if(Files.isRegularFile(destination,LinkOption.NOFOLLOW_LINKS)){access.get(file).apply(destination);GitChangeJournal.forceFile(destination);}}
            GitChangeJournal.forceDirectory(destination.getParent());
        }
        // Children are complete before restrictive parent modes are restored; the root is last.
        directories.sort(Comparator.comparingInt((Directory entry) -> entry.target().getNameCount()).reversed());
        for (var directory : directories) { read.check(); directory.finish(); }
        if (!sourceRootAccess.equals(FileAccessAttributes.read(source)) || !expected.equals(fingerprint(source, Set.of(), rootAccess)))
            throw GitReadContext.changed("Owned directory changed during publication; artifacts retained");
        if(reservation.keepExisting) {
            for(Path file:paths){Path destination=target.resolve(source.relativize(file));
                if(Files.isDirectory(file,LinkOption.NOFOLLOW_LINKS)?!Files.isDirectory(destination,LinkOption.NOFOLLOW_LINKS)||!access.get(file).equals(FileAccessAttributes.read(destination))
                    :Files.isSymbolicLink(file)?!Files.isSymbolicLink(destination)||!Files.readSymbolicLink(file).equals(Files.readSymbolicLink(destination))
                    :!Files.isRegularFile(destination,LinkOption.NOFOLLOW_LINKS)||Files.mismatch(file,destination)!=-1||!access.get(file).equals(FileAccessAttributes.read(destination)))
                    throw GitReadContext.changed("Published directory differs from its owned artifacts; recovery retained");
            }
        } else if(!expected.equals(fingerprint(target)))throw GitReadContext.changed("Directory changed during publication; owned artifacts retained");
        if (!rootAccess.equals(FileAccessAttributes.read(target)))
            throw GitReadContext.changed("Published root access policy changed; owned artifacts retained");
    }
    static void refreshIndex(GitProcess process,Path target,long deadline,java.util.function.BooleanSupplier stop)throws IOException,InterruptedException {
        var git=process.run(target,List.of("rev-parse","--absolute-git-dir"),deadline,stop);GitChangeSandbox.require(git,"Cannot locate published directory index");
        Path directory=Path.of(GitReadContext.utf8(git.stdout()).replaceFirst("\n$",""));
        if(!Files.exists(directory.resolve("index"),LinkOption.NOFOLLOW_LINKS))return;
        var common=process.run(target,List.of("rev-parse","--path-format=absolute","--git-common-dir"),deadline,stop);GitChangeSandbox.require(common,"Cannot locate published directory metadata");
        var location=new dev.tuink.project.git.RepositorySnapshot.Location(target.toUri().toString(),directory.toUri().toString(),Path.of(GitReadContext.utf8(common.stdout()).replaceFirst("\n$","")).toUri().toString());
        var read=new GitReadContext(process,deadline-System.nanoTime(),location,stop);var before=GitChangeState.Index.capture(read);
        var refreshed=read.run(true,"-c","core.hooksPath="+directory.resolve("tuink/no-hooks"),"update-index","--refresh");
        if(refreshed.exitCode()!=0&&refreshed.exitCode()!=1)GitChangeSandbox.require(refreshed,"Cannot refresh published directory index");
        if(!before.equals(GitChangeState.Index.capture(read)))throw GitReadContext.changed("Published directory index changed logically during refresh");
    }
    static String fingerprint(Path root) throws IOException {
        return fingerprint(root,Set.of());
    }
    static String accessFingerprint(Path root) throws IOException {
        var hash=GitChangeState.digest();
        field(hash,"tuink-directory-access-1".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        field(hash,FileAccessAttributes.read(root).signature().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for(Path file:entries(root)) {
            field(hash,GitNativeCheckout.relative(root,file).bytes());
            hash.update((byte)(Files.isDirectory(file,LinkOption.NOFOLLOW_LINKS)?'D':Files.isSymbolicLink(file)?'L':'F'));
            field(hash,Files.isSymbolicLink(file)?new byte[0]:FileAccessAttributes.read(file).signature().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return HexFormat.of().formatHex(hash.digest());
    }
    static String fingerprint(Path root,Set<Path> omitted) throws IOException {
        return fingerprint(root, omitted, FileAccessAttributes.read(root));
    }
    static String fingerprint(Path root,Set<Path> omitted,FileAccessAttributes rootAccess) throws IOException {
        var digest=GitChangeState.digest();byte[] block=new byte[65536];
        field(digest,"tuink-owned-directory-2".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        field(digest,rootAccess.signature().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for(Path file:entries(root)) {
            if(omitted.contains(file))continue;
            field(digest,GitNativeCheckout.relative(root,file).bytes());
            var attrs=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(attrs.isDirectory())digest.update((byte)'D');
            else if(attrs.isSymbolicLink()){digest.update((byte)'L');field(digest,Files.readSymbolicLink(file).toUri().toASCIIString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));}
            else if(attrs.isRegularFile()){digest.update((byte)'F');var contents=GitChangeState.digest();try(var input=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){for(int n;(n=input.read(block))>=0;)contents.update(block,0,n);}field(digest,contents.digest());}
            else throw GitReadContext.changed("Directory contains an unsupported filesystem entry");
            if (!attrs.isSymbolicLink()) field(digest,FileAccessAttributes.read(file).signature().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }return HexFormat.of().formatHex(digest.digest());
    }
    private static void field(java.security.MessageDigest hash,byte[] value) {
        hash.update(java.nio.ByteBuffer.allocate(4).putInt(value.length).array());hash.update(value);
    }
    private static ArrayList<Path> entries(Path source) throws IOException {
        var paths=new ArrayList<Path>();try(var walk=Files.walk(source)){var it=walk.iterator();while(it.hasNext()){Path file=it.next();if(file.equals(source))continue;if(paths.size()>=10000)throw GitReadContext.invalid("Directory publication exceeds 10000 entries");paths.add(file);}}
        paths.sort(Comparator.naturalOrder());return paths;
    }
}
