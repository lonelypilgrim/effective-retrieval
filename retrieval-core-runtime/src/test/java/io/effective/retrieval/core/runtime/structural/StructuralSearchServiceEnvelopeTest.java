package io.effective.retrieval.core.runtime.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralSearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.schema.StructuralAttributeRegistry;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 — the {@link StructuralSearchService} ENVELOPE paths that the disclosure/ordering suites
 * do not pin: a rejected predicate yields a no-row envelope carrying the EXACT validation diagnostic
 * code(s); an unknown-attribute rejection carries a {@code RefinementHint} with the near-name
 * suggestions; the generation freshness state (STALE / NOT_INDEXED) rides BOTH success and rejection
 * envelopes with its stable diagnostic; and a blank generationId is normalized to {@code "not-indexed"}.
 * Driven against a NULL index (no Lucene needed) since validation precedes any search.
 */
class StructuralSearchServiceEnvelopeTest {

    private static final Set<String> KINDS = Set.of("widget.kind");

    private static final StructuralAttributeRegistry REGISTRY = StructuralAttributeRegistry.build(
            List.of(descriptor()), KINDS);

    private static PluginDescriptor descriptor() {
        List<StructuralAttribute> attrs = List.of(
                new StructuralAttribute("widget.kind", "label", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT));
        return new PluginDescriptor("envelope-fixture", "0.1.0", List.of(), List.of(),
                List.of("widget.kind"), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), attrs);
    }

    // A service with a NULL artifactSearch: validation runs first, so rejection paths never touch it.
    private static StructuralSearchService service() {
        return new StructuralSearchService(null, REGISTRY, KINDS);
    }

    @Test
    void contradictoryKindRejectionYieldsNoRowsAndTheExactCode() {
        StructuralSearchOutcome outcome = service().search(new StructuralSearchRequest(
                        new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("kind", "other.kind")))),
                "gen-1", GenerationFreshnessState.CURRENT);
        assertThat(outcome.response().data()).isEmpty();
        assertThat(outcome.response().diagnostics())
                .containsExactly(StructuralSearchDiagnosticCodes.CONTRADICTORY_KIND);
        assertThat(outcome.matchedAttributes()).isEmpty();
    }

    @Test
    void unknownAttributeRejectionCarriesARefinementHintWithSuggestions() {
        // "labl" is edit-distance 1 from the declared "label".
        StructuralSearchOutcome outcome = service().search(
                new StructuralSearchRequest(new Leaf("labl", "alphaxx")),
                "gen-1", GenerationFreshnessState.CURRENT);
        assertThat(outcome.response().diagnostics())
                .contains(StructuralSearchDiagnosticCodes.UNKNOWN_ATTRIBUTE);
        assertThat(outcome.response().refinementHints()).isNotEmpty();
        RefinementHint hint = outcome.response().refinementHints().get(0);
        assertThat(hint.suggestedPatch()).containsEntry("suggestedAttributes", List.of("label"));
        assertThat(hint.suggestedPatch()).containsEntry("code", StructuralSearchDiagnosticCodes.UNKNOWN_ATTRIBUTE);
    }

    @Test
    void staleGenerationDiagnosticRidesARejectionEnvelope() {
        // A contradictory kind is rejected; the STALE freshness diagnostic must ALSO appear alongside it.
        StructuralSearchOutcome outcome = service().search(
                new StructuralSearchRequest(new And(List.of(
                        new Leaf("kind", "widget.kind"), new Leaf("kind", "other.kind")))),
                "gen-1", GenerationFreshnessState.STALE);
        assertThat(outcome.response().diagnostics())
                .contains(StructuralSearchDiagnosticCodes.CONTRADICTORY_KIND, "graph.stale_generation");
    }

    @Test
    void notIndexedFreshnessDiagnosticRidesARejectionEnvelope() {
        StructuralSearchOutcome outcome = service().search(
                new StructuralSearchRequest(new And(List.of(
                        new Leaf("kind", "widget.kind"), new Leaf("kind", "other.kind")))),
                "gen-1", GenerationFreshnessState.NOT_INDEXED);
        assertThat(outcome.response().diagnostics())
                .contains(StructuralSearchDiagnosticCodes.CONTRADICTORY_KIND, "generation.not_indexed");
    }

    @Test
    void blankGenerationIdIsNormalizedToNotIndexedLabel() {
        StructuralSearchOutcome outcome = service().search(
                new StructuralSearchRequest(new Leaf("kind", "widget.kind")),
                "   ", GenerationFreshnessState.CURRENT);
        assertThat(outcome.response().generationId()).isEqualTo("not-indexed");
    }

    @Test
    void nullGenerationIdIsNormalizedToNotIndexedLabel() {
        StructuralSearchOutcome outcome = service().search(
                new StructuralSearchRequest(new Leaf("kind", "widget.kind")),
                null, GenerationFreshnessState.CURRENT);
        assertThat(outcome.response().generationId()).isEqualTo("not-indexed");
    }

    @Test
    void wellFormedQueryAgainstANullIndexIsAnHonestEmptySuccess() {
        // No artifactSearch wired -> zero hits, but the query is VALID, so this is an empty SUCCESS, not a
        // rejection: no validation diagnostic codes present.
        StructuralSearchOutcome outcome = service().search(
                new StructuralSearchRequest(new And(List.of(
                        new Leaf("kind", "widget.kind"), new Leaf("label", "alpha")))),
                "gen-1", GenerationFreshnessState.CURRENT);
        assertThat(outcome.response().data()).isEmpty();
        assertThat(outcome.response().diagnostics())
                .doesNotContain(StructuralSearchDiagnosticCodes.MALFORMED_PREDICATE,
                        StructuralSearchDiagnosticCodes.CONTRADICTORY_KIND,
                        StructuralSearchDiagnosticCodes.UNKNOWN_ATTRIBUTE);
    }
}
