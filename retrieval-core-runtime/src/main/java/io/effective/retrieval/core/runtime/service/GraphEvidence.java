package io.effective.retrieval.core.runtime.service;

import java.util.*;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import static java.nio.charset.StandardCharsets.UTF_8;
import static io.effective.retrieval.core.runtime.service.AgentLookup.*;

/** One operation. Only plugin-consumed locations are checked in sites mode. */
final class GraphEvidence implements java.util.function.Function<String,String> {
    public String apply(String path) { return read(path); }
    // Reserve the explicit evidence fields before selecting rows. Final serialization checks the exact size.
    static int overhead(Map<String,Object> args) { return args.containsKey("verification") ? 120 : 0; }
    private final AgentProject project;
    private VerifiedEvidence.Work work;
    private Map<String,String> hashes=new HashMap<>();
    private final Map<String,FileVerification.Snapshot> used=new LinkedHashMap<>();
    private int remaining=32<<20;

    GraphEvidence(AgentProject project) { this.project=project; }
    static boolean valid(Map<String,Object> args,boolean caller) {
        Object mode=args.getOrDefault("verification","strict");
        if ("strict".equals(mode) || "sites".equals(mode)) return true;
        return caller && "indexed".equals(mode) && args.get("id") instanceof String id
                && args.get("name") instanceof String name && exactId(id,name)
                && Set.of("name","id","scope","limit","maxBytes","cursor","verification").containsAll(args.keySet());
    }

    // Validate the selector shape. Type spelling and overload identity belong to the plugin.
    static boolean exactId(String id,String name) {
        String prefix="java.method:";
        int hash=id.indexOf('#'), open=id.indexOf('(');
        if (!id.startsWith(prefix) || hash<=prefix.length() || hash!=id.lastIndexOf('#')
                || !identifier(name) || !id.startsWith(name+"(",hash+1) || open!=hash+1+name.length()
                || open!=id.lastIndexOf('(') || !id.endsWith(")") || id.indexOf(')')!=id.length()-1) return false;
        for(String part:id.substring(prefix.length(),hash).split("[.]",-1)) if (!identifier(part)) return false;
        String params=id.substring(open+1,id.length()-1);
        if (params.isEmpty()) return true;
        for(String slot:params.split(",",-1))
            if (slot.codePoints().allMatch(c->Character.isWhitespace(c)||Character.isSpaceChar(c))) return false;
        return true;
    }
    static boolean identifier(String text) {
        return !text.isEmpty() && Character.isJavaIdentifierStart(text.codePointAt(0))
                && text.codePoints().allMatch(Character::isJavaIdentifierPart);
    }

    void inventory(java.nio.file.Path cache,String generation) throws java.io.IOException {
        // The bounded fact parser limits expanded input. Count only distinct source reads below.
        IncomingEvidence.fileProofs(cache,generation,hashes::put);
    }

    String read(String path) { return bounded(path,Integer.MAX_VALUE).text(); }

    FileVerification.Snapshot bounded(String path,int limit) {
        try {
            var source=used.get(path);
            if (source==null) {
                if (used.size()>=50000 || !hashes.containsKey(path)) throw new IllegalArgumentException();
                source=snapshot(path,Math.min(remaining,limit),false);
                if (!source.hash().equals(hashes.get(path))) throw new IllegalArgumentException();
                remaining-=source.size();
                used.put(path,source);
            }
            if (source.size()>limit) throw new IllegalArgumentException();
            return source;
        } catch(Exception invalid) {
            throw new IllegalArgumentException("evidence_unavailable");
        }
    }
    private FileVerification.Snapshot snapshot(String path,int limit,boolean after) throws Exception {
        if (work==null) return FileVerification.snapshot(project,path,limit);
        long start=System.nanoTime();
        try { return FileVerification.snapshot(project,path,limit); }
        finally {
            if (after) { work.after++; work.afterNs+=System.nanoTime()-start; }
            else { work.before++; work.beforeNs+=System.nanoTime()-start; }
        }
    }

