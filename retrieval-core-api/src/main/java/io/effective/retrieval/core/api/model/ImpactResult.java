package io.effective.retrieval.core.api.model;

import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import java.util.List;

public record ImpactResult(
        String originArtifactId,
        List<ImpactHop> impacted,
        GenerationFreshnessState freshnessState,
        ContinuationMetadata continuation,
        List<Diagnostic> diagnostics,
        ResponseConfidence responseConfidence,
        PageInfo pageInfo,
        UncertaintyView uncertainty,
        List<KindCount> impactedKindHistogram,
        SourceLocation originLocation,
        // Feature 531 (FR-007): the origin set of a multi-origin or diff-seeded request; null in single-origin mode.
        ImpactOrigins origins
) {
    public ImpactResult {
        if ((originArtifactId == null || originArtifactId.isBlank()) && origins == null) {
            throw new IllegalArgumentException("originArtifactId is required");
        }
        originArtifactId = originArtifactId == null || originArtifactId.isBlank() ? null : originArtifactId.trim();
        impacted = List.copyOf(impacted == null ? List.of() : impacted);
        freshnessState = freshnessState == null ? GenerationFreshnessState.NOT_INDEXED : freshnessState;
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        responseConfidence = responseConfidence == null
                ? ResponseConfidenceCalculator.fromImpactHops(impacted)
                : responseConfidence;
        // pageInfo (feature 083) is nullable: populated by the impact shaping path; null otherwise.
        // uncertainty (feature 167) is nullable: attached on a resolved origin; absent (null) otherwise (FR-008).
        // impactedKindHistogram (feature 229) is nullable: an ordered kind→count breakdown over the FULL
        // pre-pagination impacted set, attached only on a resolved, non-empty origin; null otherwise (byte-parity).
        impactedKindHistogram = impactedKindHistogram == null ? null : List.copyOf(impactedKindHistogram);
        // originLocation (feature 512) is nullable: the subject's own served location, attached on a resolved
        // origin only; null (key absent) on every unresolved reply.
    }

    /** Feature 531: the pre-531 canonical form; single-origin, so {@code origins} is absent. */
    public ImpactResult(
            String originArtifactId,
            List<ImpactHop> impacted,
            GenerationFreshnessState freshnessState,
            ContinuationMetadata continuation,
            List<Diagnostic> diagnostics,
            ResponseConfidence responseConfidence,
            PageInfo pageInfo,
            UncertaintyView uncertainty,
            List<KindCount> impactedKindHistogram,
            SourceLocation originLocation
    ) {
        this(originArtifactId, impacted, freshnessState, continuation, diagnostics, responseConfidence, pageInfo,
                uncertainty, impactedKindHistogram, originLocation, null);
    }

    /** Feature 512: the pre-512 canonical form; {@code originLocation} is absent. */
    public ImpactResult(
            String originArtifactId,
            List<ImpactHop> impacted,
            GenerationFreshnessState freshnessState,
            ContinuationMetadata continuation,
            List<Diagnostic> diagnostics,
            ResponseConfidence responseConfidence,
            PageInfo pageInfo,
            UncertaintyView uncertainty,
            List<KindCount> impactedKindHistogram
    ) {
        this(originArtifactId, impacted, freshnessState, continuation, diagnostics, responseConfidence, pageInfo,
                uncertainty, impactedKindHistogram, null);
    }

    /** Feature 512: a copy of this result with the subject's served location attached (resolved origin). */
    public ImpactResult withOriginLocation(SourceLocation originLocation) {
        return new ImpactResult(originArtifactId, impacted, freshnessState, continuation, diagnostics,
                responseConfidence, pageInfo, uncertainty, impactedKindHistogram, originLocation, origins);
    }

    /** Feature 531: a copy of this result with the origin set attached. */
    public ImpactResult withOrigins(ImpactOrigins origins) {
        return new ImpactResult(originArtifactId, impacted, freshnessState, continuation, diagnostics,
                responseConfidence, pageInfo, uncertainty, impactedKindHistogram, originLocation, origins);
    }

    /**
     * Feature 512: a copy of this result with its diagnostics replaced and every other component kept. The
     * MCP facade's rewrites use it, so none of them drops a component.
     */
    public ImpactResult withDiagnostics(List<Diagnostic> diagnostics) {
        return new ImpactResult(originArtifactId, impacted, freshnessState, continuation, diagnostics,
                responseConfidence, pageInfo, uncertainty, impactedKindHistogram, originLocation, origins);
    }

    /** Feature 083: a copy of this result with the given {@link PageInfo} attached. */
    public ImpactResult withPageInfo(PageInfo pageInfo) {
        return new ImpactResult(originArtifactId, impacted, freshnessState, continuation, diagnostics,
                responseConfidence, pageInfo, uncertainty, impactedKindHistogram, originLocation, origins);
    }

    /** Feature 167: a copy of this result with the {@link UncertaintyView} subset attached (resolved origin). */
    public ImpactResult withUncertainty(UncertaintyView uncertainty) {
        return new ImpactResult(originArtifactId, impacted, freshnessState, continuation, diagnostics,
                responseConfidence, pageInfo, uncertainty, impactedKindHistogram, originLocation, origins);
    }

    /**
     * Feature 229: a copy of this result with the ordered {@link KindCount} histogram attached.
     * Mirrors {@link #withPageInfo}/{@link #withUncertainty}; pass {@code null} on empty paths.
     */
    public ImpactResult withImpactedKindHistogram(List<KindCount> impactedKindHistogram) {
        return new ImpactResult(originArtifactId, impacted, freshnessState, continuation, diagnostics,
                responseConfidence, pageInfo, uncertainty, impactedKindHistogram, originLocation, origins);
    }

    public ImpactResult(
            String originArtifactId,
            List<ImpactHop> impacted,
            GenerationFreshnessState freshnessState,
            ContinuationMetadata continuation,
            List<Diagnostic> diagnostics,
            ResponseConfidence responseConfidence,
            PageInfo pageInfo,
            UncertaintyView uncertainty
    ) {
        this(originArtifactId, impacted, freshnessState, continuation, diagnostics, responseConfidence, pageInfo,
                uncertainty, null);
    }

    public ImpactResult(
            String originArtifactId,
            List<ImpactHop> impacted,
            GenerationFreshnessState freshnessState,
            ContinuationMetadata continuation,
            List<Diagnostic> diagnostics,
            ResponseConfidence responseConfidence,
            PageInfo pageInfo
    ) {
        this(originArtifactId, impacted, freshnessState, continuation, diagnostics, responseConfidence, pageInfo,
                null, null);
    }

    public ImpactResult(
            String originArtifactId,
            List<ImpactHop> impacted,
            GenerationFreshnessState freshnessState,
            ContinuationMetadata continuation,
            List<Diagnostic> diagnostics,
            ResponseConfidence responseConfidence
    ) {
        this(originArtifactId, impacted, freshnessState, continuation, diagnostics, responseConfidence, null,
                null, null);
    }

    public ImpactResult(
            String originArtifactId,
            List<ImpactHop> impacted,
            GenerationFreshnessState freshnessState,
            ContinuationMetadata continuation,
            List<Diagnostic> diagnostics
    ) {
        this(originArtifactId, impacted, freshnessState, continuation, diagnostics, null, null, null, null);
    }
}
