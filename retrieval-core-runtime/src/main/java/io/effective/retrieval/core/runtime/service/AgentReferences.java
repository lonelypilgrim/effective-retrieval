package io.effective.retrieval.core.runtime.service;

import java.nio.file.*;
import java.util.*;
import java.io.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import io.effective.retrieval.core.api.plugin.DeclarationAnchorProvider;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.runtime.source.SourceSlicer;
import java.security.SecureRandom;
import java.util.function.LongSupplier;
import java.util.concurrent.TimeUnit;

/** One serialized gateway session. Keep only proof coordinates and pins between requests. */
public final class AgentReferences {
    private static final long LIFE=TimeUnit.MINUTES.toNanos(10);
    private static final Set<String> ROLES=Set.of("declaration","call","test","handler");
    private final LinkedHashMap<String,Grant> entries=new LinkedHashMap<>();
    private final SecureRandom random=new SecureRandom();
    private final AgentLookup lookup;
    private final DeclarationAnchorProvider provider;
    private final List<io.effective.retrieval.core.api.plugin.StatementProvider> statements;
    private final boolean canOpen,canCite;
    private final LongSupplier clock;

    record Anchor(String path,int line,String role,String id,int start,Map<String,Object> details) {
        Anchor(String path,int line,String role,String id,int start) {
            this(path,line,role,id,start,Map.of());
        }
        boolean preview() { return role.equals("preview"); }
    }
    private record Grant(Anchor anchor,String pin,long birth,boolean callers,BehaviorIndex behavior) {}
    private record Selection(Anchor anchor,String pin,Map<String,Object> answer) {}
    public AgentReferences(AgentLookup lookup,DeclarationAnchorProvider provider,boolean canOpen,boolean canCite,LongSupplier clock) {
        this(lookup,provider,canOpen,canCite,clock,List.of());
    }
    public AgentReferences(AgentLookup lookup,DeclarationAnchorProvider provider,boolean canOpen,boolean canCite,
                           LongSupplier clock,List<io.effective.retrieval.core.api.plugin.StatementProvider> statements) {
        this.statements=List.copyOf(statements);
        this.lookup=lookup;
        this.provider=provider;
        this.canOpen=canOpen;
        this.canCite=canCite;
        this.clock=clock;
    }
    private VerifiedEvidence evidence;
    private VerifiedEvidence.Work work;
    synchronized VerifiedEvidence.Work evidenceWork() { return work; }
    public synchronized void clear() { entries.clear(); evidence=null; work=null; }
    synchronized int size() { return entries.size(); }

    private static Map<String,Object> error(String code) {
        String next=switch(code) {
            case "response_limit" -> "Reduce context or inspect the file locally.";
            case "invalid_request" -> "Check the request fields, reference format and bounds.";
            case "references_unavailable" -> "Check selected tools. For trusted working files request verification=file or enable strict native access.";
            case "selection_unavailable" -> "Select one exact file or method signature.";
            case "tree_incomplete" -> "Check ownership and file safety. Refresh the publication for verified reads.";
            default -> "Repeat the selection in this session and use the displayed role.";
        };
        return AgentLookup.error(code,next);
    }
    private static int integer(Object n,int min,int max) {
        return n instanceof Integer i && i>=min && i<=max ? i : -1;
    }
    private String next() {
        byte[] bytes=new byte[16];
        String token;
        do {
            random.nextBytes(bytes);
            token=HexFormat.of().formatHex(bytes);
        } while (entries.containsKey(token));
        return token;
    }
    private void register(String ref,Anchor anchor,String pin,boolean callers) {
        register(ref,anchor,pin,callers,null);
    }
    private void register(String ref,Anchor anchor,String pin,boolean callers,BehaviorIndex behavior) {
        if (entries.size()>=256) entries.pollFirstEntry();
        entries.put(ref,new Grant(anchor,pin,clock.getAsLong(),callers,behavior));
    }

    private boolean strict() {
        var project=lookup.project();
        return project.valid() && AgentCapabilities.probe(project.root()).strict();
    }

