package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.util.*;

/** Exact, typed mutation state. Filesystem bytes and canonical Git object identities are different domains. */
final class GitChangeState {
    static final int MAX_PATHS=10_000, MAX_FILE=RepositoryStage.MAX_SAVED_BYTES;
    static final long MAX_TOTAL=256L*1024*1024;
    record ObjectId(String value) {
        ObjectId {if(!value.matches("[0-9a-f]{40}|[0-9a-f]{64}"))throw new IllegalArgumentException("Invalid Git object");}
    }
    record RawDigest(String value) {}
    record IndexKey(GitPath path,int stage) {}
    record IndexEntry(String mode,ObjectId object,int flags) {}
    record Index(Map<IndexKey,IndexEntry> entries,Map<IndexKey,IndexEntry> undo) {
        Index {entries=Map.copyOf(entries);undo=Map.copyOf(undo);}
        Index(Map<IndexKey,IndexEntry> entries){this(entries,Map.of());}
        static Index read(byte[] bytes)throws IOException {
            var result=new LinkedHashMap<IndexKey,IndexEntry>();int at=0;
            while(at<bytes.length){
                int end=at;while(end<bytes.length&&bytes[end]!=0)end++;
                int tab=at;while(tab<end&&bytes[tab]!='\t')tab++;
                if(tab==end||end==bytes.length)throw GitReadContext.invalid("Incomplete native index record");
                String[] fields=new String(bytes,at,tab-at,StandardCharsets.US_ASCII).split(" ");
                if(fields.length!=3||!fields[0].matches("[0-7]{6}")||!fields[2].matches("[0-3]"))throw GitReadContext.invalid("Unsupported native index header");
                var key=new IndexKey(new GitPath(Arrays.copyOfRange(bytes,tab+1,end)),Integer.parseInt(fields[2]));at=end+1;
                String flags="";
                for(String prefix:List.of("  ctime: ","  mtime: ","  dev: ","  uid: ","  size: ")){
                    end=at;while(end<bytes.length&&bytes[end]!='\n')end++;
                    if(end==bytes.length)throw GitReadContext.invalid("Incomplete native index metadata");
                    String line=new String(bytes,at,end-at,StandardCharsets.US_ASCII);
                    if(!line.startsWith(prefix))throw GitReadContext.invalid("Unsupported native index metadata");
                    if(prefix.equals("  size: ")){int marker=line.indexOf("\tflags: ");if(marker<0)throw GitReadContext.invalid("Missing index flags");flags=line.substring(marker+8);}
                    at=end+1;
                }
                try {
                    long bits=Long.parseLong(flags,16);
                    // Cache validity/stat data are not logical index state. Preserve all semantic flags,
                    // including CE_VALID, CE_INTENT_TO_ADD and CE_SKIP_WORKTREE.
                    // CE_UPDATE_IN_BASE (1 << 27) describes split-index storage, not staged state.
                    if((bits&~0x6820f000L)!=0)throw GitReadContext.invalid("Unknown native index flags");
                    var entry=new IndexEntry(fields[0],new ObjectId(fields[1]),(int)(bits&0x60008000L));
                    if(result.put(key,entry)!=null)throw GitReadContext.invalid("Duplicate native index stage");
                }catch(IllegalArgumentException bad){throw GitReadContext.invalid("Invalid native index identity");}
                if(result.size()>MAX_PATHS)throw GitReadContext.invalid("Prepared Git change exceeds 10000 index entries");
            }
            return new Index(result);
        }
        static Index capture(GitReadContext read)throws IOException,InterruptedException {
            return withUndo(read(read.query(true,"ls-files","--stage","--debug","-z")),read.query(true,"ls-files","--resolve-undo","-z"));
        }
        static Index capture(GitReadContext read,Path index)throws IOException,InterruptedException {
            var entries=read.runIndex(index,"ls-files","--stage","--debug","-z");GitChangeSandbox.require(entries,"Cannot inspect prepared index");
            var undo=read.runIndex(index,"ls-files","--resolve-undo","-z");GitChangeSandbox.require(undo,"Cannot inspect index resolve-undo");
            return withUndo(read(entries.stdout()),undo.stdout());
        }
        private static Index withUndo(Index index,byte[] raw)throws IOException {
            var entries=new LinkedHashMap<IndexKey,IndexEntry>();int start=0;
            for(int end=0;end<raw.length;end++)if(raw[end]==0){
                int tab=start;while(tab<end&&raw[tab]!='\t')tab++;
                if(tab==end)throw GitReadContext.invalid("Incomplete index resolve-undo record");
                String[] fields=new String(raw,start,tab-start,StandardCharsets.US_ASCII).split(" ");
                if(fields.length!=3||!fields[0].matches("100(?:644|755)|120000|160000")||!fields[2].matches("[1-3]"))throw GitReadContext.invalid("Invalid index resolve-undo header");
                try{
                    var key=new IndexKey(new GitPath(Arrays.copyOfRange(raw,tab+1,end)),Integer.parseInt(fields[2]));
                    if(entries.put(key,new IndexEntry(fields[0],new ObjectId(fields[1]),0))!=null)throw GitReadContext.invalid("Duplicate index resolve-undo entry");
                }catch(IllegalArgumentException malformed){throw GitReadContext.invalid("Invalid index resolve-undo identity");}
                if(entries.size()>3*MAX_PATHS)throw GitReadContext.invalid("Index resolve-undo exceeds its entry limit");start=end+1;
            }
            if(start!=raw.length)throw GitReadContext.invalid("Incomplete index resolve-undo records");return new Index(index.entries(),entries);
        }
        Set<ObjectId> blobs(){var objects=new HashSet<ObjectId>();for(var group:List.of(entries,undo))for(var entry:group.values())if(!entry.mode().equals("160000"))objects.add(entry.object());return objects;}
        Set<GitPath> paths(){var result=new LinkedHashSet<GitPath>();for(var key:entries.keySet())result.add(key.path());return result;}
        String fingerprint(){var hash=digest();field(hash,"tuink-git-index-1");appendTo(hash);return HexFormat.of().formatHex(hash.digest());}
        private void appendTo(MessageDigest hash){
            for(var group:List.of(entries,undo)){
                field(hash,"index-group");field(hash,Integer.toString(group.size()));
                var keys=new ArrayList<>(group.keySet());keys.sort(Comparator.comparing((IndexKey k)->encoded(k.path())).thenComparingInt(IndexKey::stage));
                for(var key:keys){var value=group.get(key);field(hash,encoded(key.path()));field(hash,Integer.toString(key.stage()));field(hash,value.mode());field(hash,value.object().value());field(hash,Integer.toUnsignedString(value.flags()));}
            }
        }
    }
    enum Kind { ABSENT, FILE, LINK, DIRECTORY }
    /** Link Path equality compares native target bytes; no display-string encoding is involved. */
    record FileIdentity(Kind kind,RawDigest digest,long size,boolean executable,Path link) {}
    record FileEntry(FileIdentity identity,Path artifact) {}
    record FilesState(Map<GitPath,FileEntry> entries) {
        FilesState {entries=Collections.unmodifiableMap(new LinkedHashMap<>(entries));}
        Map<GitPath,FileIdentity> identities(){var out=new LinkedHashMap<GitPath,FileIdentity>();entries.forEach((p,e)->out.put(p,e.identity()));return Map.copyOf(out);}
        static FilesState capture(GitReadContext read,Collection<GitPath> paths,Path storage)throws IOException,InterruptedException {
            return capture(read,paths,storage,MAX_FILE,MAX_TOTAL);
        }
        static FilesState capture(GitReadContext read,Collection<GitPath> paths,Path storage,long maximumFile,long maximumTotal)throws IOException,InterruptedException {
            if(paths.size()>MAX_PATHS)throw GitReadContext.invalid("Prepared Git change exceeds 10000 paths");
            if(storage!=null)Files.createDirectories(storage);
            var result=new LinkedHashMap<GitPath,FileEntry>();long total=0;int number=0;
            for(var name:paths){
                read.check();Path file=GitWorkingFiles.path(read,name);var identity=identity(file,read,maximumFile);
                if((total+=identity.size())>maximumTotal)throw GitReadContext.invalid("Git checkout files exceed their recovery byte limit");
                Path copy=null;
                if(storage!=null&&identity.kind()!=Kind.ABSENT&&identity.kind()!=Kind.DIRECTORY){
                    copy=storage.resolve(Integer.toString(number));Files.copy(file,copy,LinkOption.NOFOLLOW_LINKS,StandardCopyOption.COPY_ATTRIBUTES);
                    if(!identity.equals(identity(copy,read,maximumFile))||!identity.equals(identity(file,read,maximumFile)))throw GitReadContext.changed("File changed while preparing Git operation");
                }
                result.put(name,new FileEntry(identity,copy));number++;
            }
            return new FilesState(result);
        }
    }
    static FileIdentity identity(Path path,GitReadContext read)throws IOException,InterruptedException {
        return identity(path,read,MAX_FILE);
    }
    static FileIdentity identity(Path path,GitReadContext read,long maximum)throws IOException,InterruptedException {
        read.check();
        BasicFileAttributes before;
        try{before=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);}
        catch(NoSuchFileException|NotDirectoryException absent){return new FileIdentity(Kind.ABSENT,null,0,false,null);}
        if(before.isSymbolicLink())return new FileIdentity(Kind.LINK,null,0,false,Files.readSymbolicLink(path));
        if(before.isDirectory())return new FileIdentity(Kind.DIRECTORY,null,0,false,null);
        if(!before.isRegularFile())throw GitReadContext.invalid("Prepared Git changes require ordinary files or symbolic links");
        if(before.size()>maximum)throw GitReadContext.invalid("Prepared Git file exceeds its byte limit");
        var digest=digest();long total=0;byte[] block=new byte[32768];
        try(var stream=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)){int count;while((count=stream.read(block))>=0){read.check();if((total+=count)>maximum)throw GitReadContext.invalid("Prepared Git file grew beyond its byte limit");digest.update(block,0,count);}}
        var after=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!after.isRegularFile()||!Objects.equals(before.fileKey(),after.fileKey())||before.size()!=after.size()||!before.lastModifiedTime().equals(after.lastModifiedTime()))throw GitReadContext.changed("Working file changed while capturing prepared Git state");
        boolean executable=Files.getFileStore(path).supportsFileAttributeView("posix")?Files.getPosixFilePermissions(path).contains(PosixFilePermission.OWNER_EXECUTE):Files.isExecutable(path);
        return new FileIdentity(Kind.FILE,new RawDigest(HexFormat.of().formatHex(digest.digest())),total,executable,null);
    }
    record Ref(ObjectId object,String symbolic) {}
    record Refs(Map<String,Ref> entries,RepositorySnapshot.Head head) {
        Refs {entries=Map.copyOf(entries);}
        static Refs capture(GitReadContext read)throws IOException,InterruptedException {
            var result=new TreeMap<String,Ref>();
            for(String line:GitReadContext.utf8(read.query(true,"for-each-ref","--format=%(refname)%09%(objectname)%09%(symref)")).split("\n")){
                if(line.isEmpty())continue;String[] f=line.split("\t",-1);if(f.length!=3)throw GitReadContext.invalid("Unsupported native ref record");
                result.put(f[0],new Ref(new ObjectId(f[1]),f[2]));
                if(result.size()>5000)throw GitReadContext.invalid("Prepared Git refs exceed 5000 entries");
            }
            var symbolic=read.run(true,"symbolic-ref","-q","HEAD");var oid=read.run(true,"rev-parse","--verify","HEAD");
            String object=oid.exitCode()==0?GitReadContext.utf8(oid.stdout()).strip():"";
            String name=symbolic.exitCode()==0?GitReadContext.utf8(symbolic.stdout()).strip():"";
            var kind=name.isEmpty()?RepositorySnapshot.HeadKind.DETACHED:object.isEmpty()?RepositorySnapshot.HeadKind.UNBORN:RepositorySnapshot.HeadKind.BRANCH;
            return new Refs(result,new RepositorySnapshot.Head(kind,name.startsWith("refs/heads/")?name.substring(11):name,object,"",0,0));
        }
    }
    record State(Index index,Map<GitPath,FileIdentity> files,Refs refs) {
        State {files=Map.copyOf(files);}
        static State capture(GitReadContext read,Collection<GitPath> paths)throws IOException,InterruptedException {
            return new State(Index.capture(read),FilesState.capture(read,paths,null).identities(),Refs.capture(read));
        }
        String fingerprint(){
            var hash=digest();field(hash,"tuink-git-state-1");
            index.appendTo(hash);
            field(hash,"files");field(hash,Integer.toString(files.size()));var paths=new ArrayList<>(files.keySet());paths.sort(Comparator.comparing(GitChangeState::encoded));
            for(var path:paths){var value=files.get(path);field(hash,encoded(path));field(hash,value.kind().name());field(hash,value.digest()==null?"":value.digest().value());field(hash,Long.toString(value.size()));field(hash,Boolean.toString(value.executable()));field(hash,value.link()==null?"":value.link().toUri().toASCIIString());}
            field(hash,"refs");field(hash,Integer.toString(refs.entries().size()));
            for(String name:new TreeSet<>(refs.entries().keySet())){var ref=refs.entries().get(name);field(hash,name);field(hash,ref.object().value());field(hash,ref.symbolic());}
            field(hash,refs.head().kind().name());field(hash,refs.head().name());field(hash,refs.head().objectId());return HexFormat.of().formatHex(hash.digest());
        }
    }
    private static String encoded(GitPath path){return Base64.getEncoder().encodeToString(path.bytes());}
    private static void field(MessageDigest digest,String value){byte[] bytes=value.getBytes(StandardCharsets.UTF_8);digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());digest.update(bytes);}
    /** Only exact equality can issue this capability. It carries no caller-controlled success flag. */
    static final class VerifiedChange {
        private final String preparation;private final State state;
        private VerifiedChange(String preparation,State state){this.preparation=preparation;this.state=state;}
        boolean matches(String id,State actual){return preparation.equals(id)&&state.equals(actual);}
    }
    static VerifiedChange verify(GitPreparedChange prepared,State actual){return prepared.expected.equals(actual)?new VerifiedChange(prepared.id(),actual):null;}
    static MessageDigest digest(){try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}}
    static void remove(Path root)throws IOException {if(Files.exists(root,LinkOption.NOFOLLOW_LINKS))try(var walk=Files.walk(root)){for(var p:walk.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
    private GitChangeState(){}
}
