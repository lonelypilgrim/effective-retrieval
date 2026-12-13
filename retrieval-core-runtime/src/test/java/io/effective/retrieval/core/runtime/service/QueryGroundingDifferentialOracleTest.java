package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.index.lucene.IndexVocabularyEnumerator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Feature 369 (T016, FR-006c) — <strong>THE DECIDING differential-oracle run.</strong>
 *
 * <p>Property-gated on {@code q369.index}, exactly like the batch emitter, and for a reason that is
 * not tidiness: Phase 2's exit is {@code ./mvnw clean verify} from a clean reactor, which runs
 * <em>before any served index exists</em>. Left default-on this class would have two available
 * outcomes there and both are defects — it fails CI on a missing index, or it takes some fixture
 * path and reports a green that FR-006(c) would then be read as satisfied by. The default-on oracle
 * is {@link QueryGroundingOracleSmokeTest}, which is labelled non-deciding and satisfies nothing.
 *
 * <p>It runs at the Phase-4c gate, over the enumerated vocabulary of the served generation
 * {@code G}, covering <strong>every distinctive token of every deciding query</strong> in the frozen
 * batch. <strong>Any divergence on any input is a feature failure, not a tolerance</strong>, and the
 * failure names the token and the artifact.
 */
@EnabledIfSystemProperty(named = "q369.index", matches = ".+")
class QueryGroundingDifferentialOracleTest {

    @Test
    void theEvaluatorAgreesWithProductionMatchOnEveryDistinctiveTokenOfEveryDecidingQuery() {
        IndexVocabularyEnumerator enumerator = QueryGroundingBatch.vocabulary();
        List<Artifact> vocabulary = enumerator.artifacts();
        QueryGroundingEvaluator evaluator = new QueryGroundingEvaluator(vocabulary);

        List<QueryGroundingBatch.Entry> deciding = QueryGroundingBatch.entries().stream()
                .filter(QueryGroundingBatch.Entry::deciding)
                .toList();
        Set<String> tokens = new LinkedHashSet<>();
        for (QueryGroundingBatch.Entry entry : deciding) {
            tokens.addAll(evaluator.distinctiveTokens(entry.query()));
        }

        List<QueryGroundingOracle.Divergence> divergences =
                new QueryGroundingOracle().compare(vocabulary, tokens, evaluator::resolves);

        assertThat(deciding).as("the deciding cohort of the frozen batch").isNotEmpty();
        assertThat(tokens).as("distinctive tokens over the deciding queries").isNotEmpty();
        assertThat(divergences)
                .as("oracle over %d deciding queries / %d distinct tokens at generation %s",
                        deciding.size(), tokens.size(), enumerator.generationId())
                .isEmpty();
    }
}