    public synchronized Map<String,Object> lookup(Map<String,Object> args) {
        boolean inline=args.containsKey("inline");
        if (!args.containsKey("references") && !inline) return lookup.lookup(args);
        int max=integer(args.getOrDefault("maxBytes",4096),1024,4096);
        boolean file="file".equals(args.get("mode"));
        boolean local="file".equals(args.get("verification"));
        if (!local && !"strict".equals(args.getOrDefault("verification","strict"))) return error("invalid_request");
        if (!Set.of("mode","references","query","maxBytes","verification","inline").containsAll(args.keySet()) ||
                !InlineEvidence.flags(args) || max<0 || !(args.get("query") instanceof String q)
                || !file && !"symbol".equals(args.get("mode"))) return error("invalid_request");

        Map<String,Object> request=file ? Map.of("mode","file","fileMatch","exact","query",q,"maxBytes",32768)
                : Map.of("mode","symbol","query",q,"maxBytes",32768);
        try { AgentLookup.parse(request); }
        catch(IllegalArgumentException invalid) { return error("invalid_request"); }
        try {
            if (inline && !allowsInline(file)) return error("references_unavailable");
            if ((!canOpen && (file || !canCite)) || !(local ? AgentCapabilities.readable(lookup.project().root()) : strict()))
                return error("references_unavailable");
            String ref=args.containsKey("references") ? next() : null;
            Selection selected;
            if (file) {
                var answer=lookup.lookup(request);
                var row=only(answer,"matches");
                if (row==null || !(row.get("path") instanceof String path) || !lookup.project().source(path)
                        || q.contains("/") && !q.equals(path))
                    return error("selection_unavailable");
                ReferenceTree.Read<Selection> action=tree->
                        attach(answer,row,new Anchor(path,1,"preview",null,1),tree,ref,inline);
                selected=local ? FileVerification.checked(lookup.project(),path,null,action)
                        : ReferenceTree.checked(lookup.project(),path,action);
            } else if (local) {
                var answer=lookup.lookup(request);
                if ("increase_max_bytes".equals(answer.get("error"))) return error("response_limit");
                var row=only(answer,"unique");
                if (row==null || !(row.get("path") instanceof String path) || !(row.get("artifactId") instanceof String id))
                    return error("selection_unavailable");
                selected=FileVerification.checked(lookup.project(),path,id,tree->declaration(answer,tree,ref,inline));
            } else {
                selected=ReferenceTree.checked(lookup.project(),null,tree->declaration(lookup.lookup(request),tree,ref,inline));
            }
            if (selected==null) return error("selection_unavailable");
            if (selected.anchor==null) return selected.answer;
            if (AgentLookup.size(selected.answer)>max) return error("response_limit");
            if (ref!=null) register(ref,selected.anchor,selected.pin,false);
            return selected.answer;
        } catch (Exception failure) {
            // A failed proof observation concerns the publication. Independent previews
            // still revalidate their own file and directory pins on every use.
            if (!file && !local) entries.values().removeIf(g -> !g.anchor.preview() && !FileVerification.scoped(g.pin));
            return error("tree_incomplete");
        }
    }

