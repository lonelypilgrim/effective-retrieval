package io.effective.retrieval.core.runtime.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.MatchedAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralSearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.schema.StructuralAttributeRegistry;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 (T035a/T032) — the {@link StructuralSearchService} collaborator in isolation over a
 * hand-built in-memory {@link LuceneArtifactSearch} index: deterministic ordering, confidence = lowest
 * band among matched leaves (FR-023, with an INFERRED-declared attribute proving the merge), honest
 * empty, and cursor parameter-mismatch reset.
 */
class StructuralSearchServiceTest {

    private static final Set<String> KINDS = Set.of("widget.kind");

    // widget.kind declares: label (SINGLE, GLOB, EXACT-band), tag (MULTI, GLOB, INFERRED-band).
    private static final StructuralAttributeRegistry REGISTRY = StructuralAttributeRegistry.build(
            List.of(descriptor()), KINDS);

    private LuceneArtifactSearch lucene;
    private StructuralSearchService service;

    private static PluginDescriptor descriptor() {
        List<StructuralAttribute> attrs = List.of(
                new StructuralAttribute("widget.kind", "label", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT),
                new StructuralAttribute("widget.kind", "tag", Cardinality.MULTI, MatchStyle.GLOB, Confidence.INFERRED));
        return new PluginDescriptor("svc-fixture", "0.1.0", List.of(), List.of(),
                List.of("widget.kind"), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), attrs);
    }

    private static Artifact widget(String id, String name, String qualifiedName, String label, List<String> tags) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("label", label);
        fields.put("tag", tags);
        Evidence evidence = new Evidence("svc", "W.java", 1, 2, name, "w", Confidence.EXACT);
        return new Artifact(id, "widget.kind", "root", name, qualifiedName, "s", "t", "W.java:L1",
                fields, "svc", "gen-1", List.of(evidence));
    }

    @BeforeEach
    void setUp() {
        lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(REGISTRY.projection());
        lucene.index(List.of(
                widget("widget.kind:c", "Gamma", "z.Gamma", "alpha", List.of("red", "blue")),
                widget("widget.kind:a", "Alpha", "x.Alpha", "alpha", List.of("red")),
                widget("widget.kind:b", "Beta", "y.Beta", "alpha", List.of("green"))), "gen-1");
        service = new StructuralSearchService(lucene, REGISTRY, KINDS);
    }

    private StructuralSearchOutcome run(StructuralSearchRequest request) {
        return service.search(request, "gen-1", GenerationFreshnessState.CURRENT);
    }

    @Test
    void resultsAreOrderedByQualifiedNameThenNameThenId() {
        StructuralSearchOutcome outcome = run(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("label", "alpha")))));
        // qualifiedName order: x.Alpha < y.Beta < z.Gamma.
        assertThat(outcome.response().data()).extracting(RankedResult::artifactId)
                .containsExactly("widget.kind:a", "widget.kind:b", "widget.kind:c");
    }

    @Test
    void confidenceIsLowestBandAmongMatchedLeaves() {
        // A match on the INFERRED-band 'tag' leaf must report INFERRED, not EXACT (FR-023).
        StructuralSearchOutcome outcome = run(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("tag", "red")))));
        assertThat(outcome.response().data()).extracting(RankedResult::confidence)
                .containsOnly(Confidence.INFERRED);
    }

    @Test
    void labelOnlyMatchIsExactConfidence() {
        StructuralSearchOutcome outcome = run(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("label", "alpha")))));
        assertThat(outcome.response().data()).extracting(RankedResult::confidence)
                .containsOnly(Confidence.EXACT);
    }

    @Test
    void multiTagDisclosureUsesAnyMatchTrueAndExactMatchedValue() {
        StructuralSearchOutcome outcome = run(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("tag", "red")))));
        // widget c has tags [red, blue]; only 'red' matched -> disclosed, anyMatch true.
        assertThat(outcome.matchedAttributes().get("widget.kind:c"))
                .containsExactly(new MatchedAttribute("tag", List.of("red"), true));
    }

    @Test
    void zeroMatchIsHonestEmptySuccess() {
        StructuralSearchOutcome outcome = run(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("label", "nope")))));
        assertThat(outcome.response().data()).isEmpty();
        assertThat(outcome.response().diagnostics())
                .doesNotContain(StructuralSearchDiagnosticCodes.MALFORMED_PREDICATE);
        assertThat(outcome.response().generationId()).isEqualTo("gen-1");
    }

    @Test
    void cursorFromADifferentPredicateResetsToFirstPage() {
        // A cursor minted for one predicate replayed under another resets to offset 0 (not a crash).
        StructuralSearchOutcome firstPage = service.search(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("label", "alpha"))), 1),
                "gen-1", GenerationFreshnessState.CURRENT);
        String cursor = firstPage.response().pageInfo().cursor();
        assertThat(cursor).isNotBlank();
        // Replay the cursor under a DIFFERENT predicate (tag=red) -> fingerprint mismatch -> page 1.
        StructuralSearchOutcome replay = service.search(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("tag", "red"))), 5, cursor),
                "gen-1", GenerationFreshnessState.CURRENT);
        assertThat(replay.response().data()).extracting(RankedResult::rank).first().isEqualTo(1);
    }
}
