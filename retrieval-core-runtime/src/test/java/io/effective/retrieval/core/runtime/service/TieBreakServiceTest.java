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
import io.effective.retrieval.core.runtime.service.search.GraphExpansionReranker;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.search.TieBreakCandidate;
import io.effective.retrieval.core.runtime.service.search.TieBreakRule;
import io.effective.retrieval.core.runtime.service.search.TieBreakRules;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 311 — the service-level oracles: **O3** ({@code considered} is the D0a population),
 * **O4** (no false truncation claim), **O8** (ranked-row identity under {@code alphabetical}),
 * **O9** (full-envelope identity with expansion off) and FR-011's fallback.
 *
 * <p>The fixture is a miniature of {@code moat-06}: one subject with far more equally-scoring callers
 * than the bounds admit, some of them coupled to the subject through several members.
 */
class TieBreakServiceTest {

    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-311";
    private static final String SUBJECT = "java.class:Hub";

    /** Callers of exactly one member — the plateau the alphabetical rule draws from by name. */
    private static final int PLAIN_CALLERS = 30;
    /** Callers of several members — degree > 1, and named so they sort LAST alphabetically. */
    private static final int COUPLED_CALLERS = 4;

    // ───────────────────────────────────────────────── O9: expansion off is byte-identical

    @Test
    @DisplayName("O9: with both expansion flags off, the whole envelope is byte-identical")
    void expansionOffIsByteIdenticalAndEmitsNoTieBreakSignal() {
        RetrievalService service = wired(null);

        // A narrow window so a real continuation cursor exists to compare (see windowed()).
        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "hub", null, null, windowed(1));
        AgentNavigationResponse<RankedResult> explicitRule = service.searchArtifactsForAgent(
                "hub", null, null, windowed(1).withTieBreak("alphabetical"));

        // No appendix is produced, so the rule cannot have run — naming one changes nothing at all.
        assertThat(ids(explicitRule)).isEqualTo(ids(off));
        assertThat(ranks(explicitRule)).isEqualTo(ranks(off));
        assertThat(explicitRule.diagnostics()).isEqualTo(off.diagnostics());
        assertThat(off.pageInfo().cursor())
                .as("the fixture must actually mint a cursor, or this comparison is null == null")
                .isNotNull();
        assertThat(explicitRule.pageInfo().cursor()).isEqualTo(off.pageInfo().cursor());

