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
record ReferenceTree(String generation,String pin,Map<String,String> sources,int excluded,Set<String> unsupportedWindows,
                     java.util.function.Function<String,String> loader) {
    ReferenceTree(String generation,String pin,Map<String,String> sources,int excluded,Set<String> unsupportedWindows) {
        this(generation,pin,sources,excluded,unsupportedWindows,null);
    }
    ReferenceTree(String generation,String pin,Map<String,String> sources,int excluded) {
        this(generation,pin,sources,excluded,Set.of());
    }
    ReferenceTree(String generation,String pin,Map<String,String> sources) {
        this(generation,pin,sources,0);
    }
    String required(String path) {
        var text=loader==null ? sources.get(path) : loader.apply(path);
        if (text==null) throw new IllegalArgumentException("unsafe_source");
        return text;
    }
    static boolean safe(String s) {
        return s.codePoints().allMatch(ReferenceTree::safeCodePoint);
    }
    static boolean safeCodePoint(int c) {
        return (!Character.isISOControl(c) || c=='\t' || c=='\n' || c=='\r')
                && Character.getType(c)!=Character.FORMAT && c!=0x2028 && c!=0x2029;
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
        return watched(project,preview,callers,new VerificationPhase.Attempt(),read);
    }
    static <T> T watched(AgentProject project,String preview,boolean callers,
                         VerificationPhase.Attempt phase,Watched<T> read) throws Exception {
        require(!callers || preview==null);
        try (var batch=preview==null?project.history.begin():null;
             var guard=new LinuxSourceGuard()) {
            var proof=new PublicationProof();
            ReferenceTree before;
            T result;
            try(var selected=new SelectedSources(project,guard,phase)) {
                before=new Scan(project,guard,callers,preview==null?selected:null,batch).observe(preview,proof,phase);
                phase.current=VerificationPhase.PROOF;
                result=read.apply(before,guard);
                selected.finish();
            }
            phase.current=VerificationPhase.SEAL;
            if (batch!=null) batch.nextPass();
            var after=new Scan(project,guard,callers,null,batch).observe(preview,proof,phase);
            require(before.pin.equals(after.pin) && project.valid());
            phase.current=VerificationPhase.FINAL_GUARD;
            guard.unchanged();
            if (batch!=null) batch.commit();
            return result;
        }
    }

    private static final class Scan {
        private final LinuxSourceGuard guard;
        private final AgentProject project;
        private final TreeMap<String,Object> pins=new TreeMap<>();
        private final Map<String,String> sources=new HashMap<>(),hashes=new HashMap<>();
        private final Set<String> unsupportedWindows=new HashSet<>();
        private int entries,excluded;
        private final boolean callers;
        private final StreamedSource stream=new StreamedSource();
        private final SelectedSources selected;
        private final SourceHistory.Batch batch;
        Scan(AgentProject project,LinuxSourceGuard guard,boolean callers,SelectedSources selected,SourceHistory.Batch batch) {
            this.batch=batch;
            this.selected=selected;
            this.callers=callers;
            this.project=project;
            this.guard=guard;
        }
        private VerificationPhase.Attempt phase;
        ReferenceTree observe(String preview,PublicationProof validation,VerificationPhase.Attempt phase) throws Exception {
            this.phase=phase;
            phase.current=VerificationPhase.GUARD;
            String cacheDigest;
            String generation="";
            try(var root=guard.root(project.root())) {
                pins.put(".",root.stamp());
                if(preview!=null) {
                    require(AgentFiles.relative(preview) && project.source(preview));
                    select(root,preview,preview.split("/"),0);
                    cacheDigest=null;
                } else {
                    phase.current=VerificationPhase.PUBLICATION;
                    try(var workspace=guard.child(root,".effective-retrieval",true)) {
                        pins.put(".effective-retrieval",workspace.stamp());
                        metadata(workspace,"index-publication.json",16384);
                        metadata(workspace,"index-manifest.json",16<<20);
                        cacheDigest=metadata(workspace,"fact-cache.json.gz",192<<20);
                        metadata(workspace,"graph-snapshot.json",192<<20);
                    }
                    phase.current=VerificationPhase.GENERATION;
                    generation=project.publication();
                    phase.current=VerificationPhase.INVENTORY;
                    walk(root,"",0);
                }
            }
            byte[] proof=ResponseJson.toJsonRaw(List.of(project.identity(),generation,pins)).getBytes(UTF_8);
            var pin=FileFactCache.contentHash(proof);
            if (preview==null) {
                String gen=generation;
                phase.current=VerificationPhase.SEAL;
                validation.check(callers?"caller":"strict",pin,()->{
                    phase.current=VerificationPhase.INVENTORY;
                    var published=AgentInventory.inventory(project.root().resolve(".effective-retrieval"),
                            gen,project::source,cacheDigest);
                    phase.current=VerificationPhase.MISMATCH;
                    require(hashes.equals(published));
                    phase.current=VerificationPhase.SEAL;
                });
            }
            return new ReferenceTree(generation,pin,Map.copyOf(sources),excluded,Set.copyOf(unsupportedWindows),selected);
        }
        private String metadata(Fd parent,String name,int cap) throws Exception {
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
                var value=HexFormat.of().formatHex(digest.digest());
                pins.put(".effective-retrieval/"+name,List.of(initial,value));
                return value;
            }
        }
        private void select(Fd parent,String key,String[] names,int depth) throws IOException {
            String name=names[depth];
            require(depth<32 && !AgentInventory.excluded(name));
            if (depth==names.length-1) preview(parent,key,name);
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
                        if (project.source(name)) {
                            phase.current=VerificationPhase.READ;
                            source(parent,key,name);
                            phase.current=VerificationPhase.INVENTORY;
                        }
                    }
                }
            }
        }
        private void source(Fd parent,String key,String name) throws IOException {
            require(safe(key));
            try(var file=guard.child(parent,name,false)) {
                var initial=file.stamp();
                StreamedSource.Observation observation;
                try(var input=Files.newInputStream(file.path())) {
                    observation=batch.read(key,initial,input,stream);
                }
                require(initial.equals(file.stamp()));
                hashes.put(key,observation.hash());
                pins.put(key,List.of(initial,observation.hash()));
                if(!observation.safe()) {
                    require(callers);
                    excluded++;
                    return;
                }
                if(observation.unsupported()) unsupportedWindows.add(key);
                if(selected!=null) selected.record(key,initial,observation.hash());
            }
        }
        private void preview(Fd parent,String key,String name) throws IOException {
            require(safe(key));
            try(var file=guard.child(parent,name,false)) {
                var initial=file.stamp();
                require(initial.size()>0 && initial.size()<=(2<<20));
                byte[] bytes;
                try(var in=Files.newInputStream(file.path())) { bytes=in.readNBytes((int)initial.size()); }
                require(bytes.length==initial.size() && initial.equals(file.stamp()));
                String hash=FileFactCache.contentHash(bytes);
                hashes.put(key,hash);
                pins.put(key,List.of(initial,hash));
                String text=UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                require(safe(text));
                String normalized=text.replace("\r\n","\n");
                if(text.length()>524288 || normalized.contains("\r")) unsupportedWindows.add(key);
                sources.put(key,normalized.replace('\r','\n'));
            }
        }
    }
}