    static <T> T checked(AgentProject project,String mode,ReferenceTree.Read<T> action) throws Exception {
        return checked(project,mode,null,action);
    }
    static <T> T checked(AgentProject project,String mode,VerifiedEvidence memo,ReferenceTree.Read<T> action) throws Exception {
        var observation=new GraphEvidence(project);
        String gen=project.publication();
        var root=project.root();
        var inspected=FileVerification.inspect(root,gen);
        String publication=inspected.pin();
        if ("sites".equals(mode)) {
            var cache=FileFactCache.cachePath(root.resolve(".effective-retrieval"));
            if (memo==null) observation.inventory(cache,gen);
            else {
                observation.work=memo.work;
                observation.hashes=memo.inventory(project,gen,inspected,cache);
            }
        }
        var pin=FileFactCache.contentHash(String.join("\0",mode,project.identity(),publication).getBytes(UTF_8));
        T result=action.apply(new ReferenceTree(gen,pin,Map.of(),0,Set.of(),observation));
        for(var item:observation.used.entrySet()) {
            var before=item.getValue();
            if (!before.equals(observation.snapshot(item.getKey(),before.size(),true)))
                throw new IllegalArgumentException("source_changed");
        }
        if (!publication.equals(FileVerification.publication(root,gen)) || !gen.equals(project.publication()) || !project.valid())
            throw new IllegalArgumentException("publication_changed");
        return result;
    }

    static Map<String,Object> describe(Map<String,Object> args,Map<String,Object> answer) {
        if (!args.containsKey("verification") || answer.containsKey("error")) return answer;
        var page=new LinkedHashMap<>(answer);
        var mode=args.get("verification");
        page.put("verification",mode);
        page.put("resolution","indexed");
        page.put("currentComplete","unknown");
        page.put("indexedComplete",!args.containsKey("evidenceRole") && page.containsKey("target") && (page.containsKey("sites") || page.containsKey("edges"))
                && Boolean.FALSE.equals(page.get("truncated")) && !args.containsKey("cursor")
                && Integer.valueOf(0).equals(page.get("unresolvedCount")) && !page.containsKey("excludedSourceTexts"));
        if ("sites".equals(mode)) {
            page.replace("status","verified","checked_sites");
            if (page.containsKey("verifiedCount")) page.put("checkedCount",page.remove("verifiedCount"));
        }
        return page;
    }

    static Map<String,Object> indexed(Map<String,Object> args,ReferenceTree tree,IncomingEvidence.View view,int budget) {
        var page=new LinkedHashMap<String,Object>();
        var scope=args.getOrDefault("scope","all");
        page.put("scope",scope);
        page.put("generation",tree.generation());
        page.put("coverage","open");
        page.put("execution","unknown");
        page.put("dispatch","unknown");
        page.put("untrusted",true);
        String id=(String)args.get("id");
        var target=view.contains(id)?view.artifact(id):null;
        if (target==null || !"java.method".equals(target.kind()) || !target.name().equals(args.get("name"))) {
            if (args.containsKey("cursor")) return cursorError();
            page.put("status","no_target");
            return page;
        }
        page.put("target",Map.of("id",id,"name",target.name()));
        page.put("status","indexed");
        var edges=view.incoming(id,"calls");
        edges.sort(Comparator.comparing(io.effective.retrieval.core.api.model.Link::id));
        var filtered=new ArrayList<io.effective.retrieval.core.api.model.Link>();
        int unresolved=0;
        for (var edge:edges) {
            var caller=view.artifact(edge.sourceId());
            if (!scope.equals("all")) {
                if (!(caller.fields().get("testScope") instanceof Boolean test)) { unresolved++;continue; }
                if (test!=scope.equals("tests")) continue;
            }
            filtered.add(edge);
        }
        page.put("unresolvedCount",unresolved);
        page.put("edgeCount",filtered.size());
        var rows=new ArrayList<Map<String,Object>>();
        page.put("edges",rows);
        var cursors=new CallerPage(args,tree,null,budget);
        int start=0;
        if (args.get("cursor") instanceof String c) {
            if (!c.matches("[1-9][0-9]{0,7}\\.[0-9a-f]{32}")) return cursorError();
            start=Integer.parseInt(c.substring(0,c.indexOf('.')));
            if (start>=filtered.size() || !cursors.cursor(start).equals(c)) return cursorError();
        }
        int limit=(int)args.getOrDefault("limit",10);
        page.put("truncated",false);
        for (int i=start;i<filtered.size() && rows.size()<limit;i++) {
            var edge=filtered.get(i);
            rows.add(Map.of("proof",edge.id(),"caller",edge.sourceId(),"confidence",edge.confidence().name(),
                    "evidenceCount",edge.evidence().size()));
            mark(page,cursors,i+1,filtered.size());
            if (size(page)>budget) {
                rows.removeLast();
                if (rows.isEmpty()) return overflow();
                mark(page,cursors,i,filtered.size());
                break;
            }
        }
        return page;
    }
    private static Map<String,Object> cursorError() {
        return error("invalid_cursor","Repeat the original request without cursor.");
    }
    private static void mark(Map<String,Object> page,CallerPage cursors,int next,int count) {
        page.put("truncated",next<count);
        if (next<count) page.put("cursor",cursors.cursor(next)); else page.remove("cursor");
    }
}
