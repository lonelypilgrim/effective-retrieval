package io.effective.retrieval.core.runtime.claims;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimBatchResult;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 321 (T025): <strong>the one service path</strong> behind both the MCP tool and the CLI
 * command (constitution Principle V — "MCP tools and CLI commands MUST share the same service layer
 * and MUST return consistent results for equivalent requests").
 *
 * <p>This is what makes verification a PHASE rather than a capability: one call, up to fifty claims,
 * one rollup an agent can act on without reading every row. The measured evidence is that a
 * deterministic verifier roughly halves hallucination while self-critique does nothing — so no model
 * touches this path, ever.
 */
public final class CheckFactsService {

    /** Diagnostic on the SUCCESS envelope; NOT an error (research D7). */
    public static final String EMPTY_INDEX_CODE = "check_facts.empty_index";

    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    /**
     * Evaluate a batch.
     *
     * @throws NotIndexedException when no snapshot is loaded — never a batch of negative verdicts
     * @throws IllegalArgumentException when the batch exceeds the input bound
     */
    public ClaimBatchResult check(GraphSnapshot snapshot, EdgeTypeRegistry registry,
                                  ModuleCycleOracle cycles, List<FactClaim> claims,
                                  String freshness, String generationId) {
        if (snapshot == null) {
            throw new NotIndexedException();
        }
        List<FactClaim> safe = claims == null ? List.of() : claims;
        if (safe.size() > FactClaim.MAX_CLAIMS_ACCEPTED) {
            throw new IllegalArgumentException("at most " + FactClaim.MAX_CLAIMS_ACCEPTED
                    + " claims may be submitted (was " + safe.size() + ")");
        }

        // One resolver for the whole batch: a 50-claim call must not index the corpus fifty times.
        ClaimSubjectResolver resolver = new ClaimSubjectResolver(snapshot);

        int evaluatedCount = Math.min(safe.size(), FactClaim.MAX_CLAIMS_EVALUATED);
        List<ClaimResult> results = new ArrayList<>(evaluatedCount);
        for (int i = 0; i < evaluatedCount; i++) {
            results.add(evaluator.evaluate(resolver, snapshot, registry, cycles, safe.get(i)));
        }

        List<String> diagnostics = new ArrayList<>();
        if (resolver.isEmptyIndex()) {
            // Every reference truthfully failed to resolve. Say WHY, or the caller reads a wall of
            // honest not-founds as a verdict on their claims rather than on the index.
            diagnostics.add(EMPTY_INDEX_CODE);
        }

        return new ClaimBatchResult(results, ClaimBatchResult.rollupOf(results),
                safe.size() - evaluatedCount, io.effective.retrieval.core.api.model.claims
                .ClaimPredicate.VOCABULARY_VERSION, freshness, generationId, diagnostics,
                ClaimBatchResult.MANDATORY_CAVEAT);
    }
}
