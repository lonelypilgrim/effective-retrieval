package io.effective.retrieval.core.runtime.service.search;

import static io.effective.retrieval.core.runtime.service.search.TieBreakFixtures.seed;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 343 — GOLDEN A (form) and GOLDEN B (must/may) on the SECOND flagship walk: {@code
 * search_artifacts} graph expansion.
 *
 * <h2>Why this is not a copy of the impact golden</h2>
 *
 * <p>Expansion and impact are different walks. Expansion never touches {@code PolymorphicCallerUnion} — it
 * calls the scoped 4-arg walk directly with {@code SCOPED_LINK_TYPES} — so a policy threaded into the union
 * and not into the scoped overload would pass every impact golden and fail every case here. Sharing one
 * golden across the two surfaces would have hidden exactly that.
 *
 * <h2>The coupling loop (contract §8, PI-5)</h2>
 *
 * <p>The reranker counts distinct {@code (seed, linkType, candidate)} triples by RE-READING the snapshot's
 * reverse edges, under a comment claiming it "reads the same edges the walk read". A walk-side edge gate
 * that is not mirrored there makes that comment false. But mirroring it wrongly is the subtler defect:
 * a {@code "must".equals(...)} reimplementation in the coupling loop would drop UNLABELLED and
 * ONE-KEY-ONLY triples from {@code couplingDegree} while every labelled-triple assertion still passed.
 * Those rows are asserted here, on the one loop SC-010's traversal matrix does not cover.
 */
class CallsFacetExpansionGoldenTest {

    private static final String SEED = "java.class:Seed";

    private final GraphExpansionReranker reranker = new GraphExpansionReranker(new GraphTraversalService());
    private final TieBreakRule coupling = new SubjectCouplingTieBreak();

    private static RetrievalControls base() {
        return RetrievalControls.defaults().withGraphExpand(true);
    }

    // ---- GOLDEN A — the FORM axis ---------------------------------------------------------------

    @Test
    @DisplayName("Golden A: the appendix keeps direct callers and drops the method-ref caller")
    void goldenAFormDefault() {
        GraphSnapshot snapshot = mixedSnapshot();

        assertThat(ids(expand(snapshot, base())))
                .as("bytecode-recovered direct callers survive; the method-ref caller does not")
                .contains("java.class:DirectCaller", "java.class:MintCaller")
                .doesNotContain("java.class:MethodRefCaller");
    }

    @Test
    @DisplayName("Golden A witness: includeMentions restores the method-ref caller at IDENTICAL bounds")
    void goldenAFormWidenedWitness() {
        GraphSnapshot snapshot = mixedSnapshot();

        // Same seed, same scope, same controls except the one flag. Without this the absence above would
        // pass with the filter deleted, because nothing would prove the edge was ever reachable.
        assertThat(ids(expand(snapshot, base().withIncludeMentions(true))))
                .contains("java.class:MethodRefCaller", "java.class:DirectCaller", "java.class:MintCaller");
    }

    // ---- GOLDEN B — the MUST/MAY axis ------------------------------------------------------------

    @Test
    @DisplayName("Golden B: the appendix drops the declaring-class-fallback caller")
    void goldenBBandDefault() {
        GraphSnapshot snapshot = mixedSnapshot();

        assertThat(ids(expand(snapshot, base())))
                .doesNotContain("java.class:FallbackCaller")
                .contains("java.class:MintCaller");
    }

    @Test
    @DisplayName("Golden B witness: includeMay restores the fallback caller at IDENTICAL bounds")
    void goldenBBandWidenedWitness() {
        GraphSnapshot snapshot = mixedSnapshot();

        assertThat(ids(expand(snapshot, base().withIncludeMay(true))))
                .contains("java.class:FallbackCaller", "java.class:MintCaller");
    }

    @Test
    @DisplayName("the two axes stay independent on the expansion surface too (FR-007)")
    void axesAreIndependentOnExpansion() {
        GraphSnapshot snapshot = mixedSnapshot();

        assertThat(ids(expand(snapshot, base().withIncludeMentions(true))))
                .contains("java.class:MethodRefCaller").doesNotContain("java.class:FallbackCaller");
        assertThat(ids(expand(snapshot, base().withIncludeMay(true))))
                .contains("java.class:FallbackCaller").doesNotContain("java.class:MethodRefCaller");
    }