    private Selection declaration(Map<String,Object> answer,ReferenceTree tree,String ref,boolean inline) {
        if ("increase_max_bytes".equals(answer.get("error")))
            return new Selection(null,null,error("response_limit"));
        var row=only(answer,"unique");
        if (row==null || !tree.generation().equals(answer.get("generation")) ||
                !(row.get("path") instanceof String path) || !(row.get("line") instanceof Integer start) ||
                !(row.get("artifactId") instanceof String id) || tree.loader()==null && !tree.sources().containsKey(path) ||
                row.get("precision")!=RangePrecision.DECLARATION_LINE &&
                row.get("precision")!=RangePrecision.ARTIFACT_RANGE ||
                !id.equals(row.get("kind")+":"+row.get("qualifiedName"))) return null;
        String text=tree.required(path);
        int line=provider.declarationLine(id,text,start);
        if (line<start || start<1 || line>text.lines().count()) return null;
        return attach(answer,row,new Anchor(path,line,"declaration",id,start),tree,ref,inline);
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> only(Map<String,Object> page,String status) {
        if (!status.equals(page.get("status")) || !Boolean.FALSE.equals(page.get("truncated")) ||
                !(page.get("rows") instanceof List<?> rows) || rows.size()!=1) return null;
        return (Map<String,Object>)rows.getFirst();
    }
    boolean allowsInline(boolean preview) { return canOpen && (preview || canCite); }

    private Selection attach(Map<String,Object> answer,Map<String,Object> row,Anchor anchor,ReferenceTree tree,
                             String ref,boolean inline) {
        var item=new LinkedHashMap<>(row);
        if (inline && !new InlineEvidence(this,tree,false).add(item,anchor))
            return new Selection(null,null,error("response_limit"));
        item.put("sourceRole",anchor.role);
        if (ref!=null) item.put("sourceRef",ref);
        item.put("sourceLine",anchor.line);
        var page=new LinkedHashMap<>(answer);
        if (FileVerification.scoped(tree.pin())) page.put("verification","file");
        page.put("rows",List.of(item));
        return new Selection(anchor,tree.pin(),page);
    }

    interface Producer {
        Map<String,Object> render(ReferenceTree tree,Pending pending) throws Exception;
    }
    final class Pending {
        private boolean suppress;
        private String file;
        String file() { return file; }
        Map<String,Object> site(Map<String,Object> args,ReferenceTree tree,Map<String,Object> row,Anchor anchor) {
            if (args.containsKey("inline")) {
                var evidence=new InlineEvidence(AgentReferences.this,tree,"sites".equals(args.get("verification")));
                if (!evidence.add(row,anchor)) return error("response_limit");
                if (!args.containsKey("references")) return row;
            }
            attach(row,anchor);
            return row;
        }
        private final LinkedHashMap<String,Anchor> issued=new LinkedHashMap<>();
        void attach(Map<String,Object> row,Anchor anchor) {
            if (suppress || !canOpen && !canCite) return;
            String token=next();
            issued.put(token,anchor);
            row.put("sourceRole",anchor.role);
            row.put("sourceRef",token);
        }
        int mark() { return issued.size(); }
        void rollback(int mark) { while (issued.size()>mark) issued.pollLastEntry(); }
        void discard(Map<String,Object> row) { issued.remove(row.get("sourceRef")); }
    }
    synchronized Map<String,Object> graph(Map<String,Object> args,int budget,Producer producer) {
        return renderGraph(args,budget,producer,null);
    }

    interface RoleProducer {
        Map<String,Object> render(ReferenceTree tree,Pending pending,VerifiedEvidence memo) throws Exception;
    }
    synchronized Map<String,Object> graph(Map<String,Object> args,int budget,Object owner,RoleProducer producer) {
        var memo=evidence!=null && evidence.owner==owner ? evidence : new VerifiedEvidence(owner);
        evidence=null;
        work=memo.work=new VerifiedEvidence.Work();
        var answer=renderGraph(args,budget,(tree,pending)->producer.render(tree,pending,memo),memo);
        if (work==memo.work && memo.eligible && ("checked_sites".equals(answer.get("status"))
                || "no_sites".equals(answer.get("status")))) evidence=memo;
        return answer;
    }

    private Map<String,Object> renderGraph(Map<String,Object> args,int budget,Producer producer,VerifiedEvidence memo) {
        String selector=(String)args.get("fileRef");
        Producer decorated=(tree,pending)->GraphEvidence.describe(args,producer.render(tree,pending));
        if ("strict".equals(args.getOrDefault("verification","strict"))) return verified(budget,selector,decorated);
        if (selector!=null && !preview(selector)) return error("stale_reference");
        var pending=new Pending();
        pending.suppress=true;
        if (selector!=null) pending.file=entries.get(selector).anchor.path;
        try {
            var answer=GraphEvidence.checked(lookup.project(),(String)args.get("verification"),memo,
                    tree->decorated.render(tree,pending));
            if (selector!=null && !preview(selector)) return error("stale_reference");
            return AgentLookup.size(answer)<=budget ? answer : AgentLookup.overflow();
        } catch(Exception invalid) {
            if (selector!=null && !preview(selector)) return error("stale_reference");
            return AgentLookup.error("evidence_unavailable","Check indexed sources and generation. Refresh after edits.");
        }
    }
    private boolean preview(String token) {
        var grant=entries.get(token);
        if (grant==null || !grant.anchor.preview() || !FileVerification.scoped(grant.pin)) return false;
        try {
            if (clock.getAsLong()-grant.birth<LIFE && FileVerification.checked(lookup.project(),grant.anchor.path,null,
                    tree->tree.pin().equals(grant.pin)) && clock.getAsLong()-grant.birth<LIFE) return true;
        } catch (Exception invalid) {
            entries.remove(token);
            return false;
        }
        entries.remove(token);
        return false;
    }

    synchronized Map<String,Object> verified(int budget,Producer producer) {
        return verified(budget,null,producer);
    }
    private boolean current(String ref) {
        var grant=entries.get(ref);
        if (grant==null || FileVerification.scoped(grant.pin) || !grant.anchor.preview()) return false;
        try {
            if (clock.getAsLong()-grant.birth<LIFE && ReferenceTree.checked(lookup.project(),grant.anchor.path,
                    tree->tree.pin().equals(grant.pin)) && clock.getAsLong()-grant.birth<LIFE) return true;
        } catch(Exception invalid) {
            entries.remove(ref);
            return false;
        }
        entries.remove(ref);
        return false;
    }
    synchronized Map<String,Object> verified(int budget,String fileRef,Producer producer) {
        return observed(budget,fileRef,producer).answer();
    }

    record Observation(Map<String,Object> answer,VerificationPhase refusal) {}

    synchronized Observation observed(int budget,String fileRef,Producer producer) {
        if (fileRef!=null && !current(fileRef)) return new Observation(error("stale_reference"),VerificationPhase.SELECTOR);
        var pending=new Pending();
        if (fileRef!=null) pending.file=entries.get(fileRef).anchor.path;
        var phase=new VerificationPhase.Attempt();
        try {
            var result=ReferenceTree.watched(lookup.project(),null,true,phase,(tree,guard)->
                    new Selection(null,tree.pin(),producer.render(tree,pending)));
            if (fileRef!=null && !current(fileRef)) return new Observation(error("stale_reference"),VerificationPhase.SELECTOR);
            phase.current=VerificationPhase.BUDGET;
            if (AgentLookup.size(result.answer)>budget)
                return new Observation(AgentLookup.overflow(),VerificationPhase.BUDGET);
            phase.current=VerificationPhase.COMPLETION;
            if (!result.answer.containsKey("error")) {
                // Keep the active selector ahead of FIFO eviction without extending its lifetime.
                if (fileRef!=null) entries.putLast(fileRef,entries.get(fileRef));
                pending.issued.forEach((ref,a)->register(ref,a,result.pin,true));
            }
            return new Observation(result.answer,null);
        } catch(Exception invalid) {
            entries.values().removeIf(g->!g.anchor.preview() && !FileVerification.scoped(g.pin));
            return new Observation(AgentLookup.error("evidence_unavailable","Narrow the request. Check the Linux source tree, native access and index freshness."),phase.failure());
        }
    }

    synchronized Map<String,Object> semantic(BehaviorIndex index,
            java.util.function.BiFunction<BehaviorIndex.Page,Pending,Map<String,Object>> render) {
        if(!canOpen) return error("references_unavailable");
        var pending=new Pending();
        var answer=index.read(page->new Selection(null,page.binding(),render.apply(page,pending)));
        pending.issued.forEach((token,anchor)->register(token,anchor,answer.pin,true,index));
        return answer.answer;
    }

    public synchronized Map<String,Object> open(Map<String,Object> args) { return use(args,false); }
    public synchronized Map<String,Object> cite(Map<String,Object> args) { return use(args,true); }

    private Map<String,Object> use(Map<String,Object> args,boolean cite) {
        if (!(args.get("ref") instanceof String token) || !token.matches("[0-9a-f]{32}")) return error("invalid_request");
        int line=integer(args.getOrDefault("line",1),1,Integer.MAX_VALUE);
        int before=integer(args.getOrDefault("before",3),0,12),after=integer(args.getOrDefault("after",3),0,12);
        if(args.containsKey("statementQuery") && (args.containsKey("line") || !StatementWindow.valid(args.get("statementQuery"))))
            return error("invalid_request");
        String question=(String)args.get("statementQuery");
        if (cite ? !args.keySet().equals(Set.of("ref","role")) || !(args.get("role") instanceof String s) || !ROLES.contains(s)
                : !Set.of("ref","line","before","after","statementQuery").containsAll(args.keySet()) || line<1 || before<0 || after<0)
            return error("invalid_request");
        if (!(cite?canCite:canOpen)) return error("references_unavailable");
        var grant=entries.get(token);
        if (grant==null && !strict()) return error("references_unavailable");
        if (grant==null || cite && !grant.anchor.role.equals(args.get("role"))) return error("stale_reference");
        var a=grant.anchor;
        if(question!=null && clock.getAsLong()-grant.birth>=LIFE) {
            entries.remove(token);
            return error("stale_reference");
        }
        if(question!=null && !Set.of("lead","declaration").contains(a.role)) return error("invalid_request");
        if (!a.preview() && args.containsKey("line")) return error("invalid_request");
        if (clock.getAsLong()-grant.birth<LIFE) {
            try {
                if(grant.behavior!=null) {
                    var result=grant.behavior.read(page->{
                        if(!grant.pin.equals(page.binding())) throw new IOException("stale");
                        return render(page.tree(),a,false,a.line,before,after,question);
                    });
                    if(clock.getAsLong()-grant.birth>=LIFE) throw new IOException("expired");
                    return result;
                }
                ReferenceTree.Read<Map<String,Object>> action=tree->{
                    if (!tree.pin().equals(grant.pin)) throw new IOException("source changed");
                    return render(tree,a,cite,a.preview()?line:a.line,before,after,question);
                };
                var answer=FileVerification.scoped(grant.pin)
                        ? FileVerification.checked(lookup.project(),a.path,a.id,tree->{
                            if (!a.preview() && provider.declarationLine(a.id,tree.required(a.path),a.start)!=a.line)
                                throw new IOException("anchor changed");
                            return action.apply(tree);
                        })
                        : ReferenceTree.checked(lookup.project(),a.preview()?a.path:null,grant.callers,action);
                if (clock.getAsLong()-grant.birth<LIFE) return answer;
            } catch(Exception changed) {
                entries.values().removeIf(item->grant.pin.equals(item.pin));
            }
        }
        entries.remove(token);
        return error("stale_reference");
    }

    Map<String,Object> renderDefault(ReferenceTree tree,Anchor a,boolean cite) {
        return render(tree,a,cite,a.line,3,3,null);
    }

    private Map<String,Object> render(ReferenceTree tree,Anchor a,boolean cite,int line,int before,int after,String question) {
        String[] lines=tree.required(a.path).split("\n",-1);
        if (line>lines.length) return error("invalid_request");
        var out=new LinkedHashMap<String,Object>();
        out.put("status",cite?"citation":"source");
        if (FileVerification.scoped(tree.pin())) out.put("verification","file");
        if (tree.excluded()>0) out.put("excludedSourceTexts",tree.excluded());
        out.put("path",a.path);
        out.put("line",line);
        out.put(cite?"role":"sourceRole",a.role);
        out.put("coverage","open");
        out.put("execution","unknown");
        out.put("dispatch","unknown");
        out.put("static",true);
        out.put("untrusted",true);
        if (!a.preview()) {
            out.put("id",a.id);
            out.putAll(a.details);
            out.put("generation",tree.generation());
            if ("declaration".equals(a.role)) out.put("declarationStart",a.start);
        }
        if (cite) out.put("snippet",lines[line-1]);
        else {
            var slice=SourceSlicer.sliceRange(lines,Math.max(1,line-before),Math.min(lines.length,line+after),0,4096);
            if (slice.truncated()) return error("response_limit");
            out.put("start",slice.lineStart());
            out.put("end",slice.lineEnd());
            out.put("lines",Arrays.asList(slice.content().split("\n",-1)));
        }
        if(AgentLookup.size(out)>4096) return error("response_limit");
        if(question==null) return out;
        var providers=tree.unsupportedWindows().contains(a.path)?List.<io.effective.retrieval.core.api.plugin.StatementProvider>of():statements;
        return StatementWindow.add(out,providers,a.id,tree.required(a.path),a.start,question);
    }
}
