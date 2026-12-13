package io.effective.retrieval.core.runtime.unreferenced;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.List;
import java.util.Map;

/**
 * Feature 191 — the deterministic negative-search response envelope (data-model.md). Pure value:
 * every list is already in its FINAL deterministic order when constructed ({@code entries} ascending
 * lexicographic artifact id; provenance lists sorted) so serialization is byte-stable across JVMs
 * (FR-010; NO {@code Map.copyOf} anywhere on the assembly path — 173 SALT32L lesson; the
 * {@code scopeEcho} map is an insertion-ordered {@code LinkedHashMap} built by the read model).
 *
 * <p>Honesty contract: {@code caveat} + {@code provenance} are present on EVERY response (FR-014/
 * FR-015 require them on non-error responses; error envelopes keep them too so the published
 * single-required-set output contract holds for every shape). {@code cleanNegative} fires when no
 * ACTIVE plugin produces the mode's TRIGGER evidence link types (FR-016 as amended by plan-critique
 * I-1: for {@code no_test} the trigger set is {@code tests}+{@code same_method_as} only — {@code calls}
 * is displayed but non-triggering). The result NEVER claims "dead code"/"unused"; confidence is at
 * most HEURISTIC (FR-014/FR-017).
 *
 * @param status            {@link #STATUS_OK} | {@link #STATUS_NOT_INDEXED} | {@link #STATUS_INVALID}
 * @param mode              echo of the requested mode (empty when mode itself was invalid)
 * @param generationId      artifact generation of the pinned snapshot (FR-018)
 * @param graphGenerationId graph generation of the pinned snapshot
 * @param freshness         the service's freshness verdict for the active index
 * @param scopeEcho         echoed filters + {@code effectiveLimit} (insertion-ordered)
 * @param totalMatched      honest pre-truncation total for the scope, recomputed per page (FR-009)
 * @param entries           the page, sorted ascending lexicographic artifact id, ≤ effectiveLimit
 * @param omittedCount      matches remaining AFTER this page (reachable via {@code nextCursor}); 0 on
 *                          the final page (172 lossless convention)
 * @param nextCursor        opaque resume cursor; null on the final page (FR-011)
 * @param caveat            the mandatory honesty caveat (FR-014)
 * @param provenance        evidence link types consulted + active producing plugins (FR-015)
 * @param cleanNegative     true when the FR-016 trigger intersection is empty (vacuous result)
 * @param diagnostics       stable coded diagnostics (validation / cursor / clean-negative / binding)
 */
public record FindUnreferencedResult(
        String status,
        String mode,
        String generationId,
        String graphGenerationId,
        String freshness,
        Map<String, Object> scopeEcho,
        int totalMatched,
        List<Entry> entries,
        int omittedCount,
        String nextCursor,
        String caveat,
        Provenance provenance,
        boolean cleanNegative,
        List<Diagnostic> diagnostics
) {
    public static final String STATUS_OK = "ok";
    public static final String STATUS_NOT_INDEXED = "find_unreferenced.not_indexed";
    public static final String STATUS_INVALID = "find_unreferenced.invalid";

    /** Identity projection of one matching artifact — metadata only, NO source content (data-model). */
    public record Entry(String artifactId, String kind, String name, String qualifiedName, String module) {
    }

    /**
     * The FR-015 provenance block: which evidence link types the verdict consulted and which plugins —
     * active for the CURRENT index generation (registry owners ∩ manifest activePlugins, IMP-3) —
     * could possibly have produced them. Both lists sorted (deterministic).
     */
    public record Provenance(List<String> evidenceLinkTypes, List<String> activePlugins) {
    }

    /** Rebuild with replaced diagnostics (the 175 facade binding-verdict adapter uses this). */
    public FindUnreferencedResult withDiagnostics(List<Diagnostic> replaced) {
        return new FindUnreferencedResult(status, mode, generationId, graphGenerationId, freshness,
                scopeEcho, totalMatched, entries, omittedCount, nextCursor, caveat, provenance,
                cleanNegative, replaced);
    }
}