    // ---- SC-010 fail-open on the expansion walk -------------------------------------------------

    @Test
    @DisplayName("SC-010: unlabelled and one-key-only callers survive the default appendix")
    void unlabelledAndOneKeyOnlyCallersSurvive() {
        GraphSnapshot snapshot = mixedSnapshot();

        assertThat(ids(expand(snapshot, base())))
                .contains("java.class:UnlabelledCaller", "java.class:FormOnlyCaller",
                        "java.class:BandOnlyCaller");
    }

    // ---- the coupling loop (contract §8) ---------------------------------------------------------

    @Test
    @DisplayName("coupling: a `may` calls triple does NOT count at default, and DOES under includeMay")
    void couplingLoopMirrorsTheWalk() {
        // `Both` qualifies as a candidate through `injects` (a type the facet policy never consults) and is
        // ADDITIONALLY joined to the seed by a `may` calls edge. At default that calls triple must not
        // count, so Both has degree 1 and ties with the plain degree-1 caller — alphabetical order decides.
        // Under includeMay the calls triple counts, Both reaches degree 2, and it sorts FIRST.
        //
        // If the coupling loop were left unmirrored, `Both` would be degree 2 at DEFAULT too and the two
        // orderings below would be identical — which is the silent divergence the loop's own honesty block
        // was written to prevent.
        GraphSnapshot snapshot = snapshot(
                labelled("java.class:zBoth", SEED, "injects", null, null),
                labelled("java.class:zBoth", SEED, "calls", "direct", "may"),
                labelled("java.class:aPlain", SEED, "calls", "direct", "must"));

        assertThat(ids(expand(snapshot, base())))
                .as("degree 1 vs degree 1 at default — alphabetical")
                .containsExactly("java.class:aPlain", "java.class:zBoth");
        assertThat(ids(expand(snapshot, base().withIncludeMay(true))))
                .as("degree 2 vs degree 1 under includeMay — the coupled candidate leads")
                .containsExactly("java.class:zBoth", "java.class:aPlain");
    }

    @Test
    @DisplayName("PI-5 coupling: an UNLABELLED calls triple still counts at default")
    void couplingLoopFailsOpenOnUnlabelledTriples() {
        // The defect this catches: a `"must".equals(field)` reimplementation inside the coupling loop.
        // It drops unlabelled triples from couplingDegree while every LABELLED assertion above still
        // passes — SC-010's traversal matrix does not reach this loop, so nothing else would notice.
        GraphSnapshot snapshot = snapshot(
                labelled("java.class:zBoth", SEED, "injects", null, null),
                labelled("java.class:zBoth", SEED, "calls", null, null),
                labelled("java.class:aPlain", SEED, "calls", "direct", "must"));

        assertThat(ids(expand(snapshot, base())))
                .as("the unlabelled calls triple counts, so zBoth is degree 2 and leads despite sorting last")
                .containsExactly("java.class:zBoth", "java.class:aPlain");
        // The widen-ON witness at identical bounds: unchanged, because nothing was being filtered.
        assertThat(ids(expand(snapshot, base().withIncludeMentions(true).withIncludeMay(true))))
                .containsExactly("java.class:zBoth", "java.class:aPlain");
    }

    @Test
    @DisplayName("PI-5 coupling: a FORM-ONLY labelled calls triple still counts at default")
    void couplingLoopFailsOpenOnFormOnlyTriples() {
        GraphSnapshot snapshot = snapshot(
                labelled("java.class:zBoth", SEED, "injects", null, null),
                labelled("java.class:zBoth", SEED, "calls", "direct", null),
                labelled("java.class:aPlain", SEED, "calls", "direct", "must"));

        assertThat(ids(expand(snapshot, base())))
                .as("labelled on form only ⇒ unlabelled on the band axis ⇒ counted")
                .containsExactly("java.class:zBoth", "java.class:aPlain");
    }