        assertThat(off.diagnostics()).doesNotContain(SearchDiagnosticCodes.TIE_BREAK_APPLIED);
        assertThat(explicitRule.diagnostics()).doesNotContain(SearchDiagnosticCodes.TIE_BREAK_APPLIED);
        assertThat(hint(off)).isEmpty();
        assertThat(hint(explicitRule)).isEmpty();
    }

    // ──────────────────────────────────────────────────── O8: alphabetical reproduces 280

    @Test
    @DisplayName("the two rules select different appendix rows through the full service path")
    void theTwoRulesSelectDifferentRowsEndToEnd() {
        // Renamed after the final review: the old name claimed this was the FR-009/O8 oracle, and it
        // is not — it never compares against a pre-311 build, and asserts neither rank integers nor
        // proof traces. What it does prove is that the rule survives the whole service path and
        // changes the SERVED rows, which is the end-to-end half of US1.
        RetrievalService service = wired(null);

        AgentNavigationResponse<RankedResult> alpha = service.searchArtifactsForAgent(
                "hub", null, null, expanded().withTieBreak("alphabetical"));
        AgentNavigationResponse<RankedResult> coupling = service.searchArtifactsForAgent(
                "hub", null, null, expanded().withTieBreak("subject-coupling"));

        // The two rules genuinely disagree on this fixture — otherwise O8 would pass vacuously.
        assertThat(ids(coupling)).isNotEqualTo(ids(alpha));

        // Under alphabetical the appendix is the alphabetically-first callers; the coupled ones (named
        // to sort last) are absent, which is exactly the ROADMAP #91 defect.
        List<String> alphaGraph = graphIds(alpha);
        assertThat(alphaGraph).doesNotContain("java.class:zCoupled0", "java.class:zCoupled1");
        // and under coupling they lead the appendix.
        assertThat(graphIds(coupling).subList(0, COUPLED_CALLERS)).containsExactly(
                "java.class:zCoupled0", "java.class:zCoupled1", "java.class:zCoupled2",
                "java.class:zCoupled3");

        // Scores are untouched by the rule (FR-006): every appendix row is EXACT × EXACT = 1.0.
        assertThat(coupling.data().stream()
                .filter(r -> r.artifactId().startsWith("java.class:zCoupled"))
                .map(RankedResult::score)).allMatch(s -> s == 1.0);
    }

    // ─────────────────────────────────────────────────────────── O3 / O4: the honesty pair

    @Test
    @DisplayName("O3: considered is the pre-truncation population, not the global cap's input")
    void consideredCountsThePreTruncationPopulation() {
        RetrievalService service = wired(null);

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "hub", null, null, expanded());

        Map<String, Object> data = hint(response).orElseThrow().suggestedPatch();
        assertThat(data.get("rule")).isEqualTo("subject-coupling");
        // 34 distinct qualifying callers — every caller of the subject's one seeded member — against
        // 25 returned. The GLOBAL CAP's input is far smaller (the per-seed quota has already cut it
        // to at most 5 per seed), so a `considered` derived from that would report a much lower
        // number and would understate the sample. That is what this exact integer pins.
        assertThat(data.get("considered")).isEqualTo(PLAIN_CALLERS + COUPLED_CALLERS);
        // Feature 319: `returned` is now 25 of 34 where it was 5 of 34. `considered` is UNCHANGED,
        // which is the point — the honesty signal was always right about the population, and the
        // budget fill is what made the sample honest about the page. "5 of 34" described a response
        // with twenty empty slots; "25 of 34" describes a genuinely bounded one.
        assertThat(data.get("returned")).isEqualTo(GraphExpansionReranker.MAX_INJECTED);
        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.TIE_BREAK_APPLIED);
    }

    @Test
    @DisplayName("O4: an untruncated appendix reports considered == returned, claiming no truncation")
    void anUntruncatedAppendixDoesNotClaimTruncation() {
        RetrievalService service = wiredSmall();

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "small", null, null, expanded());

        Map<String, Object> data = hint(response).orElseThrow().suggestedPatch();
        assertThat(data.get("considered")).isEqualTo(2);
        assertThat(data.get("returned")).isEqualTo(2);
        assertThat(hint(response).orElseThrow().expectedEffect())
                .as("the message must not imply a bounded sample when none occurred")
                .contains("all 2 qualifying candidate(s) returned");
    }

    @Test
    @DisplayName("a filter that strips every GRAPH row makes the rule a no-op: no claim, no cursor token")
    void aFilterThatRemovesTheWholeAppendixSuppressesTheDiagnosticAndTheCursorToken() {
        // The defect the mandatory final review found. `tieBreakRule` was resolved at expansion time,
        // BEFORE the post-cap phaseFilter/minConfidence pass — so a request that served ZERO graph rows
        // still claimed "returned 25 of 295" and still fingerprinted `tieBreak=` onto its cursor.
        //
        // `search_artifacts` documents phaseFilter ["GRAPH"] as the way to remove the appendix, so this
        // is a user-reachable path, not a theoretical one. Same no-effect suppression rule features 299
        // and 309 already apply twenty lines below in the same method.
        RetrievalService service = wired(null);

        AgentNavigationResponse<RankedResult> stripped = service.searchArtifactsForAgent("hub", null, null,
                windowed(1).withGraphExpand(true).withPhaseFilter(Set.of(MatchPhase.GRAPH)));
        // The comparison partner must differ ONLY in the tie-break. An expansion-OFF request would
        // also differ on feature 280's `graphExpand` fingerprint component, so comparing against one
        // conflates two discriminators — the first version of this test did exactly that and failed
        // once a real cursor existed to compare, which is the point of making it non-vacuous.
        AgentNavigationResponse<RankedResult> otherRule = service.searchArtifactsForAgent("hub", null, null,
                windowed(1).withGraphExpand(true).withPhaseFilter(Set.of(MatchPhase.GRAPH))
                        .withTieBreak("alphabetical"));

        // Precondition, asserted over the FULL result set rather than the narrow page: the filter
        // really did remove every graph row (the page is narrowed only so a cursor is minted).
        assertThat(service.searchArtifactsForAgent("hub", null, null,
                expanded().withPhaseFilter(Set.of(MatchPhase.GRAPH))).data())
                .noneMatch(r -> r.matchPhase() == MatchPhase.GRAPH);
        assertThat(stripped.data()).noneMatch(r -> r.matchPhase() == MatchPhase.GRAPH);

        // No claim about an appendix nobody received.
        assertThat(hint(stripped)).isEmpty();
        assertThat(stripped.diagnostics()).doesNotContain(SearchDiagnosticCodes.TIE_BREAK_APPLIED);
        // ...and both rules mint the SAME cursor, so replay does not raise a spurious
        // CURSOR_PARAMETER_MISMATCH. (Against the OTHER RULE, not against an expansion-off request —
        // see the comment above for why that partner would conflate two fingerprint components.)
        assertThat(ids(stripped)).isEqualTo(ids(otherRule));
        assertThat(otherRule.pageInfo().cursor())
                .as("the fixture must actually mint a cursor, or this comparison is null == null")
                .isNotNull();
        assertThat(stripped.pageInfo().cursor())
                .as("neither rule influenced the served rows, so both must mint the SAME cursor")
                .isEqualTo(otherRule.pageInfo().cursor());
    }

    @Test
    @DisplayName("`returned` counts SERVED graph rows, not the rows expansion produced")
    void returnedCountsRowsThatSurvivedTheFilters() {
        // The PARTIAL case: a filter removes SOME appendix rows, so `returned` must fall with them
        // while `considered` — a property of the graph, not of the filters — must not.
        //
        // The fixture is built so the filter genuinely bites: four callers, two reached by EXACT edges
        // and two by INFERRED ones, and no bound binds (4 < MAX_PER_SEED... 4 < 5, and 4 < 25). An
        // earlier version of this test reused the all-EXACT fixture, where minConfidence removed
        // nothing and the assertion held with or without the production fix — vacuous, and caught by
        // re-running it against the reverted code.
        RetrievalService service = wiredMixedConfidence();

        AgentNavigationResponse<RankedResult> unfiltered = service.searchArtifactsForAgent(
                "mixed", null, null, expanded());
        AgentNavigationResponse<RankedResult> exactOnly = service.searchArtifactsForAgent(
                "mixed", null, null, expanded().withMinConfidence(Confidence.EXACT));

        // Precondition: the filter removed some, but not all, graph rows.
        assertThat(graphIds(unfiltered)).hasSize(4);
        assertThat(graphIds(exactOnly)).hasSize(2);

        assertThat(hint(unfiltered).orElseThrow().suggestedPatch().get("returned")).isEqualTo(4);
        assertThat(hint(exactOnly).orElseThrow().suggestedPatch().get("returned"))
                .as("`returned` is the SERVED appendix size, never the pre-filter one")
                .isEqualTo(2);
        // `considered` is unchanged: four candidates qualified in the graph either way.
        assertThat(hint(unfiltered).orElseThrow().suggestedPatch().get("considered")).isEqualTo(4);
        assertThat(hint(exactOnly).orElseThrow().suggestedPatch().get("considered")).isEqualTo(4);
    }

    // ────────────────────────────────────────────────────────────── FR-011: the fallback

    @Test
    @DisplayName("FR-011: an unrecognised rule runs the default and the response says which ran")
    void unrecognisedRuleFallsBackAndReportsTheRuleThatRan() {
        RetrievalService service = wired(null);

        AgentNavigationResponse<RankedResult> unknown = service.searchArtifactsForAgent(
                "hub", null, null, windowed(2).withGraphExpand(true).withTieBreak("no-such-rule"));
        AgentNavigationResponse<RankedResult> explicitDefault = service.searchArtifactsForAgent(
                "hub", null, null, windowed(2).withGraphExpand(true).withTieBreak("subject-coupling"));

        // The request succeeded rather than failing...
        assertThat(unknown.data()).isNotEmpty();
        // ...and the diagnostic names the rule that RAN, not the one asked for.
        assertThat(hint(unknown).orElseThrow().suggestedPatch().get("rule")).isEqualTo("subject-coupling");
        assertThat(ids(unknown)).isEqualTo(ids(explicitDefault));
        // The two mint the SAME cursor: they were ordered by the same rule, so a fingerprint that
        // carried the REQUESTED string would wrongly separate them (and, worse, would wrongly join two
        // pages that a fallback had ordered differently).
        assertThat(explicitDefault.pageInfo().cursor())
                .as("the fixture must actually mint a cursor, or this comparison is null == null")
                .isNotNull();
        assertThat(unknown.pageInfo().cursor()).isEqualTo(explicitDefault.pageInfo().cursor());
    }

    // ─────────────────────────────────────────────────── the injected registry governs a SERVED order

    @Test
    @DisplayName("a test-only rule registered in an injected registry governs the served order")
    void anInjectedRegistrysRuleGovernsTheServedOrder() {
        // The property feature 310's first diff gate found missing in its sibling seam: a rule that is
        // registered and unit-tested but cannot govern a SERVED order proves nothing about the seam.
        TieBreakRules registry = TieBreakRules.copyOfDefaults();
        registry.register(new ReverseIdRule());
        RetrievalService service = wired(registry);

        AgentNavigationResponse<RankedResult> reversed = service.searchArtifactsForAgent(
                "hub", null, null, expanded().withTieBreak("reverse-id"));

        List<String> graph = graphIds(reversed);
        assertThat(graph).isNotEmpty();
        assertThat(graph).isSortedAccordingTo((a, b) -> b.compareTo(a));
        assertThat(hint(reversed).orElseThrow().suggestedPatch().get("rule")).isEqualTo("reverse-id");
    }

    // ─────────────────────────────────────────────────────────────────────────────── helpers

    /** A rule that exists only in test sources — unselectable if the registry were a closed enum. */
    private record ReverseIdRule() implements TieBreakRule {
        @Override
        public String name() {
            return "reverse-id";
        }

        @Override
        public int compare(TieBreakCandidate a, TieBreakCandidate b) {
            return b.artifactId().compareTo(a.artifactId());
        }
    }

    private RetrievalService wired(TieBreakRules registry) {
        return build(corpus(), links(), registry);
    }

    /** Four callers, two EXACT and two INFERRED, no bound binding — so a confidence floor bites. */
    private RetrievalService wiredMixedConfidence() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact("java.class:Mixed", "java.class", "mixed", "mixed entry point"));
        artifacts.add(artifact("java.method:Mixed#run()", "java.method", "mixed", "mixed method body"));
        for (String id : List.of("java.class:E1", "java.class:E2", "java.class:I1", "java.class:I2")) {
            artifacts.add(artifact(id, "java.class", id.substring(id.indexOf(':') + 1), "unrelated body"));
        }
        List<Link> links = List.of(
                link("java.class:Mixed", "java.method:Mixed#run()", "declares"),
                link("java.class:E1", "java.class:Mixed", "calls"),
                link("java.class:E2", "java.class:Mixed", "calls"),
                inferredLink("java.class:I1", "java.class:Mixed"),
                inferredLink("java.class:I2", "java.class:Mixed"));
        return build(artifacts, links, null);
    }

    /** An INFERRED (0.85) reverse edge — above the 0.55 walk floor, below an EXACT minConfidence. */
    private static Link inferredLink(String source, String target) {
        return new Link(source + "|calls|" + target, source, target, "calls", Confidence.INFERRED,
                "fixture", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/Graph.java", 1, 1, source, "fixture",
                        Confidence.INFERRED)));
    }

    private RetrievalService wiredSmall() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact("java.class:Small", "java.class", "small", "small entry point"));
        artifacts.add(artifact("java.method:Small#run()", "java.method", "small", "small method body"));
        artifacts.add(artifact("java.class:C1", "java.class", "C1", "unrelated one"));
        artifacts.add(artifact("java.class:C2", "java.class", "C2", "unrelated two"));
        List<Link> links = List.of(
                link("java.class:Small", "java.method:Small#run()", "declares"),
                link("java.class:C1", "java.class:Small", "calls"),
                link("java.class:C2", "java.class:Small", "calls"));
        return build(artifacts, links, null);
    }

    private RetrievalService build(List<Artifact> artifacts, List<Link> links, TieBreakRules registry) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-07T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot, null, registry, null);
    }

    private static List<Artifact> corpus() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact(SUBJECT, "java.class", "hub", "hub entry point"));
        artifacts.add(artifact("java.method:Hub#run()", "java.method", "hub", "hub method body"));
        for (int i = 0; i < PLAIN_CALLERS; i++) {
            artifacts.add(artifact("java.class:aPlain" + String.format("%02d", i), "java.class",
                    "aPlain" + i, "unrelated plain caller body " + i));
        }
        for (int i = 0; i < COUPLED_CALLERS; i++) {
            artifacts.add(artifact("java.class:zCoupled" + i, "java.class", "zCoupled" + i,
                    "unrelated coupled caller " + i));
        }
        return artifacts;
    }

    private static List<Link> links() {
        List<Link> links = new ArrayList<>();
        links.add(link(SUBJECT, "java.method:Hub#run()", "declares"));
        for (int i = 0; i < PLAIN_CALLERS; i++) {
            links.add(link("java.class:aPlain" + String.format("%02d", i), SUBJECT, "calls"));
        }
        // The coupled callers reach the subject by THREE link types each — degree 3 against 1.
        for (int i = 0; i < COUPLED_CALLERS; i++) {
            links.add(link("java.class:zCoupled" + i, SUBJECT, "calls"));
            links.add(link("java.class:zCoupled" + i, SUBJECT, "injects"));
            links.add(link("java.class:zCoupled" + i, SUBJECT, "tests"));
        }
        return links;
    }

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 50, 1 << 20, 8, 8, 200, true, Set.of(), Set.of());
    }

    private RetrievalControls expanded() {
        return controls().withGraphExpand(true);
    }

    /**
     * A NARROW window, so the response is truncated and a continuation cursor is actually minted.
     *
     * <p>Needed because {@code RetrievalService} emits a cursor only when {@code hasMore ||
     * responseSizeTruncated}. Asserting cursor equality at {@code maxResults = 50} over a 2-row page
     * compares {@code null} to {@code null} — which is precisely the vacuity that let feature 310 ship
     * a dead cursor guard, reproduced one layer up. Caught by the mandatory final review.
     */
    private RetrievalControls windowed(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 1 << 20, 8, 8, 200, true, Set.of(), Set.of());
    }

    private static Optional<RefinementHint> hint(AgentNavigationResponse<RankedResult> response) {
        return response.refinementHints().stream()
                .filter(h -> SearchDiagnosticCodes.TIE_BREAK_APPLIED.equals(h.reason()))
                .findFirst();
    }

    private static List<String> ids(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream().map(RankedResult::artifactId).toList();
    }

    private static List<Integer> ranks(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream().map(RankedResult::rank).toList();
    }

    private static List<String> graphIds(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream()
                .filter(r -> r.matchPhase() == MatchPhase.GRAPH)
                .map(RankedResult::artifactId).toList();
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
                List.of(new Evidence("test", "src/Graph.java", 1, 1, source, "fixture", Confidence.EXACT)));
    }
}
