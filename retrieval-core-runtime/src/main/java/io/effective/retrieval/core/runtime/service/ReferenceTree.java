package io.effective.retrieval.core.runtime.service;

import java.nio.file.*;
import java.util.*;
import java.io.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.security.*;
import static io.effective.retrieval.core.runtime.service.LinuxSourceGuard.require;
import io.effective.retrieval.core.runtime.service.LinuxSourceGuard.Fd;

/** Scoped to an operation. Only pin and generation may survive in the grant table. */
record ReferenceTree(String generation,String pin,Map<String,String> sources,int excluded,Set<String> unsupportedWindows) {
    ReferenceTree(String generation,String pin,Map<String,String> sources,int excluded) {
        this(generation,pin,sources,excluded,Set.of());
    }
    ReferenceTree(String generation,String pin,Map<String,String> sources) {
        this(generation,pin,sources,0);
    }
    String required(String path) {
        var text=sources.get(path);
        if (text==null) throw new IllegalArgumentException("unsafe_source");
        return text;
    }
    interface Read<T> { T apply(ReferenceTree tree) throws Exception; }
    interface Watched<T> { T apply(ReferenceTree tree,LinuxSourceGuard guard) throws Exception; }

    static <T> T checked(AgentProject project,String preview,Read<T> read) throws Exception {
        return checked(project,preview,false,read);
    }
    static <T> T checked(AgentProject project,String preview,boolean callers,Read<T> read) throws Exception {
        return watched(project,preview,callers,(tree,guard)->read.apply(tree));
    }
    static <T> T watched(AgentProject project,String preview,boolean callers,Watched<T> read) throws Exception {
        require(!callers || preview==null);
        try (var guard=new LinuxSourceGuard()) {
            var before=new Scan(project,guard,callers).observe(preview);
            T result=read.apply(before,guard);
            var after=new Scan(project,guard,callers).observe(preview);
            require(before.pin.equals(after.pin) && project.valid());
            guard.unchanged();
            return result;
        }
    }

    private static final class Scan {
        private final LinuxSourceGuard guard;
        private final AgentProject project;
        private final TreeMap<String,Object> pins=new TreeMap<>();
        private final Map<String,String> sources=new HashMap<>(),hashes=new HashMap<>();
        private final Set<String> unsupportedWindows=new HashSet<>();
        private int entries,remaining=32<<20;
        private final boolean callers;
        Scan(AgentProject project,LinuxSourceGuard guard,boolean callers) {
            this.callers=callers;
            this.project=project;
            this.guard=guard;
        }
        ReferenceTree observe(String preview) throws Exception {
            String generation="";
            try(var root=guard.root(project.root())) {
                pins.put(".",root.stamp());
                if(preview!=null) {
                    require(AgentFiles.relative(preview) && project.source(preview));
                    select(root,preview,preview.split("/"),0);
                } else {
                    try(var workspace=guard.child(root,".effective-retrieval",true)) {
                        pins.put(".effective-retrieval",workspace.stamp());
                        metadata(workspace,"index-publication.json",16384);
                        metadata(workspace,"index-manifest.json",16<<20);
                        metadata(workspace,"fact-cache.json.gz",192<<20);
                        metadata(workspace,"graph-snapshot.json",192<<20);
                    }
                    generation=project.publication();
                    walk(root,"",0);
                    require(hashes.equals(AgentInventory.published(project.root().resolve(".effective-retrieval"),
                            generation,project::source)));
                }
            }
            byte[] proof=ResponseJson.toJsonRaw(List.of(project.identity(),generation,pins)).getBytes(UTF_8);
            return new ReferenceTree(generation,FileFactCache.contentHash(proof),Map.copyOf(sources),hashes.size()-sources.size(),Set.copyOf(unsupportedWindows));
        }
        private void metadata(Fd parent,String name,int cap) throws Exception {
            try(var item=guard.child(parent,name,false)) {
                var initial=item.stamp();
                require(initial.size()>0 && initial.size()<=cap);
                var digest=MessageDigest.getInstance("SHA-256");
                try(var stream=new DigestInputStream(Files.newInputStream(item.path()),digest)) {
                    byte[] block=new byte[65536];
                    long total=0;
                    for(int n;(n=stream.read(block))!=-1;) require((total+=n)<=cap);
                    require(total==initial.size() && initial.equals(item.stamp()));
                }
                pins.put(".effective-retrieval/"+name,List.of(initial,HexFormat.of().formatHex(digest.digest())));
            }
        }
        private void select(Fd parent,String key,String[] names,int depth) throws IOException {
            String name=names[depth];
            require(depth<32 && !AgentInventory.excluded(name));
            if (depth==names.length-1) source(parent,key,name);
            else try(var child=guard.child(parent,name,true)) {
                pins.put(String.join("/",Arrays.copyOf(names,depth+1)),child.stamp());
                select(child,key,names,depth+1);
            }
        }
        private void walk(Fd parent,String prefix,int depth) throws IOException {
            try(var stream=Files.newDirectoryStream(parent.path())) {
                for(Path path:stream) {
                    require(++entries<=50000 && depth<32);
                    String name=path.getFileName().toString();
                    if (AgentInventory.excluded(name)) continue;
                    require(AgentFiles.relative(name) && !name.contains(":") && !name.contains("\ufffd")
                            && safe(name) && parent.path().resolve(name).equals(path));
                    String key=prefix+name;
                    if (Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)) {
                        try(var dir=guard.child(parent,name,true)) {
                            pins.put(key,dir.stamp());
                            walk(dir,key+"/",depth+1);
                        }
                    } else {
                        require(Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS));
                        if (project.source(name)) source(parent,key,name);
                    }
                }
            }
        }
        private static boolean safe(String s) {
            return s.codePoints().noneMatch(c-> (Character.isISOControl(c) && c!='\t' && c!='\n' && c!='\r')
                    || Character.getType(c)==Character.FORMAT || c==0x2028 || c==0x2029);
        }
        private void source(Fd parent,String key,String name) throws IOException {
            require(safe(key));
            try(var file=guard.child(parent,name,false)) {
                var initial=file.stamp();
                require(initial.size()>0 && initial.size()<=Math.min(remaining,2<<20));
                byte[] bytes;
                try(var in=Files.newInputStream(file.path())) { bytes=in.readNBytes((int)initial.size()); }
                require(bytes.length==initial.size() && initial.equals(file.stamp()));
                remaining-=bytes.length;
                String hash=FileFactCache.contentHash(bytes);
                hashes.put(key,hash);
                pins.put(key,List.of(initial,hash));
                // Every byte affects the proof pin. Only displayable text can reach a caller provider.
                String text;
                try { text=UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString(); }
                catch(java.nio.charset.CharacterCodingException invalid) {
                    if (!callers) throw invalid;
                    return;
                }
                if (!safe(text)) {
                    require(callers);
                    return;
                }
                String normalized=text.replace("\r\n","\n");
                if(text.length()>524288 || normalized.contains("\r")) unsupportedWindows.add(key);
                sources.put(key,normalized.replace('\r','\n'));
            }
        }
    }
}
