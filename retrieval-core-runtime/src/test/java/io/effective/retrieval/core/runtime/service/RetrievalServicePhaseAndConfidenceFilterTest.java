package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 289 (FR-007/FR-008/FR-010/FR-011/FR-012/FR-015/FR-016): {@code minConfidence}/
 * {@code phaseFilter} applied end-to-end through the real {@link RetrievalService} pipeline (real
 * Lucene index + graph snapshot) — the weight-band floor over the post-cap/post-append list, the
 * MatchPhase exclude set, contiguous re-ranking, correct {@code pageInfo}, filters-unset byte-identity,
 * multi-page cursor stability, combined filters, and the service-level cursor-fingerprint fold.
 */
class RetrievalServicePhaseAndConfidenceFilterTest {

    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-289";

    // ── (a) AC-007: weight-band floor incl. EXACT==MANUAL tie ─────────────────────────────

    @Test
    void minConfidenceInferredKeepsExactManualInferredDropsHeuristic() {
        RetrievalService service = wired(List.of(
                bandProbe("Exact", Confidence.EXACT),
                bandProbe("Heuristic", Confidence.HEURISTIC),
                bandProbe("Inferred", Confidence.INFERRED),
                bandProbe("Manual", Confidence.MANUAL)), List.of());

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "BandProbe", null, null, controls().withMinConfidence(Confidence.INFERRED));

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:BandProbeExact", "java.class:BandProbeInferred",
                        "java.class:BandProbeManual");
        assertThat(response.data()).extracting(RankedResult::rank).containsExactly(1, 2, 3);
    }

    @Test
    void minConfidenceExactKeepsBothExactAndManualWeightTieDropsInferredAndHeuristic() {
        RetrievalService service = wired(List.of(
                bandProbe("Exact", Confidence.EXACT),
                bandProbe("Heuristic", Confidence.HEURISTIC),
                bandProbe("Inferred", Confidence.INFERRED),
                bandProbe("Manual", Confidence.MANUAL)), List.of());

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "BandProbe", null, null, controls().withMinConfidence(Confidence.EXACT));

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:BandProbeExact", "java.class:BandProbeManual");
        assertThat(response.data()).extracting(RankedResult::rank).containsExactly(1, 2);
    }

    // ── (b) AC-008: minConfidence floors the MIXED-capped BM25 band ───────────────────────

    @Test
    void minConfidenceInferredRemovesTheMixedCappedBm25RowsKeepingOnlyTheAnchor() {
        RetrievalService service = wired(handleFixture(), List.of());

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "handle", null, null, controls().withMinConfidence(Confidence.INFERRED));

        // The 3 auth methods co-exist as BM25 (their searchableText contains "handle") and are demoted
        // to HEURISTIC by the anchored-MIXED cap (FR-001); minConfidence=INFERRED then removes them,
        // proving the floor sees the POST-CAP band, not the intrinsic EXACT band.
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:HandleRegistry");
        assertThat(response.data().get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(response.data().get(0).rank()).isEqualTo(1);
    }

    // ── (c) AC-009: phaseFilter={BM25} identity-only ──────────────────────────────────────

    @Test
    void phaseFilterExcludingBm25KeepsOnlyTheNonBm25RowsWithCorrectPageInfo() {
        RetrievalService service = wired(handleFixture(), List.of());

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "handle", null, null, controls().withPhaseFilter(Set.of(MatchPhase.BM25)));

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:HandleRegistry");
        assertThat(response.data()).extracting(RankedResult::matchPhase).doesNotContain(MatchPhase.BM25);
        assertThat(response.pageInfo().total()).isEqualTo(1);
        assertThat(response.pageInfo().returned()).isEqualTo(1);
        assertThat(response.pageInfo().hasMore()).isFalse();
    }

    // ── (d) AC-010: phaseFilter={GRAPH} drops the appendix, lexical block unchanged ───────

    @Test
    void phaseFilterExcludingGraphDropsTheAppendixButLeavesTheLexicalBlockUnchanged() {
        RetrievalService service = wiredWithGraph(
                List.of(seedArtifact(), callerArtifact()), List.of(callsLink()));
        RetrievalControls graphOn = controls().withGraphExpand(true);

        AgentNavigationResponse<RankedResult> withAppendix =
                service.searchArtifactsForAgent("SeedService", "java.class", null, graphOn);
        AgentNavigationResponse<RankedResult> appendixExcluded = service.searchArtifactsForAgent(
                "SeedService", "java.class", null, graphOn.withPhaseFilter(Set.of(MatchPhase.GRAPH)));

        // With the appendix present, the GRAPH row is there; excluding it removes ONLY that row.
        assertThat(withAppendix.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:SeedService", "java.class:CallerService");
        assertThat(appendixExcluded.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:SeedService");
        assertThat(appendixExcluded.pageInfo().total()).isEqualTo(1);
        // The lexical row itself is byte-identical (same rank/score/confidence) with or without the filter.
        assertThat(appendixExcluded.data().get(0)).isEqualTo(withAppendix.data().get(0));
    }

    // ── (e) AC-011: filters-unset baseline == no-filter ───────────────────────────────────

    @Test
    void explicitNullMinConfidenceAndEmptyPhaseFilterIsByteIdenticalToTheUntouchedBaseline() {
        RetrievalService service = wiredWithGraph(
                List.of(seedArtifact(), callerArtifact()), List.of(callsLink()));
        RetrievalControls baseline = controls().withGraphExpand(true);
        RetrievalControls explicitDefaults = baseline.withMinConfidence(null).withPhaseFilter(Set.of());

        AgentNavigationResponse<RankedResult> a =
                service.searchArtifactsForAgent("SeedService", "java.class", null, baseline);
        AgentNavigationResponse<RankedResult> b =
                service.searchArtifactsForAgent("SeedService", "java.class", null, explicitDefaults);

        assertThat(b.data()).isEqualTo(a.data());
        assertThat(b.continuation()).isEqualTo(a.continuation());
        assertThat(b.diagnostics()).isEqualTo(a.diagnostics());
        assertThat(b.responseConfidence()).isEqualTo(a.responseConfidence());
        assertThat(b.pageInfo()).isEqualTo(a.pageInfo());
    }

    // ── (f) AC-015: filtered multi-page pagination, dense ranks, no repeat/skip ───────────

    @Test
    void minConfidenceFilteredMultiPagePaginationIsDenseAndConsistent() {
        RetrievalService service = wired(List.of(
                pageItem("PageItem", "001", Confidence.EXACT),
                pageItem("PageItem", "002", Confidence.HEURISTIC),
                pageItem("PageItem", "003", Confidence.EXACT),
                pageItem("PageItem", "004", Confidence.HEURISTIC),
                pageItem("PageItem", "005", Confidence.EXACT),
                pageItem("PageItem", "006", Confidence.HEURISTIC)), List.of());
        RetrievalControls floored =
                new RetrievalControls(0.0, 2, 32768, 8, 8, 200, true, Set.of(), Set.of())
                        .withMinConfidence(Confidence.INFERRED);

        AgentNavigationResponse<RankedResult> page1 =
                service.searchArtifactsForAgent("PageItem", "java.class", null, floored, null);

        // POST-FILTER dense list is [001, 003, 005] (3 survivors, not the raw 6 candidates).
        assertThat(page1.pageInfo().total()).isEqualTo(3);
        assertThat(page1.pageInfo().returned()).isEqualTo(2);
        assertThat(page1.pageInfo().hasMore()).isTrue();
        assertThat(page1.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.PageItem001", "java.class:com.example.PageItem003");
        assertThat(page1.data()).extracting(RankedResult::rank).containsExactly(1, 2);

        AgentNavigationResponse<RankedResult> page2 = service.searchArtifactsForAgent(
                "PageItem", "java.class", null, floored, page1.continuation().cursor());

        assertThat(page2.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(page2.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.PageItem005");
        assertThat(page2.data()).extracting(RankedResult::rank).containsExactly(3);
        assertThat(page2.pageInfo().hasMore()).isFalse();
    }

    @Test
    void phaseFilterExcludingBm25FilteredMultiPagePaginationIsDenseAndConsistent() {
        List<Artifact> artifacts = new java.util.ArrayList<>(List.of(
                handleProbe("HandleA"), handleProbe("HandleB"), handleProbe("HandleC")));
        artifacts.addAll(handleFixture()); // adds 1 more PROBE ("HandleRegistry") + 3 BM25 noise rows
        RetrievalService service = wired(artifacts, List.of());
        RetrievalControls smallPage =
                new RetrievalControls(0.0, 2, 32768, 8, 8, 200, true, Set.of(), Set.of())
                        .withPhaseFilter(Set.of(MatchPhase.BM25));

        AgentNavigationResponse<RankedResult> page1 =
                service.searchArtifactsForAgent("handle", null, null, smallPage, null);

        // 4 identity-anchored (PROBE) survivors: HandleA, HandleB, HandleC, HandleRegistry (BM25 noise
        // excluded). Page 1 (size 2) returns the first two in candidate order.
        assertThat(page1.pageInfo().total()).isEqualTo(4);
        assertThat(page1.pageInfo().returned()).isEqualTo(2);
        assertThat(page1.pageInfo().hasMore()).isTrue();
        assertThat(page1.data()).extracting(RankedResult::matchPhase)
                .containsOnly(MatchPhase.PROBE);

        AgentNavigationResponse<RankedResult> page2 = service.searchArtifactsForAgent(
                "handle", null, null, smallPage, page1.continuation().cursor());

        assertThat(page2.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(page2.data()).hasSize(2);
        assertThat(page2.data()).extracting(RankedResult::matchPhase).containsOnly(MatchPhase.PROBE);
        // No repeat/skip: the union of page1+page2 artifactIds is the exact 4-row survivor set.
        List<String> combined = new java.util.ArrayList<>();
        combined.addAll(page1.data().stream().map(RankedResult::artifactId).toList());
        combined.addAll(page2.data().stream().map(RankedResult::artifactId).toList());
        assertThat(combined).containsExactlyInAnyOrder(
                "java.class:HandleA", "java.class:HandleB", "java.class:HandleC", "java.class:HandleRegistry");
        assertThat(new java.util.LinkedHashSet<>(combined)).hasSize(4);
        assertThat(page2.pageInfo().hasMore()).isFalse();
    }

    // ── (g) AC-016 combined filters: exact survivor set after BOTH passes ─────────────────

    @Test
    void combinedPhaseFilterGraphAndMinConfidenceInferredYieldsExactSurvivorSet() {
        RetrievalService service = wiredWithGraph(
                List.of(bandProbeNamed("Combo", "Combo", Confidence.EXACT), comboHeuristicSeed(), callerOfCombo()),
                List.of(callsCombo(Confidence.INFERRED)));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "Combo", null, null,
                controls().withGraphExpand(true).withPhaseFilter(Set.of(MatchPhase.GRAPH))
                        .withMinConfidence(Confidence.INFERRED));

        // phaseFilter drops the GRAPH (INFERRED) appendix; minConfidence then drops the HEURISTIC
        // lexical PROBE row — only the EXACT PROBE seed survives BOTH passes.
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:BandProbeCombo");
        assertThat(response.data()).extracting(RankedResult::rank).containsExactly(1);
    }

    // ── (g) AC-016 all-rows-removed: stable empty envelope ────────────────────────────────

    @Test
    void aFilterThatRemovesEveryRowProducesAStableEmptyEnvelope() {
        RetrievalService service = wired(List.of(bandProbe("OnlyHeuristic", Confidence.HEURISTIC)), List.of());

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "BandProbe", null, null, controls().withMinConfidence(Confidence.EXACT));

        assertThat(response.data()).isEmpty();
        assertThat(response.pageInfo().total()).isZero();
        assertThat(response.pageInfo().hasMore()).isFalse();
        assertThat(response.diagnostics()).doesNotContain(
                SearchDiagnosticCodes.INVALID_MIN_CONFIDENCE, SearchDiagnosticCodes.INVALID_PHASE);
    }

    // ── (h) AC-012 (service level): cursor minted under a non-default filter mismatches ───

    @Test
    void cursorMintedUnderMinConfidenceReplayedUnderDefaultTripsParameterMismatch() {
        RetrievalService service = wired(List.of(
                pageItem("PageItem", "001", Confidence.EXACT),
                pageItem("PageItem", "002", Confidence.HEURISTIC),
                pageItem("PageItem", "003", Confidence.EXACT)), List.of());
        RetrievalControls floored =
                new RetrievalControls(0.0, 1, 32768, 8, 8, 200, true, Set.of(), Set.of())
                        .withMinConfidence(Confidence.INFERRED);

        AgentNavigationResponse<RankedResult> minted =
                service.searchArtifactsForAgent("PageItem", "java.class", null, floored, null);
        String cursor = minted.continuation().cursor();

        RetrievalControls defaultControls =
                new RetrievalControls(0.0, 1, 32768, 8, 8, 200, true, Set.of(), Set.of());
        AgentNavigationResponse<RankedResult> replayed =
                service.searchArtifactsForAgent("PageItem", "java.class", null, defaultControls, cursor);

        assertThat(replayed.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    @Test
    void cursorMintedUnderPhaseFilterReplayedUnderADifferentPhaseFilterTripsParameterMismatch() {
        List<Artifact> artifacts = new java.util.ArrayList<>(List.of(
                handleProbe("HandleA"), handleProbe("HandleB"), handleProbe("HandleC")));
        artifacts.addAll(handleFixture());
        RetrievalService service = wired(artifacts, List.of());
        RetrievalControls excludeBm25 =
                new RetrievalControls(0.0, 1, 32768, 8, 8, 200, true, Set.of(), Set.of())
                        .withPhaseFilter(Set.of(MatchPhase.BM25));

        AgentNavigationResponse<RankedResult> minted =
                service.searchArtifactsForAgent("handle", null, null, excludeBm25, null);
        String cursor = minted.continuation().cursor();

        RetrievalControls excludeGraphInstead =
                new RetrievalControls(0.0, 1, 32768, 8, 8, 200, true, Set.of(), Set.of())
                        .withPhaseFilter(Set.of(MatchPhase.GRAPH));
        AgentNavigationResponse<RankedResult> replayed =
                service.searchArtifactsForAgent("handle", null, null, excludeGraphInstead, cursor);

        assertThat(replayed.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    // ── (i) includeLowConfidence x minConfidence: orthogonal, fixed pipeline order ─────────

    @Test
    void includeLowConfidenceHasNoEffectOnAMinConfidenceFilteredSearchTheyAreOrthogonal() {
        // 289 Non-Goals: includeLowConfidence is documented as orthogonal to minConfidence. VERIFIED
        // against live source: RetrievalService's search path (searchArtifactCandidates /
        // Bm25SuppressionPolicy / the 289 filter block) never reads RetrievalControls.
        // includeLowConfidence() at all (it is read only by unrelated impact/graph-walk config
        // construction) — so toggling it must have ZERO effect on a minConfidence-floored search
        // response. This pins that fact: a future accidental wiring of includeLowConfidence into the
        // search path would change one of these two responses and fail this assertion.
        RetrievalService service = wired(List.of(
                bandProbe("Exact", Confidence.EXACT), bandProbe("Heuristic", Confidence.HEURISTIC)), List.of());

        RetrievalControls includeLowConfidenceTrue = new RetrievalControls(0.0, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of()).withMinConfidence(Confidence.INFERRED);
        RetrievalControls includeLowConfidenceFalse = new RetrievalControls(0.0, 20, 32768, 8, 8, 200,
                false, Set.of(), Set.of()).withMinConfidence(Confidence.INFERRED);

        AgentNavigationResponse<RankedResult> withFlagTrue =
                service.searchArtifactsForAgent("BandProbe", null, null, includeLowConfidenceTrue);
        AgentNavigationResponse<RankedResult> withFlagFalse =
                service.searchArtifactsForAgent("BandProbe", null, null, includeLowConfidenceFalse);

        assertThat(withFlagTrue.data()).isEqualTo(withFlagFalse.data());
        // Both still correctly floor out the HEURISTIC row regardless of includeLowConfidence.
        assertThat(withFlagTrue.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:BandProbeExact");
    }

    // ───────────────────────────────────────────────────────────────── fixtures ──

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }

    private RetrievalService wired(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = legacyLucene();
        lucene.index(artifacts, GEN);
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private RetrievalService wiredWithGraph(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = legacyLucene();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-07-03T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    /** A PROBE-phase row: `name` equals the query exactly. All share kind java.class. */
    private static Artifact bandProbe(String idSuffix, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/BandProbe" + idSuffix + ".java", 1, 1,
                "BandProbe", "fixture", confidence);
        return new Artifact("java.class:BandProbe" + idSuffix, "java.class", "root", "BandProbe",
                "com.example.BandProbe" + idSuffix, "summary", "BandProbe fixture text",
                "src/BandProbe" + idSuffix + ".java:L1", Map.of(), "test", GEN, List.of(evidence));
    }

    /** A zero-padded PROBE-phase (contains-match) row for pagination fixtures. */
    private static Artifact pageItem(String prefix, String suffix, Confidence confidence) {
        String name = prefix + suffix;
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 1, name, "fixture", confidence);
        return new Artifact("java.class:com.example." + name, "java.class", "root", name,
                "com.example." + name, "summary " + name, name + " fixture text",
                "src/" + name + ".java:L1", Map.of(), "test", GEN, List.of(evidence));
    }

    /**
     * The anchored-MIXED fixture: one PROBE identity anchor ("HandleRegistry", name="handle",
     * confidence EXACT) plus 3 BM25-tail auth methods whose searchableText contains "handle" but whose
     * NAME does not equal it (so they fall to the BM25 phase, not PROBE), confidence EXACT intrinsically.
     */
    private static List<Artifact> handleFixture() {
        return List.of(
                probeNamed("HandleRegistry", "handle", Confidence.EXACT),
                method("java.method:com.acme.security.AccessGuard#authorizeUser()", "authorizeUser",
                        "authorize user lookup method handle"),
                method("java.method:com.acme.security.AccessGuard#hasPrivilege()", "hasPrivilege",
                        "check privilege lookup method handle"),
                method("java.method:com.acme.security.AccessGuard#revokeAccess()", "revokeAccess",
                        "revoke access lookup method handle"));
    }

    private static Artifact handleProbe(String idSuffix) {
        return probeNamed(idSuffix, "handle", Confidence.EXACT);
    }

    private static Artifact probeNamed(String idSuffix, String name, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/" + idSuffix + ".java", 1, 1, name, "fixture", confidence);
        return new Artifact("java.class:" + idSuffix, "java.class", "root", name,
                "com.example." + idSuffix, "summary " + idSuffix, name + " fixture text",
                "src/" + idSuffix + ".java:L1", Map.of(), "test", GEN, List.of(evidence));
    }

    private static Artifact method(String id, String name, String searchableText) {
        String qualified = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, "java.method", "module", name, qualified, "summary " + name,
                searchableText, "src/" + name + ".java", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, "", "fixture", Confidence.EXACT)));
    }

    // ── (g) combined-filter fixture: a 2nd "Combo"-named seed (HEURISTIC) + its graph caller ──

    private static Artifact comboHeuristicSeed() {
        return bandProbeNamed("HeuristicCombo", "Combo", Confidence.HEURISTIC);
    }

    private static Artifact bandProbeNamed(String idSuffix, String name, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/BandProbe" + idSuffix + ".java", 1, 1, name,
                "fixture", confidence);
        return new Artifact("java.class:BandProbe" + idSuffix, "java.class", "root", name,
                "com.example.BandProbe" + idSuffix, "summary", name + " fixture text",
                "src/BandProbe" + idSuffix + ".java:L1", Map.of(), "test", GEN, List.of(evidence));
    }

    /**
     * The graph caller for the (g) combined-filter fixture. Deliberately named/texted WITHOUT the
     * substring "combo" so it can ONLY enter the result set via graph expansion, never via a lexical
     * probe/BM25 coincidence on the query "Combo" (proving the appendix exclusion, not a lexical
     * accident, is what removes it).
     */
    private static Artifact callerOfCombo() {
        Evidence evidence = new Evidence("test", "src/CallerX.java", 1, 1, "CallerX",
                "fixture", Confidence.EXACT);
        return new Artifact("java.class:CallerX", "java.class", "root", "CallerX",
                "com.example.CallerX", "summary", "CallerX fixture caller text",
                "src/CallerX.java:L1", Map.of(), "test", GEN, List.of(evidence));
    }

    private static Link callsCombo(Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/CallerX.java", 5, 5,
                "CallerX -> BandProbeCombo", "fixture", confidence);
        return new Link("java.class:CallerX|calls|java.class:BandProbeCombo", "java.class:CallerX",
                "java.class:BandProbeCombo", "calls", confidence, "fixture", Map.of(), "test", GEN,
                List.of(evidence));
    }

    // ── (d)/(e) graph-appendix fixture (mirrors RetrievalServiceGraphExpandTest) ──

    private static Artifact seedArtifact() {
        Evidence evidence = new Evidence("test", "src/SeedService.java", 1, 2, "SeedService",
                "fixture", Confidence.EXACT);
        return new Artifact("java.class:SeedService", "java.class", "root", "SeedService",
                "com.example.SeedService", "summary SeedService", "SeedService seed retrieval text",
                "src/SeedService.java:L1-L2", Map.of(), "test", GEN, List.of(evidence));
    }

    private static Artifact callerArtifact() {
        Evidence evidence = new Evidence("test", "src/CallerService.java", 1, 2, "CallerService",
                "fixture", Confidence.EXACT);
        return new Artifact("java.class:CallerService", "java.class", "root", "CallerService",
                "com.example.CallerService", "summary CallerService", "CallerService caller text",
                "src/CallerService.java:L1-L2", Map.of(), "test", GEN, List.of(evidence));
    }

    private static Link callsLink() {
        Evidence evidence = new Evidence("test", "src/CallerService.java", 5, 5,
                "CallerService -> SeedService", "fixture", Confidence.INFERRED);
        return new Link("java.class:CallerService|calls|java.class:SeedService", "java.class:CallerService",
                "java.class:SeedService", "calls", Confidence.INFERRED, "fixture", Map.of(), "test", GEN,
                List.of(evidence));
    }

    /**
     * A Lucene search pinned to {@code legacy} tokenization.
     *
     * <p>This suite is about graph expansion / phase filtering / reload, not about tokenization, and
     * its fixtures name types {@code SeedService}, {@code CallerService} and the like. Under the
     * {@code identifier-aware} default those share the constituent {@code service}, so exact-set
     * assertions pick up unrelated fixture types and the suite fails for a reason that is not its
     * subject. Pinning keeps each oracle measuring what it was written to measure. The precision
     * cost of the default is asserted on purpose in the lucene module's
     * {@code IdentifierAwarePartialMatchTest}.
     */
    private static LuceneArtifactSearch legacyLucene() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.configure(new ProjectProfile("test", java.nio.file.Path.of("."), List.of(), List.of(),
                Map.of("search", Map.of("tokenization", "legacy")), List.of(), Map.of(), null), d -> { });
        return lucene;
    }
}
