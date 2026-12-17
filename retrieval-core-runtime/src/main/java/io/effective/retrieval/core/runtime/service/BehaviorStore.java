package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;
import io.effective.retrieval.core.runtime.service.LinuxSourceGuard.Fd;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.*;
import static io.effective.retrieval.core.runtime.service.LinuxSourceGuard.require;

/** Each operation owns an independent directory descriptor and a nonblocking flock. */
final class BehaviorStore implements EmbeddingRuntime.Lease {
    static final String MARKER="er-v2.owner",ACTIVE="er-v2.active",PENDING="er-v2.pending";
    private static final Set<String> NAMES=Set.of(MARKER,ACTIVE,PENDING);
    private final Path root,home;
    private final Fd dir;
    private final LinuxSourceGuard guard;
    private final String marker;
    private String observed;
    private boolean checked;
    private Thread owner;
    private void requireLease() {
        if (Thread.currentThread()!=owner) throw new Failure("invalid_store");
    }

    interface Use<T> {T apply(BehaviorStore store) throws Exception;}
    static void initialize(Path root,Path home) {
        access(root,home,true,s->null);
    }
    static <T> T locked(Path root,Path home,Use<T> use) {
        return access(root,home,false,use);
    }
    private static <T> T access(Path root,Path home,boolean create,Use<T> use) {
        try(var guard=new LinuxSourceGuard();var project=guard.root(root);var base=guard.root(home)) {
            require(!root.startsWith(home) && !home.startsWith(root));
            require((base.stamp().mode()&07777)==0700);
            for(var mount:List.of(Path.of("/usr"),Path.of(System.getProperty("user.home"),"models"),
                    Path.of(System.getProperty("user.home"),"llama.cpp/build/bin")))
                require(EncoderGrant.separate(root,home.resolve(MARKER),mount));
            if(create) Files.createDirectory(base.path().resolve("vectors"),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            try(var dir=guard.child(base,"vectors",true)) {
                if(!guard.tryLock(dir)) throw new Failure("busy");
                try {
                    var store=new BehaviorStore(root,home,dir,guard,project,base);
                    if(create) store.write(MARKER,store.marker.getBytes(UTF_8));
                    store.validate();
                    T result;
                    store.owner=Thread.currentThread();
                    try {result=use.apply(store);}
                    finally {store.owner=null;}
                    if (!store.checked) store.validate();
                    return result;
                } finally {guard.unlock(dir);}
            }
        } catch(Failure f) {throw new Failure(f.getMessage());}
        catch(Exception e) {throw new Failure("invalid_store");}
    }
    private BehaviorStore(Path root,Path home,Fd dir,LinuxSourceGuard guard,Fd project,Fd base) throws IOException {
        this.guard=guard;
        this.dir=dir;
        this.root=root;
        this.home=home;
        this.marker=identity(project,base,dir);
    }
    private String identity(Fd... dirs) throws IOException {
        StringBuilder id=new StringBuilder(root+"\0"+home);
        for(Fd fd:dirs) {
            var stamp=fd.stamp();
            id.append(':').append(stamp.dev()).append(':').append(stamp.inode());
        }
        return "ER-V2 "+LocalEmbeddings.hash(id.toString());
    }
    // Check the active file before the final source and grant checks, while both watches are alive.
    public void finishRead() {
        requireLease();
        try {validate(); checked=true;}
        catch(IOException | RuntimeException e) {throw new Failure("invalid_store");}
    }
    private void validate() throws IOException {
        try(var project=guard.root(root);var base=guard.root(home);var current=guard.child(base,"vectors",true)) {
            require((base.stamp().mode()&07777)==0700 && (current.stamp().mode()&07777)==0700);
            require(marker.equals(identity(project,base,current)));
        }
        try(var paths=Files.newDirectoryStream(dir.path())) {
            for(var path:paths) {
                String name=path.getFileName().toString();
                require(NAMES.contains(name));
                try(var file=guard.child(dir,name,false)) {require((file.stamp().mode()&07777)==0600);}
            }
        }
        require(marker.equals(new String(read(MARKER,256),UTF_8)));
        if(observed!=null) require(observed.equals(digest()));
    }
    private byte[] read(String name,int max) throws IOException {
        try(var child=guard.child(dir,name,false);var stream=Files.newInputStream(child.path())) {
            var before=child.stamp();
            require(before.size()<=max && (before.mode()&07777)==0600);
            byte[] bytes=stream.readNBytes((int)before.size());
            require(before.equals(child.stamp()) && bytes.length==before.size());
            return bytes;
        }
    }
    private void write(String name,byte[] bytes) throws IOException {
        try(var out=FileChannel.open(dir.path().resolve(name),Set.of(WRITE,CREATE_NEW),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
            var buffer=ByteBuffer.wrap(bytes);
            while(buffer.hasRemaining()) out.write(buffer);
            out.force(true);
        }
    }
    private String digest() throws IOException {
        if(Files.notExists(dir.path().resolve(ACTIVE),LinkOption.NOFOLLOW_LINKS)) return "";
        return FileFactCache.contentHash(read(ACTIVE,BehaviorSnapshot.MAX));
    }
    public BehaviorSnapshot load() throws IOException {
        requireLease();
        if(Files.notExists(dir.path().resolve(ACTIVE),LinkOption.NOFOLLOW_LINKS)) {
            observed="";
            return null;
        }
        byte[] bytes=read(ACTIVE,BehaviorSnapshot.MAX);
        observed=FileFactCache.contentHash(bytes);
        return BehaviorSnapshot.decode(bytes);
    }
    public String binding() {requireLease(); return observed;}
    private void sync() throws IOException {
        try(var stream=FileChannel.open(dir.path(),READ)) {stream.force(true);}
    }
    public void purge() throws IOException {
        requireLease();
        validate();
        Files.deleteIfExists(dir.path().resolve(PENDING));
        Files.deleteIfExists(dir.path().resolve(ACTIVE));
        observed="";
        sync();
    }
    public void publish(BehaviorSnapshot snapshot,Runnable check) throws IOException {
        requireLease();
        byte[] data=snapshot.encode();
        validate();
        check.run();
        Path pending=dir.path().resolve(PENDING);
        Files.deleteIfExists(pending);
        try {
            write(PENDING,data);
            validate();
            require(Arrays.equals(data,read(PENDING,BehaviorSnapshot.MAX)));
            check.run();
            Files.move(pending,dir.path().resolve(ACTIVE),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            observed=FileFactCache.contentHash(data);
            sync();
        } finally {Files.deleteIfExists(pending);}
    }
}
