package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 336 (FR-014 / FR-015 / FR-016) — {@code related.seed_suppressed} and the four empty-packet
 * message combinations, per {@code contracts/seed-suppressed-diagnostic.md}.
 *
 * <p><b>Messages are asserted in full, never by substring</b> — 335's rule, for the reason 335 gave: a
 * diagnostic whose text can drift is one an agent cannot rely on, and this project has already shipped two
 * vocabularies for one concept. The two unsuppressed low-signal strings are asserted <i>verbatim
 * unchanged</i> because FR-004's byte identity depends on them.
 *
 * <p><b>Two predicates, deliberately different, never collapsed.</b> FR-014 fires when the candidate list
 * changed at all (membership or order). FR-016 fires only when the change displaced something the seed loop
 * would have accepted. A drop below the selectable prefix satisfies the first and not the second — so a
 * packet can carry the disclosure while its empty-packet wording correctly says nothing about suppression.
 */
class RelatedContextSeedSuppressionTest {

    private static final String GEN = "gen-336-suppression";
    private static final String CODE = "related.seed_suppressed";

    private static final String METHOD_A = "java.method:a.Foo#load()";
    private static final String METHOD_B = "java.method:a.Bar#load()";
    private static final String METHOD_C = "java.method:a.Baz#load()";
    private static final String METHOD_D = "java.method:a.Qux#load()";
    private static final String TEST_E = "test.junit.method:a.FooTest#load()";
    private static final String GHOST = "java.method:a.Ghost#missing()";

    // ===============================================================================================
    // FR-014 — the four predicate rows. Each is independently failable.
    // ===============================================================================================

    @Test
    void aDropFiresTheDisclosureWithBothQuantities() {
        RelatedContextResponse r = assemble(
                hits(rows(METHOD_B), rows(METHOD_A, METHOD_B), 1, false), Map.of(METHOD_A, "java.method",
                        METHOD_B, "java.method"), request("load foo"));

        assertThat(codes(r, CODE)).hasSize(1);
        assertThat(message(r, CODE)).isEqualTo(
                "Seed discovery applied retrieval suppression: 133 dropped 1 rows; 296 role demotion did"
                        + " not reorder the list.");
    }

    @Test
    void aRoleDemotionFiresItEvenThoughNothingWasDropped() {
        // droppedCount is 0 here. A `droppedCount > 0` predicate would report NOTHING for this run, even
        // though the reorder can push a row out of the three-seed window — which is precisely why the
        // predicate is the disjunction and the message carries both quantities.
        RelatedContextResponse r = assemble(
                hits(rows(METHOD_B, METHOD_A), rows(METHOD_A, METHOD_B), 0, true),
                Map.of(METHOD_A, "java.method", METHOD_B, "java.method"), request("load foo"));

        assertThat(codes(r, CODE)).hasSize(1);
        assertThat(message(r, CODE)).isEqualTo(
                "Seed discovery applied retrieval suppression: 133 dropped 0 rows; 296 role demotion"
                        + " reordered the list.");
    }

    /**
     * The fourth FR-014 row — a confidence recap with no drop and no reorder — is deliberately NOT tested
     * here. At this seam it is the same input as an unchanged list ({@code droppedCount == 0},
     * {@code roleDemotionReordered == false}), so a second test would assert one behaviour under a renamed
     * input. The recap is discriminated where it is actually observable: at the policy seam, by
     * {@code SeedSearchWindowTest#anIdentityAnchoredListIsNotMateriallyChangedEvenWhenConfidenceIsRecapped},
     * which feeds a real identity-anchored list and asserts the policy reports no material change.
     */
    @Test
    void anUnchangedListDoesNotFireIt() {
        RelatedContextResponse r = assemble(
                RelatedContextAssembler.SeedSearchHits.passThrough(rows(METHOD_A)),
                Map.of(METHOD_A, "java.method"), request("load foo"));

        assertThat(codes(r, CODE)).isEmpty();
    }

    @Test
    void suppliedSeedsSkipTheSearchSoNothingIsDisclosed() {
        RelatedContextResponse r = assemble(
                hits(rows(METHOD_B), rows(METHOD_A, METHOD_B), 1, false),
                Map.of(METHOD_A, "java.method", METHOD_B, "java.method"),
                RelatedContextRequest.builder("load foo").seedArtifactIds(List.of(METHOD_A)).build());

        assertThat(codes(r, CODE))
                .as("the seed search never ran, so there is no suppression to report")
                .isEmpty();
    }

    // ===============================================================================================
    // FR-016 — the disclosure predicate and the emptiness predicate are NOT the same bit.
    // ===============================================================================================

