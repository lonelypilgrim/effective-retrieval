package io.effective.retrieval.core.runtime.service;

import java.io.*;
import java.nio.channels.Channels;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Bounded ordinary observations on trusted local roots. No notification or lock guarantee. */
final class SourceAccess {
    private SourceAccess() {}
    private static void require(boolean ok) throws IOException {
        if (!ok) throw new IOException("unsafe source");
    }
    static Object key(Object key) throws IOException {
        require(key!=null && !key.toString().isBlank());
        return key;
    }
    static boolean component(String s) {
        return !s.isBlank() && !s.endsWith(".") && !s.endsWith(" ") && !s.contains(":")
                && !s.contains("/") && !s.contains("\\") && !s.contains("\ufffd")
                && s.chars().noneMatch(Character::isISOControl);
    }
    static String identity(Path root) throws IOException {
        var a=Files.readAttributes(root,BasicFileAttributes.class,NOFOLLOW_LINKS);
        require(a.isDirectory() && root.equals(root.toRealPath()));
        return root+"\0"+key(a.fileKey())+"\0"+a.creationTime();
    }
    private record Stamp(Object key,long size,boolean directory,boolean regular,Map<String,Object> attributes) {}

    /** Basic attributes alone cannot establish single linkage or change time. */
    private static final class UnixProvider {
        static Stamp observe(Path path) throws IOException {
            require(path.getFileSystem().supportedFileAttributeViews().contains("unix"));
            var a=Files.readAttributes(path,"unix:fileKey,size,nlink,ctime,mode,uid,gid,lastModifiedTime",NOFOLLOW_LINKS);
            require(a.size()==8 && !a.containsValue(null));
            int kind=(int)a.get("mode")&0170000;
            return new Stamp(key(a.get("fileKey")),(long)a.get("size"),kind==0040000,
                    kind==0100000 && ((Number)a.get("nlink")).longValue()==1,Map.copyOf(a));
        }
    }

    static boolean available(Path root) {
        try (var dir=Directory.open(root)) {
            return Files.isReadable(root) && Files.isExecutable(root);
        } catch(IOException | RuntimeException e) { return false; }
    }
    private record Directory(Path path, Stamp stamp, SecureDirectoryStream<Path> stream) implements AutoCloseable {
        static Directory open(Path path) throws IOException {
            require(path.equals(path.toRealPath()));
            var expected=UnixProvider.observe(path);
            require(expected.directory);
            return bind(path,expected,Files.newDirectoryStream(path));
        }
        static Directory bind(Path path,Stamp expected,DirectoryStream<Path> handle) throws IOException {
            try {
                require(handle instanceof SecureDirectoryStream<?>);
                var dir=new Directory(path,expected,(SecureDirectoryStream<Path>)handle);
                dir.validate();
                return dir;
            } catch (IOException | RuntimeException failure) {
                try { handle.close(); } catch (IOException close) { failure.addSuppressed(close); }
                throw failure;
            }
        }
        private void validate() throws IOException {
            var current=stream.getFileAttributeView(BasicFileAttributeView.class).readAttributes();
            require(current.isDirectory() && stamp.key.equals(current.fileKey())
                    && stamp.equals(UnixProvider.observe(path)) && path.equals(path.toRealPath()));
        }
        Stamp observe(Path child) throws IOException {
            require(path.equals(child.getParent()) && component(child.getFileName().toString()));
            var view=stream.getFileAttributeView(child.getFileName(),BasicFileAttributeView.class,NOFOLLOW_LINKS);
            var current=view.readAttributes();
            var mark=UnixProvider.observe(child);
            require(mark.key.equals(current.fileKey()) && mark.size==current.size());
            return mark;
        }
        @Override public void close() throws IOException {
            try (stream) { validate(); }
        }
    }

