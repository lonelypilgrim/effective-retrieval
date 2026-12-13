package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 341 (ROADMAP #168) — SC-009 / FR-013, plus the two facts the cells findings cite.
 *
 * <p><b>Why this is structural and not a corpus scan.</b> The obvious formulation — "the string
 * {@code "Reachable within N hop(s) of a seed."} does not appear in the 66 committed dumps" — is not
 * an unreachability proof. Absence on a sample only says the sample never triggered it, so the
 * assertion would pass on a roster that simply never exercised the branch, and it would keep passing
 * if the branch became reachable for inputs the roster does not contain. These tests instead pin the
 * two properties of {@code whyRelated} construction that make the branch dead for <i>any</i> candidate
 * the assembler can build.
 */
class WhyRelatedFallbackReachabilityTest {

    /** {@code RelatedContextAssembler:450} — the branch this class proves unreachable. */
    private static final String FALLBACK_PREFIX = "Reachable within ";

    private static GraphSnapshot graph() {
        return MetamorphicFixtures.capBindingGraph(
                MetamorphicFixtures.EXACT_MATCH_ADMITTED, MetamorphicFixtures.NOISE_REJECTED);
    }

    private static RelatedContextResponse assemble(int maxArtifacts) {
        return MetamorphicFixtures.assembler(graph()).assemble(
                RelatedContextRequest.builder(MetamorphicFixtures.PROMPT)
                        .seedArtifactIds(List.of(MetamorphicFixtures.SEED_A, MetamorphicFixtures.SEED_B))
                        .maxArtifacts(maxArtifacts)
                        .includeRankExplanation(true)
                        .build());
    }

    @Test
    void everySeedRowCarriesTheStampAndEveryNonSeedRowCarriesATypedReason() {
        RelatedContextResponse response = assemble(MetamorphicMeasure.CAPSET_MAX_ARTIFACTS);
        assertThat(response.rankedResources()).isNotEmpty();

        int seeds = 0;
        int nonSeeds = 0;
        for (RankedResource row : response.rankedResources()) {
            List<String> why = row.whyRelated();
            assertThat(why)
                    .as("whyRelated is never empty for %s — that emptiness is the only way to reach "
                            + "the :450 fallback", row.artifactId())
                    .isNotEmpty();

            if (why.contains(PacketPrecisionMeasure.SEED_STAMP)) {
                seeds++;
            } else {
                nonSeeds++;
                // addReason runs unconditionally on every Link walk (:400), so an expand-produced
                // candidate always arrives with at least one "<type> from <shortId>".
                assertThat(why)
                        .as("expand-produced row %s must carry a typed relationship reason",
                                row.artifactId())
                        .anyMatch(w -> w.contains(" from "));
            }
        }

        // The fixture must actually contain both classes, or the loop above proves nothing.
        assertThat(seeds).isPositive();
        assertThat(nonSeeds).isPositive();
    }

    @Test
    void theFallbackBranchIsNeverEmittedForAnyRowTheAssemblerCanBuild() {
        for (int maxArtifacts : new int[] {1, 2, 5, MetamorphicMeasure.CAPSET_MAX_ARTIFACTS}) {
            RelatedContextResponse response = assemble(maxArtifacts);
            for (RankedResource row : response.rankedResources()) {
                assertThat(row.whyRelated())
                        .as("the :450 fallback is dead: %s at maxArtifacts=%d", row.artifactId(),
                                maxArtifacts)
                        .noneMatch(w -> w.startsWith(FALLBACK_PREFIX));
            }
        }
    }

    // ── the two facts the cells findings cite, asserted rather than typed in ────────────────────

    @Test
    void everyRelationshipPathIsASingleHopWithPathLengthOne() {
        RelatedContextResponse response = assemble(MetamorphicMeasure.CAPSET_MAX_ARTIFACTS);
        assertThat(response.relationshipPaths())
                .as("the fixture must emit paths, or this proves nothing")
                .isNotEmpty();

        for (RelationshipPath path : response.relationshipPaths()) {
            // RelatedContextAssembler:504-506 emits List.of(hop) with pathLength hardcoded to 1, so
            // the record's multi-hop shape is never exercised and no hop distance is recoverable from
            // relationshipPaths. This backs findings.pathLengthHardcoded.
            assertThat(path.pathLength()).isEqualTo(1);
            assertThat(path.path()).hasSize(1);
        }
    }

    @Test
    void minHopIsComputedForRankingAndNeverPublishedOnAWireRecord() {
        // It exists on the internal candidate and drives the comparator
        // (RelatedContextScorer:69, :89) ...
        RelatedContextCandidate candidate = new RelatedContextCandidate(
                MetamorphicFixtures.artifact("java.method:a.x", "java.method"), false, 3);
        assertThat(candidate.minHop()).isEqualTo(3);
        candidate.observeHop(2);
        assertThat(candidate.minHop()).isEqualTo(2);

        // ... and appears on no served record. This backs findings.minHopDiscarded, and is why the
        // published depth is a lower bound rather than a distance.
        assertThat(componentNames(RankedResource.class)).doesNotContain("minHop");
        assertThat(componentNames(RelatedContextResponse.class)).doesNotContain("minHop");
        assertThat(componentNames(RelationshipPath.class)).doesNotContain("minHop");
        assertThat(componentNames(PathHop.class)).doesNotContain("minHop");
    }

    private static List<String> componentNames(Class<?> record) {
        return java.util.Arrays.stream(record.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toList();
    }
}