    @Test
    void aBelowWindowDropIsDisclosedButChangesNoAnchor() {
        // Four selectable rows; the fourth is dropped. The seed loop breaks at three, so the packet's
        // anchors are identical — the list changed, the anchors did not.
        RelatedContextResponse r = assemble(
                hits(rows(METHOD_A, METHOD_B, METHOD_C), rows(METHOD_A, METHOD_B, METHOD_C, METHOD_D), 1,
                        false),
                Map.of(METHOD_A, "java.method", METHOD_B, "java.method", METHOD_C, "java.method",
                        METHOD_D, "java.method"),
                request("load foo"));

        assertThat(seedIds(r))
                .as("the drop was below the three-seed window, so every anchor survives")
                .containsExactly(METHOD_A, METHOD_B, METHOD_C);
        assertThat(codes(r, CODE))
                .as("but it is still disclosed: the list the packet was drawn from was filtered")
                .hasSize(1);
    }

    @Test
    void anEmptyPacketWhoseDropsWereAllUnselectableDoesNotBlameSuppression() {
        // TQ-007 (h2). Both rows are unresolvable ids, so neither could ever have anchored the packet. The
        // policy dropped one of them: the list changed (FR-014 fires) but nothing selectable was displaced
        // (FR-016 does not), and the empty-packet wording must therefore stay the unsuppressed one.
        RelatedContextResponse r = assemble(
                hits(rows(GHOST), rows(GHOST, "java.method:a.Ghost#other()"), 1, false),
                Map.of(METHOD_A, "java.method"), request("zzznothingmatches"));

        assertThat(seedIds(r)).isEmpty();
        assertThat(codes(r, CODE)).hasSize(1);
        assertThat(uncertaintyMessage(r))
                .isEqualTo("No typed seed matched the prompt; packet is empty or near-empty.");
        assertThat(message(r, "related.low_signal"))
                .isEqualTo("No typed artifact matched; returning an honest empty packet.");
    }

    @Test
    void anEmptyPacketWithBothCausesNamesBothAndClaimsNeitherIsTheOnlyOne() {
        // TQ-007 (h1), the mixed case. Suppression removed the one selectable row; the survivor is an
        // excluded kind, so it could not anchor either. Both causes applied, and the claim is worded so it
        // stays true without asserting that suppression was the whole story.
        RelatedContextResponse r = assemble(
                hits(rows(TEST_E), rows(METHOD_A, TEST_E), 1, false),
                Map.of(METHOD_A, "java.method", TEST_E, "test.junit.method"),
                RelatedContextRequest.builder("load foo")
                        .excludedKinds(List.of("test.junit.method")).build());

        assertThat(seedIds(r)).isEmpty();
        assertThat(uncertaintyMessage(r)).isEqualTo(
                "Typed artifacts matched and at least one of the eligible kinds was removed by retrieval"
                        + " suppression within the searched window; no eligible seed remained; packet is"
                        + " empty or near-empty.");
        assertThat(message(r, "related.low_signal")).isEqualTo(
                "Typed artifacts matched and at least one of the eligible kinds was removed by retrieval"
                        + " suppression within the searched window; no eligible seed remained. Returning an"
                        + " honest empty packet. The narrowing is described in related.seed_kind_narrowed."
                        + " The suppression is described in related.seed_suppressed.");
        assertThat(codes(r, CODE)).hasSize(1);
        assertThat(codes(r, "related.seed_kind_narrowed"))
                .as("both cross-referenced codes must be present, not just the wording that names them")
                .hasSize(1);
    }

    // ===============================================================================================
    // FR-015 — all four combinations. Cases 1 and 2 are byte-identical to the pre-336 build.
    // ===============================================================================================

    @Test
    void emptyWithNeitherCauseKeepsTheOriginalStringsVerbatim() {
        RelatedContextResponse r = assemble(
                RelatedContextAssembler.SeedSearchHits.passThrough(List.of()),
                Map.of(METHOD_A, "java.method"), request("zzznothingmatches"));

        assertThat(uncertaintyMessage(r))
                .isEqualTo("No typed seed matched the prompt; packet is empty or near-empty.");
        assertThat(message(r, "related.low_signal"))
                .isEqualTo("No typed artifact matched; returning an honest empty packet.");
    }

    @Test
    void emptyWithNarrowingOnlyKeepsThe335StringsVerbatim() {
        RelatedContextResponse r = assemble(
                RelatedContextAssembler.SeedSearchHits.passThrough(List.of()),
                Map.of(METHOD_A, "java.method"),
                RelatedContextRequest.builder("load foo").allowedKinds(List.of("spring.bean")).build());

        assertThat(uncertaintyMessage(r)).isEqualTo(
                "No typed seed of the eligible kinds matched the prompt within the searched window; packet"
                        + " is empty or near-empty.");
        assertThat(message(r, "related.low_signal")).isEqualTo(
                "No typed artifact matched under the kind narrowing in force; returning an honest empty"
                        + " packet. The narrowing is described in related.seed_kind_narrowed.");
    }

