package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 473 — the served-path oracle for the windowed lexical dedup (contract D6′).
 *
 * <p>The fixture is the golden {@code moat-38} shape in miniature. The query token {@code dispatch} is
 * matched by thirty short noise rows and by the subject {@code Dispatcher}, which is a lexical seed. Six
 * classes call the subject. Some of them ("weak" callers) also mention the token once in a long body, so
 * their lexical copies rank after every noise row, beyond the first page. Before 473, those weak callers
 * lost their proof-carrying GRAPH row to that buried lexical copy.
 */
class AppendixLexicalPromotionServiceTest {

    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-473";
    private static final String SUBJECT = "java.class:Dispatcher";
    private static final String IN_WINDOW_CALLER = "java.class:Noise12a";

    // ───────────────────────────── premise

    @Test
    void premiseWeakCallersRankBeyondThePageAndTheInWindowCallerInsideIt() {
        RetrievalService service = wired(fixture(Set.of(1, 2)).withInWindowCaller());

        List<String> lexical = ids(allPages(service, "dispatch", controls(100)));

        assertThat(lexical).hasSize(34);
        assertThat(lexical.indexOf(caller(1))).isGreaterThanOrEqualTo(20);
        assertThat(lexical.indexOf(caller(2))).isGreaterThanOrEqualTo(20);
        assertThat(lexical.indexOf(IN_WINDOW_CALLER)).isBetween(2, 11);
    }

    // ───────────────────────────── US1 / FR-002: the deep copy is served once, as GRAPH, in the block