    static File file(Path path) throws IOException {
        require(path.getParent()!=null);
        try(var dir=Directory.open(path.getParent())) {
            var mark=dir.observe(path);
            require(mark.regular);
            return new File(path,dir.stamp,mark);
        }
    }
    record File(Path path, Stamp parent, Stamp mark) {
        long size() { return mark.size; }
        String identity() { return mark.key+" "+new TreeMap<>(mark.attributes); }
        InputStream open(long limit) throws IOException {
            require(mark.regular && size()>=0 && size()<=limit);
            var dir=Directory.open(path.getParent());
            try {
                require(parent.equals(dir.stamp) && mark.equals(dir.observe(path)));
                var channel=dir.stream.newByteChannel(path.getFileName(),Set.of(StandardOpenOption.READ,NOFOLLOW_LINKS));
                return new CheckedInput(this,dir,Channels.newInputStream(channel));
            } catch (IOException | RuntimeException failure) {
                try { dir.close(); } catch (IOException close) { failure.addSuppressed(close); }
                throw failure;
            }
        }
    }
    private static final class CheckedInput extends InputStream {
        private final File file;
        private final Directory dir;
        private final InputStream input;
        private long remaining;
        private boolean closed;
        CheckedInput(File file,Directory dir,InputStream input) {
            this.file=file;
            this.dir=dir;
            this.input=input;
            remaining=file.size();
        }
        @Override public int read() throws IOException {
            if (remaining==0) return -1;
            int value=input.read();
            require(value>=0);
            remaining--;
            return value;
        }
        @Override public int read(byte[] b,int off,int len) throws IOException {
            Objects.checkFromIndexSize(off,len,b.length);
            if (len==0) return 0;
            if (remaining==0) return -1;
            int n=input.read(b,off,(int)Math.min(remaining,len));
            require(n>=0);
            remaining-=n;
            return n;
        }
        @Override public void close() throws IOException {
            if (closed) return;
            closed=true;
            try (dir) {
                input.close();
                require(file.mark.equals(dir.observe(file.path)));
            }
        }
    }

    static final class Budget {
        private int checked,visited;
        void exact(Iterable<Path> entries,String name) throws IOException {
            for (Path entry:entries) {
                require(++checked<=50000);
                if (entry.getFileName().toString().equals(name)) return;
            }
            throw new IOException("unknown spelling");
        }
    }
    /** A null file signals an unsafe discovered entry. Explicit unsafe scopes always fail. */
    interface Visitor { void visit(String path,File file,boolean explicit) throws IOException; }
    static void walk(Path root,String scope,boolean all,Visitor visitor) throws IOException {
        String[] parts=scope==null || scope.equals(".") ? new String[0] : scope.split("/",-1);
        require(parts.length<=32);
        try(var dir=Directory.open(root)) {
            walk(dir,"",0,parts,all,new Budget(),visitor);
        }
    }
    private static void walk(Directory dir,String prefix,int depth,String[] parts,boolean all,
                             Budget budget,Visitor visitor) throws IOException {
        boolean explicit=depth<parts.length;
        Iterable<Path> children=dir.stream;
        if (explicit) {
            var name=parts[depth];
            require(component(name) && !AgentInventory.excluded(name));
            budget.exact(children,name);
            children=List.of(dir.path.resolve(name));
        }
        for (Path child:children) {
            require(depth<32 && (explicit || ++budget.visited<=50000));
            var name=child.getFileName().toString();
            if (!all && AgentInventory.excluded(name)) continue;
            var path=prefix+name;
            var mark=component(name) && dir.path.resolve(name).equals(child) ? dir.observe(child) : null;
            if (mark!=null && mark.directory) {
                try(var next=Directory.bind(child,mark,dir.stream.newDirectoryStream(child.getFileName(),NOFOLLOW_LINKS))) {
                    walk(next,path+"/",depth+1,parts,all,budget,visitor);
                }
            } else if (mark!=null && mark.regular) {
                require(depth+1>=parts.length);
                visitor.visit(path,new File(child,dir.stamp,mark),explicit);
                require(mark.equals(dir.observe(child)));
            } else {
                require(!explicit && !all);
                visitor.visit(path,null,false);
            }
        }
    }
}
