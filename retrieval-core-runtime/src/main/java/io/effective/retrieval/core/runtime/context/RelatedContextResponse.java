package io.effective.retrieval.core.runtime.context;

import java.util.List;

/**
 * Feature 180 (FR-039) — the top-level direct packet. Byte-identical for a given
 * {@code (generationId, normalizedPrompt, seedIds, controls)} (FR-041): every list here is built in a
 * canonical order by the assembler/packer and serialized via the shared compact mapper.
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
public record RelatedContextResponse(
        String prompt,
        String interpretedIntent,
        String intentConfidence,
        List<String> intentEvidence,
        /*
         * Feature 498: the one record component exempt from NON_EMPTY. Feature 433 decided (do-not-re-litigate)
         * that generationId stays REQUIRED and is an explicit null when the generation is unavailable — an
         * honest "unavailable", not an omitted key.
         */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
        String generationId,
        String snapshotId,
        String freshness,
        Summary summary,
        /**
         * Feature 339 — the completeness block, emitted only when the packet is empty and/or a bound
         * fired. Placed before {@code rankedResources} so it precedes the row list (FR-005).
         *
         * <p>This is the ALREADY-RENDERED wire map from {@code CompletenessPayload.of}, not a
         * {@code CompletenessView}. That is deliberate and was forced by a real defect: because
         * {@code ResponseJson}'s compaction passes are {@code Map}/{@code List} walks that never reach a
         * record's components, a typed component here was serialized by Jackson directly and produced a
         * DIFFERENT shape from every other surface — {@code "state":"EMPTY"} (the enum name, not the wire
         * token), plus an empty {@code bounds} array and an explicit {@code "posture":null}. Holding the
         * rendered map instead makes this surface byte-identical to the other five by construction rather
         * than by a second, parallel set of Jackson annotations kept in step by hand.
         *
         * <p>{@code @JsonInclude(NON_NULL)} remains load-bearing for the silence path: without it the
         * absent block would serialize as {@code "completeness": null}, a key that says nothing on the one
         * surface where the key's absence IS the signal.
         *
         * <p>Since feature 498 this component-level {@code NON_NULL} overrides the record's class-level
         * {@code NON_EMPTY} for this key: a null block is omitted, as before, and a non-null block is served
         * whatever it holds, exactly as {@code CompletenessPayload.of} rendered it.
         */
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        java.util.Map<String, Object> completeness,
        List<RankedResource> rankedResources,
        List<RelationshipPath> relationshipPaths,
        List<EvidenceRecord> evidencePacket,
        List<UncertaintyNote> uncertainty,
        List<FollowUpHint> followUpHints,
        OmittedAccount omitted,
        List<DiagnosticNote> diagnostics
) {
    /**
     * Back-compat: no completeness block ⇒ the key is omitted (FR-004 silence). Kept so the pre-339
     * construction sites and their assertions stay exactly as they were rather than being re-arity'd into
     * saying nothing new.
     */
    public RelatedContextResponse(String prompt, String interpretedIntent, String intentConfidence,
            List<String> intentEvidence, String generationId, String snapshotId, String freshness,
            Summary summary, List<RankedResource> rankedResources,
            List<RelationshipPath> relationshipPaths, List<EvidenceRecord> evidencePacket,
            List<UncertaintyNote> uncertainty, List<FollowUpHint> followUpHints, OmittedAccount omitted,
            List<DiagnosticNote> diagnostics) {
        this(prompt, interpretedIntent, intentConfidence, intentEvidence, generationId, snapshotId,
                freshness, summary, null, rankedResources, relationshipPaths, evidencePacket, uncertainty,
                followUpHints, omitted, diagnostics);
    }

    public RelatedContextResponse {
        intentEvidence = List.copyOf(intentEvidence == null ? List.of() : intentEvidence);
        rankedResources = List.copyOf(rankedResources == null ? List.of() : rankedResources);
        relationshipPaths = List.copyOf(relationshipPaths == null ? List.of() : relationshipPaths);
        evidencePacket = List.copyOf(evidencePacket == null ? List.of() : evidencePacket);
        uncertainty = List.copyOf(uncertainty == null ? List.of() : uncertainty);
        followUpHints = List.copyOf(followUpHints == null ? List.of() : followUpHints);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        omitted = omitted == null ? OmittedAccount.none() : omitted;
    }
}
