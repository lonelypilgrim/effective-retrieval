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
import io.effective.retrieval.core.runtime.service.search.MemberSeedResponseComparison;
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
 * Feature 309 — the service-level oracle for member-aware subject seeding (contract C1, C6, C7, C8, C11).
 *
 * <p>The fixture reproduces the defect this feature exists for, in miniature: a query names the type
 * {@code Orchestrator}; the caller calls the type's declared METHOD, not the type. Subject seeding alone
 * therefore injects nothing — reproduced live on eight OpenMRS subjects, and reproduced here as a
 * positive control — while member seeding reaches the caller in one hop from the member.
 *
 * <p>Comparison standards follow FR-000: control OFF is asserted BYTE-IDENTICAL; control ON but inert is
 * asserted RESULT-EQUIVALENT, because FR-014 requires the additive diagnostic on exactly those paths.
 */
class RetrievalServiceMemberSeedTest {
    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-309";
    private static final String SUBJECT = "java.class:Orchestrator";
    private static final String MEMBER = "java.method:Orchestrator#dispatch()";
    private static final String CALLER = "java.method:Client#run()";

    // ─── C1 / FR-001: control off ⇒ BYTE-identical ──

    @Test
    void memberSeedOffIsByteIdenticalToTheControlOffResponse() {
        RetrievalService service = wired(callerCallsMemberCorpus(), callerCallsMemberLinks());
        RetrievalControls graphConsuming = controls().withGraphExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "Orchestrator", null, null, graphConsuming);
        AgentNavigationResponse<RankedResult> explicitFalse = service.searchArtifactsForAgent(
                "Orchestrator", null, null, graphConsuming.withMemberSeed(false));

