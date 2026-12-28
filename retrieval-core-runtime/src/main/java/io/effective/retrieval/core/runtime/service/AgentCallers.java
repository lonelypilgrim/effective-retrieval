package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.InvocationProvider;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.graph.snapshot.CachingGraphSnapshotStore;
import java.util.*;
import static io.effective.retrieval.core.runtime.service.AgentLookup.error;

/** Read only checked publication facts. The text tool uses a separate working-tree path. */
public final class AgentCallers {
    private final Object proofOwner=new Object();
    private final IncomingEvidence reader=new IncomingEvidence();
    private final CachingGraphSnapshotStore store=new CachingGraphSnapshotStore();
    private final AgentProject project;
    private final RetrievalRuntimeFactory factory;
    private final AgentReferences refs;
    private static final Set<String> KEYS=Set.of("name","owner","signature","path","line","scope","id","limit","maxBytes","cursor","verification");

    public AgentCallers(AgentProject project,RetrievalRuntimeFactory factory,AgentReferences refs) {
        this.project=project;
        this.factory=factory;
        this.refs=refs;
    }

    public Map<String,Object> callers(Map<String,Object> args) {
        if (args.containsKey("recoverFrom") || args.containsKey("serviceChange") || args.containsKey("evidenceRole")) return RoleEvidence.read(args,this,refs,factory,proofOwner);
        if (args.containsKey("indexedRoute")) return new IndexedCallRoute().read(args,this,project,refs,factory);
        boolean inline=args.containsKey("inline");
        var filters=new HashMap<>(args);
        if (inline) {
            filters.remove("inline");
            filters.remove("references");
            if (!InlineEvidence.flags(args) || !Integer.valueOf(1).equals(args.getOrDefault("limit",1))
                    || "indexed".equals(args.get("verification"))
                    || "sites".equals(args.get("verification")) && args.containsKey("references"))
                return error("invalid_request","Use inline=true with one checked site. Only strict can issue references.");
        }
        if (!valid(filters) || !GraphEvidence.valid(args,true)) return error("invalid_request","Check name, filters, bounds and paired path and line.");
        if (inline && !refs.allowsInline(false)) return error("references_unavailable","Select both source consumers.");
        int budget=(int)args.getOrDefault("maxBytes",8192);
        // An inline page has at most one row. The graph callback checks its final decorated bytes
        // before committing any grants. Only a multi-row page needs room reserved while paginating.
        int available=inline ? budget : budget-GraphEvidence.overhead(args);
        return refs.graph(args,budget,(tree,pending)->{
            var view=view(tree);
            if ("indexed".equals(args.get("verification"))) return GraphEvidence.indexed(args,tree,view,available);
            var provider=factory.invocationProvider();
            var choices=select(args,tree,view,provider);
            String scope=(String)args.getOrDefault("scope","all");
            var result=choices.size()==1?verify(tree,view,provider,choices.getFirst().method,scope):new Results();
            return new CallerPage(args,tree,pending,available).render(choices,result,scope);
        });
    }

    IncomingEvidence.View view(ReferenceTree tree) {
        var root=project.root();
        return reader.typed(root,store,tree.generation(),GenerationPublication.hasPredecessor(root,tree.generation()));
    }

    static boolean valid(Map<String,Object> args) {
        if (!KEYS.containsAll(args.keySet()) || !args.containsKey("name") ||
                args.containsKey("path")!=args.containsKey("line")) return false;
        for(var entry:args.entrySet()) {
            Object v=entry.getValue();
            boolean ok=switch(entry.getKey()) {
                case "limit" -> v instanceof Integer i && i>=1 && i<=50;
                case "maxBytes" -> v instanceof Integer i && i>=1024 && i<=32768;
                case "line" -> v instanceof Integer i && i>=1;
                default -> validText(v);
            };
            if (!ok) return false;
        }
        return Set.of("tests","production","all").contains(args.getOrDefault("scope","all"))
                && (!(args.get("path") instanceof String path) || AgentFiles.relative(path));
    }

    static boolean validText(Object value) {
        return value instanceof String s && !s.isBlank() && s.codePointCount(0,s.length())<=1024
                && s.chars().noneMatch(Character::isISOControl) && java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(s);
    }

    record Target(Artifact method,int line,String signature) {}
    static List<Target> select(Map<String,Object> args,ReferenceTree tree,IncomingEvidence.View view,InvocationProvider provider) {
        var selected=new ArrayList<Target>();
        Iterable<Artifact> candidates=args.containsKey("recoverFrom") && args.get("id") instanceof String id
                ? (view.contains(id)?List.of(view.artifact(id)):List.of()) : view.artifacts();
        for(var a:candidates) {
            if (!"java.method".equals(a.kind()) || !a.name().equals(args.get("name"))
                    || args.containsKey("path") && !args.get("path").equals(a.sourceLocation())
                    || args.containsKey("id") && !args.get("id").equals(a.id())) continue;
            String q=a.qualifiedName();
            int split=q.indexOf('#');
            if (split<1) throw new IllegalArgumentException("invalid_method");
            String owner=q.substring(0,split), signature=q.substring(split+1);
            if (args.containsKey("owner") && !owner.equals(args.get("owner"))
                    && !owner.substring(owner.lastIndexOf('.')+1).equals(args.get("owner"))
                    || args.containsKey("signature") && !signature.equals(args.get("signature"))) continue;
            int line=provider.methodLine(view.artifact(a.id()),tree.required(a.sourceLocation()));
            if (line<1) throw new IllegalArgumentException("invalid_method");
            if (!args.containsKey("line") || args.get("line").equals(line)) selected.add(new Target(a,line,signature));
        }
        selected.sort(Comparator.comparing(t->t.method.id()));
        return selected;
    }

    record Site(Artifact caller,Link edge,InvocationProvider.Token token,boolean test) {}
    static final class Results {
        private static final Comparator<Site> ORDER=Comparator.comparing((Site s)->s.caller.sourceLocation())
                .thenComparingInt(s->s.token.line()).thenComparingInt(s->s.token.column()).thenComparing(s->s.caller.id());
        private static final Comparator<Site> PROOF=Comparator.comparing((Site s)->s.edge.id())
                .thenComparingInt(s->s.token.evidenceIndex());
        final TreeMap<Site,Site> sites=new TreeMap<>(ORDER);
        int unresolved;
        void add(Site site) { sites.merge(site,site,(a,b)->PROOF.compare(a,b)<=0?a:b); }
    }

    static Results verify(ReferenceTree tree,IncomingEvidence.View view,InvocationProvider provider,Artifact target,String scope) {
        return verify(tree,view,provider,target,scope,view.incoming(target.id(),"calls"));
    }

    static Results verify(ReferenceTree tree,IncomingEvidence.View view,InvocationProvider provider,Artifact target,String scope,List<Link> edges) {
        var result=new Results();
        for(var edge:edges) {
            var caller=view.artifact(edge.sourceId());
            if (!(caller.fields().get("testScope") instanceof Boolean test)) {
                result.unresolved+=edge.evidence().size();
                continue;
            }
            if (!scope.equals("all") && test!=scope.equals("tests")) continue;
            var tokens=provider.invocations(caller,tree.required(caller.sourceLocation()),target,edge);
            result.unresolved+=edge.evidence().size()-tokens.size();
            for(var token:tokens) result.add(new Site(caller,edge,token,test));
        }
        return result;
    }
}
