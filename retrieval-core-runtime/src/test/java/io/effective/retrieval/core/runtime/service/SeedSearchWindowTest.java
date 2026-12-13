package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.context.RelatedContextAssembler;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 336 (ROADMAP #122) — the seed search applies the same BM25 negative-control suppression
 * (feature 133) and message-bundle demotion (feature 296) that every served agent surface applies, and it
 * applies them <b>before</b> the {@code maxResults} window is taken.
 *
 * <p><b>Why two levels of test in one class, and why that is not duplication.</b>
 * {@link RetrievalService#applySeedSuppression} is a pure function over a constructed list, so it can pin
 * the policy's own behaviour exactly. It cannot pin <i>what list production hands it</i> — and that is the
 * whole of FR-001a. A production wiring of
 * {@code SeedSearchHits.passThrough(searchArtifacts(...))} keeps every constructed-list test in this class
 * green while violating FR-001a, because {@code searchArtifacts} windows first
 * ({@code RetrievalService:836-838}). So {@link #theWindowIsTakenAfterThePolicySoADropIsBackfilled()} runs
 * through the <b>wired service</b> against a real Lucene index instead, and it is the only test here that
 * can tell the two wirings apart.
 *
 * <p><b>The three wirings this class distinguishes</b> (recorded because an earlier draft of the task list
 * got the asymmetry backwards):
 *
 * <pre>
 *                                      in-window drop      backfill (FR-001a)
 *   no policy at all                        RED                  RED
 *   suppress AFTER .limit()                GREEN                 RED    &lt;- discriminating case
 *   suppress THEN window (shipped)         GREEN                GREEN
 * </pre>
 */
class SeedSearchWindowTest {

    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-336";

    // ===============================================================================================
    // The policy itself, over constructed lists. Exact ids; no corpus.
    // ===============================================================================================

    @Test
    void anInWindowDroppableRowIsNotASeed() {
        // No identity anchor, so feature 133's drop branch is live. "run" carries no distinctive query
        // token; "payloadHandler" carries "payload".
        List<RankedResult> raw = List.of(
                bm25("java.method:com.x.A#run()", "run"),
                bm25("java.method:com.x.B#payloadHandler()", "payloadHandler"));

        RelatedContextAssembler.SeedSearchHits hits = RetrievalService.applySeedSuppression(
                raw, "widgetronic payload", 20, RetrievalControls.defaults(),
                Bm25SuppressionPolicy.LiteralTextLookup.NONE);

        assertThat(ids(hits.postPolicyHits()))
                .as("the unsupported java.method row is dropped; the supported one survives")
                .containsExactly("java.method:com.x.B#payloadHandler()");
        assertThat(hits.droppedCount()).isEqualTo(1);
        assertThat(hits.roleDemotionReordered())
                .as("a 133 drop preserves relative order, so it is not a role-demotion reorder")
                .isFalse();
        assertThat(ids(hits.prePolicyHits()))
                .as("the pre-policy view is the counterfactual: what the pre-336 build served")
                .containsExactly("java.method:com.x.A#run()", "java.method:com.x.B#payloadHandler()");
    }

    @Test
    void aMessageBundleRowIsSunkBelowItsHigherValueCoMatch() {
        // The co-match must be one feature 296 considers higher-value: an EXACT/PROBE-phase row, or one
        // whose confidence outranks HEURISTIC. A BM25 row cannot serve, because feature 133 recaps every
        // BM25 survivor to HEURISTIC *before* the demotion runs, so it would no longer qualify by the time
        // it was consulted.
        List<RankedResult> raw = List.of(
                messageBundle("config.property:messages.payload.title"),
                probe("java.method:com.x.B#payloadHandler()", "payloadHandler"));

        RelatedContextAssembler.SeedSearchHits hits = RetrievalService.applySeedSuppression(
                raw, "widgetronic payload", 20, RetrievalControls.defaults(),
                Bm25SuppressionPolicy.LiteralTextLookup.NONE);

        assertThat(ids(hits.postPolicyHits()))
                .as("feature 296 sinks the i18n row below the code row, so the code row anchors")
                .containsExactly("java.method:com.x.B#payloadHandler()",
                        "config.property:messages.payload.title");
        assertThat(hits.droppedCount())
                .as("296 reorders without dropping — a droppedCount-only predicate would miss this entirely")
                .isZero();
        assertThat(hits.roleDemotionReordered()).isTrue();
    }

    @Test
    void aMessageBundleOnlyListIsLeftAlone() {
        // applyRoleDemotion returns its input unchanged when no higher-value co-match exists, so this is
        // the FR-004 no-op class and NOT a demonstration of 296.
        List<RankedResult> raw = List.of(
                messageBundle("config.property:messages.payload.title"),
                messageBundle("config.property:messages.payload.body"));

        RelatedContextAssembler.SeedSearchHits hits = RetrievalService.applySeedSuppression(
                raw, "widgetronic payload", 20, RetrievalControls.defaults(),
                Bm25SuppressionPolicy.LiteralTextLookup.NONE);

        assertThat(ids(hits.postPolicyHits())).containsExactlyElementsOf(ids(raw));
        assertThat(hits.droppedCount()).isZero();
        assertThat(hits.roleDemotionReordered()).isFalse();
    }

    @Test
    void anIdentityAnchoredListIsNotMateriallyChangedEvenWhenConfidenceIsRecapped() {
        // An EXACT row confers set-wide trust: 133 drops nothing and only re-bands the BM25 row's
        // confidence. Seed selection reads artifactId in rank order and never confidence, so no anchor can
        // move — which is why this must NOT count as a material change.
        List<RankedResult> raw = List.of(
                exact("java.class:com.x.Widgetronic", "Widgetronic"),
                bm25Exact("java.method:com.x.A#run()", "run"));

        RelatedContextAssembler.SeedSearchHits hits = RetrievalService.applySeedSuppression(
                raw, "widgetronic payload", 20, RetrievalControls.defaults(),
                Bm25SuppressionPolicy.LiteralTextLookup.NONE);

        assertThat(ids(hits.postPolicyHits())).containsExactlyElementsOf(ids(raw));
        assertThat(hits.droppedCount()).isZero();
        assertThat(hits.roleDemotionReordered()).isFalse();
    }

    @Test
    void anUnchangedListIsPassThroughEquivalent() {
        List<RankedResult> raw = List.of(
                bm25("java.method:com.x.B#payloadHandler()", "payloadHandler"));

        RelatedContextAssembler.SeedSearchHits hits = RetrievalService.applySeedSuppression(
                raw, "widgetronic payload", 20, RetrievalControls.defaults(),
                Bm25SuppressionPolicy.LiteralTextLookup.NONE);

        assertThat(ids(hits.postPolicyHits())).containsExactlyElementsOf(ids(raw));
        assertThat(ids(hits.prePolicyHits())).containsExactlyElementsOf(ids(raw));
        assertThat(hits.droppedCount()).isZero();
        assertThat(hits.roleDemotionReordered()).isFalse();
    }

    @Test
    void bothViewsAreWindowedToTheRequestedArity() {
        List<RankedResult> raw = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            raw.add(bm25("java.method:com.x.B" + i + "#payloadHandler()", "payloadHandler"));
        }

        RelatedContextAssembler.SeedSearchHits hits = RetrievalService.applySeedSuppression(
                raw, "widgetronic payload", 3, RetrievalControls.defaults(),
                Bm25SuppressionPolicy.LiteralTextLookup.NONE);

        assertThat(hits.postPolicyHits()).hasSize(3);
        assertThat(hits.prePolicyHits())
                .as("the pre-policy view is bounded by the same window; the candidate fetch itself is NOT "
                        + "bounded by bm25MaxCandidates, so this is the only real bound available")
                .hasSize(3);
    }

    // ===============================================================================================
    // FR-001a — the wired path. This is the only test here that can fail a suppress-after-limit build.
    // ===============================================================================================

    @Test
    void theWindowIsTakenAfterThePolicySoADropIsBackfilled() {
        // Seven BM25 candidates, no identity anchor. The six unsupported "run" rows lead; the one supported
        // row sits at position 7 — beyond the seed arity of 5 that the assembler requests.
        //
        //   suppress THEN window : the six are dropped, payloadHandler is promoted into the window and
        //                          anchors the packet.
        //   window THEN suppress : the window holds only the six droppable rows, all die, packet is empty.
        //   no policy at all     : the first three "run" rows anchor the packet.
        //
        // Three distinct outcomes, so this assertion cannot pass by accident under either wrong wiring.
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            artifacts.add(artifact("java.method:com.x.Alpha" + i + "#run()", "java.method", "run",
                    "widgetronic frobnicator payload " + i));
        }
        artifacts.add(artifact("java.method:com.x.Beta#payloadHandler()", "java.method", "payloadHandler",
                "widgetronic frobnicator extra"));

        // maxArtifacts(5) is load-bearing, not decoration. The assembler asks the port for
        // max(5, maxArtifacts) rows, and the default maxArtifacts is 25 — so at the default the whole
        // seven-row candidate list fits inside the window and suppress-after-limit becomes
        // indistinguishable from suppress-then-window. An earlier draft of this test omitted it and was
        // VACUOUS: a deliberately sabotaged suppress-after-limit build passed all eight cases. The window
        // must be narrower than the position of the surviving row, or this test proves nothing.
        RelatedContextResponse response = wiredService(artifacts)
                .assembleRelatedContext(RelatedContextRequest.builder("widgetronic payload")
                        .maxArtifacts(5).build());

        assertThat(seedIds(response))
                .as("the surviving row was outside the pre-policy window and must be backfilled into it")
                .containsExactly("java.method:com.x.Beta#payloadHandler()");
    }

    @Test
    void seedDiscoveryProducesNoGraphPhaseRow() {
        // A posture pin, not evidence: this passes on the unmodified build too. It exists so that a later
        // feature cannot grant graph-derived anchors without deleting a test that says so out loud.
        // ROADMAP #122 is settled NO on reachability — the seed port never enters AgentSearchReadModel,
        // which is the only place GraphExpansionReranker is constructed.
        List<Artifact> artifacts = List.of(
                artifact("java.method:com.x.Beta#payloadHandler()", "java.method", "payloadHandler",
                        "widgetronic frobnicator extra"));

        RelatedContextAssembler.SeedSearchHits hits =
                wiredService(artifacts).seedSearch("widgetronic payload", 20, Set.of());

        assertThat(hits.postPolicyHits()).isNotEmpty();
        assertThat(hits.postPolicyHits()).noneMatch(row -> row.matchPhase() == MatchPhase.GRAPH);
        assertThat(hits.prePolicyHits()).noneMatch(row -> row.matchPhase() == MatchPhase.GRAPH);
    }

    // ===============================================================================================
    // fixtures
    // ===============================================================================================

    private RetrievalService wiredService(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-14T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);
    }

    private static Artifact artifact(String id, String kind, String name, String searchableText) {
        return new Artifact(id, kind, "module", name, id, "summary " + name, searchableText, "src/X.java",
                Map.of(), "java-source", GEN,
                List.of(new Evidence("java-source", "src/X.java", 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static List<String> seedIds(RelatedContextResponse response) {
        List<String> ids = new ArrayList<>();
        response.rankedResources().stream()
                .filter(r -> r.whyRelated().contains("Discovered seed matching the prompt."))
                .forEach(r -> ids.add(r.artifactId()));
        return ids;
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private static RankedResult bm25(String id, String name) {
        return row(id, name, MatchPhase.BM25, Confidence.HEURISTIC, null);
    }

    private static RankedResult bm25Exact(String id, String name) {
        return row(id, name, MatchPhase.BM25, Confidence.EXACT, null);
    }

    private static RankedResult exact(String id, String name) {
        return row(id, name, MatchPhase.EXACT, Confidence.EXACT, null);
    }

    private static RankedResult probe(String id, String name) {
        return row(id, name, MatchPhase.PROBE, Confidence.EXACT, null);
    }

    private static RankedResult messageBundle(String id) {
        return row(id, "title", MatchPhase.BM25, Confidence.HEURISTIC, "message-bundle");
    }

    private static RankedResult row(String id, String name, MatchPhase phase, Confidence confidence,
            String role) {
        String kind = id.substring(0, id.indexOf(':'));
        RankedResult base = new RankedResult(id, id, name, id, phase, 1, 1.0, List.of("searchableText"),
                "src/" + name + ".java", true, "explanation", confidence, List.of(), kind, null, null, null);
        return role == null ? base : base.withRole(role);
    }
}
