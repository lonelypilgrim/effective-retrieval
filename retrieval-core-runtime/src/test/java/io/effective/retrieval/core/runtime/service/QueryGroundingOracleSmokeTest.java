package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 369 (T015) — <strong>SMOKE, AND IT DECIDES NOTHING.</strong>
 *
 * <p>This is the <em>only</em> default-on oracle in the feature, and being green here licenses
 * exactly nothing about the C-B rates. Its vocabulary is hand-built: no index, no enumerator, no
 * served generation. What it proves is narrow and real — the reflection into the private production
 * {@code match}, the plumbing, and US4 cell 9's falsifying case — <em>before</em> an index is built,
 * so a mechanical fault costs minutes rather than a full probe pass.
 *
 * <p><strong>FR-006(c) is satisfied only by {@code QueryGroundingDifferentialOracleTest}</strong>,
 * which is property-gated on {@code q369.index} and runs at the Phase-4c gate over the enumerated
 * vocabulary of the served generation {@code G}. An oracle green against a vocabulary no probe was
 * served from licenses nothing about the generation the JSONL is stamped with.
 */
class QueryGroundingOracleSmokeTest {

    private final List<Artifact> vocabulary = QueryGroundingFixtures.vocabulary();
    private final QueryGroundingEvaluator evaluator = new QueryGroundingEvaluator(vocabulary);
    private final QueryGroundingOracle oracle = new QueryGroundingOracle();

    /** Tokens covering all three equality branches, the containment trap, and two clean misses. */
    private static final List<String> TOKENS = List.of(
            "java.class:org.openmrs.api.orderserviceimpl",   // resolves by id      -> EXACT
            "patientservice",                                // resolves by name    -> PROBE@1.0
            "org.openmrs.orderfrequency",                    // by qualifiedName    -> PROBE@1.0
            "order",                                         // containment ONLY    -> excluded
            "service",                                       // containment ONLY    -> excluded
            "pharmacydispenseservice");                      // absent entirely

    @Test
    void theEvaluatorAgreesWithProductionMatchOnEveryTokenOfTheFixture() {
        assertThat(oracle.compare(vocabulary, TOKENS, evaluator::resolves)).isEmpty();
    }

    @Test
    void theOracleGoesREDOnTheContainmentFalsifierAndNamesTheTokenANDTheArtifact() {
        // US4 cell 9: an evaluator that counted RetrievalService.java:2291-2293 (PROBE @ 0.85) would
        // diverge on the first token that is merely a substring of a longer name. A falsification
        // step that never fails is the false green it exists to prevent, so it is exercised here.
        List<QueryGroundingOracle.Divergence> divergences =
                oracle.compare(vocabulary, TOKENS, this::containmentCountingResolver);

        assertThat(divergences).hasSize(2);
        assertThat(divergences).extracting(QueryGroundingOracle.Divergence::token)
                .containsExactly("order", "service");
        assertThat(divergences).allMatch(d -> d.evaluatorSaid() && !d.productionSaid());
        assertThat(divergences.get(0).artifactId()).isEqualTo("java.class:org.openmrs.OrderFrequency");
        assertThat(divergences.get(1).artifactId())
                .isEqualTo("java.class:org.openmrs.api.PatientService");
    }

    @Test
    void productionItselfPutsTheContainmentMatchesBelowTheOneDotZeroBar() {
        // The exclusion is not the evaluator's opinion: production returns a PROBE at 0.85 for a
        // containment hit, and the oracle's bar is {EXACT, PROBE@1.0}.
        assertThat(oracle.productionMatchArtifact(vocabulary, "order")).isNull();
        assertThat(oracle.anyPhaseMatchArtifact(vocabulary, "order"))
                .isEqualTo("java.class:org.openmrs.OrderFrequency");
    }

    /** The SABOTAGED verdict: equality OR containment — the predicate FR-005 excludes. */
    private boolean containmentCountingResolver(String token) {
        if (evaluator.resolves(token)) {
            return true;
        }
        return vocabulary.stream().anyMatch(a ->
                (a.name() != null && a.name().toLowerCase().contains(token))
                        || (a.qualifiedName() != null
                                && a.qualifiedName().toLowerCase().contains(token)));
    }
}