    @Test
    void emptyWithSuppressionOnlySaysSoWithoutOverclaiming() {
        RelatedContextResponse r = assemble(
                hits(List.of(), rows(METHOD_A), 1, false), Map.of(METHOD_A, "java.method"),
                request("load foo"));

        assertThat(uncertaintyMessage(r)).isEqualTo(
                "Typed artifacts matched the prompt and at least one was removed by retrieval suppression;"
                        + " no eligible seed remained; packet is empty or near-empty.");
        assertThat(message(r, "related.low_signal")).isEqualTo(
                "Typed artifacts matched the prompt and at least one was removed by retrieval suppression;"
                        + " no eligible seed remained. Returning an honest empty packet. The suppression is"
                        + " described in related.seed_suppressed.");
        assertThat(codes(r, CODE))
                .as("the sentence above points the agent at a code, so that code must actually be there —"
                        + " a cross-reference to a diagnostic the packet does not carry is a dead end")
                .hasSize(1);
    }

    // ===============================================================================================
    // FR-012 — a graph neighbour in the packet body is not a graph ANCHOR.
    // ===============================================================================================

    @Test
    void aGraphNeighbourInThePacketIsNotAnAnchor() {
        // ROADMAP #122 asked whether a packet may anchor on a graph-derived row; this feature settles that
        // NO. The packet body has always contained graph neighbours — the assembler expands <=2 hops from
        // its seeds — so a test that only checked packet MEMBERSHIP would report "graph rows are in the
        // packet" and prove nothing about anchoring. The distinction is the seed set.
        List<Artifact> artifacts = List.of(artifact(METHOD_A, "java.method"), artifact(METHOD_B,
                "java.method"));
        GraphSnapshot snapshot = new GraphSnapshotStore().build(GEN, GEN, artifacts,
                List.of(new io.effective.retrieval.core.api.model.Link("l1", METHOD_A, METHOD_B, "calls",
                        Confidence.EXACT, "calls from " + METHOD_A, Map.of(), "java-source", GEN,
                        List.of(new Evidence("java-source", "src/x.java", 1, 2, "c", "call",
                                Confidence.EXACT)))));

        RelatedContextResponse r = new RelatedContextAssembler(
                (q, max, kinds) -> RelatedContextAssembler.SeedSearchHits.passThrough(rows(METHOD_A)),
                snapshot, null, new RelatedExpansionPolicy(), GEN, "index:" + GEN + ":" + GEN, "FRESH")
                .assemble(request("load foo"));

        assertThat(r.rankedResources()).extracting(RankedResource::artifactId)
                .as("the neighbour reached by the calls edge IS in the packet body")
                .contains(METHOD_B);
        assertThat(seedIds(r))
                .as("but only the searched row anchored it; the graph-reached row is not a seed")
                .containsExactly(METHOD_A);
    }

    // ===============================================================================================
    // fixture
    // ===============================================================================================

    private static RelatedContextRequest request(String prompt) {
        return RelatedContextRequest.builder(prompt).build();
    }

    private static List<RankedResult> rows(String... ids) {
        List<RankedResult> rows = new ArrayList<>();
        int rank = 1;
        for (String id : ids) {
            rows.add(RankedResult.exact(id, id, rank++));
        }
        return rows;
    }

    private static RelatedContextAssembler.SeedSearchHits hits(List<RankedResult> post,
            List<RankedResult> pre, int droppedCount, boolean roleDemotionReordered) {
        return new RelatedContextAssembler.SeedSearchHits(post, pre, droppedCount, roleDemotionReordered);
    }

    private static RelatedContextResponse assemble(RelatedContextAssembler.SeedSearchHits searchHits,
            Map<String, String> kindById, RelatedContextRequest request) {
        List<Artifact> artifacts = new ArrayList<>();
        Map<String, String> ordered = new LinkedHashMap<>(kindById);
        ordered.forEach((id, kind) -> artifacts.add(artifact(id, kind)));
        GraphSnapshot snapshot = new GraphSnapshotStore().build(GEN, GEN, artifacts, List.of());
        return new RelatedContextAssembler((q, max, kinds) -> searchHits, snapshot, null,
                new RelatedExpansionPolicy(), GEN, "index:" + GEN + ":" + GEN, "FRESH").assemble(request);
    }

    private static Artifact artifact(String id, String kind) {
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, id, "summary", "", "src/x.java", Map.of(),
                "java-source", GEN,
                List.of(new Evidence("java-source", "src/x.java", 1, 2, "c", "declaration",
                        Confidence.EXACT)));
    }

    private static List<String> seedIds(RelatedContextResponse r) {
        return r.rankedResources().stream()
                .filter(x -> x.whyRelated().contains("Discovered seed matching the prompt."))
                .map(RankedResource::artifactId)
                .toList();
    }

    private static List<DiagnosticNote> codes(RelatedContextResponse r, String code) {
        return r.diagnostics().stream().filter(d -> d.code().equals(code)).toList();
    }

    private static String message(RelatedContextResponse r, String code) {
        return codes(r, code).getFirst().message();
    }

    private static String uncertaintyMessage(RelatedContextResponse r) {
        return r.uncertainty().stream().filter(u -> u.code().equals("low_signal")).findFirst()
                .orElseThrow().message();
    }
}
