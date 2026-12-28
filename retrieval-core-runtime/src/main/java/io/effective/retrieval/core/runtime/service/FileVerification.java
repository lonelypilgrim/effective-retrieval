package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.runtime.index.FileFactCache;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A file-bound observation never certifies the rest of the working tree. */
final class FileVerification {
    private FileVerification() {}
    static boolean scoped(String pin) { return pin.startsWith("file:"); }
    private static void require(boolean ok) throws IOException {
        if (!ok) throw new IOException("unavailable file proof");
    }

    static <T> T checked(AgentProject project,String path,String artifact,ReferenceTree.Read<T> action) throws Exception {
        var proof=new PublicationProof();
        var first=observe(project,path,artifact,proof);
        var result=action.apply(first);
        var second=observe(project,path,artifact,proof);
        require(project.valid() && first.pin().equals(second.pin()));
        return result;
    }

    record Snapshot(String identity,String hash,String text,int size,Set<String> unsupported) {}

    static Snapshot snapshot(AgentProject project,String path,long remaining) throws Exception {
        var root=project.root();
        require(project.source(path) && AgentFiles.relative(path) && ReferenceTree.safe(path));
        var selected=new ArrayList<SourceAccess.File>(1);
        SourceAccess.walk(root,path,false,(name,file,explicit)->{
            require(explicit && file!=null && path.equals(name));
            selected.add(file);
        });
        require(selected.size()==1);
        var file=selected.getFirst();
        require(file.size()>0 && file.size()<=Math.min(remaining,2<<20));
        byte[] bytes;
        try(var stream=file.open(2<<20)) { bytes=stream.readNBytes((int)file.size()); }
        require(bytes.length==file.size());
        var hash=FileFactCache.contentHash(bytes);
        var decoded=UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        var text=decoded.replace("\r\n","\n");
        require(ReferenceTree.safe(text));
        var unsupported=decoded.length()>524288 || text.contains("\r") ? Set.of(path) : Set.<String>of();
        return new Snapshot(file.identity(),hash,text.replace('\r','\n'),bytes.length,unsupported);
    }

    static String publication(Path root,String generation) throws Exception {
        return inspect(root,generation).pin();
    }
    record Publication(String pin,String facts,String graph) {}
    static Publication inspect(Path root,String generation) throws Exception {
        String facts=null,graph=null;
        var parts=new ArrayList<>(List.of(generation));
        Path dir=root.resolve(".effective-retrieval");
        for (var name:List.of("index-publication.json","index-manifest.json","graph-snapshot.json","fact-cache.json.gz")) {
            var entry=dir.resolve(name);
            long cap=switch(name) {
                case "index-publication.json" -> 16384;
                case "index-manifest.json" -> 16<<20;
                default -> 192L<<20;
            };
            var metadata=SourceAccess.file(entry);
            require(metadata.size()>0 && metadata.size()<=cap);
            parts.add(metadata.identity());
            var hash=IncomingEvidence.digest(entry);
            parts.add(hash);
            if (name.equals("fact-cache.json.gz")) facts=hash;
            if (name.equals("graph-snapshot.json")) graph=hash;
        }
        return new Publication(FileFactCache.contentHash(String.join("\0",parts).getBytes(UTF_8)),facts,graph);
    }

    private static ReferenceTree observe(AgentProject project,String path,String artifact,PublicationProof proof) throws Exception {
        var source=snapshot(project,path,2<<20);
        var generation=artifact==null ? "" : project.publication();
        var parts=new ArrayList<>(List.of(project.identity(),path,source.identity(),source.hash(),generation));
        var publication=artifact==null ? null : inspect(project.root(),generation);
        if (publication!=null) {
            parts.add(artifact);
            parts.add(publication.pin());
        }
        var pin="file:"+FileFactCache.contentHash(String.join("\0",parts).getBytes(UTF_8));
        if (publication!=null) proof.check("file",pin,()->{
            var dir=project.root().resolve(".effective-retrieval");
            var facts=IncomingEvidence.verifiedFacts(FileFactCache.cachePath(dir),generation,null,publication.facts()).get(path);
            require(facts!=null && source.hash().equals(facts.hash()) && facts.ids().contains(artifact));
        });
        return new ReferenceTree(generation,pin,Map.of(path,source.text()),0,source.unsupported());
    }
}