    @Test
    void us1_deepLexicalCopyIsServedOnceAsGraphInTheReservedBlock() {
        RetrievalService service = wired(fixture(Set.of(1, 2)));
        RetrievalControls on = controls(12).withGraphExpand(true);

        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent("dispatch", null, null, on);

        // maxResults 12 ⇒ effectiveOffset 2, effectiveBudget 10: the reserved block starts at rank 3.
        assertThat(ids(page1.data()).subList(2, 8)).containsExactly(caller(1), caller(2), caller(3),
                caller(4), caller(5), caller(6));
        assertThat(page1.data().subList(2, 8)).allMatch(r -> r.matchPhase() == MatchPhase.GRAPH);
        RankedResult promoted = page1.data().get(2);
        assertThat(promoted.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(promoted.explanation()).contains("calls");
        assertThat(promoted.rank()).isEqualTo(3);
        // Across every page the promoted artifacts occur exactly once, and never as a lexical row.
        List<RankedResult> all = allPages(service, "dispatch", on);
        assertThat(all.stream().filter(r -> r.artifactId().equals(caller(1)))).hasSize(1)
                .allMatch(r -> r.matchPhase() == MatchPhase.GRAPH);
        assertThat(all.stream().filter(r -> r.artifactId().equals(caller(2)))).hasSize(1)
                .allMatch(r -> r.matchPhase() == MatchPhase.GRAPH);
    }

    @Test
    void us1_implExpandOnlyRowIsPromoted() {
        RetrievalService service = wired(fixture(Set.of()).withWeakImplementor());
        RetrievalControls implOnly = controls(12).withImplExpand(true).withGraphExpand(false);

        List<RankedResult> all = allPages(service, "dispatch", implOnly);

        assertThat(all.stream().filter(r -> r.artifactId().equals("java.class:Impl1"))).hasSize(1)
                .allMatch(r -> r.matchPhase() == MatchPhase.GRAPH);
        AgentNavigationResponse<RankedResult> page1 =
                service.searchArtifactsForAgent("dispatch", null, null, implOnly);
        assertThat(ids(page1.data()).subList(2, 4)).containsExactly("java.class:Impl1", "java.class:Impl2");
    }

    // ───────────────────────────── US2: nothing on the page moves, nothing appears twice

    @Test
    void us2_inWindowLexicalCopyIsNotAppended() {
        // Noise12a calls the subject AND is lexical row 6 (inside the 12-row window, but after the
        // effectiveOffset of 2). Protecting only effectiveOffset rows (variant A, mutant 2) would promote it.
        RetrievalService service = wired(fixture(Set.of(1, 2)).withInWindowCaller());
        RetrievalControls on = controls(12).withGraphExpand(true);

        List<RankedResult> all = allPages(service, "dispatch", on);

        assertThat(all.stream().filter(r -> r.artifactId().equals(IN_WINDOW_CALLER))).hasSize(1)
                .allMatch(r -> r.matchPhase() != MatchPhase.GRAPH);
        assertThat(graphIds(all)).containsExactly(caller(1), caller(2), caller(3), caller(4), caller(5),
                caller(6));
    }

    @Test
    void us2_deferredRowBeyondTheBudgetKeepsItsLexicalCopy() {
        // maxResults 4 ⇒ offset 1, budget 3. Windowed appendix: C1, C2*, C3, C4, C5*, C6 (* = deep copy).
        // C2 lands at kept position 1 < 3 ⇒ promoted. C5 lands at kept position 4 ⇒ dropped, lexical stays.
        RetrievalService service = wired(fixture(Set.of(2, 5)));
        RetrievalControls on = controls(4).withGraphExpand(true);

        List<RankedResult> all = allPages(service, "dispatch", on);

        assertThat(graphIds(all)).containsExactly(caller(1), caller(2), caller(3), caller(4), caller(6));
        assertThat(all.stream().filter(r -> r.artifactId().equals(caller(5)))).hasSize(1)
                .allMatch(r -> r.matchPhase() == MatchPhase.BM25);
        assertThat(all.stream().filter(r -> r.artifactId().equals(caller(2)))).hasSize(1)
                .allMatch(r -> r.matchPhase() == MatchPhase.GRAPH);
        // C2 is inside the reserved block (ranks 2..4); C4 and C6 trail every lexical row, as today.
        assertThat(ids(all).subList(1, 4)).containsExactly(caller(1), caller(2), caller(3));
        assertThat(ids(all).subList(all.size() - 2, all.size())).containsExactly(caller(4), caller(6));
    }

    @Test
    void us2_everyIdOnceAcrossAllPages() {
        RetrievalService service = wired(fixture(Set.of(1, 2, 5)).withInWindowCaller());

        for (int maxResults : List.of(4, 12, 20)) {
            List<RankedResult> all = allPages(service, "dispatch", controls(maxResults).withGraphExpand(true));

            assertThat(ids(all)).as("maxResults %d", maxResults).doesNotHaveDuplicates();
            assertThat(all).extracting(RankedResult::rank).as("contiguous ranks")
                    .containsExactlyElementsOf(contiguousTo(all.size()));
            // Every artifact the expansion-off request serves is still served.
            assertThat(ids(all)).containsAll(ids(allPages(service, "dispatch", controls(maxResults))));
        }
    }

    // ───────────────────────────── US3: opt-out and no-effect requests are unchanged

    @Test
    void us3_trailingServesThePreFeatureOrder() {
        RetrievalService service = wired(fixture(Set.of(1, 2)));
        RetrievalControls trailing = controls(12).withGraphExpand(true).withAppendixPlacement("trailing");

        List<RankedResult> all = allPages(service, "dispatch", trailing);

        // Under trailing every lexical row precedes the appendix, so the old rule never demoted anything:
        // C1 and C2 keep their lexical rows and get no GRAPH row, exactly as before 473.
        assertThat(graphIds(all)).containsExactly(caller(3), caller(4), caller(5), caller(6));
        assertThat(ids(all).subList(all.size() - 4, all.size()))
                .containsExactly(caller(3), caller(4), caller(5), caller(6));
        assertThat(all.stream().filter(r -> r.artifactId().equals(caller(1))))
                .singleElement().extracting(RankedResult::matchPhase).isEqualTo(MatchPhase.BM25);
        assertThat(hasDiagnostic(service, "dispatch", trailing, SearchDiagnosticCodes.TIE_BREAK_APPLIED)).isTrue();
        assertThat(tieBreak(service.searchArtifactsForAgent("dispatch", null, null, trailing)))
                .containsEntry("considered", 4);
    }

    @Test
    void us3_expansionOffIsUnchanged() {
        RetrievalService service = wired(fixture(Set.of(1, 2)));

        List<RankedResult> all = allPages(service, "dispatch", controls(12));

        assertThat(graphIds(all)).isEmpty();
        assertThat(ids(all).subList(all.size() - 2, all.size())).containsExactly(caller(1), caller(2));
    }

    @Test
    void us3_zeroPromotionRequestUsesTheControlAppendix() {
        // maxResults 4 ⇒ budget 3. The deep copies are C5 and C6, which sort after C1..C4 (pre-impl r1): in
        // the windowed selection they land at kept positions 4 and 5, so both are dropped and NOTHING is
        // promoted. The response must then be the control appendix: C1..C4 only, `considered` 4 (not 6).
        RetrievalService service = wired(fixture(Set.of(5, 6)));
        RetrievalControls on = controls(4).withGraphExpand(true);

        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent("dispatch", null, null, on);
        List<RankedResult> all = allPages(service, "dispatch", on);

        assertThat(graphIds(all)).containsExactly(caller(1), caller(2), caller(3), caller(4));
        assertThat(all.stream().filter(r -> r.artifactId().equals(caller(5))))
                .singleElement().extracting(RankedResult::matchPhase).isEqualTo(MatchPhase.BM25);
        assertThat(tieBreak(page1)).containsEntry("considered", 4).containsEntry("returned", 4);
        // Same answer as the trailing request on the same fixture, which takes the pre-473 path.
        RetrievalControls trailing = on.withAppendixPlacement("trailing");
        assertThat(graphIds(allPages(service, "dispatch", trailing))).isEqualTo(graphIds(all));
        assertThat(tieBreak(service.searchArtifactsForAgent("dispatch", null, null, trailing)))
                .isEqualTo(tieBreak(page1));
    }

    @Test
    void us3_maxResultsOnePromotesNothing() {
        RetrievalService service = wired(fixture(Set.of(1, 2)));

        List<RankedResult> all = allPages(service, "dispatch", controls(1).withGraphExpand(true));

        assertThat(graphIds(all)).containsExactly(caller(3), caller(4), caller(5), caller(6));
        assertThat(all.stream().filter(r -> r.artifactId().equals(caller(1))))
                .singleElement().extracting(RankedResult::matchPhase).isEqualTo(MatchPhase.BM25);
    }

    @Test
    void us3_shortLexicalListIsUnchanged() {
        // |L| = 33 <= maxResults 50: the window is the whole list, so nothing is deferred.
        RetrievalService service = wired(fixture(Set.of(1, 2)));

        List<RankedResult> all = allPages(service, "dispatch", controls(50).withGraphExpand(true));

        assertThat(graphIds(all)).containsExactly(caller(3), caller(4), caller(5), caller(6));
    }

    // ───────────────────────────── US4: filters, counters, cursor

    @Test
    void us4_phaseFilterGraphKeepsTheLexicalCopy() {
        // FR-002(b), mutant 4: promoting C1 would remove its lexical copy, and the filter would then remove
        // the GRAPH copy too.
        RetrievalService service = wired(fixture(Set.of(1, 2)));
        RetrievalControls noGraph = controls(12).withGraphExpand(true).withPhaseFilter(Set.of(MatchPhase.GRAPH));

        List<RankedResult> all = allPages(service, "dispatch", noGraph);

        assertThat(graphIds(all)).isEmpty();
        assertThat(ids(all)).contains(caller(1), caller(2));
        assertThat(ids(all)).containsExactlyElementsOf(ids(allPages(service, "dispatch", controls(12))));
    }

    @Test
    void us4_minConfidenceBlocksThePromotionOfAWeakerGraphRow() {
        // FR-002(b), the minConfidence half of `keep` (diff gate r1, Opus: mutant 4 removed both halves, so
        // the phaseFilter tests alone could not tell). C1/C2 reach the subject over INFERRED edges, so their
        // GRAPH rows are INFERRED and fail minConfidence EXACT; promoting them would serve the windowed
        // appendix for nothing. With no promotion the response must come from `control`: the deferred
        // candidates are neither considered nor returned.
        RetrievalService service = wired(fixture(Set.of(1, 2)).withInferredEdgesFrom(1, 2));
        RetrievalControls exactOnly = controls(12).withGraphExpand(true).withMinConfidence(Confidence.EXACT);

        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent("dispatch", null, null, exactOnly);

        assertThat(graphIds(page1.data())).containsExactlyInAnyOrder(caller(3), caller(4), caller(5), caller(6));
        assertThat(tieBreak(page1)).containsEntry("considered", 4).containsEntry("returned", 4);
        // The lexical copies are BM25 (HEURISTIC), so EXACT removes them as well: C1/C2 are served zero times,
        // exactly as without the feature.
        assertThat(ids(page1.data())).doesNotContain(caller(1), caller(2));
        // Positive control: without the floor the same request promotes both.
        assertThat(tieBreak(service.searchArtifactsForAgent("dispatch", null, null,
                controls(12).withGraphExpand(true)))).containsEntry("considered", 6).containsEntry("returned", 6);
    }

    @Test
    void us4_aGraphRowWhoseLexicalCopyTheFiltersRemoveIsNotPromoted() {
        // Diff gate r2 (Opus): a promotion must be a MOVE. C1/C2 reach the subject over EXACT edges, so their
        // GRAPH rows pass minConfidence EXACT, but their BM25 copies (HEURISTIC) do not. Without the feature
        // the GRAPH row is deduplicated against that copy and the filter removes the copy, so C1/C2 are
        // served zero times. Promoting them would ADD two artifacts and push the appendix past MAX_INJECTED's
        // documented page bound; the served set must stay the pre-feature one.
        RetrievalService service = wired(fixture(Set.of(1, 2)));
        RetrievalControls exactOnly = controls(12).withGraphExpand(true).withMinConfidence(Confidence.EXACT);

        List<RankedResult> all = allPages(service, "dispatch", exactOnly);

        assertThat(ids(all)).doesNotContain(caller(1), caller(2));
        assertThat(graphIds(all)).containsExactlyInAnyOrder(caller(3), caller(4), caller(5), caller(6));
        assertThat(ids(all)).hasSize(5); // plus the subject, whose own lexical row is EXACT
        assertThat(tieBreak(service.searchArtifactsForAgent("dispatch", null, null, exactOnly)))
                .containsEntry("considered", 4).containsEntry("returned", 4);
    }

    @Test
    void us4_tieBreakCountsDescribeTheServedRows() {
        RetrievalService service = wired(fixture(Set.of(1, 2)));
        RetrievalControls on = controls(12).withGraphExpand(true);

        Map<String, Object> data = tieBreak(service.searchArtifactsForAgent("dispatch", null, null, on));

        // Six served GRAPH rows (two promoted), from six considered candidates (two deferred).
        assertThat(data).containsEntry("considered", 6).containsEntry("returned", 6);
    }

    @Test
    void us4_aPromotionReplayedAtADifferentPageSizeIsRejected() {
        // maxResults 20 and 25 share offset 10 / budget 10, so only the protected window tells them apart.
        RetrievalService service = wired(fixture(Set.of(1, 2)));
        RetrievalControls at20 = controls(20).withGraphExpand(true).withAppendixWindow("reserved");

        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent("dispatch", null, null, at20);
        assertThat(page1.pageInfo().cursor()).isNotNull();
        assertThat(graphIds(page1.data())).contains(caller(1));

        AgentNavigationResponse<RankedResult> sameSize = service.searchArtifactsForAgent("dispatch", null, null,
                at20, page1.pageInfo().cursor());
        AgentNavigationResponse<RankedResult> wider = service.searchArtifactsForAgent("dispatch", null, null,
                controls(25).withGraphExpand(true).withAppendixWindow("reserved"), page1.pageInfo().cursor());

        assertThat(sameSize.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(wider.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    @Test
    void us4_aZeroPromotionReplayedAtADifferentPageSizeIsAccepted() {
        // The phase filter blocks every promotion, so the cursor must be the pre-473 one, whose placement
        // token is identical at 20 and 25.
        RetrievalService service = wired(fixture(Set.of(1, 2)));
        RetrievalControls at20 = controls(20).withGraphExpand(true).withAppendixWindow("reserved")
                .withPhaseFilter(Set.of(MatchPhase.GRAPH));

        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent("dispatch", null, null, at20);
        assertThat(page1.pageInfo().cursor()).isNotNull();
        AgentNavigationResponse<RankedResult> wider = service.searchArtifactsForAgent("dispatch", null, null,
                controls(25).withGraphExpand(true).withAppendixWindow("reserved").withPhaseFilter(Set.of(MatchPhase.GRAPH)),
                page1.pageInfo().cursor());

        assertThat(wider.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    // ───────────────────────────── helpers

    private static String caller(int i) {
        return "java.class:Caller" + i;
    }

    private static RetrievalControls controls(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 1 << 20, 8, 8, 200, true, Set.of(), Set.of());
    }

    private static List<RankedResult> allPages(RetrievalService service, String query, RetrievalControls controls) {
        List<RankedResult> all = new ArrayList<>();
        String cursor = null;
        for (int guard = 0; guard < 100; guard++) {
            AgentNavigationResponse<RankedResult> page =
                    service.searchArtifactsForAgent(query, null, null, controls, cursor);
            assertThat(page.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
            all.addAll(page.data());
            if (!page.pageInfo().hasMore()) {
                return all;
            }
            cursor = page.pageInfo().cursor();
        }
        throw new AssertionError("pagination did not terminate");
    }

    private static boolean hasDiagnostic(RetrievalService service, String query, RetrievalControls controls,
            String code) {
        return service.searchArtifactsForAgent(query, null, null, controls).diagnostics().contains(code);
    }

    private static Map<String, Object> tieBreak(AgentNavigationResponse<RankedResult> response) {
        return response.refinementHints().stream()
                .filter(h -> SearchDiagnosticCodes.TIE_BREAK_APPLIED.equals(h.reason()))
                .map(RefinementHint::suggestedPatch).findFirst()
                .orElseThrow(() -> new AssertionError("no tie_break.applied hint"));
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private static List<String> graphIds(List<RankedResult> rows) {
        return rows.stream().filter(r -> r.matchPhase() == MatchPhase.GRAPH).map(RankedResult::artifactId).toList();
    }

    private static List<Integer> contiguousTo(int n) {
        List<Integer> expected = new ArrayList<>(n);
        for (int i = 1; i <= n; i++) {
            expected.add(i);
        }
        return expected;
    }

    /** The corpus and links, with optional extras. */
    private record Fixture(List<Artifact> artifacts, List<Link> links) {
        Fixture withInWindowCaller() {
            List<Artifact> a = new ArrayList<>(artifacts);
            List<Link> l = new ArrayList<>(links);
            a.add(artifact(IN_WINDOW_CALLER, "Noise12a", "dispatch helper text 99"));
            l.add(link(IN_WINDOW_CALLER, SUBJECT, "calls"));
            return new Fixture(a, l);
        }

        Fixture withInferredEdgesFrom(int... callers) {
            List<Link> l = new ArrayList<>();
            for (Link link : links) {
                boolean weaken = java.util.Arrays.stream(callers).anyMatch(i -> link.sourceId().equals(caller(i)));
                l.add(weaken ? link(link.sourceId(), link.targetId(), link.type(), Confidence.INFERRED) : link);
            }
            return new Fixture(artifacts, l);
        }

        Fixture withWeakImplementor() {
            List<Artifact> a = new ArrayList<>(artifacts);
            List<Link> l = new ArrayList<>(links);
            a.add(artifact("java.class:Impl1", "Impl1", "unrelated implementation body " + WEAK_TAIL));
            a.add(artifact("java.class:Impl2", "Impl2", "unrelated implementation body"));
            l.add(link("java.class:Impl1", SUBJECT, "implements"));
            l.add(link("java.class:Impl2", SUBJECT, "implements"));
            return new Fixture(a, l);
        }
    }

    private static final String WEAK_TAIL =
            "with a long tail of other words that dilute the single dispatch mention considerably here";

    private static Fixture fixture(Set<Integer> weakCallers) {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact(SUBJECT, "Dispatcher", "Dispatcher dispatch entry"));
        for (int i = 1; i <= 30; i++) {
            artifacts.add(artifact("java.class:Noise" + i, "Noise" + i, "dispatch helper text " + i));
        }
        List<Link> links = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            String body = "unrelated caller body " + i + (weakCallers.contains(i) ? " " + WEAK_TAIL : "");
            artifacts.add(artifact(caller(i), "Caller" + i, body));
            links.add(link(caller(i), SUBJECT, "calls"));
        }
        return new Fixture(artifacts, links);
    }

    private RetrievalService wired(Fixture fixture) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(fixture.artifacts(), GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, fixture.artifacts(), fixture.links()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, fixture.artifacts().size(), Map.of(), List.of(), List.of(),
                        "2026-11-13T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot, null);
    }

    private static Artifact artifact(String id, String name, String text) {
        return new Artifact(id, "java.class", "root", name, "com.example." + name, "summary", text,
                "src/" + name + ".java", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, id, "fixture", Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type) {
        return link(source, target, type, Confidence.EXACT);
    }

    private static Link link(String source, String target, String type, Confidence confidence) {
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/Graph.java", 1, 1, "x", "fixture", Confidence.EXACT)));
    }
}
