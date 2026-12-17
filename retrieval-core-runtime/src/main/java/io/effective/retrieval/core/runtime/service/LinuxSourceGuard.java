package io.effective.retrieval.core.runtime.service;

import java.nio.file.*;
import java.util.*;
import java.io.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import static java.lang.foreign.ValueLayout.*;

/** Local x86-64 Linux only. Fail closed if native access or synchronous event checks are unavailable. */
final class LinuxSourceGuard implements AutoCloseable {
    private static final int AT_FDCWD=-100, DIRECTORY=0x10000, NONBLOCK=0x800, CLOEXEC=0x80000, NOFOLLOW=0x20000;
    private static final int EVENTS=0x02|0x04|0x08|0x40|0x80|0x100|0x200|0x400|0x800;

    private static final class Calls {
        private final Linker linker=Linker.nativeLinker();
        private MethodHandle handle(String name,MemoryLayout... arguments) {
            return linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(),
                    FunctionDescriptor.of(JAVA_INT,arguments));
        }
        final MethodHandle init=handle("inotify_init1",JAVA_INT);
        final MethodHandle add=handle("inotify_add_watch",JAVA_INT,ADDRESS,JAVA_INT);
        final MethodHandle poll=handle("poll",ADDRESS,JAVA_LONG,JAVA_INT);
        final MethodHandle close=handle("close",JAVA_INT);
        final MethodHandle uid=handle("geteuid");
        final MethodHandle flock=handle("flock",JAVA_INT,JAVA_INT);
        final MethodHandle open=linker.downcallHandle(linker.defaultLookup().find("openat").orElseThrow(),
                FunctionDescriptor.of(JAVA_INT,JAVA_INT,ADDRESS,JAVA_INT),Linker.Option.firstVariadicArg(3));
    }
    private static Calls load() {
        if (!"Linux".equals(System.getProperty("os.name")) ||
                !Set.of("amd64","x86_64").contains(System.getProperty("os.arch")) ||
                !Files.isDirectory(Path.of("/proc/self/fd"))) return null;
        try { return new Calls(); }
        catch (RuntimeException | LinkageError denied) { return null; }
    }
    private static final Calls C=load();
    static boolean supported() { return C!=null; }

    static void require(boolean ok) throws IOException {
        if (!ok) throw new IOException("unconfirmed source");
    }
    private static int invoke(MethodHandle fn,Object... args) throws IOException {
        try {
            int value=(int)fn.invokeWithArguments(args);
            require(value>=0);
            return value;
        } catch (Error e) { throw e; }
        catch (Throwable e) { throw new IOException("native observation failed",e); }
    }
    record Stamp(long dev,long inode,long size,int mode,String changed) {}
    record Fd(int number) implements AutoCloseable {
        Path path() { return Path.of("/proc/self/fd/"+number); }
        Stamp stamp() throws IOException {
            var a=Files.readAttributes(path(),"unix:dev,ino,ctime,mode,size,uid,nlink");
            int mode=(int)a.get("mode");
            require((int)a.get("uid")==invoke(C.uid) && (mode&0022)==0);
            require((mode&0170000)==0040000 || (mode&0170000)==0100000 && (int)a.get("nlink")==1);
            return new Stamp((long)a.get("dev"),(long)a.get("ino"),(long)a.get("size"),mode,a.get("ctime").toString());
        }
        public void close() throws IOException { invoke(C.close,number); }
    }
    private final Fd queue;

    LinuxSourceGuard() throws IOException {
        require(supported());
        queue=new Fd(invoke(C.init,NONBLOCK|CLOEXEC));
    }
    private Fd open(int parent,String name,boolean directory) throws IOException {
        try(var memory=Arena.ofConfined()) {
            int flags=NOFOLLOW|CLOEXEC|NONBLOCK|(directory?DIRECTORY:0);
            return new Fd(invoke(C.open,parent,memory.allocateFrom(name),flags));
        }
    }
    Fd root(Path root) throws IOException {
        require(root.isAbsolute() && root.normalize().equals(root) && root.getNameCount()>0);
        Fd dir=open(AT_FDCWD,"/",true);
        try {
            for (Path part:root.getParent()) {
                Fd prior=dir;
                dir=open(prior.number,part.toString(),true);
                prior.close();
            }
            return child(dir,root.getFileName().toString(),true);
        } finally { dir.close(); }
    }
    Fd child(Fd parent,String name,boolean directory) throws IOException {
        require(!name.contains("/") && AgentFiles.relative(name) && !name.contains(":") && !name.contains("\ufffd"));
        var item=open(parent.number,name,directory);
        boolean keep=false;
        try(var memory=Arena.ofConfined()) {
            invoke(C.add,queue.number,memory.allocateFrom(item.path().toString()),EVENTS);
            require(((item.stamp().mode()&0170000)==0040000)==directory);
            keep=true;
            return item;
        } finally { if (!keep) item.close(); }
    }
    void unchanged() throws IOException {
        try(var arena=Arena.ofConfined()) {
            // struct pollfd { int fd; short events; short revents; }. Any event, including overflow, fails.
            var pollfd=arena.allocate(8,4);
            pollfd.set(JAVA_INT,0,queue.number);
            pollfd.set(JAVA_SHORT,4,(short)1);
            require(invoke(C.poll,pollfd,1L,0)==0);
        }
    }
    @Override public void close() throws IOException { queue.close(); }
    // Only for untrusted inputs copied and pinned by digest before use. No source authority.
    Fd untrusted(Path path) throws IOException {
        require(path.isAbsolute() && path.normalize().equals(path) && path.getNameCount()>0);
        Fd dir=open(AT_FDCWD,"/",true);
        try {
            for(Path part:path.getParent()) {
                Fd prior=dir;
                dir=open(prior.number,part.toString(),true);
                prior.close();
            }
            return open(dir.number,path.getFileName().toString(),false);
        } finally {dir.close();}
    }

    void unlock(Fd dir) throws IOException {
        invoke(C.flock,dir.number,8); // LOCK_UN, including when a concurrent fork briefly retains the description
    }
    boolean tryLock(Fd dir) throws IOException {
        try {
            return (int)C.flock.invokeWithArguments(dir.number,6)==0; // LOCK_EX | LOCK_NB
        } catch(Throwable error) {throw new IOException("cannot lock cache");}
    }
}
