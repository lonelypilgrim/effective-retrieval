package io.effective.retrieval.core.runtime.smells;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.Set;

/**
 * Feature 236 (FR-005): the request shape shared by the MCP {@code detect_smells} tool and the CLI
 * {@code smells} command (constitution rule 5 — one service path, two thin surfaces).
 *
 * @param scope         {@code whole-project} (default; null/blank treated as such) | {@code artifactId:<id>}
 *                      | {@code module:<path>}
 * @param smellKinds    optional kind filter ({@code dependency.cycle}/{@code dependency.hub}/
 *                      {@code dependency.unstable}); empty/null = all kinds
 * @param maxFindings   page cap (top-K); null/&le;0 → the default {@link GraphSmellService#DEFAULT_MAX_FINDINGS}
 * @param minConfidence optional minimum confidence floor; findings below it are dropped; null = no floor
 * @param cursor        opaque resume cursor minted by a previous page (encodes the offset); null = first page
 */
public record DetectSmellsRequest(
        String scope,
        Set<String> smellKinds,
        Integer maxFindings,
        Confidence minConfidence,
        String cursor
) {
    public DetectSmellsRequest {
        smellKinds = smellKinds == null ? Set.of() : Set.copyOf(smellKinds);
    }

    /** A whole-project request with all kinds, default cap, no confidence floor, first page. */
    public static DetectSmellsRequest wholeProject() {
        return new DetectSmellsRequest(null, Set.of(), null, null, null);
    }
}
