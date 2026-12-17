package io.effective.retrieval.core.runtime.service;

import static java.nio.charset.StandardCharsets.UTF_8;
import java.util.*;
import java.nio.file.*;
import java.io.IOException;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.runtime.service.resolve.*;
import io.effective.retrieval.core.runtime.source.*;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Bounded discovery. A returned name or text match is never a verified call. */
public record AgentLookup(AgentProject project, Function<ResolveSymbolRequest,ResolveSymbolOutcome> resolve,
        BiFunction<String,RetrievalControls,AgentNavigationResponse<RankedResult>> search) {
    private static final Set<String> KEYS = Set.of("mode","query","fileMatch","fileCursor","sourceScope",
            "sourceCursor","expandMatch","limit","maxBytes","minScore");

    static Map<String,Object> error(String code,String hint) {
        return Map.of("status","error","error",code,"next",hint);
    }
    static Map<String,Object> overflow() {
        return error("increase_max_bytes","Increase maxBytes to 32768 or narrow the query and read the file directly.");
    }
    static int size(Object value) {
        return ResponseJson.toJsonRaw(value).getBytes(UTF_8).length;
    }
    private static void check(boolean ok) {
        if (!ok) throw new IllegalArgumentException("invalid_request");
    }
    private static String text(Object v) {
        check(v instanceof String s && !s.isBlank() && s.codePointCount(0,s.length())<=1024 && UTF_8.newEncoder().canEncode(s)
                && s.chars().noneMatch(c -> c!='\t' && (Character.isISOControl(c) || c==0x2028 || c==0x2029)));
        return (String)v;
    }
    private static int number(Object v,int min,int max) {
        check(v instanceof Number n && n.doubleValue()>=min && n.doubleValue()<=max && n.doubleValue()==n.intValue());
        return ((Number)v).intValue();
    }
    record Request(String mode,String query,String match,String scope,int limit,int bytes,double floor,String token,boolean expand) {}
    static Request parse(Map<String,Object> args) {
        check(KEYS.containsAll(args.keySet()));
        String q = text(args.get("query")), mode = text(args.getOrDefault("mode","auto"));
        String match = text(args.getOrDefault("fileMatch","auto"));
        check(Set.of("auto","file","symbol","literal","description").contains(mode));
        check(Set.of("auto","indexed","exact","partial","glob").contains(match));
        String scope = args.containsKey("sourceScope") ? text(args.get("sourceScope")) : null;
        check(scope==null || mode.equals("literal"));
        if (mode.equals("auto")) {
            if (args.containsKey("fileMatch")) mode="file";
            else if (q.startsWith("\"") && q.endsWith("\"") && q.length()>1) {
                mode="literal";
                q=text(q.substring(1,q.length()-1));
            } else if (q.chars().noneMatch(Character::isWhitespace) && (q.contains("/") ||
                    q.matches("(?i).*[.](java|kt|kts|scala|gradle|xml|sql|ya?ml|properties|json|toml|md|js|ts|jsp|py|txt)"))) mode="file";
            else if (Arrays.stream(q.split("[.#]",-1)).allMatch(s -> !s.isEmpty() &&
                    Character.isJavaIdentifierStart(s.codePointAt(0)) && s.codePoints().allMatch(Character::isJavaIdentifierPart))) mode="symbol";
            else mode=q.matches(".*[(){};=<>].*") ? "literal" : "description";
        }
        boolean file=mode.equals("file");
        check(file || !args.containsKey("fileMatch"));
        if (file) check(AgentFiles.relative(q.endsWith("/") && Set.of("auto","partial").contains(match)
                ? q.substring(0,q.length()-1) : q));
        double floor=0;
        if (args.containsKey("minScore")) {
            check(mode.equals("description") && args.get("minScore") instanceof Number);
            floor=((Number)args.get("minScore")).doubleValue();
            check(floor>=0 && floor<=1);
        }
        String token=null;
        for (String key : List.of("fileCursor","sourceCursor","expandMatch")) if (args.containsKey(key)) {
            check(token==null && (key.equals("fileCursor") ? file && !match.equals("indexed") : scope!=null));
            token=text(args.get(key));
            check(token.length()<=96);
        }
        return new Request(mode,q,match,scope,number(args.getOrDefault("limit",scope==null?5:20),1,20),
                number(args.getOrDefault("maxBytes",scope==null?4096:1200),1024,32768),floor,token,args.containsKey("expandMatch"));
    }
    public Map<String,Object> usages(Map<String,Object> args) {
        if (!Set.of("name","limit","maxBytes","sourceScope","sourceCursor","expandMatch").containsAll(args.keySet()))
            return error("invalid_request","Use name and optional sourceScope for literal usages.");
        var request=new HashMap<>(args);
        request.put("query",request.remove("name"));
        request.put("mode","literal");
        if (!request.containsKey("sourceScope")) request.put("sourceScope",".");
        Request parsed;
        try { parsed=parse(request); }
        catch(IllegalArgumentException bad) { return error("invalid_request","Check literal name, bounds and cursor."); }
        try {
            if (!project.valid()) return error("project_unavailable","Restart with a valid project root.");
            if (!AgentCapabilities.readable(project.root()))
                return error("platform_unavailable","Check the project filesystem.");
            var page=new AgentFiles(project,parsed).usages();
            if (project.valid()) return page;
        } catch(IOException | RuntimeException unsafe) {
            return error("scope_unavailable","Check relative Java paths and links.");
        }
        return error("project_unavailable","Restart with a valid project root.");
    }

    public Map<String,Object> lookup(Map<String,Object> args) {
        Request r;
        try { r=parse(args); }
        catch (IllegalArgumentException invalid) {
            var reply=error("invalid_request","Use one query. Set mode=literal with sourceScope, file with fileMatch, description with minScore. Check limits.");
            if (args.keySet().equals(Set.of("query","sourceScope")) && args.get("sourceScope") instanceof String scope
                    && (scope.equals(".") || AgentFiles.relative(scope))) {
                var retry=new LinkedHashMap<>(args);
                retry.put("mode","literal");
                try {
                    parse(retry);
                    return suggestion(reply,retry,1024);
                } catch (IllegalArgumentException unsupported) { return reply; }
            }
            return reply;
        }
        var unavailable=error("project_unavailable","Restart with a valid project root.");
        if (!project.valid()) return unavailable;
        if (!AgentCapabilities.readable(project.root()))
            return error("platform_unavailable","Check the project filesystem.");
        boolean current = r.mode.equals("literal") || r.mode.equals("file") && !r.match.equals("indexed");
        Map<String,Object> reply;
        try {
            if (current) {
                var scan=new AgentFiles(project,r);
                reply=r.mode.equals("literal") && r.scope==null ? profile(r,scan) : scan.page();
            } else reply=indexed(r);
        } catch (IOException | RuntimeException failure) {
            reply=current ? error("scope_unavailable","Check paths and links. Use explicit literal sourceScope for a smaller source subtree.")
                    : error("index_unavailable","Check the project and rebuild the index if necessary.");
        }
        if (!project.valid()) return unavailable;
        if ("no_candidates".equals(reply.get("status"))) {
            if (r.mode.equals("file") && Set.of("exact","glob","indexed").contains(r.match))
                return suggestion(reply,Map.of("query",r.query,"mode","file","fileMatch","partial"),r.bytes);
            if (r.mode.equals("symbol") || r.mode.equals("description"))
                return suggestion(reply,Map.of("query",r.query,"mode","literal"),r.bytes);
        }
        if (reply.containsKey("mode")) return reply;
        var copy=new LinkedHashMap<>(reply);
        copy.put("mode",r.mode);
        return copy;
    }
    private static Map<String,Object> suggestion(Map<String,Object> reply,Map<String,Object> retry,int budget) {
        var out=new LinkedHashMap<>(reply);
        out.put("retry",retry);
        return size(out)<=budget ? out : reply;
    }
    private Map<String,Object> profile(Request r,AgentFiles scan) throws IOException {
        scan.preflight();
        var partial = new HashSet<String>();
        var page = new SourceContentSearchService().searchWithin(project.root(),
                new SourceSearchRequest(r.query,r.limit,65536,0,2048,null,null,null),64L<<20,partial);
        var rows = new ArrayList<Map<String,Object>>();
        for (var h:page.hits()) rows.add(Map.of("path",h.path(),"line",h.line(),"column",h.column(),
                "snippet",h.snippet(),"possiblyShortened",partial.contains(h.path()) || h.snippet().length()>2048));
        var diagnostics=new ArrayList<String>();
        if (!partial.isEmpty()) diagnostics.add("profile_input_incomplete");
        page.diagnostics().forEach(d -> diagnostics.add(d.code()));
        return bounded(r,rows,Map.of("scope","profile text","query",r.query.trim()),"matches",
                page.hasMore() || !diagnostics.isEmpty(),diagnostics);
    }
    private Map<String,Object> indexed(Request r) {
        String generation = project.publication();
        var info = new LinkedHashMap<String,Object>();
        info.put("generation",generation);
        info.put("scope","indexed "+r.mode);
        var rows = new ArrayList<Map<String,Object>>();
        boolean truncated;
        String status;
        List<String> diagnostics;
        if (r.mode.equals("symbol")) {
            var out=resolve.apply(new ResolveSymbolRequest(r.query,null,20));
            check(generation.equals(out.generationId()) && out.freshness()==GenerationFreshnessState.CURRENT);
            diagnostics=out.diagnostics().stream().map(Diagnostic::code).toList();
            check(!diagnostics.contains(ResolveDiagnosticCodes.INDEX_UNAVAILABLE));
            truncated=out.truncated() || out.omittedCount()>0 ||
                    diagnostics.stream().anyMatch(code -> !ResolveDiagnosticCodes.NO_MATCH.equals(code));
            status=out.unique()==null ? "ambiguous" : truncated ? "incomplete" : "unique";
            for (var h:out.unique()==null ? out.candidates() : List.of(out.unique()))
                rows.add(row(h.artifactId(),h.kind(),h.name(),h.qualifiedName(),h.rank(),h.confidence(),h.location()));
        } else {
            boolean file = r.mode.equals("file");
            String term = file ? r.query.substring(r.query.lastIndexOf('/')+1) : r.query;
            var out=search.apply(term,RetrievalControls.defaults().withMaxResults(20));
            check(generation.equals(out.generationId()));
            diagnostics=out.diagnostics();
            check(Collections.disjoint(diagnostics,List.of("retrieval.not_indexed","retrieval.stale_generation","extraction.incomplete")));
            truncated=out.truncated() || !diagnostics.isEmpty() || out.continuation()!=null && out.continuation().hasMore() || out.queryBounds()!=null && !out.queryBounds().isEmpty();
            status=file ? "matches" : "leads";
            int filtered=0;
            for (var h:out.data()) {
                if (file) {
                    String path = h.location()==null ? null : h.location().path();
                    if (path!=null && (path.equals(r.query) || path.endsWith("/"+r.query))) {
                        Map<String,Object> item=Map.of("path",path);
                        if (!rows.contains(item)) rows.add(item);
                    }
                } else if (h.score()>=r.floor) {
                    var item=row(h.artifactId(),h.kind(),h.name(),h.qualifiedName(),h.rank(),h.confidence(),h.location());
                    item.put("score",h.score());
                    item.put("phase",h.matchPhase());
                    rows.add(item);
                } else filtered++;
            }
            if (!file) info.put("filtered",filtered);
        }
        check(generation.equals(project.publication()));
        return bounded(r,rows,info,status,truncated,diagnostics);
    }
    private static Map<String,Object> row(String id,String kind,String name,String qualified,int rank,
                                          Confidence confidence,SourceLocation location) {
        var row=new LinkedHashMap<String,Object>();
        row.put("artifactId",id);
        row.put("kind",kind);
        row.put("name",name);
        row.put("qualifiedName",qualified);
        row.put("rank",rank);
        row.put("confidence",confidence);
        if (location!=null) {
            row.put("path",location.path());
            row.put("line",location.startLine());
            row.put("precision",location.rangePrecision());
        }
        row.values().removeIf(Objects::isNull);
        return row;
    }
    private static Map<String,Object> bounded(Request r,List<Map<String,Object>> rows,Map<String,Object> info,
                                              String status,boolean truncated,List<String> diagnostics) {
        var out=new LinkedHashMap<>(info);
        out.put("mode",r.mode);
        out.put("status",rows.isEmpty() ? truncated ? "incomplete" : "no_candidates" : status);
        out.put("diagnostics",diagnostics.stream().limit(5).toList());
        out.put("next","Narrow the query or inspect source. No proof of absence.");
        for(int i=Math.min(rows.size(),r.limit);i>=Math.min(1,rows.size());i--) {
            out.put("rows",rows.subList(0,i));
            out.put("truncated",truncated || i<rows.size());
            if (size(out)<=r.bytes) return out;
        }
        return overflow();
    }
}
