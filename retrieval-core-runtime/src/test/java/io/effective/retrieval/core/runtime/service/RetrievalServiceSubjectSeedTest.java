package io.effective.retrieval.core.runtime.service;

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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 299 (T011b): the service-level oracle for subject-seeded graph expansion, driving the full path
 * (real Lucene + on-disk graph snapshot). Covers the TQ-007 matrix — (a) both-expansions-off no-op
 * byte-identity modulo the additive diagnostic, (b) graphExpand-on buried subject neighbours surface,
 * (c) inheritance-only (subjectSeed+implExpand, graphExpand OFF) — plus the I2 below-window positive
 * control (subject ABSENT from the lexical rows, so an append-into-seedRows impl truncates it), FR-009
 * dedup, and the honest stale/absent-snapshot injectedCount=0 case. US1/US2/US3 phases EXTEND this class.
 */
class RetrievalServiceSubjectSeedTest {
    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-299";

    // ─── TQ-007(a): both expansions off ⇒ no-op byte-identity modulo the additive diagnostic ──

    @Test
    void subjectSeedOnBothExpansionsOffIsNoOpByteIdenticalModuloDiagnostic() {
        RetrievalService service = wired(List.of(subjectArtifact(), neighbourTestArtifact()),
                List.of(testsLink()));
        RetrievalControls off = controls();
        RetrievalControls seedNoExpand = off.withSubjectSeed(true); // both graphExpand & implExpand off

        AgentNavigationResponse<RankedResult> offResp = service.searchArtifactsForAgent(
                "Orchestrator", null, null, off);
        AgentNavigationResponse<RankedResult> seedResp = service.searchArtifactsForAgent(
                "Orchestrator", null, null, seedNoExpand);

        // Rows + cursor + confidence byte-identical (the subject resolved but seeded nothing — no-op).
        assertThat(seedResp.data()).isEqualTo(offResp.data());
        assertThat(seedResp.continuation()).isEqualTo(offResp.continuation());
        assertThat(seedResp.responseConfidence()).isEqualTo(offResp.responseConfidence());
        // Only the additive subject_seed.applied diagnostic differs (resolved-but-no-op).
        assertThat(offResp.diagnostics()).doesNotContain(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED);
        assertThat(seedResp.diagnostics()).contains(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED);
        assertThat(seedResp.data()).allMatch(r -> r.seedSubjectId() == null);
    }

    // ─── I2 / TQ-007(b): a subject ABSENT from the lexical top-15 still injects its neighbour ──

