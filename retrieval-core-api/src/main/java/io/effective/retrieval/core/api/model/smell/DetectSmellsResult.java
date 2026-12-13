package io.effective.retrieval.core.api.model.smell;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 236 (FR-004): the bounded {@code detect_smells} response envelope — mirrors the
 * {@code ImpactResult}/{@code FindUnreferencedResult} honesty contract: top-K {@code findings} +
 * an honest {@code omittedCount} + a continuation {@code nextCursor} (silent truncation forbidden),
 * carrying {@code generationId}/{@code graphGenerationId}/{@code freshness}/{@code diagnostics}/
 * {@code responseConfidence}. {@code snapshot==null} → {@link #notIndexed()}; loaded-but-empty →
 * an honest empty success (status ok, zero findings) per the feature-235 rule.
 *
 * @param status             {@link #STATUS_OK} | {@link #STATUS_NOT_INDEXED}
 * @param generationId       artifact generation of the pinned snapshot (null when not indexed)
 * @param graphGenerationId  graph generation of the pinned snapshot (null when not indexed)
 * @param freshness          the service's per-call freshness verdict (235)
 * @param scopeEcho          echoed scope + filters (insertion-ordered)
 * @param findings           the bounded, deterministically ordered page of {@link SmellFinding}s
 * @param findingsCount      size of {@code findings} (the returned page)
 * @param omittedCount       findings remaining AFTER this page (reachable via {@code nextCursor}); 0 on final page
 * @param nextCursor         opaque resume cursor; null on the final page
 * @param diagnostics        stable coded diagnostics
 * @param responseConfidence the worst/best/by-band confidence over the returned findings
 */
public record DetectSmellsResult(
        String status,
        String generationId,
        String graphGenerationId,
        String freshness,
        Map<String, Object> scopeEcho,
        List<SmellFinding> findings,
        int findingsCount,
        int omittedCount,
        String nextCursor,
        List<Diagnostic> diagnostics,
        ResponseConfidence responseConfidence
) {
    public static final String STATUS_OK = "ok";
    public static final String STATUS_NOT_INDEXED = "detect_smells.not_indexed";

    public DetectSmellsResult {
        // scopeEcho: insertion-ordered (NO Map.copyOf — per-JVM order would break byte stability).
        scopeEcho = scopeEcho == null ? new LinkedHashMap<>() : new LinkedHashMap<>(scopeEcho);
        findings = List.copyOf(findings == null ? List.of() : findings);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }

    /** FR-007: the honest not-indexed envelope ({@code snapshot==null}); zero findings, freshness NOT_INDEXED. */
    public static DetectSmellsResult notIndexed() {
        return new DetectSmellsResult(STATUS_NOT_INDEXED, null, null, "NOT_INDEXED",
                new LinkedHashMap<>(), List.of(), 0, 0, null, List.of(), null);
    }
}
