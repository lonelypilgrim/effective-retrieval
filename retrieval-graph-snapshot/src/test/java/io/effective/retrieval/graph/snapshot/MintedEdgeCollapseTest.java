package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

/**
 * Feature 243 (FR-008/FR-015, plan-critique C1): the same-pair collapse-collision invariant lives at the
 * graph-snapshot builder (dedup key {@code sourceId|type|targetId} — line dropped), NOT at the call
 * extractor (which returns the pre-merge link multiset). A minted {@code INFERRED bytecode-minted} edge
 * sharing a pair with a {@code HEURISTIC} edge at a DIFFERENT line collapses to ONE graph edge: the
 * max-confidence (minted) survivor with unioned evidence — correct de-noising, not a duplicate. This test
 * pins the behavior 243's minting relies on; it uses only the model + snapshot builder (no plugin types).
 */
class MintedEdgeCollapseTest {

    private static final String SRC = "java.method:com.ex.Caller#run()";
    private static final String TGT = "java.method:com.ex.Base#greet()";

    @Test
    void samePairMintedAndHeuristicCollapseToOneEdgeWithMintedSurvivor() {
        Link heuristic = link(SRC + ":calls:" + TGT + ":L10", SRC, TGT, Confidence.HEURISTIC,
                "declaring-class-fallback", 10);
        Link minted = link(SRC + ":calls:" + TGT + ":L20", SRC, TGT, Confidence.INFERRED,
                "bytecode-minted", 20);

        InMemoryGraphSnapshot snapshot = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen").graphGenerationId("gen")
                .addArtifact(node(SRC)).addArtifact(node(TGT))
                .addLink(heuristic).addLink(minted)
                .build();

        List<Link> from = linksFrom(snapshot, SRC);
        assertThat(from).hasSize(1);
        Link survivor = from.get(0);
        assertThat(survivor.targetId()).isEqualTo(TGT);
        assertThat(survivor.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(survivor.fields()).containsEntry("targetPrecision", "bytecode-minted");
        // Evidence is unioned across the collapsed records (both call-site lines preserved).
        assertThat(survivor.evidence()).extracting(Evidence::lineStart).containsExactlyInAnyOrder(10, 20);
    }

    @Test
    void samePairConfirmedExactAndMintedInferredCollapseToConfirmedExactSurvivor() {
        // CG3 (275, T004a/D4): post-CG3 a bytecode-CONFIRMED edge is EXACT (precedence 3); a 243 minted edge
        // is INFERRED (precedence 2). For the SAME pair at different lines they collapse to ONE edge whose
        // winner is now the confirmed EXACT edge (precedences no longer tie). Evidence is unioned, and the
        // surviving precision label is the confirmed one (the merge winner is deterministic by precedence,
        // not by canonical line order, once the confidences differ).
        Link confirmed = link(SRC + ":calls:" + TGT + ":L10", SRC, TGT, Confidence.EXACT,
                "bytecode-confirmed", 10);
        Link minted = link(SRC + ":calls:" + TGT + ":L20", SRC, TGT, Confidence.INFERRED,
                "bytecode-minted", 20);

        InMemoryGraphSnapshot snapshot = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen").graphGenerationId("gen")
                .addArtifact(node(SRC)).addArtifact(node(TGT))
                .addLink(confirmed).addLink(minted)
                .build();

        List<Link> from = linksFrom(snapshot, SRC);
        assertThat(from).hasSize(1);
        Link survivor = from.get(0);
        assertThat(survivor.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(survivor.evidence()).extracting(Evidence::lineStart).containsExactlyInAnyOrder(10, 20);
        assertThat(survivor.fields()).containsEntry("targetPrecision", "bytecode-confirmed");
    }

    @Test
    void samePairConfirmedExactAndHeuristicCollapseToConfirmedExactSurvivor() {
        // CG3 (275, T004a/D4 — the headline merge case): a caller with two call sites to the SAME target,
        // one heuristic-resolved and one bytecode-confirmed (EXACT), collapses to ONE calls edge whose winner
        // is the confirmed EXACT edge (precedence 3 > HEURISTIC 1). The more-trustworthy resolution wins;
        // evidence is unioned. This is an INTENDED FR-013 change (was a ≤INFERRED max pre-CG3).
        Link heuristic = link(SRC + ":calls:" + TGT + ":L10", SRC, TGT, Confidence.HEURISTIC,
                "declaring-class-fallback", 10);
        Link confirmed = link(SRC + ":calls:" + TGT + ":L20", SRC, TGT, Confidence.EXACT,
                "bytecode-confirmed", 20);

        InMemoryGraphSnapshot snapshot = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen").graphGenerationId("gen")
                .addArtifact(node(SRC)).addArtifact(node(TGT))
                .addLink(heuristic).addLink(confirmed)
                .build();

        List<Link> from = linksFrom(snapshot, SRC);
        assertThat(from).hasSize(1);
        Link survivor = from.get(0);
        assertThat(survivor.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(survivor.fields()).containsEntry("targetPrecision", "bytecode-confirmed");
        assertThat(survivor.evidence()).extracting(Evidence::lineStart).containsExactlyInAnyOrder(10, 20);
    }

    @Test
    void samePairHeuristicAndInferredMergeWinnerIsUnchangedInertControl() {
        // CG3 (275, T004a inert control): two non-confirmed edges {HEURISTIC, INFERRED} for the same pair
        // collapse exactly as pre-CG3 — the INFERRED edge (precedence 2 > HEURISTIC 1) wins, label unchanged.
        // CG3 touches nothing on this path (no confirmed edge present).
        Link heuristic = link(SRC + ":calls:" + TGT + ":L10", SRC, TGT, Confidence.HEURISTIC,
                "declaring-class-fallback", 10);
        Link inferred = link(SRC + ":calls:" + TGT + ":L20", SRC, TGT, Confidence.INFERRED,
                "exact-member", 20);

        InMemoryGraphSnapshot snapshot = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen").graphGenerationId("gen")
                .addArtifact(node(SRC)).addArtifact(node(TGT))
                .addLink(heuristic).addLink(inferred)
                .build();

        List<Link> from = linksFrom(snapshot, SRC);
        assertThat(from).hasSize(1);
        Link survivor = from.get(0);
        assertThat(survivor.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(survivor.fields()).containsEntry("targetPrecision", "exact-member");
        assertThat(survivor.evidence()).extracting(Evidence::lineStart).containsExactlyInAnyOrder(10, 20);
    }

    @Test
    void differentTargetPairsRemainDistinctEdges() {
        String tgt2 = "java.method:com.ex.Base#bye()";
        InMemoryGraphSnapshot snapshot = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen").graphGenerationId("gen")
                .addArtifact(node(SRC)).addArtifact(node(TGT)).addArtifact(node(tgt2))
                .addLink(link(SRC + ":calls:" + TGT + ":L20", SRC, TGT, Confidence.INFERRED,
                        "bytecode-minted", 20))
                .addLink(link(SRC + ":calls:" + tgt2 + ":L21", SRC, tgt2, Confidence.HEURISTIC,
                        "declaring-class-fallback", 21))
                .build();

        assertThat(linksFrom(snapshot, SRC)).hasSize(2);
    }

    private static List<Link> linksFrom(InMemoryGraphSnapshot snapshot, String id) {
        return StreamSupport.stream(snapshot.linksFrom(id).spliterator(), false).toList();
    }

    private static Link link(String id, String src, String tgt, Confidence c, String precision, int line) {
        Evidence ev = new Evidence("java-source", "com/ex/Caller.java", line, line, "a.greet()", "r", c);
        return new Link(id, src, tgt, "calls", c, "reason",
                Map.of("targetPrecision", precision, "resolutionStrategy", precision), "java-source", "gen",
                List.of(ev));
    }

    private static Artifact node(String id) {
        return new Artifact(id, "java.method", "root", "n", id, "s", "", null, Map.of(), "test", "gen",
                List.of(new Evidence("test", "X.java", 1, 1, "x", "r", Confidence.EXACT)));
    }
}
