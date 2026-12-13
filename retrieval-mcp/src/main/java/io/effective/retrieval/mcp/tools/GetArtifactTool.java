package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.contract.RetrievalError;
import io.effective.retrieval.core.api.contract.TruncationInfo;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.SourceLocationDeriver;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
import io.effective.retrieval.core.api.output.DiagnosticCompactor;
import io.effective.retrieval.core.api.output.EvidenceSummary;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class GetArtifactTool {
    private final McpRetrievalFacade facade;

    public GetArtifactTool() {
        this.facade = null;
    }

    public GetArtifactTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "get_artifact";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("get_artifact",
                // Feature 177 (FR-001/data-model §2): one discriminating sentence (artifact/record/id keywords).
                "Fetch one raw artifact record by its stable artifact id.",
                "mcp/tools/get_artifact.schema.json", "mcp/tools/get_artifact.schema.json",
                65536, "FAST", List.of(), List.of("artifact-search", "mcp-bounded-response"),
                "SUPPORTED", "");
    }

    public RetrievalEnvelope<Artifact> handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("GetArtifactTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        return facade.getArtifact(string(values, "artifactId"));
    }

    /**
     * Feature 130 US2 (T028): the compact JSON payload for {@code get_artifact}. The single result is
     * the uniform compact {@link ArtifactRefFactory} reference (identity + structured location derived
     * from the artifact's PRIMARY EVIDENCE — the most precise path, since the full {@link Artifact} is
     * available) plus the artifact-detail fields. The envelope wrapper (generation, diagnostics,
     * truncation, error) is mapped so Rule 1 omits its null/empty members.
     */
    public static Map<String, Object> toPayload(RetrievalEnvelope<Artifact> envelope) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generation", generationPayload(envelope.generation()));
        // T010: compact embedded Diagnostic records to Maps so Rule 1 strips their null/empty fields.
        payload.put("diagnostics", DiagnosticCompactor.compact(envelope.diagnostics()));
        payload.put("truncated", envelope.truncated());
        payload.put("truncation", truncationPayload(envelope.truncation()));

        ResponseConfidence rc = envelope.responseConfidence();
        if (rc != null) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("highest", rc.highest() == null ? null : rc.highest().name());
            c.put("lowest", rc.lowest() == null ? null : rc.lowest().name());
            c.put("countsByBand", rc.countsByBand());
            payload.put("responseConfidence", c);
        }

        Artifact a = envelope.result();
        if (a != null) {
            // Full artifact available ⇒ derive the most precise location from primary evidence;
            // fall back to the flat sourceLocation string only when there is no evidence (feature 512:
            // the same rule impact's originLocation uses).
            SourceLocation location = SourceLocationDeriver.served(a);
            Map<String, Object> result = ArtifactRefFactory.compactRef(
                    a.id(), a.name(), a.qualifiedName(), a.kind(), a.module(), null, location, null);
            result.put("summary", a.summary());
            result.put("searchableText", a.searchableText());
            // Feature 347: the model's field map is now INSERTION-ORDERED (a sequenced copy), because
            // the Lucene identity flatten is rebuilt at write time and must reproduce the extract-time
            // token order byte for byte. Feature 188's canonicalizer treats a sequenced map as
            // deliberate order and preserves it, so without this the served field order would change
            // from sorted to producer-insertion order — an agent-visible MCP output change this
            // feature explicitly does not make (RC-003). Sorting here keeps the served contract
            // (op 037) while the model keeps the order the flatten needs.
            result.put("fields", new java.util.TreeMap<>(a.fields()));
            result.put("producer", a.producer());
            result.put("generationId", a.generationId());
            // FR-012: get_artifact is a DETAIL surface — keep the FULL evidence, but as null-stripped
            // Maps (T010) so the raw records' null sub-fields (snippet, absent lines) do not leak.
            List<Map<String, Object>> evidence = EvidenceSummary.fullList(a.evidence());
            if (evidence != null) {
                result.put("evidence", evidence);
            }
            payload.put("result", result);
        }

        RetrievalError error = envelope.error();
        if (error != null) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("code", error.code());
            e.put("message", error.message());
            e.put("hint", error.hint());
            e.put("retryable", error.retryable());
            e.put("details", error.details());
            payload.put("error", e);
        }
        return payload;
    }

    private static Map<String, Object> generationPayload(GenerationInfo g) {
        if (g == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("artifactGenerationId", g.artifactGenerationId());
        out.put("graphGenerationId", g.graphGenerationId());
        out.put("freshness", g.freshness());
        out.put("profileHash", g.profileHash());
        out.put("pluginSetHash", g.pluginSetHash());
        return out;
    }

    private static Map<String, Object> truncationPayload(TruncationInfo t) {
        if (t == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("droppedResults", t.droppedResults());
        out.put("reason", t.reason());
        return out;
    }

    private static String string(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value == null ? null : String.valueOf(value).trim();
    }
}
