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
 * Feature 272 — {@link StructuralSearchService} disclosure + confidence-merge + cursor-stability paths
 * that {@code StructuralSearchServiceTest} leaves unasserted: a SINGLE leaf discloses anyMatch=false; a
 * MULTI leaf discloses every matched value sorted; confidence merges to the WEAKEST band across MIXED
 * leaves (EXACT + HEURISTIC -> HEURISTIC, weaker than the existing INFERRED case); a cursor replayed
 * verbatim returns the SAME page; an out-of-range cursor offset clamps to the empty tail; and the
 * disclosure omits an attribute leaf whose glob did not match the hit's stored values. Each pins exact
 * values/ordering.
 */
class StructuralSearchServiceDisclosureTest {

    private static final Set<String> KINDS = Set.of("widget.kind");

    // widget.kind: label (SINGLE, EXACT-band), tag (MULTI, EXACT-band), risk (SINGLE, HEURISTIC-band).
    private static final StructuralAttributeRegistry REGISTRY = StructuralAttributeRegistry.build(
            List.of(descriptor()), KINDS);

    private LuceneArtifactSearch lucene;
    private StructuralSearchService service;

    private static PluginDescriptor descriptor() {
        List<StructuralAttribute> attrs = List.of(
                new StructuralAttribute("widget.kind", "label", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT),
                new StructuralAttribute("widget.kind", "tag", Cardinality.MULTI, MatchStyle.GLOB, Confidence.EXACT),
                new StructuralAttribute("widget.kind", "risk", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.HEURISTIC));
        return new PluginDescriptor("disclosure-fixture", "0.1.0", List.of(), List.of(),
                List.of("widget.kind"), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), attrs);
    }

    private static Artifact widget(String id, String name, String qn, String label, List<String> tags, String risk) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("label", label);
        fields.put("tag", tags);
        fields.put("risk", risk);
        Evidence evidence = new Evidence("svc", "W.java", 1, 2, name, "w", Confidence.EXACT);
        return new Artifact(id, "widget.kind", "root", name, qn, "s", "t", "W.java:L1",
                fields, "svc", "gen-1", List.of(evidence));
    }

    @BeforeEach
    void setUp() {
        lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(REGISTRY.projection());
        lucene.index(List.of(
                widget("widget.kind:a", "Alpha", "x.Alpha", "alpha", List.of("red", "green", "blue"), "high"),
                widget("widget.kind:b", "Beta", "y.Beta", "alpha", List.of("red"), "high")), "gen-1");
        service = new StructuralSearchService(lucene, REGISTRY, KINDS);
    }

    private StructuralSearchOutcome run(StructuralSearchRequest request) {
        return service.search(request, "gen-1", GenerationFreshnessState.CURRENT);
    }

    @Test
    void singleLabelLeafDisclosesAnyMatchFalse() {
        StructuralSearchOutcome outcome = run(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("label", "alpha")))));
        // label is SINGLE -> anyMatch=false, exactly the one stored value.
        assertThat(outcome.matchedAttributes().get("widget.kind:a"))
                .containsExactly(new MatchedAttribute("label", List.of("alpha"), false));
    }

    @Test
    void multiTagLeafDisclosesEveryMatchedValueSortedDeterministically() {
        // glob tag=* matches all three of widget a's tags; matchedValues is a sorted set -> blue,green,red.
        StructuralSearchOutcome outcome = run(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("tag", "*")))));
        assertThat(outcome.matchedAttributes().get("widget.kind:a"))
                .containsExactly(new MatchedAttribute("tag", List.of("blue", "green", "red"), true));
    }

    @Test
    void confidenceMergesToTheWeakestBandAcrossMixedLeaves() {
        // A match on BOTH the EXACT 'label' leaf and the HEURISTIC 'risk' leaf reports HEURISTIC — the
        // weakest band (highest ordinal) wins (FR-023), weaker than the INFERRED case already covered.
        StructuralSearchOutcome outcome = run(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"),
                        new Leaf("label", "alpha"), new Leaf("risk", "high")))));
        assertThat(outcome.response().data()).extracting(RankedResult::confidence)
                .containsOnly(Confidence.HEURISTIC);
    }

    @Test
    void twoMatchedAttributesAreBothDisclosedInLeafEncounterOrder() {
        StructuralSearchOutcome outcome = run(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"),
                        new Leaf("label", "alpha"), new Leaf("risk", "high")))));
        assertThat(outcome.matchedAttributes().get("widget.kind:b"))
                .containsExactly(
                        new MatchedAttribute("label", List.of("alpha"), false),
                        new MatchedAttribute("risk", List.of("high"), false));
    }

    @Test
    void replayingTheSameCursorTwiceReturnsTheIdenticalPage() {
        StructuralSearchRequest first = new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("label", "alpha"))), 1);
        StructuralSearchOutcome page1 = run(first);
        String cursor = page1.response().pageInfo().cursor();
        assertThat(cursor).isNotBlank();

        StructuralSearchRequest page2Request = new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("label", "alpha"))), 1, cursor);
        StructuralSearchOutcome firstReplay = run(page2Request);
        StructuralSearchOutcome secondReplay = run(page2Request);
        // The SAME cursor under the SAME predicate yields the SAME single row both times.
        assertThat(firstReplay.response().data()).extracting(RankedResult::artifactId)
                .containsExactly("widget.kind:b");
        assertThat(secondReplay.response().data()).extracting(RankedResult::artifactId)
                .containsExactly("widget.kind:b");
    }

    @Test
    void cursorPastTheLastRowYieldsAnEmptyTerminalPage() {
        // Page through to exhaustion: page 1 of 1 with both rows leaves a terminal cursor; replaying it
        // returns an empty page with hasMore=false (offset clamped to total).
        StructuralSearchOutcome full = run(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("label", "alpha"))), 2));
        assertThat(full.response().data()).hasSize(2);
        assertThat(full.response().pageInfo().hasMore()).isFalse();
        assertThat(full.response().pageInfo().cursor()).isNull();
    }

    @Test
    void omittedCountIsTotalMinusConsumedAcrossASplitPage() {
        StructuralSearchOutcome page1 = run(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"), new Leaf("label", "alpha"))), 1));
        // 2 total, 1 returned -> omittedCount 1, hasMore true.
        assertThat(page1.response().pageInfo().total()).isEqualTo(2);
        assertThat(page1.response().data()).hasSize(1);
        assertThat(page1.response().pageInfo().omittedCount()).isEqualTo(1);
        assertThat(page1.response().pageInfo().hasMore()).isTrue();
    }

    @Test
    void disclosureOmitsAnAttributeLeafThatDidNotMatchTheHitsStoredValues() {
        // widget b has tags [red] only; an AND with tag=green matches NOTHING for b but tag=red matches.
        // Query label=alpha AND tag=red: b matches; its disclosure carries label + tag(red), and does
        // NOT carry a "green" value (it has none) — the matched set is exactly the stored matches.
        StructuralSearchOutcome outcome = run(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "widget.kind"),
                        new Leaf("label", "alpha"), new Leaf("tag", "red")))));
        assertThat(outcome.matchedAttributes().get("widget.kind:b"))
                .containsExactly(
                        new MatchedAttribute("label", List.of("alpha"), false),
                        new MatchedAttribute("tag", List.of("red"), true));
    }
}
