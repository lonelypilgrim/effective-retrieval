package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 169 test helper — projects a trace result into an ORDERED nested map of its observable surface
 * (subject, ordered candidate/section ids + bands, ordered hop ids + linkType + confidence, paging flags,
 * diagnostic codes). The map preserves list/segment order, so serializing it captures the exact ordering
 * an MCP/CLI payload would emit — letting the determinism test assert byte-identity of the ORDER without
 * pulling in the retrieval-mcp module.
 */
final class TraceProjection {

    private TraceProjection() {
    }

    static Map<String, Object> entrypoint(EntrypointTraceResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subject", result.envelope().subject());
        List<Object> candidates = new ArrayList<>();
        for (EntrypointCandidate candidate : result.candidates()) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("id", candidate.artifactId());
            c.put("rank", candidate.specificityRank());
            c.put("reason", candidate.specificityReason());
            c.put("handler", hop(candidate.handler()));
            candidates.add(c);
        }
        payload.put("candidates", candidates);
        payload.put("downstreamCalls", hops(result.downstreamCalls()));
        payload.put("tables", hops(result.tables()));
        payload.put("tests", hops(result.tests()));
        payload.putAll(envelope(result.envelope()));
        return payload;
    }

    static Map<String, Object> table(TableTraceResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subject", result.envelope().subject());
        List<Object> readers = new ArrayList<>();
        for (StatementReaderWriter row : result.statementReadersWriters()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("statement", hop(row.statement()));
            r.put("access", row.access().name());
            r.put("mapperType", hop(row.mapperType()));
            readers.add(r);
        }
        payload.put("statementReadersWriters", readers);
        List<Object> mappers = new ArrayList<>();
        for (EntityRepositoryMapper row : result.entityRepositoryMappers()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("entity", hop(row.entity()));
            m.put("repository", hop(row.repository()));
            mappers.add(m);
        }
        payload.put("entityRepositoryMappers", mappers);
        payload.put("tests", hops(result.tests()));
        payload.putAll(envelope(result.envelope()));
        return payload;
    }

    private static Map<String, Object> envelope(TraceResponseEnvelope envelope) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("truncated", envelope.truncated());
        e.put("cursor", envelope.continuation() == null ? null : envelope.continuation().cursor());
        e.put("freshnessState", envelope.freshnessState().name());
        List<Object> codes = new ArrayList<>();
        envelope.diagnostics().forEach(d -> codes.add(d.code()));
        e.put("diagnostics", codes);
        return e;
    }

    private static List<Object> hops(List<TraceHop> hops) {
        List<Object> out = new ArrayList<>();
        for (TraceHop hop : hops) {
            out.add(hop(hop));
        }
        return out;
    }

    private static Object hop(TraceHop hop) {
        if (hop == null) {
            return null;
        }
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("id", hop.artifactId());
        h.put("linkType", hop.linkType());
        h.put("confidence", hop.confidence().name());
        h.put("path", hop.sourcePath());
        h.put("line", hop.sourceLine());
        return h;
    }
}
