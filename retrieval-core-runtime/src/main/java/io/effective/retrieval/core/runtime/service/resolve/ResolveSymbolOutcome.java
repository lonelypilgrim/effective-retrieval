package io.effective.retrieval.core.runtime.service.resolve;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.index.lucene.NearMissCandidate;
import io.effective.retrieval.index.lucene.TokenNearMissCandidate;
import java.util.List;

/**
 * Feature 292 (FR-010, RC-004) — three-way resolution union plus envelope metadata.
 *
 * <p>Feature 317 (FR-006) adds {@code nearMisses}, populated ONLY on {@link Variant#NONE} with
 * {@code resolve.no_match}. It is empty — never null — on every other outcome, and the payload
 * builder omits the key entirely off the {@code NONE} path so {@code UNIQUE} and {@code CANDIDATES}
 * envelopes stay byte-identical to their pre-317 goldens (FR-008).
 *
 * <p>Feature 515 adds {@code tokenNearMisses} under the same rule: non-empty only on that NONE path, and
 * only when the token read was enabled and a name qualified.
 */
public record ResolveSymbolOutcome(
        Variant variant,
        ResolvedRef unique,
        List<ResolvedRef> candidates,
        int omittedCount,
        boolean truncated,
        String generationId,
        GenerationFreshnessState freshness,
        List<Diagnostic> diagnostics,
        List<NearMissCandidate> nearMisses,
        List<TokenNearMissCandidate> tokenNearMisses,
        @JsonInclude(JsonInclude.Include.NON_NULL) String nextCallerPage,
        @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean callerPageRejected
) {
    public ResolveSymbolOutcome(Variant variant, ResolvedRef unique, List<ResolvedRef> candidates,
            int omittedCount, boolean truncated, String generationId, GenerationFreshnessState freshness,
            List<Diagnostic> diagnostics, List<NearMissCandidate> nearMisses,
            List<TokenNearMissCandidate> tokenNearMisses) {
        this(variant, unique, candidates, omittedCount, truncated, generationId, freshness, diagnostics,
                nearMisses, tokenNearMisses, null, false);
    }

    public enum Variant {
        UNIQUE, CANDIDATES, NONE
    }

    public ResolveSymbolOutcome {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
        nearMisses = nearMisses == null ? List.of() : List.copyOf(nearMisses);
        tokenNearMisses = tokenNearMisses == null ? List.of() : List.copyOf(tokenNearMisses);
    }

    /** Feature 515: the pre-515 nine-argument shape, defaulting {@code tokenNearMisses} to empty. */
    public ResolveSymbolOutcome(
            Variant variant,
            ResolvedRef unique,
            List<ResolvedRef> candidates,
            int omittedCount,
            boolean truncated,
            String generationId,
            GenerationFreshnessState freshness,
            List<Diagnostic> diagnostics,
            List<NearMissCandidate> nearMisses
    ) {
        this(variant, unique, candidates, omittedCount, truncated, generationId, freshness,
                diagnostics, nearMisses, List.of());
    }

    /**
     * Feature 317: the pre-317 eight-argument shape, defaulting {@code nearMisses} to empty. Kept so
     * the many existing construction sites that legitimately have no near-misses need not thread an
     * empty list, and so a {@code UNIQUE}/{@code CANDIDATES} caller cannot accidentally supply one.
     */
    public ResolveSymbolOutcome(
            Variant variant,
            ResolvedRef unique,
            List<ResolvedRef> candidates,
            int omittedCount,
            boolean truncated,
            String generationId,
            GenerationFreshnessState freshness,
            List<Diagnostic> diagnostics
    ) {
        this(variant, unique, candidates, omittedCount, truncated, generationId, freshness,
                diagnostics, List.of());
    }

    public static ResolveSymbolOutcome unique(ResolvedRef row, String generationId,
            GenerationFreshnessState freshness, List<Diagnostic> diagnostics) {
        return new ResolveSymbolOutcome(Variant.UNIQUE, row, List.of(), 0, false,
                generationId, freshness, diagnostics, List.of());
    }

    public static ResolveSymbolOutcome candidates(List<ResolvedRef> rows, int omittedCount,
            String generationId, GenerationFreshnessState freshness, List<Diagnostic> diagnostics) {
        return new ResolveSymbolOutcome(Variant.CANDIDATES, null, rows, omittedCount,
                omittedCount > 0, generationId, freshness, diagnostics, List.of());
    }

    public static ResolveSymbolOutcome none(String generationId, GenerationFreshnessState freshness,
            List<Diagnostic> diagnostics) {
        return new ResolveSymbolOutcome(Variant.NONE, null, List.of(), 0, false,
                generationId, freshness, diagnostics, List.of());
    }

    /**
     * Feature 317: a {@code NONE} outcome carrying "did you mean" candidates. Separate from
     * {@link #none} so that every existing no-match site keeps returning an empty list unless it
     * deliberately opts in.
     */
    public static ResolveSymbolOutcome none(String generationId, GenerationFreshnessState freshness,
            List<Diagnostic> diagnostics, List<NearMissCandidate> nearMisses) {
        return new ResolveSymbolOutcome(Variant.NONE, null, List.of(), 0, false,
                generationId, freshness, diagnostics, nearMisses);
    }

    /** Feature 515: a {@code NONE} outcome carrying both kinds of suggestion. */
    public static ResolveSymbolOutcome none(String generationId, GenerationFreshnessState freshness,
            List<Diagnostic> diagnostics, List<NearMissCandidate> nearMisses,
            List<TokenNearMissCandidate> tokenNearMisses) {
        return new ResolveSymbolOutcome(Variant.NONE, null, List.of(), 0, false,
                generationId, freshness, diagnostics, nearMisses, tokenNearMisses);
    }
}