    @Test
    @DisplayName("PI-5 coupling: a BAND-ONLY labelled calls triple still counts at default")
    void couplingLoopFailsOpenOnBandOnlyTriples() {
        GraphSnapshot snapshot = snapshot(
                labelled("java.class:zBoth", SEED, "injects", null, null),
                labelled("java.class:zBoth", SEED, "calls", null, "must"),
                labelled("java.class:aPlain", SEED, "calls", "direct", "must"));

        assertThat(ids(expand(snapshot, base())))
                .as("labelled on the band only ⇒ unlabelled on the form axis ⇒ counted")
                .containsExactly("java.class:zBoth", "java.class:aPlain");
    }

    @Test
    @DisplayName("PI-5 coupling: a `method-ref` calls triple does NOT count at default")
    void couplingLoopDropsMethodRefTriples() {
        GraphSnapshot snapshot = snapshot(
                labelled("java.class:zBoth", SEED, "injects", null, null),
                labelled("java.class:zBoth", SEED, "calls", "method-ref", "must"),
                labelled("java.class:aPlain", SEED, "calls", "direct", "must"));

        assertThat(ids(expand(snapshot, base())))
                .as("the form axis applies to the coupling loop as well as to the walk")
                .containsExactly("java.class:aPlain", "java.class:zBoth");
        assertThat(ids(expand(snapshot, base().withIncludeMentions(true))))
                .as("widen-ON witness at identical bounds")
                .containsExactly("java.class:zBoth", "java.class:aPlain");
    }

    @Test
    @DisplayName("a non-`calls` triple is never gated, whatever fields it carries")
    void nonCallsTriplesAreNeverGated() {
        // The `injects` edge below deliberately carries facet-shaped values. A predicate that read the
        // FIELDS before checking the link TYPE would drop it from the coupling count.
        GraphSnapshot snapshot = snapshot(
                labelled("java.class:zBoth", SEED, "injects", "method-ref", "may"),
                labelled("java.class:zBoth", SEED, "calls", "direct", "must"),
                labelled("java.class:aPlain", SEED, "calls", "direct", "must"));

        assertThat(ids(expand(snapshot, base())))
                .containsExactly("java.class:zBoth", "java.class:aPlain");
    }

    // ---- fixture ---------------------------------------------------------------------------------

    private List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private List<RankedResult> expand(GraphSnapshot snapshot, RetrievalControls controls) {
        List<RankedResult> seeds = List.of(seed(SEED, 1.0));
        return reranker.expandWithProvenance(seeds, seeds, Set.of(), null, snapshot, controls, List.of(),
                coupling).rows();
    }

    /** One seed, one caller per facet shape — all at depth 1, so only the filter can explain an absence. */
    private static GraphSnapshot mixedSnapshot() {
        return snapshot(
                labelled("java.class:DirectCaller", SEED, "calls", "direct", "must"),
                labelled("java.class:MintCaller", SEED, "calls", "direct", "must"),
                labelled("java.class:MethodRefCaller", SEED, "calls", "method-ref", "must"),
                labelled("java.class:FallbackCaller", SEED, "calls", "direct", "may"),
                labelled("java.class:UnlabelledCaller", SEED, "calls", null, null),
                labelled("java.class:FormOnlyCaller", SEED, "calls", "direct", null),
                labelled("java.class:BandOnlyCaller", SEED, "calls", null, "must"));
    }

    private static Link labelled(String source, String target, String type, String form, String band) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("callKind", "method");
        if (form != null) {
            fields.put("invocationForm", form);
        }
        if (band != null) {
            fields.put("targetResolution", band);
        }
        Evidence ev = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target, "fixture",
                Confidence.EXACT);
        return new Link(source + "|" + type + "|" + target, source, target, type, Confidence.EXACT,
                "fixture", Map.copyOf(fields), "test", "generation-1", List.of(ev));
    }

    private static GraphSnapshot snapshot(Link... links) {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        for (Link l : links) {
            artifacts.computeIfAbsent(l.sourceId(), TieBreakFixtures::artifact);
            artifacts.computeIfAbsent(l.targetId(), TieBreakFixtures::artifact);
        }
        return new GraphSnapshotStore().build("generation-1", "generation-1",
                new ArrayList<>(artifacts.values()), List.of(links));
    }
}