    @Test
    void buriedSubjectNeighbourSurfacesOnlyViaSubjectSeed_belowWindowPositiveControl() {
        // 18 "Handler" filler methods flood the lexical seed window; the subject class "Orchestrator" is
        // ABSENT from the lexical result set for this query, so an append-into-seedRows impl would truncate
        // it. Only the priority-seed lane can surface its reverse `tests` neighbour.
        List<Artifact> corpus = new ArrayList<>(handlerFillers(18));
        corpus.add(subjectArtifact());
        corpus.add(neighbourTestArtifact());
        RetrievalService service = wired(corpus, List.of(testsLink()));

        RetrievalControls graphOnly = controls().withGraphExpand(true);
        AgentNavigationResponse<RankedResult> withoutSeed = service.searchArtifactsForAgent(
                "Handler Orchestrator", null, null, graphOnly);
        // Positive control: graphExpand alone does NOT inject the buried subject's neighbour.
        assertThat(withoutSeed.data()).extracting(RankedResult::artifactId)
                .doesNotContain("test.junit.method:CoverageProbe");

        AgentNavigationResponse<RankedResult> withSeed = service.searchArtifactsForAgent(
                "Handler Orchestrator", null, null, graphOnly.withSubjectSeed(true));
        RankedResult injected = withSeed.data().stream()
                .filter(r -> r.artifactId().equals("test.junit.method:CoverageProbe"))
                .findFirst().orElseThrow();
        assertThat(injected.matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(injected.seedSubjectId()).isEqualTo("java.class:Orchestrator");
        assertThat(withSeed.diagnostics()).contains(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED);
    }

    // ─── Feature 319 (US1 acceptance scenario 3): the Cause-A failure pair, under a kind filter ──

    @Test
    void aBuriedSubjectUnderAKindFilterNoLongerReportsAnEmptyExpansionAndNoResults() {
        // This is the covers-query shape from ROADMAP #85 reduced to a fixture: the subject is buried
        // below the lexical seed window AND the caller narrows to the neighbour's kind. On the shipped
        // pre-319 posture that combination produced `search.graph_expansion_empty` +
        // `retrieval.no_results` — an answer of nothing, on a question the graph could already answer.
        // Measured on the real roster this is moat-03/04/12/14 going from resultsAvailable 0 to 5.
        //
        // The assertion is on the DIAGNOSTIC PAIR rather than only on the row, because those two codes
        // are what an agent reads to decide whether to give up. A fix that returned the row while still
        // announcing an empty expansion would be half a fix.
        List<Artifact> corpus = new ArrayList<>(handlerFillers(18));
        corpus.add(subjectArtifact());
        corpus.add(neighbourTestArtifact());
        RetrievalService service = wired(corpus, List.of(testsLink()));
        RetrievalControls graphOnly = controls().withGraphExpand(true);

        AgentNavigationResponse<RankedResult> before = service.searchArtifactsForAgent(
                "Handler Orchestrator", "test.junit.method", null, graphOnly);
        assertThat(before.data()).as("the pre-319 posture answers nothing here").isEmpty();
        // The empty-answer companion code here is `retrieval.over_constrained`, NOT the
        // `retrieval.no_results` the live corpus emits for the same shape. Written the other way
        // first and corrected against the failure rather than the assumption: this fixture's kind
        // filter names a kind the corpus does hold, so feature 226's ordering prefers the
        // over-constrained explanation. The claim under test is unaffected — both codes say "your
        // answer is empty", and what must disappear is the pair, whichever companion it carries.
        assertThat(before.diagnostics())
                .containsExactly(SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY,
                        "retrieval.over_constrained");

        AgentNavigationResponse<RankedResult> after = service.searchArtifactsForAgent(
                "Handler Orchestrator", "test.junit.method", null, graphOnly.withSubjectSeed(true));
        assertThat(after.data()).extracting(RankedResult::artifactId)
                .containsExactly("test.junit.method:CoverageProbe");
        assertThat(after.diagnostics())
                .doesNotContain(SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY,
                        "retrieval.over_constrained", "retrieval.no_results");
    }

    // ─── TQ-007(c): inheritance-only cell — subjectSeed + implExpand on, graphExpand OFF ──

    @Test
    void inheritanceOnlyCellSeedsSubjectViaImplExpandWithGraphExpandOff() {
        // The subject interface is ABSENT from the lexical rows (Handler fillers flood them); with
        // implExpand on and graphExpand OFF, the priority seed still drives the reverse implements walk.
        List<Artifact> corpus = new ArrayList<>(handlerFillers(18));
        corpus.add(interfaceSubjectArtifact());
        corpus.add(implArtifact());
        RetrievalService service = wired(corpus, List.of(implementsLink()));

        RetrievalControls implOnly = controls().withImplExpand(true).withSubjectSeed(true); // graphExpand off

        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent(
                "Handler IOrchestrator", null, null, implOnly);

        RankedResult impl = resp.data().stream()
                .filter(r -> r.artifactId().equals("java.class:OrchestratorImpl"))
                .findFirst().orElseThrow();
        assertThat(impl.matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(impl.seedSubjectId()).isEqualTo("java.interface:IOrchestrator");
        assertThat(impl.explanation())
                .isEqualTo("graph-expanded from java.interface:IOrchestrator via implements (EXACT)");
    }

    // ─── FR-009: a subject present in the lexical top-N ⇒ its neighbour injected exactly once ──

    @Test
    void subjectInLexicalTopNInjectsNeighbourExactlyOnceStampedWithSubject() {
        // "Orchestrator" resolves AND is a lexical row (rank 1). It is both a lexical seed and a priority
        // seed; the reranker must walk it once and inject its neighbour a single time.
        RetrievalService service = wired(List.of(subjectArtifact(), neighbourTestArtifact()),
                List.of(testsLink()));

        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent(
                "Orchestrator", null, null, controls().withGraphExpand(true).withSubjectSeed(true));

        long neighbourCount = resp.data().stream()
                .filter(r -> r.artifactId().equals("test.junit.method:CoverageProbe")).count();
        assertThat(neighbourCount).isEqualTo(1);
        RankedResult injected = resp.data().stream()
                .filter(r -> r.artifactId().equals("test.junit.method:CoverageProbe"))
                .findFirst().orElseThrow();
        assertThat(injected.seedSubjectId()).isEqualTo("java.class:Orchestrator");
        // The subject's own lexical row is present exactly once and carries NO seedSubjectId.
        assertThat(resp.data().stream().filter(r -> r.artifactId().equals("java.class:Orchestrator")).count())
                .isEqualTo(1);
        assertThat(resp.data().stream()
                .filter(r -> r.artifactId().equals("java.class:Orchestrator"))
                .findFirst().orElseThrow().seedSubjectId()).isNull();
    }

    // ─── stale/absent snapshot: subject resolves by name but is absent from the graph ⇒ injectedCount=0 ──

    @Test
    void subjectResolvedButAbsentFromSnapshotInjectsNothingHonestly() {
        // The subject is present in the LUCENE index (so resolveSymbol finds it by name) but ABSENT from the
        // graph snapshot (its id is not an snapshot artifact) ⇒ the reranker's dangling guard drops it ⇒
        // zero injected rows. subject_seed.applied still fires (the subject DID resolve), honestly reporting
        // no injection.
        RetrievalService service = wiredSplit(
                List.of(subjectArtifact(), neighbourTestArtifact()), // Lucene sees the subject
                List.of(neighbourTestArtifact()),                    // graph snapshot does NOT contain it
                List.of());

        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent(
                "Orchestrator", null, null, controls().withGraphExpand(true).withSubjectSeed(true));

        assertThat(resp.data()).extracting(RankedResult::matchPhase).doesNotContain(MatchPhase.GRAPH);
        assertThat(resp.data()).allMatch(r -> r.seedSubjectId() == null);
        assertThat(resp.diagnostics()).contains(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED);
        // TQ-009 (service level): zero injection ⇒ rows AND cursor byte-identical to control-off.
        AgentNavigationResponse<RankedResult> controlOff = service.searchArtifactsForAgent(
                "Orchestrator", null, null, controls().withGraphExpand(true));
        assertThat(resp.data()).isEqualTo(controlOff.data());
        assertThat(resp.continuation()).isEqualTo(controlOff.continuation());
    }

    // ─── FR-008 (moat-03/04 shape): subject kind ≠ result kind ⇒ subject seeds requested-kind neighbours
    //     while the subject's own row is excluded by the kind filter ──

    @Test
    void kindFilteredSubjectSeedsRequestedKindNeighbourWhileSubjectRowAbsent() {
        RetrievalService service = wired(List.of(subjectArtifact(), neighbourTestArtifact()),
                List.of(testsLink()));

        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent(
                "Orchestrator", "test.junit.method", null,
                controls().withGraphExpand(true).withSubjectSeed(true));

        // The subject class is filtered OUT of the visible results (kind mismatch)...
        assertThat(resp.data()).extracting(RankedResult::artifactId)
                .doesNotContain("java.class:Orchestrator");
        // ...but it still seeded the reverse-`tests` walk, so its covering test method (requested kind)
        // surfaces, stamped with the subject id.
        RankedResult injected = resp.data().stream()
                .filter(r -> r.artifactId().equals("test.junit.method:CoverageProbe"))
                .findFirst().orElseThrow();
        assertThat(injected.matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(injected.seedSubjectId()).isEqualTo("java.class:Orchestrator");
    }

    // ─── FR-002 (INV-1): default-off (subjectSeed absent) produces ZERO feature artifacts ──

    @Test
    void defaultOffProducesNoSubjectSeedArtifacts() {
        RetrievalService service = wired(List.of(subjectArtifact(), neighbourTestArtifact()),
                List.of(testsLink()));

        // controls() leaves subjectSeed at its default (false); graphExpand on to exercise the appendix.
        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent(
                "Orchestrator", null, null, controls().withGraphExpand(true));

        assertThat(resp.diagnostics()).doesNotContain(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED,
                SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT);
        assertThat(resp.data()).allMatch(r -> r.seedSubjectId() == null);
        assertThat(resp.refinementHints()).noneMatch(h ->
                h.reason().equals(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED)
                        || h.reason().equals(SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT));
    }

    @Test
    void noDistinctiveSubjectEmitsNoSubjectDiagnosticAndByteIdenticalRows() {
        // A prose-only query ("service manager") has no identifier-shaped token ⇒ no subject resolves ⇒
        // subject_seed.no_subject, and rows/cursor identical to control-off.
        RetrievalService service = wired(List.of(subjectArtifact(), neighbourTestArtifact()),
                List.of(testsLink()));

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "service manager", null, null, controls().withGraphExpand(true));
        AgentNavigationResponse<RankedResult> seed = service.searchArtifactsForAgent(
                "service manager", null, null, controls().withGraphExpand(true).withSubjectSeed(true));

        assertThat(seed.data()).isEqualTo(off.data());
        assertThat(seed.continuation()).isEqualTo(off.continuation());
        assertThat(seed.diagnostics()).contains(SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT);
        assertThat(seed.diagnostics()).doesNotContain(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED);
    }

    // ─── Feature 319 (ROADMAP #85): the blank query keeps ONE root-cause code ──

    @Test
    void aBlankQueryReportsOnlyItsOwnRootCauseEvenWithSubjectSeedingOn() {
        // Feature 257 makes `search.empty_query_no_enumeration` the SINGLE root-cause code for a blank
        // query — it supersedes every request-side explanation, because nothing else is true of a query
        // that enumerates nothing by construction. Feature 299's "always report" rule would have
        // appended `subject_seed.no_subject` beside it the moment the control defaulted ON, which is
        // exactly what feature 319's blast-radius census caught. A second code that is trivially true
        // and tells the agent nothing is not additive information; it is dilution of a signal chosen to
        // be singular.
        RetrievalService service = wired(List.of(subjectArtifact(), neighbourTestArtifact()),
                List.of(testsLink()));

        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent(
                "  ", null, null, controls().withGraphExpand(true).withSubjectSeed(true));

        assertThat(resp.diagnostics())
                .as("a blank query answers with its own root cause and nothing else")
                .containsExactly(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
    }

    @Test
    void aQueryWithNoResolvableSubjectStillReportsBecause299sRuleIsUntouched() {
        // The counterweight to the test above, and the reason the fix is scoped to BLANK rather than to
        // "no subject resolved". A real query that resolves nothing must still say so — that is what
        // makes the control's no-op case visible instead of silent. If the 319 change had been written
        // as "suppress the diagnostic when no subject resolved", this test would fail.
        RetrievalService service = wired(List.of(subjectArtifact(), neighbourTestArtifact()),
                List.of(testsLink()));

        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent(
                "service manager", null, null, controls().withGraphExpand(true).withSubjectSeed(true));

        assertThat(resp.diagnostics()).contains(SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT);
    }

    // ─── US3 (T027/SC-003): the applied hint carries the structured audit payload ──

    @Test
    void subjectSeedAppliedHintCarriesStructuredPayload() {
        RetrievalService service = wired(List.of(subjectArtifact(), neighbourTestArtifact()),
                List.of(testsLink()));

        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent(
                "Orchestrator", null, null, controls().withGraphExpand(true).withSubjectSeed(true));

        RefinementHint hint = resp.refinementHints().stream()
                .filter(h -> h.reason().equals(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED))
                .findFirst().orElseThrow();
        Map<String, Object> data = hint.suggestedPatch();
        // Feature 390 (FR-011a): the raw query embed is gone; the hint names the ISSUED terms instead.
        assertThat(data).containsOnlyKeys("queryTerms", "subjectIds", "injectedCount", "expansionActive", "skips");
        assertThat(data.get("queryTerms")).isEqualTo(java.util.List.of("orchestrator"));
        assertThat(data.get("subjectIds")).isEqualTo(List.of("java.class:Orchestrator"));
        assertThat(data.get("injectedCount")).isEqualTo(1);
        assertThat(data.get("expansionActive")).isEqualTo(true);
        assertThat(data.get("skips")).isEqualTo(List.of());
    }

    // ─── US3 (T027/I5): a seeding query paginates across pages with NO cursor-parameter mismatch ──

    @Test
    void seedingQueryPaginatesAcrossPagesWithoutCursorMismatch() {
        List<Artifact> corpus = new ArrayList<>(handlerFillers(18));
        corpus.add(subjectArtifact());
        corpus.add(neighbourTestArtifact());
        RetrievalService service = wired(corpus, List.of(testsLink()));
        RetrievalControls paged = new RetrievalControls(0.0, 2, 1 << 20, 8, 8, 200, true, Set.of(), Set.of())
                .withGraphExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent(
                "Handler Orchestrator", null, null, paged);
        assertThat(page1.continuation()).isNotNull();
        String cursor = page1.continuation().cursor();
        assertThat(cursor).isNotBlank();

        AgentNavigationResponse<RankedResult> page2 = service.searchArtifactsForAgent(
                "Handler Orchestrator", null, null, paged, cursor);
        // The outcome-derived subjectSeed cursor discriminator is stable page-to-page (deterministic
        // resolution on a fixed snapshot) — no false cursor-parameter mismatch, and page 2 advances.
        assertThat(page2.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(page2.data()).isNotEmpty();
        assertThat(page2.data().get(0).artifactId()).isNotEqualTo(page1.data().get(0).artifactId());
    }

    // ─── Polish (T031/FR-013): subjectSeed + graphExpand + implExpand ⇒ no double-injection ──

    @Test
    void composeAllThreeExpansionFlagsInjectSharedNeighbourExactlyOnce() {
        // The subject's reverse-`tests` neighbour is reachable through the single shared 280∪293 reverse
        // walk; with all three flags on it must be injected exactly once (no extra dedup mechanism).
        RetrievalService service = wired(List.of(subjectArtifact(), neighbourTestArtifact()),
                List.of(testsLink()));
        RetrievalControls all = controls().withGraphExpand(true).withImplExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent(
                "Orchestrator", null, null, all);

        List<String> ids = resp.data().stream().map(RankedResult::artifactId).toList();
        assertThat(ids).doesNotHaveDuplicates();
        assertThat(ids).filteredOn(id -> id.equals("test.junit.method:CoverageProbe")).hasSize(1);
    }

    // ─────────────────────────────────────────── fixtures ──

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 50, 1 << 20, 8, 8, 200, true, Set.of(), Set.of());
    }

    private RetrievalService wired(List<Artifact> artifacts, List<Link> links) {
        return wiredSplit(artifacts, artifacts, links);
    }

    /** Lucene and graph snapshot may hold DIFFERENT artifact sets (for the absent-from-snapshot case). */
    private RetrievalService wiredSplit(List<Artifact> luceneArtifacts, List<Artifact> graphArtifacts,
            List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(luceneArtifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, graphArtifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, luceneArtifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-06-21T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static List<Artifact> handlerFillers(int count) {
        List<Artifact> fillers = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String suffix = String.format("%02d", i);
            String id = "java.method:Handler" + suffix;
            fillers.add(new Artifact(id, "java.method", "root", "Handler" + suffix,
                    "com.example.Handler" + suffix, "summary", "handler text", "src/H" + suffix + ".java",
                    Map.of(), "test", GEN, List.of(new Evidence("test", "src/H" + suffix + ".java", 1, 1, id,
                    "fixture", Confidence.EXACT))));
        }
        return fillers;
    }

    /** The subject class, resolvable by the name "Orchestrator"; its searchable text avoids "Handler". */
    private static Artifact subjectArtifact() {
        return new Artifact("java.class:Orchestrator", "java.class", "root", "Orchestrator",
                "com.example.Orchestrator", "summary", "orchestration text only", "src/Orchestrator.java",
                Map.of(), "test", GEN, List.of(new Evidence("test", "src/Orchestrator.java", 1, 1,
                "java.class:Orchestrator", "fixture", Confidence.EXACT)));
    }

    /** A test.junit.method that reverse-`tests` the subject; its text never matches the query lexically. */
    private static Artifact neighbourTestArtifact() {
        return new Artifact("test.junit.method:CoverageProbe", "test.junit.method", "root",
                "CoverageProbe", "com.example.CoverageProbe", "summary", "unrelated coverage text",
                "src/CoverageProbe.java", Map.of(), "test", GEN, List.of(new Evidence("test",
                "src/CoverageProbe.java", 1, 1, "test.junit.method:CoverageProbe", "fixture",
                Confidence.EXACT)));
    }

    private static Link testsLink() {
        return new Link("test.junit.method:CoverageProbe|tests|java.class:Orchestrator",
                "test.junit.method:CoverageProbe", "java.class:Orchestrator", "tests", Confidence.EXACT,
                "fixture", Map.of(), "test", GEN, List.of(new Evidence("test", "src/CoverageProbe.java",
                1, 1, "x", "fixture", Confidence.EXACT)));
    }

    /** A subject interface resolvable by "IOrchestrator"; searchable text avoids "Handler". */
    private static Artifact interfaceSubjectArtifact() {
        return new Artifact("java.interface:IOrchestrator", "java.interface", "root", "IOrchestrator",
                "com.example.IOrchestrator", "summary", "orchestration interface text",
                "src/IOrchestrator.java", Map.of(), "test", GEN, List.of(new Evidence("test",
                "src/IOrchestrator.java", 1, 1, "java.interface:IOrchestrator", "fixture", Confidence.EXACT)));
    }

    private static Artifact implArtifact() {
        return new Artifact("java.class:OrchestratorImpl", "java.class", "root", "OrchestratorImpl",
                "com.example.OrchestratorImpl", "summary", "impl text", "src/OrchestratorImpl.java",
                Map.of(), "test", GEN, List.of(new Evidence("test", "src/OrchestratorImpl.java", 1, 1,
                "java.class:OrchestratorImpl", "fixture", Confidence.EXACT)));
    }

    /** OrchestratorImpl --implements--> IOrchestrator : the reverse inheritance neighbour of the subject. */
    private static Link implementsLink() {
        return new Link("java.class:OrchestratorImpl|implements|java.interface:IOrchestrator",
                "java.class:OrchestratorImpl", "java.interface:IOrchestrator", "implements", Confidence.EXACT,
                "fixture", Map.of(), "test", GEN, List.of(new Evidence("test", "src/OrchestratorImpl.java",
                1, 1, "x", "fixture", Confidence.EXACT)));
    }

    // ------------------------------------------------------------ feature 390 (FR-014 / T024)

    /**
     * FR-014 on the LIVE service path: a giant query on both queryModes never throws (the
     * constructor ceiling is a guard for the next producer, not a runtime branch), and every
     * query-carrying payload stays non-empty and free of request text.
     *
     * <p>Feature 392: the giant query is exactly {@code QueryGuardBounds.CEILING} code points. It
     * used to be 208,007; above the caller-query ceiling the request is now REFUSED before any seed
     * producer runs ({@code QueryCeilingRefusalTest} covers that page), so the largest query that
     * can reach the sites this test sweeps is the ceiling itself -- still 25x the guard threshold,
     * and still the size class 390's defect lived in.
     */
    @Test
    void aGiantQueryOnBothModesNeverThrowsAndEveryQueryCarryingPayloadStaysBounded() {
        RetrievalService service = wired(List.of(subjectArtifact(), neighbourTestArtifact()),
                List.of(testsLink()));
        StringBuilder giantBuilder = new StringBuilder("Orchestrator ");
        while (giantBuilder.codePointCount(0, giantBuilder.length())
                < io.effective.retrieval.core.api.model.QueryGuardBounds.CEILING) {
            giantBuilder.append("pasted stack trace line\n");
        }
        String giant = giantBuilder.substring(0, io.effective.retrieval.core.api.model.QueryGuardBounds.CEILING);
        assertThat(giant.codePointCount(0, giant.length()))
                .isEqualTo(io.effective.retrieval.core.api.model.QueryGuardBounds.CEILING);
        RetrievalControls on = controls().withGraphExpand(true).withSubjectSeed(true).withMemberSeed(true)
                .withRecallFloor(true);
        Set<String> affected = Set.of(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED,
                SearchDiagnosticCodes.SUBJECT_SEED_APPLIED, SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT,
                SearchDiagnosticCodes.MEMBER_SEED_APPLIED, SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED);

        for (RetrievalControls controls : List.of(on, on.withQueryMode("verbatim"))) {
            AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent(giant, null, null, controls);
            List<RefinementHint> hits = resp.refinementHints().stream()
                    .filter(h -> affected.contains(h.reason())).toList();
            assertThat(hits).as("the subject/member sites fire on mode %s", controls.queryMode()).isNotEmpty();
            for (RefinementHint hint : hits) {
                Map<String, Object> patch = hint.suggestedPatch();
                assertThat(patch).as(hint.reason()).isNotEmpty();
                assertThat(patch.keySet()).as(hint.reason()).containsAnyOf("queryTerms", "query");
                Object query = patch.get("query");
                if (query != null) {
                    assertThat(query).isEqualTo("<your original query>");
                }
                assertThat(String.valueOf(patch)).doesNotContain("pasted stack trace line");
            }
        }
    }
}
