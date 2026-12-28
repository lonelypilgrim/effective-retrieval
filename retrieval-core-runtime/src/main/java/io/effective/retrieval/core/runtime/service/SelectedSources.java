package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.LinuxSourceGuard.require;
import static java.nio.charset.StandardCharsets.UTF_8;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

/** Checked source strings are accessible only on the producer thread during a strict observation. */
final class SelectedSources implements AutoCloseable,java.util.function.Function<String,String> {
    private record Entry(LinuxSourceGuard.Stamp stamp,String hash) {}
    private final Map<String,Entry> recorded=new HashMap<>();
    private final Map<String,String> text=new HashMap<>();
    private final AgentProject project;
    private final LinuxSourceGuard guard;
    private final VerificationPhase.Attempt phase;
    private final Thread owner=Thread.currentThread();
    private int used;
    private boolean closed,failed;
    SelectedSources(AgentProject project,LinuxSourceGuard guard) {
        this(project,guard,new VerificationPhase.Attempt());
    }
    SelectedSources(AgentProject project,LinuxSourceGuard guard,VerificationPhase.Attempt phase) {
        this.phase=phase;
        this.project=project;
        this.guard=guard;
    }

    void record(String path,LinuxSourceGuard.Stamp stamp,String hash) {
        recorded.put(path,new Entry(stamp,hash));
    }

    private byte[] open(LinuxSourceGuard.Fd dir,String[] parts,int i,Entry entry) throws IOException {
        boolean last=i==parts.length-1;
        try(var file=guard.child(dir,parts[i],!last)) {
            if (!last) return open(file,parts,i+1,entry);
            require(file.stamp().equals(entry.stamp));
            int size=(int)entry.stamp.size();
            try(var input=Files.newInputStream(file.path())) {
                var bytes=input.readNBytes(size);
                require(bytes.length==size && file.stamp().equals(entry.stamp));
                return bytes;
            }
        }
    }

    @Override public synchronized String apply(String path) {
        try {
            require(!closed && !failed && Thread.currentThread()==owner);
            String loaded=text.get(path);
            if (loaded!=null) return loaded;
            var entry=recorded.get(path);
            require(entry!=null && entry.stamp.size()>0 && entry.stamp.size()<=2<<20);
            used+=(int)entry.stamp.size();
            require(used<=32<<20);
            byte[] bytes;
            try(var root=guard.root(project.root())) { bytes=open(root,path.split("/"),0,entry); }
            require(FileFactCache.contentHash(bytes).equals(entry.hash));
            var value=UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            require(ReferenceTree.safe(value));
            String normalized=value.replace("\r\n","\n").replace('\r','\n');
            text.put(path,normalized);
            return normalized;
        } catch(Exception failure) {
            if(!closed) phase.rejectRead();
            failed=true;
            throw new IllegalArgumentException("unsafe_source");
        }
    }

    synchronized int used() { return used; }
    synchronized void finish() throws IOException {
        require(!closed && !failed && Thread.currentThread()==owner);
        close();
    }
    @Override public synchronized void close() {
        closed=true;
        text.clear();
        recorded.clear();
        used=0;
    }
}