        assertThat(explicitFalse).isEqualTo(off);
        assertThat(off.diagnostics()).doesNotContain(SearchDiagnosticCodes.MEMBER_SEED_APPLIED,
                SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED);
    }

    // ─── C1 / FR-006: control on but inert ⇒ RESULT-equivalent + the honest reason ──

    @Test
    void expansionOffIsResultEquivalentToControlOffAndReportsExpansionOff() {
        RetrievalService service = wired(callerCallsMemberCorpus(), callerCallsMemberLinks());
        RetrievalControls noExpansion = controls().withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "Orchestrator", null, null, noExpansion);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "Orchestrator", null, null, noExpansion.withMemberSeed(true));

        assertResultEquivalent(on, off);
        assertThat(on.diagnostics()).contains(SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED);
        assertThat(reasonOf(on)).isEqualTo(SearchDiagnosticCodes.MEMBER_SEED_REASON_EXPANSION_OFF);
        // Feature 390 (FR-011a): the member_seed payload names the issued terms, never the raw query.
        Map<String, Object> patch = on.refinementHints().stream()
                .filter(h -> SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED.equals(h.reason()))
                .findFirst().orElseThrow().suggestedPatch();
        assertThat(patch).containsOnlyKeys("queryTerms", "subjectIds", "reason");
        assertThat(patch.get("queryTerms")).isEqualTo(List.of("orchestrator"));
    }

    @Test
    void subjectSeedOffIsResultEquivalentToControlOffAndReportsSubjectSeedOff() {
        RetrievalService service = wired(callerCallsMemberCorpus(), callerCallsMemberLinks());
        RetrievalControls graphOnly = controls().withGraphExpand(true);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "Orchestrator", null, null, graphOnly);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "Orchestrator", null, null, graphOnly.withMemberSeed(true));

        assertResultEquivalent(on, off);
        assertThat(reasonOf(on)).isEqualTo(SearchDiagnosticCodes.MEMBER_SEED_REASON_SUBJECT_SEED_OFF);
    }

    @Test
    void anAbsentSnapshotReportsSnapshotUnavailableRatherThanExpansionOff() {
        // Expansion IS enabled; the graph is not servable. Reporting `expansion_off` here would be a
        // false statement about the request and would send a reader to the wrong flag.
        RetrievalService service = wiredWithoutSnapshot(callerCallsMemberCorpus());
        RetrievalControls graphConsuming = controls().withGraphExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "Orchestrator", null, null, graphConsuming.withMemberSeed(true));

        assertThat(reasonOf(on))
                .isEqualTo(SearchDiagnosticCodes.MEMBER_SEED_REASON_SNAPSHOT_UNAVAILABLE);
        assertThat(on.diagnostics()).contains(SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED);
    }

    @Test
    void aMethodSubjectReportsNoTypeSubjectAndIsResultEquivalentToControlOff() {
        // The query names the METHOD, which resolves as a subject in its own right. A method declares
        // nothing, so member seeding is inert — but for a different reason than the flags being off.
        RetrievalService service = wired(callerCallsMemberCorpus(), callerCallsMemberLinks());
        RetrievalControls graphConsuming = controls().withGraphExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "Client#run()", null, null, graphConsuming);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "Client#run()", null, null, graphConsuming.withMemberSeed(true));

        assertResultEquivalent(on, off);
        assertThat(reasonOf(on)).isEqualTo(SearchDiagnosticCodes.MEMBER_SEED_REASON_NO_TYPE_SUBJECT);
    }

    @Test
    void aTypeWithNoDeclaredMemberReportsNoEligibleMember() {
        // A marker type: resolvable, expandable in principle, declaring nothing. The distinction from
        // `no_type_subject` matters — one says "you named the wrong thing", the other "there was nothing
        // to seed".
        List<Artifact> corpus = List.of(artifact("java.class:Marker", "java.class", "Marker",
                "marker text"), artifact(CALLER, "java.method", "Client#run()", "client text"));
        RetrievalService service = wired(corpus, List.of());
        RetrievalControls graphConsuming = controls().withGraphExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "Marker", null, null, graphConsuming.withMemberSeed(true));

        assertThat(reasonOf(on)).isEqualTo(SearchDiagnosticCodes.MEMBER_SEED_REASON_NO_ELIGIBLE_MEMBER);
    }

    // ─── C1 / US1 AC1: the capability, with its positive control ──

    @Test
    void theCallerOfATypesMethodSurfacesOnlyWithMemberSeedingAndIsAttributedToTheType() {
        RetrievalService service = wired(callerCallsMemberCorpus(), callerCallsMemberLinks());
        RetrievalControls graphConsuming = controls().withGraphExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> without = service.searchArtifactsForAgent(
                "Orchestrator", null, null, graphConsuming);
        AgentNavigationResponse<RankedResult> with = service.searchArtifactsForAgent(
                "Orchestrator", null, null, graphConsuming.withMemberSeed(true));

        // Positive control — this is the defect, reproduced: a type seed reaches no caller, because no
        // `calls` edge targets a type.
        assertThat(without.data()).extracting(RankedResult::artifactId).doesNotContain(CALLER);
        // With member seeding the caller surfaces, attributed to the TYPE the query named.
        assertThat(with.data()).extracting(RankedResult::artifactId).contains(CALLER);
        RankedResult injected = with.data().stream()
                .filter(r -> r.artifactId().equals(CALLER)).findFirst().orElseThrow();
        assertThat(injected.seedSubjectId()).isEqualTo(SUBJECT);
        assertThat(with.diagnostics()).contains(SearchDiagnosticCodes.MEMBER_SEED_APPLIED);
    }

    @Test
    void exactlyOneMemberSeedCodeIsEmittedWheneverTheControlIsOn() {
        RetrievalService service = wired(callerCallsMemberCorpus(), callerCallsMemberLinks());
        RetrievalControls graphConsuming = controls().withGraphExpand(true).withSubjectSeed(true);

        for (RetrievalControls variant : List.of(
                controls().withMemberSeed(true),                                   // expansion off
                controls().withGraphExpand(true).withMemberSeed(true),             // subject seeding off
                graphConsuming.withMemberSeed(true))) {                            // applied
            AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                    "Orchestrator", null, null, variant);

            long codes = response.diagnostics().stream()
                    .filter(c -> c.startsWith("member_seed.")).count();
            assertThat(codes).as("controls %s", variant).isEqualTo(1L);
        }
    }

    // ─── C8 / FR-015 / TQ-008b: the no-effect cursor and the all-filtered path ──

    @Test
    void anInertRequestMintsTheControlOffCursor() {
        RetrievalService service = wired(callerCallsMemberCorpus(), callerCallsMemberLinks());
        RetrievalControls graphOnly = controls().withGraphExpand(true); // subject seeding off ⇒ inert

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "Orchestrator", null, null, graphOnly);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "Orchestrator", null, null, graphOnly.withMemberSeed(true));

        assertThat(on.continuation()).isEqualTo(off.continuation());
    }

    @Test
    void allNeighboursFilteredYieldsAppliedDiagnosticAndTheControlOffCursor() {
        // TQ-008b: members ARE seeded (so the diagnostic is `applied` — none of the five not-applied
        // causes holds), but the active kindFilter removes every neighbour they reach, so member seeding
        // had no EFFECT and pagination must be indistinguishable from control-off.
        RetrievalService service = wired(callerCallsMemberCorpus(), callerCallsMemberLinks());
        RetrievalControls graphConsuming = controls().withGraphExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "Orchestrator", "java.class", null, graphConsuming);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "Orchestrator", "java.class", null, graphConsuming.withMemberSeed(true));

        assertThat(on.diagnostics()).contains(SearchDiagnosticCodes.MEMBER_SEED_APPLIED);
        assertThat(on.data()).extracting(RankedResult::artifactId).doesNotContain(CALLER);
        assertThat(on.continuation()).isEqualTo(off.continuation());
        assertResultEquivalent(on, off);
    }

    // ─── C11 / FR-019: inheritance-only expansion is NOT a no-op ──

    @Test
    void inheritanceOnlyExpansionInjectsTheOverridersOfTheSubjectsMethods() {
        List<Artifact> corpus = new ArrayList<>(List.of(
                artifact(SUBJECT, "java.class", "Orchestrator", "orchestration text"),
                artifact(MEMBER, "java.method", "dispatch", "dispatch text"),
                artifact("java.method:SubOrchestrator#dispatch()", "java.method", "dispatch",
                        "subclass dispatch text")));
        List<Link> links = List.of(
                link(SUBJECT, MEMBER, "declares"),
                link("java.method:SubOrchestrator#dispatch()", MEMBER, "overrides"));
        RetrievalService service = wired(corpus, links);
        RetrievalControls inheritanceOnly = controls().withImplExpand(true).withSubjectSeed(true);

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "Orchestrator", null, null, inheritanceOnly.withMemberSeed(true));

        assertThat(on.diagnostics()).contains(SearchDiagnosticCodes.MEMBER_SEED_APPLIED);
        assertThat(on.data()).extracting(RankedResult::artifactId)
                .contains("java.method:SubOrchestrator#dispatch()");
        RankedResult injected = on.data().stream()
                .filter(r -> r.artifactId().equals("java.method:SubOrchestrator#dispatch()"))
                .findFirst().orElseThrow();
        assertThat(injected.seedSubjectId()).isEqualTo(SUBJECT);
    }

    // ─── SC-006: determinism ──

    @Test
    void twoIdenticalRequestsProduceByteIdenticalResponses() {
        RetrievalService service = wired(callerCallsMemberCorpus(), callerCallsMemberLinks());
        RetrievalControls on = controls().withGraphExpand(true).withSubjectSeed(true).withMemberSeed(true);

        assertThat(service.searchArtifactsForAgent("Orchestrator", null, null, on))
                .isEqualTo(service.searchArtifactsForAgent("Orchestrator", null, null, on));
    }

    // ─── Feature 473 (FR-007 bullet 2 / TQ-001a): the injected count follows the SERVED copy ──

    private static final String MEMBER_CALLER = "java.method:Zulu#runOrchestrator()";
    private static final String TYPE_CALLER = "java.method:Zed#zedOrchestrator()";

    /**
     * Both deep callers have a lexical copy beyond the page (a long text dilutes their one
     * {@code orchestrator} term below eight helpers). Every GRAPH row scores 1.0, so the appendix is
     * ordered by id: {@code Alpha} (no lexical copy), {@code Zed} (type-seeded), {@code Zulu}
     * (member-seeded).
     */
    private static List<Artifact> deepCallersCorpus() {
        List<Artifact> corpus = new ArrayList<>(List.of(
                artifact(SUBJECT, "java.class", "Orchestrator", "orchestration text"),
                artifact(MEMBER, "java.method", "dispatch", "dispatch text"),
                artifact("java.class:Alpha", "java.class", "Alpha", "alpha body"),
                artifact(TYPE_CALLER, "java.method", "zedOrchestrator", "zed text" + DILUTING_TAIL),
                artifact(MEMBER_CALLER, "java.method", "runOrchestrator", "zulu text" + DILUTING_TAIL)));
        for (int i = 1; i <= 8; i++) {
            corpus.add(artifact("java.class:OrchestratorHelper" + i, "java.class", "OrchestratorHelper" + i,
                    "orchestrator helper " + i));
        }
        return corpus;
    }

    private static final String DILUTING_TAIL =
            " with a long tail of many other unrelated words diluting the term orchestrator here";

    private static List<Link> deepCallersLinks() {
        return List.of(link(SUBJECT, MEMBER, "declares"), link("java.class:Alpha", SUBJECT, "calls"),
                link(TYPE_CALLER, SUBJECT, "calls"), link(MEMBER_CALLER, MEMBER, "calls"));
    }

    @Test
    void aPromotedMemberSeededRowCountsAndADroppedOneDoesNot_473() {
        RetrievalService service = wired(deepCallersCorpus(), deepCallersLinks());
        RetrievalControls on = controls().withGraphExpand(true).withSubjectSeed(true).withMemberSeed(true);
        List<String> unpaged = service.searchArtifactsForAgent("Orchestrator", null, null, controls()).data()
                .stream().map(RankedResult::artifactId).toList();
        assertThat(unpaged.indexOf(MEMBER_CALLER)).as("precondition: a deep lexical copy").isGreaterThan(4);
        assertThat(unpaged.indexOf(TYPE_CALLER)).as("precondition: a deep lexical copy").isGreaterThan(4);

        // maxResults 4: budget 3 holds Alpha, Zed and Zulu, so the member-seeded caller is promoted.
        AgentNavigationResponse<RankedResult> promoted = service.searchArtifactsForAgent("Orchestrator", null,
                null, on.withMaxResults(4));
        assertThat(graphIds(promoted)).containsExactly("java.class:Alpha", TYPE_CALLER, MEMBER_CALLER);
        assertThat(memberSeedHint(promoted).suggestedPatch()).containsEntry("injectedCount", 1);

        // maxResults 3: budget 2 holds Alpha and Zed; Zulu is dropped and its lexical copy stays. That copy
        // is a BM25 row, not an injected neighbour, so it must not be counted (mutant: the winning-seed map
        // is not restricted to the kept appendix).
        AgentNavigationResponse<RankedResult> dropped = service.searchArtifactsForAgent("Orchestrator", null,
                null, on.withMaxResults(3));
        assertThat(graphIds(dropped)).containsExactly("java.class:Alpha", TYPE_CALLER);
        assertThat(memberSeedHint(dropped).suggestedPatch()).containsEntry("injectedCount", 0);
        assertThat(dropped.diagnostics()).contains(SearchDiagnosticCodes.MEMBER_SEED_APPLIED);
    }

    private static List<String> graphIds(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream().filter(r -> r.matchPhase() == MatchPhase.GRAPH)
                .map(RankedResult::artifactId).toList();
    }

    private static RefinementHint memberSeedHint(AgentNavigationResponse<RankedResult> response) {
        return response.refinementHints().stream()
                .filter(h -> h.reason().equals(SearchDiagnosticCodes.MEMBER_SEED_APPLIED)).findFirst().orElseThrow();
    }

    // ─────────────────────────────────────────── helpers ──

    /**
     * FR-000 result-equivalence, through the SHARED helper — a WHOLE-envelope comparison with only the
     * additive {@code member_seed.*} diagnostic and its hint removed.
     *
     * <p>Deliberately not a hand-rolled field-by-field check: the first version of this class compared
     * data, continuation, confidence, pageInfo and diagnostic codes, and silently ignored
     * {@code summary}, {@code truncated}, {@code generationId}, {@code followupHandles},
     * {@code responseSizeBytes} and every hint PAYLOAD — so an inert path that drifted in any of those
     * would have false-greened FR-006. The helper has its own test proving it strips nothing else.
     */
    private static void assertResultEquivalent(AgentNavigationResponse<RankedResult> actual,
            AgentNavigationResponse<RankedResult> expected) {
        assertThat(MemberSeedResponseComparison.withoutMemberSeedDiagnostic(actual))
                .isEqualTo(MemberSeedResponseComparison.withoutMemberSeedDiagnostic(expected));
    }

    private static String reasonOf(AgentNavigationResponse<RankedResult> response) {
        return response.refinementHints().stream()
                .filter(h -> SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED.equals(h.reason()))
                .findFirst()
                .map(h -> String.valueOf(h.suggestedPatch().get("reason")))
                .orElseThrow(() -> new AssertionError("no member_seed.not_applied hint on the response"));
    }

    // ─────────────────────────────────────────── fixtures ──

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 50, 1 << 20, 8, 8, 200, true, Set.of(), Set.of());
    }

    /** The defect in miniature: the caller calls the type's METHOD, never the type. */
    private static List<Artifact> callerCallsMemberCorpus() {
        return List.of(
                artifact(SUBJECT, "java.class", "Orchestrator", "orchestration text"),
                artifact(MEMBER, "java.method", "dispatch", "dispatch text"),
                artifact(CALLER, "java.method", "run", "client invocation text"));
    }

    private static List<Link> callerCallsMemberLinks() {
        return List.of(link(SUBJECT, MEMBER, "declares"), link(CALLER, MEMBER, "calls"));
    }

    private RetrievalService wired(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-06T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    /** Indexed, but with no graph snapshot on disk — the `snapshot_unavailable` arm. */
    private RetrievalService wiredWithoutSnapshot(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-06T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                manifestStore, projectRoot);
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
}
