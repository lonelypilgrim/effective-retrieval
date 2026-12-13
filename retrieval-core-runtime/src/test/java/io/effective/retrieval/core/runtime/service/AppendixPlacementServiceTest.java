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
import io.effective.retrieval.core.runtime.service.search.AppendixPlacementStrategy;
import io.effective.retrieval.core.runtime.service.search.AppendixPlacements;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 310 — the service-level oracle for GRAPH appendix placement.
 *
 * <p>The fixture reproduces the ROADMAP #89 shape in miniature: a query token that many lexical rows
 * match (so the lexical block is wide), plus one subject whose callers the graph knows with EXACT
 * confidence. Under the pre-feature order those callers land after every lexical row; the point of
 * this suite is that they no longer do — and that nothing else moved.
 */
class AppendixPlacementServiceTest {

    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-310";
    private static final String SUBJECT = "java.class:Dispatcher";

    // ───────────────────────────── US3 / FR-008: expansion off is byte-identical

    @Test
    void expansionOffIsByteIdenticalToTheControlOffResponse() {
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "dispatch", null, null, controls());
        AgentNavigationResponse<RankedResult> explicitTrailing = service.searchArtifactsForAgent(
                "dispatch", null, null, controls().withAppendixPlacement("trailing"));

        // Placement never runs with expansion off, so even an explicit strategy name changes nothing.
        assertThat(ids(explicitTrailing)).isEqualTo(ids(off));
        assertThat(ranks(explicitTrailing)).isEqualTo(ranks(off));
        assertThat(explicitTrailing.pageInfo().cursor()).isEqualTo(off.pageInfo().cursor());
        assertThat(explicitTrailing.diagnostics()).isEqualTo(off.diagnostics());
    }

    @Test
    void noPlacementDiagnosticOrHintWhenExpansionIsOff() {
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> off =
                service.searchArtifactsForAgent("dispatch", null, null, controls());

        assertThat(off.diagnostics())
                .doesNotContain(SearchDiagnosticCodes.APPENDIX_PLACEMENT_APPLIED);
        assertThat(placementHint(off)).isEmpty();
    }

    @Test
    void noPlacementDiagnosticWhenTheAppendixIsEmpty() {
        // A query that matches lexically but whose matches have no reverse neighbours in scope.
        RetrievalService service = wired();

        AgentNavigationResponse<RankedResult> ranButEmpty = service.searchArtifactsForAgent(
                "orphan", null, null, controls().withGraphExpand(true));

        assertThat(ranButEmpty.diagnostics())
                .doesNotContain(SearchDiagnosticCodes.APPENDIX_PLACEMENT_APPLIED);
        assertThat(placementHint(ranButEmpty)).isEmpty();
    }

    // ───────────────────────────── US1 / FR-002: graph rows reach the window

    @Test
    void reservedBudgetServesTheExactFr015bPermutationEndToEnd() {
        RetrievalService service = wired();
        RetrievalControls graphConsuming = windowed(8).withGraphExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> served =
                service.searchArtifactsForAgent("dispatch Dispatcher", null, null, graphConsuming);

        // |L| = 2 (suppression keeps only the two genuine token matches). Feature 319: |A| = 6, not
        // the quota's 5 — the fixture's sixth caller is admitted by the budget fill, since six rows
        // against a global cap of twenty-five leaves nothing competing for its slot.
        // FR-015b: L[0:1] ++ A[0:6] ++ L[1:] — asserted as an EXACT id order, not a phase count. The
        // PLACEMENT is what this test is about, and it is unchanged: one lexical row, then the whole
        // appendix, then the rest of the lexical block.
        assertThat(ids(served)).containsExactly(
                "java.method:Dispatcher#dispatch()",
                "java.class:Caller1", "java.class:Caller2", "java.class:Caller3",
                "java.class:Caller4", "java.class:Caller5", "java.class:Caller6",
                "java.class:Dispatcher");
        assertThat(ranks(served)).containsExactly(1, 2, 3, 4, 5, 6, 7, 8);
    }

    @Test
    void trailingServesTheExactPreFeatureOrderForTheSameQuery() {
        // The contrast that makes the previous test a claim rather than a restatement of the fixture:
        // same rows, same ranks 1..7, DIFFERENT order — graph rows trail the whole lexical block.
        RetrievalService service = wired();
        RetrievalControls trailing = windowed(8).withGraphExpand(true).withSubjectSeed(true)
                .withAppendixPlacement("trailing");

        AgentNavigationResponse<RankedResult> served =
                service.searchArtifactsForAgent("dispatch Dispatcher", null, null, trailing);

        assertThat(ids(served)).containsExactly(
                "java.method:Dispatcher#dispatch()",
                "java.class:Dispatcher",
                "java.class:Caller1", "java.class:Caller2", "java.class:Caller3",
                "java.class:Caller4", "java.class:Caller5", "java.class:Caller6");
        assertThat(ranks(served)).containsExactly(1, 2, 3, 4, 5, 6, 7, 8);
    }

    @Test
    void servedGraphRowsKeepEveryPieceOfProvenance() {
        RetrievalService service = wired();
        RetrievalControls graphConsuming = windowed(8).withGraphExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> served =
                service.searchArtifactsForAgent("dispatch Dispatcher", null, null, graphConsuming);

        RankedResult graphRow = served.data().stream()
                .filter(row -> row.matchPhase() == MatchPhase.GRAPH).findFirst().orElseThrow();
        assertThat(graphRow.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(graphRow.explanation()).contains("calls");
        assertThat(graphRow.sourceLocation()).isNotBlank();
        assertThat(graphRow.evidenceAvailable()).isTrue();
    }

    @Test
    void placementChangesPositionOnly_theInjectedSetIsIdenticalAcrossStrategies() {
        RetrievalService service = wired();
        RetrievalControls base = deep().withGraphExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> reserved =
                service.searchArtifactsForAgent("dispatch Dispatcher", null, null, base);
        AgentNavigationResponse<RankedResult> trailing = service.searchArtifactsForAgent(
                "dispatch Dispatcher", null, null, base.withAppendixPlacement("trailing"));

        // Same rows, same scores, same bands — only the order differs.
        assertThat(ids(reserved)).containsExactlyInAnyOrderElementsOf(ids(trailing));
        assertThat(graphIds(reserved)).containsExactlyInAnyOrderElementsOf(graphIds(trailing));
        assertThat(scoresById(reserved)).isEqualTo(scoresById(trailing));
    }

    // ───────────────────────────── FR-017: implExpand-only must not be left behind

    @Test
    void placementAppliesWhenOnlyInheritanceExpansionIsOn() {
        RetrievalService service = wired();
        // graphExpand explicitly OFF: only the inheritance hop is enabled. FR-017 says the default
        // strategy applies on `graphExpand() || implExpand()`, so wiring it as graphExpand-only
        // would leave exactly this caller under the pre-feature ceiling — silently.
        RetrievalControls implOnly = windowed(8).withImplExpand(true).withGraphExpand(false);

        AgentNavigationResponse<RankedResult> served =
                service.searchArtifactsForAgent("dispatch Dispatcher", null, null, implOnly);

        // Exact order, not "some GRAPH row": |L| = 2, |A| = 3 implementors, effectiveOffset = 1.
        assertThat(ids(served)).containsExactly(
                "java.method:Dispatcher#dispatch()",
                "java.class:Impl1", "java.class:Impl2", "java.class:Impl3",
                "java.class:Dispatcher");
        assertThat(served.diagnostics()).contains(SearchDiagnosticCodes.APPENDIX_PLACEMENT_APPLIED);
        assertThat(placementHint(served).orElseThrow().suggestedPatch())
                .containsEntry("strategy", "reserved-budget");
    }

    // ───────────────────────────── US5 / FR-015d: what the response reports

    @Test
    void reservedBudgetReportsStrategyWithItsEffectiveParameters() {
        RetrievalService service = wired();
        RetrievalControls graphConsuming = windowed(8).withGraphExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> served =
                service.searchArtifactsForAgent("dispatch Dispatcher", null, null, graphConsuming);

        assertThat(served.diagnostics()).contains(SearchDiagnosticCodes.APPENDIX_PLACEMENT_APPLIED);
        Map<String, Object> data = placementHint(served).orElseThrow().suggestedPatch();
        assertThat(data).containsEntry("strategy", "reserved-budget");
        // maxResults 8 -> budget min(10, 7) = 7, offset min(10, 8-7) = 1
        assertThat(data).containsEntry("budget", 7);
        assertThat(data).containsEntry("offset", 1);
    }

    @Test
    void trailingReportsTheStrategyWithNoParameterKeys() {
        RetrievalService service = wired();
        RetrievalControls trailing = windowed(8).withGraphExpand(true).withSubjectSeed(true)
                .withAppendixPlacement("trailing");

        AgentNavigationResponse<RankedResult> served =
                service.searchArtifactsForAgent("dispatch Dispatcher", null, null, trailing);

        Map<String, Object> data = placementHint(served).orElseThrow().suggestedPatch();
        assertThat(data).containsEntry("strategy", "trailing");
        // ABSENT, not null: trailing has no offset/budget, and placeholders would invite a golden
        // to assert them (FR-015d).
        assertThat(data).doesNotContainKeys("offset", "budget");
    }

    @Test
    void anUnknownStrategyNameSucceedsUnderTheDefaultAndReportsWhatActuallyRan() {
        RetrievalService service = wired();
        RetrievalControls bogus = windowed(8).withGraphExpand(true).withSubjectSeed(true)
                .withAppendixPlacement("no-such-strategy");

        AgentNavigationResponse<RankedResult> served =
                service.searchArtifactsForAgent("dispatch Dispatcher", null, null, bogus);

        assertThat(served.data()).isNotEmpty();
        assertThat(placementHint(served).orElseThrow().suggestedPatch())
                .containsEntry("strategy", "reserved-budget");
    }

    // ───────────────────────────── US4 / FR-007: pagination over a reordered list

    @Test
    void paginatingAReorderedSetYieldsEveryRowExactlyOnce() {
        RetrievalService service = wired();
        RetrievalControls paged = windowed(4).withGraphExpand(true).withSubjectSeed(true);

        List<String> collected = new ArrayList<>();
        List<Integer> collectedRanks = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < 20; page++) {
            AgentNavigationResponse<RankedResult> response =
                    service.searchArtifactsForAgent("dispatch Dispatcher", null, null, paged, cursor);
            assertThat(response.diagnostics())
                    .doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
            response.data().forEach(row -> {
                collected.add(row.artifactId());
                collectedRanks.add(row.rank());
            });
            if (!response.pageInfo().hasMore()) {
                break;
            }
            cursor = response.pageInfo().cursor();
        }

        assertThat(collected).doesNotHaveDuplicates();
        // Ranks are contiguous 1..n across the concatenated pages.
        for (int i = 0; i < collectedRanks.size(); i++) {
            assertThat(collectedRanks.get(i)).isEqualTo(i + 1);
        }
    }

    @Test
    void aNoEffectRequestPaginatesIdenticallyToTheDefaultEncoding() {
        RetrievalService service = wired();
        // "Dispatcher" alone matches only the subject and its member -- the noise rows carry
        // "dispatch" but not "Dispatcher". So the lexical block is <= the default effective offset,
        // the permutation degenerates to trailing (FR-010), and the fingerprint must therefore match
        // the unset encoding so the cursors agree.
        RetrievalControls narrow = deep().withGraphExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> asDefault =
                service.searchArtifactsForAgent("Dispatcher", null, null, narrow);
        AgentNavigationResponse<RankedResult> asTrailing = service.searchArtifactsForAgent(
                "Dispatcher", null, null, narrow.withAppendixPlacement("trailing"));

        assertThat(ids(asTrailing)).isEqualTo(ids(asDefault));
        assertThat(asTrailing.pageInfo().cursor()).isEqualTo(asDefault.pageInfo().cursor());
    }

    // ───────────────────────────── FR-007: the fingerprint must DIVERGE when the order diverges

    @Test
    void aCursorMintedUnderOneOrderingIsRejectedByAnother() {
        // The defect this pins, found by the final review: the no-effect predicate existed but the
        // codec never read the field, so EVERY placement minted the same fingerprint. Paging a
        // `trailing` cursor into a `reserved-budget` page then silently duplicated some rows and
        // SKIPPED the graph rows the agent asked for — no diagnostic, because the offset stays valid.
        // Equality assertions cannot catch that; only the divergence direction can.
        //
        // Feature 365 (T071, census FR-013.6): the appendix WINDOW is pinned on both arms. It is not
        // the control under test here, and once its served default became `additive` it stopped being
        // inert on this fixture: only TWO rows of this corpus anchor lexically for "dispatch
        // Dispatcher" (the Noise rows match in body text only and the no-anchor suppression drops
        // them), so an additive cut at maxResults = 3 never reaches a third non-appendix row, takes
        // the W4 exhaustion arm, and serves the WHOLE merged list on page one — no cursor, and this
        // case would fail on its own premise rather than on the divergence it exists to prove. Pinning
        // `reserved` holds the page shape the case was written against so PLACEMENT stays the only
        // thing that varies between the two arms.
        RetrievalService service = wired();
        RetrievalControls narrow = windowed(3).withGraphExpand(true).withSubjectSeed(true)
                .withAppendixWindow("reserved");
        RetrievalControls trailing = narrow.withAppendixPlacement("trailing");

        AgentNavigationResponse<RankedResult> page1 =
                service.searchArtifactsForAgent("dispatch Dispatcher", null, null, trailing);
        String cursor = page1.pageInfo().cursor();
        assertThat(cursor).as("the fixture must actually paginate for this test to mean anything")
                .isNotBlank();

        // Replay that cursor against the DEFAULT strategy — a different ordering.
        AgentNavigationResponse<RankedResult> replayed = service.searchArtifactsForAgent(
                "dispatch Dispatcher", null, null, narrow, cursor);

        assertThat(replayed.diagnostics())
                .as("a cursor minted under one ordering must not silently apply to another")
                .contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    @Test
    void changingMaxResultsBetweenPagesIsRejectedUnderReservedBudget() {
        // FR-015c makes the effective offset/budget functions of maxResults, so the ORDERED LIST —
        // not just the slice of it — changes with page size. Feature 131 deliberately excludes
        // maxResults from the fingerprint (it used only to slice an unchanged list), so the token
        // carries the effective parameters to close exactly this hole.
        // Feature 365 (T071, census FR-013.6): the appendix window is pinned to `reserved` on both
        // arms for the reason given in aCursorMintedUnderOneOrderingIsRejectedByAnother — under the
        // new `additive` default this fixture serves its whole merged list on page one and mints no
        // cursor at all. maxResults, not the window, is what this case varies.
        RetrievalService service = wired();
        RetrievalControls narrowPage = windowed(3).withGraphExpand(true).withSubjectSeed(true)
                .withAppendixWindow("reserved");

        AgentNavigationResponse<RankedResult> page1 =
                service.searchArtifactsForAgent("dispatch Dispatcher", null, null, narrowPage);
        String cursor = page1.pageInfo().cursor();
        assertThat(cursor).isNotBlank();

        AgentNavigationResponse<RankedResult> widerPage = service.searchArtifactsForAgent(
                "dispatch Dispatcher", null, null,
                windowed(7).withGraphExpand(true).withSubjectSeed(true)
                        .withAppendixWindow("reserved"), cursor);

        assertThat(widerPage.diagnostics())
                .as("a wider window changes the reserved-budget ordering, not just the slice")
                .contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    // ───────────────────────────── FR-002a: filters remove, placement does not refill

    @Test
    void aFilterThatRemovesGraphRowsLeavesNoRefillAndReAnchorsRanks() {
        RetrievalService service = wired();
        RetrievalControls filtered = windowed(8).withGraphExpand(true).withSubjectSeed(true)
                .withPhaseFilter(Set.of(MatchPhase.GRAPH));

        AgentNavigationResponse<RankedResult> served =
                service.searchArtifactsForAgent("dispatch Dispatcher", null, null, filtered);

        assertThat(served.data()).noneMatch(row -> row.matchPhase() == MatchPhase.GRAPH);
        List<Integer> ranks = ranks(served);
        for (int i = 0; i < ranks.size(); i++) {
            assertThat(ranks.get(i)).isEqualTo(i + 1);
        }
    }

    @Test
    void noPlacementDiagnosticWhenTheSnapshotIsAbsent() {
        // FR-008a / FR-009: expansion is on but there is no usable snapshot, so expansion is SKIPPED
        // and placement never runs. Nothing new may appear on this path.
        RetrievalService unwired = new RetrievalService(null, new LuceneArtifactSearch(),
                new GraphTraversalService(), new GraphSnapshotStore(), new IndexingManifestStore(),
                projectRoot);

        AgentNavigationResponse<RankedResult> served = unwired.searchArtifactsForAgent(
                "dispatch Dispatcher", null, null, windowed(8).withGraphExpand(true));

        assertThat(served.diagnostics())
                .doesNotContain(SearchDiagnosticCodes.APPENDIX_PLACEMENT_APPLIED);
        assertThat(placementHint(served)).isEmpty();
    }

    // ───────────────────────────── FR-009a: the response-size trim over a reordered page

    @Test
    void theByteBudgetTrimDropsFromTheTailOfTheReorderedPage() {
        // Placement changes WHICH rows occupy the tail, so it changes which rows the trim drops.
        // Asserted as an exact set against the trailing arm rather than left to fall out.
        RetrievalService service = wired();
        // The byte budget was 900 while GRAPH rows serialized WITHOUT a location object. Once those
        // rows started carrying their structured location (and therefore a `path`), each row grew and
        // only two fit — the trim was still correctly taking from the tail, the budget simply no
        // longer bought three rows. Raised to the new minimum that restores the three-row page, which
        // keeps the golden exact AND keeps the trim active (8 requested, 3 survive).
        RetrievalControls tiny = new RetrievalControls(0.0, 8, 950, 8, 8, 200, true, Set.of(), Set.of())
                .withGraphExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> reserved =
                service.searchArtifactsForAgent("dispatch Dispatcher", null, null, tiny);
        AgentNavigationResponse<RankedResult> trailing = service.searchArtifactsForAgent(
                "dispatch Dispatcher", null, null, tiny.withAppendixPlacement("trailing"));

        // Both pages are trimmed from the TAIL, so each is a prefix of its own untrimmed order —
        // asserted as an exact id list, which is what makes this a golden rather than a size check.
        assertThat(ids(reserved)).containsExactly(
                "java.method:Dispatcher#dispatch()", "java.class:Caller1", "java.class:Caller2");
        assertThat(ids(trailing)).containsExactly(
                "java.method:Dispatcher#dispatch()", "java.class:Dispatcher", "java.class:Caller1");
        assertThat(ranks(reserved)).isEqualTo(contiguousTo(3));
        assertThat(ranks(trailing)).isEqualTo(contiguousTo(3));
        // The consequence that matters: the same byte budget buys TWO graph answers under
        // reserved-budget and ONE under trailing. Placement changes what survives the trim.
        assertThat(graphIds(reserved)).hasSize(2);
        assertThat(graphIds(trailing)).hasSize(1);
    }

    // ───────────────────────────── SC-009 end-to-end: a test-only strategy governs a SERVED order

    @Test
    void aTestOnlyStrategyGovernsTheOrderServedByTheService() {
        // The claim SC-009 actually makes: implementing the strategy ALONE is enough. If this test
        // needed an edit to RetrievalService, AppendixPlacements, or either shipped strategy, the
        // seam would be decoration. It needs none — only an injected registry.
        AppendixPlacements registry = AppendixPlacements.copyOfDefaults();
        registry.register(new AppendixPlacementStrategy() {
            @Override
            public String name() {
                return "test-appendix-first";
            }

            @Override
            public List<RankedResult> place(List<RankedResult> lexical, List<RankedResult> appendix,
                    int maxResults) {
                List<RankedResult> merged = new ArrayList<>();
                merged.addAll(appendix == null ? List.of() : appendix);
                merged.addAll(lexical == null ? List.of() : lexical);
                return AppendixPlacementStrategy.reAnchor(merged);
            }
        });
        RetrievalService service = wired(registry);
        RetrievalControls controls = windowed(8).withGraphExpand(true).withSubjectSeed(true)
                .withAppendixPlacement("test-appendix-first");

        AgentNavigationResponse<RankedResult> served =
                service.searchArtifactsForAgent("dispatch Dispatcher", null, null, controls);

        // Appendix first: every row on the page is a GRAPH row (there are 6 callers + 3 impls).
        assertThat(served.data().get(0).matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(placementHint(served).orElseThrow().suggestedPatch())
                .containsEntry("strategy", "test-appendix-first")
                .doesNotContainKeys("offset", "budget");
    }

    // ───────────────────────────── helpers

    private static List<Integer> contiguousTo(int n) {
        List<Integer> expected = new ArrayList<>(n);
        for (int i = 1; i <= n; i++) {
            expected.add(i);
        }
        return expected;
    }

    private RetrievalService wired() {
        return wired(null);
    }

    private RetrievalService wired(AppendixPlacements registry) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        List<Artifact> artifacts = corpus();
        List<Link> links = links();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-07T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot, registry);
    }

    /** Default-ish controls: a wide window so pagination is not the thing under test. */
    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 50, 1 << 20, 8, 8, 200, true, Set.of(), Set.of());
    }

    /** A narrow window, so "inside the window" is a meaningful claim. */
    private RetrievalControls windowed(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 1 << 20, 8, 8, 200, true, Set.of(), Set.of());
    }

    /** A window wide enough that the whole result set fits on one page. */
    private RetrievalControls deep() {
        return new RetrievalControls(0.0, 100, 1 << 20, 8, 8, 200, true, Set.of(), Set.of());
    }

    /**
     * The ROADMAP #89 shape in miniature: many rows share the "dispatch" token so the lexical block is
     * wide, one type is the query subject, and its callers are reachable only through the graph.
     */
    private static List<Artifact> corpus() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact(SUBJECT, "java.class", "Dispatcher", "Dispatcher dispatch entry"));
        artifacts.add(artifact("java.method:Dispatcher#dispatch()", "java.method", "dispatch",
                "dispatch Dispatcher body"));
        // The lexical noise: rows that match the query token but are not the answer.
        for (int i = 1; i <= 30; i++) {
            artifacts.add(artifact("java.class:Noise" + i, "java.class", "Noise" + i,
                    "dispatch helper text " + i));
        }
        // The answer: callers reachable by a reverse `calls` edge, lexically invisible.
        for (int i = 1; i <= 6; i++) {
            artifacts.add(artifact("java.class:Caller" + i, "java.class", "Caller" + i,
                    "unrelated caller body " + i));
        }
        // Implementors, reachable only by a reverse `implements` edge — the implExpand-only path.
        for (int i = 1; i <= 3; i++) {
            artifacts.add(artifact("java.class:Impl" + i, "java.class", "Impl" + i,
                    "unrelated implementation body " + i));
        }
        artifacts.add(artifact("java.class:Orphan", "java.class", "Orphan", "orphan no neighbours"));
        return artifacts;
    }

    private static List<Link> links() {
        List<Link> links = new ArrayList<>();
        links.add(link(SUBJECT, "java.method:Dispatcher#dispatch()", "declares"));
        for (int i = 1; i <= 6; i++) {
            links.add(link("java.class:Caller" + i, SUBJECT, "calls"));
        }
        for (int i = 1; i <= 3; i++) {
            links.add(link("java.class:Impl" + i, SUBJECT, "implements"));
        }
        return links;
    }

    private static Artifact artifact(String id, String kind, String name, String text) {
        return new Artifact(id, kind, "root", name, "com.example." + name, "summary", text,
                "src/" + name + ".java", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, id, "fixture",
                        Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type) {
        return new Link(source + "|" + type + "|" + target, source, target, type, Confidence.EXACT,
                "fixture", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/Graph.java", 1, 1, "x", "fixture", Confidence.EXACT)));
    }

    private static List<String> ids(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream().map(RankedResult::artifactId).toList();
    }

    private static List<String> graphIds(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream()
                .filter(row -> row.matchPhase() == MatchPhase.GRAPH)
                .map(RankedResult::artifactId).toList();
    }

    private static List<Integer> ranks(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream().map(RankedResult::rank).toList();
    }

    private static Map<String, Double> scoresById(AgentNavigationResponse<RankedResult> response) {
        Map<String, Double> scores = new java.util.LinkedHashMap<>();
        response.data().forEach(row -> scores.put(row.artifactId(), row.score()));
        return new java.util.TreeMap<>(scores);
    }

    private static Optional<RefinementHint> placementHint(
            AgentNavigationResponse<RankedResult> response) {
        return response.refinementHints().stream()
                .filter(hint -> SearchDiagnosticCodes.APPENDIX_PLACEMENT_APPLIED.equals(hint.reason()))
                .findFirst();
    }
}
