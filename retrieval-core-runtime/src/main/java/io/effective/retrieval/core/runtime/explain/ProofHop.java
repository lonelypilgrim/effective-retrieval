package io.effective.retrieval.core.runtime.explain;

import java.util.List;

/**
 * Feature 182 — one hop of a {@link ProofPath} (modeled on 180's {@code PathHop} plus the 178
 * annotation). {@code linkType} is the raw edge-type string (never renamed); {@code confidence} is the
 * recovered {@code Link.confidence().name()} verbatim (never upgraded — RC-002).
 * {@code edgeTypeDescription}/{@code edgeConfidenceClass} are the 178 registry annotation when the type
 * is registry-known; {@code registryMiss} is true when the type is neither registered nor
 * {@code manual.}-prefixed. {@code evidenceRefs} are {@code ev-<n>} ids into the trace's
 * {@code evidencePacket} (OMITTED at serialization time in {@code style=summary}).
 */
public record ProofHop(
        String sourceId,
        String linkType,
        String targetId,
        String confidence,
        String edgeTypeDescription,
        String edgeConfidenceClass,
        boolean registryMiss,
        List<String> evidenceRefs,
        // Feature 343 (FR-008): the two calls-facet keys ECHOED off the hop's Link, null for any hop whose
        // edge is not a labelled `calls` edge. explain_related echoes and NEVER filters — a hop that
        // proves relatedness must never be omitted, so a `may` or `method-ref` hop appears here on the
        // default walk exactly as it did before this feature, now with its labels visible.
        //
        // Carrier choice (O-EXPLAIN-ECHO): ProofHop is widened rather than the keys being bolted onto the
        // MCP hop map alone, because there is exactly ONE production construction site
        // (ExplainRelatedFormatter, which holds the hop's crossed Link since 530) and TWO renderers
        // that must both show the keys. Widening here serves MCP and CLI from one place; a map-only
        // carrier would have served one surface and silently left the other blind.
        String invocationForm,
        String targetResolution,
        // Feature 490 (R6): the hop link's site kinds, echoed like the facet keys; null when it has none.
        List<String> linkSites,
        // Feature 529: the hop link's served fields (LinkFieldProjection), echoed like linkSites; null when none.
        java.util.Map<String, Object> linkFields,
        // Feature 530: true when the walk crossed this hop's link against its stored direction (the link points from
        // targetId to sourceId); sourceId/targetId stay in walk order so the hops chain head to tail.
        boolean reversed
) {
    public ProofHop {
        evidenceRefs = List.copyOf(evidenceRefs == null ? List.of() : evidenceRefs);
        linkSites = linkSites == null ? null : List.copyOf(linkSites);
        linkFields = linkFields == null || linkFields.isEmpty() ? null
                : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(linkFields));
    }

    /** Feature 530: back-compat 12-arg constructor (the prior canonical signature); a forward hop. */
    public ProofHop(String sourceId, String linkType, String targetId, String confidence,
            String edgeTypeDescription, String edgeConfidenceClass, boolean registryMiss,
            List<String> evidenceRefs, String invocationForm, String targetResolution, List<String> linkSites,
            java.util.Map<String, Object> linkFields) {
        this(sourceId, linkType, targetId, confidence, edgeTypeDescription, edgeConfidenceClass, registryMiss,
                evidenceRefs, invocationForm, targetResolution, linkSites, linkFields, false);
    }

    /** Feature 529: back-compat 11-arg constructor (the prior canonical signature); no served link fields. */
    public ProofHop(String sourceId, String linkType, String targetId, String confidence,
            String edgeTypeDescription, String edgeConfidenceClass, boolean registryMiss,
            List<String> evidenceRefs, String invocationForm, String targetResolution, List<String> linkSites) {
        this(sourceId, linkType, targetId, confidence, edgeTypeDescription, edgeConfidenceClass, registryMiss,
                evidenceRefs, invocationForm, targetResolution, linkSites, null);
    }

    /** Feature 490: back-compat 10-arg constructor (the prior canonical signature); no link sites. */
    public ProofHop(String sourceId, String linkType, String targetId, String confidence,
            String edgeTypeDescription, String edgeConfidenceClass, boolean registryMiss,
            List<String> evidenceRefs, String invocationForm, String targetResolution) {
        this(sourceId, linkType, targetId, confidence, edgeTypeDescription, edgeConfidenceClass,
                registryMiss, evidenceRefs, invocationForm, targetResolution, null);
    }

    /**
     * Feature 343: back-compat 8-arg constructor (the prior canonical signature ending in
     * {@code evidenceRefs}) — both facet keys default to {@code null} so every existing positional call
     * site compiles and behaves unchanged.
     */
    public ProofHop(String sourceId, String linkType, String targetId, String confidence,
            String edgeTypeDescription, String edgeConfidenceClass, boolean registryMiss,
            List<String> evidenceRefs) {
        this(sourceId, linkType, targetId, confidence, edgeTypeDescription, edgeConfidenceClass,
                registryMiss, evidenceRefs, null, null);
    }
}
