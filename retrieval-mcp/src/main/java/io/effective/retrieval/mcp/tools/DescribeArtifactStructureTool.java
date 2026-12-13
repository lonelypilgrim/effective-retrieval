package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.structure.ArtifactIdentity;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.StructureFollowup;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.model.structure.StructureTruncation;
import io.effective.retrieval.core.api.model.SourceLocationDeriver;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
import io.effective.retrieval.core.api.output.DiagnosticCompactor;
import io.effective.retrieval.core.api.output.EvidenceSummary;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * MCP tool {@code describe_artifact_structure} (Feature 058): composes a bounded,
 * evidence-backed structure packet for one artifact on demand. Delegates to the
 * shared {@code ArtifactStructureService} via {@link McpRetrievalFacade}.
 */
public class DescribeArtifactStructureTool {

    private final McpRetrievalFacade facade;

    public DescribeArtifactStructureTool() {
        this.facade = null;
    }

    public DescribeArtifactStructureTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "describe_artifact_structure";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("describe_artifact_structure",
                "Compose a bounded, evidence-backed structure packet for one artifact by id, with an additive "
                        + "relationshipSummary and a detailLevel that collapses the uncertainty block at "
                        + "standard.",
                "mcp/tools/describe_artifact_structure.schema.json",
                "mcp/tools/describe_artifact_structure.schema.json",
                65536, "FAST", List.of(), List.of("artifact-structure", "mcp-bounded-response"),
                "SUPPORTED", "");
    }

    public ArtifactStructure handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("DescribeArtifactStructureTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        // Feature 230 (C2/FR-020): validate the detailLevel input arg up front (unknown non-blank → reject with
        // the shared DetailLevel.parse message). detailLevel governs ONLY presentation (toPayload), NEVER the
        // read model / StructureRequest, so it is parsed but not threaded into the request.
        io.effective.retrieval.core.api.model.DetailLevel.parse(string(values, "detailLevel"));
        StructureRequest request = new StructureRequest(
                string(values, "artifactId"),
                intValue(values, "maxSections"),
                intValue(values, "maxItemsPerSection"),
                intValue(values, "maxOutgoingLinks"),
                intValue(values, "maxIncomingLinks"),
                intValue(values, "maxResponseSize"),
                boolValue(values, "includeRelationships", true));
        return facade.describeArtifactStructure(request);
    }

    /**
     * Feature 230 — convenience for callers that hold the raw input map: parse the {@code detailLevel} arg via
     * the shared {@link io.effective.retrieval.core.api.model.DetailLevel#parse(String)} (default standard;
     * {@code summary}→standard; unknown → IllegalArgumentException).
     */
    public static io.effective.retrieval.core.api.model.DetailLevel detailLevelOf(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        return io.effective.retrieval.core.api.model.DetailLevel.parse(string(values, "detailLevel"));
    }

    /**
     * Feature 130 US2 (T028/T025): the compact JSON payload for {@code describe_artifact_structure}.
     * The wide {@link StructureSectionItem} record carries 8 fields covering every item kind, so a
     * {@code fact} item leaves {@code line}/{@code artifactId}/{@code targetId}/{@code confidence}/
     * {@code details} null/empty. Emitting the structure as a Map lets the serializer (Rule 1) drop
     * every such null/empty key — exactly the per-item waste that the record-based path leaked. The
     * subject {@code artifact} identity is the uniform compact {@link ArtifactRefFactory} reference.
     */
    public static Map<String, Object> toPayload(ArtifactStructure structure) {
        return toPayload(structure, io.effective.retrieval.core.api.model.DetailLevel.STANDARD);
    }

    /**
     * Feature 230 (C2/FR-020) — the detailLevel-governed payload. At {@code STANDARD} (the default; {@code
     * SUMMARY} also maps here) the heuristic-uncertainty block is COLLAPSED to {@code {count, byReason}} (NO
     * enumerated lists); at {@code FULL} the existing enumerated shape is retained. When clean, NO collapsed
     * block is injected (canonical-parity, FR-014). All other fields are unchanged + additive
     * {@code relationshipSummary} is serialized when present.
     */
    public static Map<String, Object> toPayload(ArtifactStructure structure,
            io.effective.retrieval.core.api.model.DetailLevel detailLevel) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generation", structure.generation());
        payload.put("artifact", identityPayload(structure.artifact()));

        List<Map<String, Object>> sections = new ArrayList<>();
        for (StructureSection section : structure.sections()) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("name", section.name());
            s.put("title", section.title());
            List<Map<String, Object>> items = new ArrayList<>();
            for (StructureSectionItem item : section.items()) {
                Map<String, Object> i = new LinkedHashMap<>();
                i.put("label", item.label());
                i.put("kind", item.kind());
                i.put("value", item.value());
                i.put("line", item.line());
                i.put("artifactId", item.artifactId());
                i.put("targetId", item.targetId());
                i.put("confidence", item.confidence() == null ? null : item.confidence().name());
                i.put("details", item.details());
                items.add(i);
            }
            s.put("items", items);
            s.put("truncation", truncationPayload(section.truncation()));
            sections.add(s);
        }
        payload.put("sections", sections);

        List<Map<String, Object>> relationships = new ArrayList<>();
        for (StructureRelationship rel : structure.relationships()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("direction", rel.direction() == null ? null : rel.direction().name());
            r.put("type", rel.type());
            r.put("neighborId", rel.neighborId());
            r.put("neighborKind", rel.neighborKind());
            r.put("neighborName", rel.neighborName());
            r.put("confidence", rel.confidence() == null ? null : rel.confidence().name());
            r.put("reason", rel.reason());
            // T010: the link's single Evidence projected to a compact summary (record nulls stripped).
            Map<String, Object> relEvidence = rel.evidence() == null
                    ? null : EvidenceSummary.of(List.of(rel.evidence()));
            if (relEvidence != null) {
                r.put("evidence", relEvidence);
            }
            relationships.add(r);
        }
        payload.put("relationships", relationships);

        // T010: compact the envelope evidence list + diagnostic records so Rule 1 strips their nulls.
        Map<String, Object> envelopeEvidence = EvidenceSummary.of(structure.evidence());
        if (envelopeEvidence != null) {
            payload.put("evidence", envelopeEvidence);
        }
        payload.put("diagnostics", DiagnosticCompactor.compact(structure.diagnostics()));

        List<Map<String, Object>> truncation = new ArrayList<>();
        for (StructureTruncation t : structure.truncation()) {
            truncation.add(truncationPayload(t));
        }
        payload.put("truncation", truncation);

        List<Map<String, Object>> followups = new ArrayList<>();
        for (StructureFollowup f : structure.followupHandles()) {
            followups.add(followupPayload(f));
        }
        payload.put("followupHandles", followups);

        payload.put("responseConfidence",
                structure.responseConfidence() == null ? null : structure.responseConfidence().name());

        // Feature 166 (FR-014/FR-017, I1/I-2): the net-new negativeConstraints block — present on a resolved
        // subject, ABSENT when artifact == null / not_found (the view is null there). Routes through the SHARED
        // NegativeConstraintsPayload view mapper so describe and assemble_fix_context emit a byte-identical shape
        // (SC-003); null detail is OMITTED identically on both surfaces.
        Map<String, Object> negative = NegativeConstraintsPayload.toPayload(structure.negativeConstraints());
        if (negative != null) {
            payload.put("negativeConstraints", negative);
        }
        // Feature 167/230 (FR-012/FR-013/FR-014): the uncertainty block, detailLevel-governed.
        //   - FULL  → the existing enumerated full-surface shape (UncertaintyPayload.toPayload).
        //   - STANDARD (default; SUMMARY maps here) → the COLLAPSED {count, byReason} shape when uncertainty is
        //     present; when CLEAN, the existing clean shape is emitted (NO collapsed block injected, FR-014).
        // ABSENT (key omitted) when the subject did not resolve (view null).
        if (structure.uncertainty() != null) {
            boolean full = detailLevel == io.effective.retrieval.core.api.model.DetailLevel.FULL;
            Map<String, Object> uncertainty;
            if (full) {
                uncertainty = UncertaintyPayload.toPayload(structure.uncertainty());
            } else {
                Map<String, Object> collapsed =
                        UncertaintyPayload.toStructureStandardPayload(structure.uncertainty());
                // collapsed is null when CLEAN → fall back to the existing clean shape (canonical-parity).
                uncertainty = collapsed != null ? collapsed
                        : UncertaintyPayload.toPayload(structure.uncertainty());
            }
            if (uncertainty != null) {
                payload.put("uncertainty", uncertainty);
            }
        }
        // Feature 230 (FR-008): the additive relationshipSummary — present ONLY when non-empty (the service
        // leaves it null on empty, so the key is OMITTED — additive parity).
        if (structure.relationshipSummary() != null) {
            payload.put("relationshipSummary", relationshipSummaryPayload(structure.relationshipSummary()));
        }
        return payload;
    }

    /** Feature 230 — map the additive relationshipSummary to its JSON payload. */
    private static Map<String, Object> relationshipSummaryPayload(
            io.effective.retrieval.core.api.model.structure.RelationshipSummary summary) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", summary.total());
        List<Map<String, Object>> byKind = new ArrayList<>();
        for (var kc : summary.byKind()) {
            Map<String, Object> k = new LinkedHashMap<>();
            k.put("kind", kc.kind());
            k.put("count", kc.count());
            byKind.add(k);
        }
        out.put("byKind", byKind);
        return out;
    }

    private static Map<String, Object> identityPayload(ArtifactIdentity identity) {
        if (identity == null) {
            return null;
        }
        Map<String, Object> ref = ArtifactRefFactory.compactRef(
                identity.id(), identity.name(), identity.qualifiedName(), identity.kind(),
                identity.module(), null,
                SourceLocationDeriver.deriveFromSourceLocation(identity.sourceLocation()), null);
        ref.put("summary", identity.summary());
        ref.put("producer", identity.producer());
        return ref;
    }

    private static Map<String, Object> truncationPayload(StructureTruncation t) {
        if (t == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scope", t.scope());
        out.put("limit", t.limit());
        out.put("returned", t.returned());
        out.put("omitted", t.omitted());
        out.put("followupHandle", followupPayload(t.followupHandle()));
        return out;
    }

    private static Map<String, Object> followupPayload(StructureFollowup f) {
        if (f == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", f.kind());
        out.put("params", f.params());
        return out;
    }

    private static String string(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value == null ? null : String.valueOf(value).trim();
    }

    private static int intValue(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String string && !string.isBlank()) {
            try {
                return Integer.parseInt(string.trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private static boolean boolValue(Map<String, Object> values, String key, boolean fallback) {
        Object value = values.get(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String string && !string.isBlank()) {
            return Boolean.parseBoolean(string.trim());
        }
        return fallback;
    }
}
