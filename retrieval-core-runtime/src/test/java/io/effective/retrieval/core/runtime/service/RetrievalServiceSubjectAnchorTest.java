package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.SearchCursor;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import io.effective.retrieval.core.api.model.SearchCursorCodec;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 402 — subject-anchor promotion through the real service: Lucene index, graph snapshot, the
 * resolver, the read model (the fixture roster F1–F15 of research R9; the four pure shapes live in
 * {@code SubjectAnchorPromotionTest}).
 *
 * <p><b>Corpus rules</b> (research R9, verified in source): BM25 reads {@code headingText}/{@code bodyText}/
 * {@code codeRefsText} only and {@code headingText} is built from the {@code fields} map, so an anchor's
 * searchable text must carry its own name token; with {@code includeFuzzyMatches=false} every
 * {@code java.*} BM25 row is dropped unless a distinctive query token is a camel-case token of its name or
 * simple qualified name, so every non-anchor is NAMED after query tokens ({@code confirmsChannelNN}) and
 * never after the leading token {@code lost}, which must match no name so the multi-token probe returns
 * nothing and BM25 runs.
 */
class RetrievalServiceSubjectAnchorTest {

    static final String GEN = "gen-402";
    static final String F1_QUERY = "lost confirms channel Orchestrator";
    static final String ANCHOR = "java.class:Orchestrator";
    /** Captured by T015a at the pre-wiring commit; regeneration is forbidden in the suite. */
    private static final String F1_CONTROL_OFF_GOLDEN = "/402/f1-control-off.golden";

    @TempDir
    Path projectRoot;

    // ------------------------------------------------------------------ F1 precondition and F14 (control off)

    @Test
    void f1PreconditionTheNamedClassIsPresentButNotFirstUnderControlOff() {
        RetrievalService service = wired(f1Corpus(12), List.of());

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, null, null, controls());

        List<String> ids = ids(off.data());
        assertThat(off.data()).as("the leading token matches no name, so the block is the BM25 lane")
                .allMatch(r -> r.matchPhase() == MatchPhase.BM25);
        assertThat(ids).as("the named class is present").contains(ANCHOR);
        assertThat(ids.indexOf(ANCHOR)).as("…and NOT first: the member rows carry more of the report's words")
                .isGreaterThan(0);
        assertThat(ids.get(0)).startsWith("java.method:com.example.Unrelated#confirmsChannel");
        assertThat(ids).hasSize(13);
    }

    @Test
    void f14ControlOffIsByteIdenticalToTheGoldenCapturedBeforeTheWiring() throws IOException {
        RetrievalService service = wired(f1Corpus(12), List.of());

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, null, null,
                controls().withSubjectAnchor(false));

        String actual = SearchEnvelopeByteIdentityTest.canonical(off);
        String regenDir = System.getProperty("er402.regenGolden");
        if (regenDir != null && !regenDir.isBlank()) {
            Path target = Path.of(regenDir).resolve("f1-control-off.golden");
            Files.createDirectories(target.getParent());
            Files.writeString(target, actual, StandardCharsets.UTF_8);
        }
        assertThat(actual).isEqualTo(golden());
        assertThat(off.diagnostics()).noneMatch(code -> code.startsWith("subject_anchor."));
        assertThat(off.refinementHints()).noneMatch(h -> h.reason().startsWith("subject_anchor."));
        assertThat(regenDir).as("golden regeneration mode must never run in the suite").isNull();
    }

    // ------------------------------------------------------------------ US1: F1 applied, F7, F15

    @Test
    void theNamedClassFollowsTheLeadingRowAndEverythingElseKeepsItsOrder_F1() {
        RetrievalService service = wired(f1Corpus(12), List.of());
        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, null, null, controls());
        assertThat(ids(off.data()).indexOf(ANCHOR)).as("precondition: not first under control-off").isEqualTo(12);

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(F1_QUERY, null, null,
                controls().withSubjectAnchor(true));

        // Feature 481: rank 1 is the row control-off serves first; the named class is rank 2.
        List<String> expected = new ArrayList<>();
        expected.add(ids(off.data()).get(0));
        expected.add(ANCHOR);
        ids(off.data()).stream().skip(1).filter(id -> !id.equals(ANCHOR)).forEach(expected::add);
        assertThat(ids(on.data())).containsExactlyElementsOf(expected);
        assertThat(on.data().get(0)).as("the leading row is the same row, rank included").isEqualTo(off.data().get(0));
        assertThat(on.data()).extracting(RankedResult::rank).containsExactlyElementsOf(
                java.util.stream.IntStream.rangeClosed(1, 13).boxed().toList());
        for (RankedResult row : on.data()) {
            RankedResult before = off.data().stream().filter(r -> r.artifactId().equals(row.artifactId()))
                    .findFirst().orElseThrow();
            assertThat(row.score()).as("score of %s", row.artifactId()).isEqualTo(before.score());
            assertThat(row.withRank(before.rank())).as("every field but rank, %s", row.artifactId()).isEqualTo(before);
        }
        assertThat(anchorCodes(on)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        RefinementHint hint = anchorHint(on);
        assertThat(hint.suggestedPatch()).containsOnlyKeys("queryTerms", "promoted", "anchoredFileCount",
                "servedResolutions", "unnamedSubjects");
        assertThat(hint.suggestedPatch().get("unnamedSubjects")).as("483: the one subject is the named class")
                .isEqualTo(0);
        assertThat(hint.suggestedPatch().get("servedResolutions")).isEqualTo(Map.of("UNIQUE", 1, "CANDIDATES", 0));
        assertThat(hint.suggestedPatch().get("queryTerms"))
                .isEqualTo(hintNamed(on, SearchDiagnosticCodes.SUBJECT_SEED_APPLIED).suggestedPatch().get("queryTerms"));
        assertThat(hint.suggestedPatch().get("promoted")).isEqualTo(List.of(Map.of(
                "artifactId", ANCHOR, "resolution", "UNIQUE", "fromRank", 13, "toRank", 2)));
        assertThat(hint.suggestedPatch().get("anchoredFileCount")).isEqualTo(1);
        assertThat(hint.expectedEffect()).startsWith("Subject-anchor promotion moved 1 resolved subject row(s) "
                + "directly below the leading row");
    }

    @Test
    void theAppendixIsSeededFromTheUnpromotedBlockAndTheHintRanksAreTheLexicalFrame_F7() {
        String edgeSeed = "java.method:com.example.Unrelated#confirmsChannel15";
        List<Artifact> corpus = new ArrayList<>(f1Corpus(16));
        corpus.add(testMethod("CoverageProbe"));
        corpus.add(testMethod("SliceEdgeProbe"));
        List<Link> links = List.of(testsLink("CoverageProbe", ANCHOR), testsLink("SliceEdgeProbe", edgeSeed));
        RetrievalService service = wired(corpus, links);
        RetrievalControls graph = controls().withGraphExpand(true);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, null, null, graph);
        List<RankedResult> offLexical = lexical(off.data());
        // Preconditions: the 16 identical texts tie on BM25, so the index's tie order decides which row is
        // 15th; the probe's test methods must not be lexical hits (lexical dedup would hide the injection).
        assertThat(ids(offLexical).get(14)).isEqualTo(edgeSeed);
        assertThat(ids(offLexical).indexOf(ANCHOR)).isEqualTo(16);
        assertThat(ids(offLexical)).doesNotContain("test.junit.method:SliceEdgeProbe", "test.junit.method:CoverageProbe");
        assertThat(ids(graphRows(off.data()))).as("both neighbours injected under control-off")
                .containsExactlyInAnyOrder("test.junit.method:CoverageProbe", "test.junit.method:SliceEdgeProbe");

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(F1_QUERY, null, null,
                graph.withSubjectAnchor(true));

        // FR-008: the appendix — rows, order, served positions — is the control-off appendix. A reranker fed
        // the promoted list would seed the top-15 of [anchor, cc01..cc14], never walk cc15, and drop
        // SliceEdgeProbe (sabotage S1 goes RED here).
        assertThat(ids(graphRows(on.data()))).containsExactlyElementsOf(ids(graphRows(off.data())));
        assertThat(graphPositions(on.data())).containsExactlyElementsOf(graphPositions(off.data()));
        assertThat(graphRows(on.data())).extracting(RankedResult::seedSubjectId)
                .containsExactlyElementsOf(graphRows(off.data()).stream().map(RankedResult::seedSubjectId).toList());
        List<String> expectedLexical = new ArrayList<>();
        expectedLexical.add(ids(offLexical).get(0));
        expectedLexical.add(ANCHOR);
        ids(offLexical).stream().skip(1).filter(id -> !id.equals(ANCHOR)).forEach(expectedLexical::add);
        assertThat(ids(lexical(on.data()))).containsExactlyElementsOf(expectedLexical);
        // The rank frame: the hint speaks in lexical-block positions (17 → 2); the served `rank` of the anchor
        // under control-off is its MERGED position, which the two appendix rows pushed past 17.
        RefinementHint hint = anchorHint(on);
        assertThat(hint.suggestedPatch().get("promoted")).isEqualTo(List.of(Map.of(
                "artifactId", ANCHOR, "resolution", "UNIQUE", "fromRank", 17, "toRank", 2)));
        RankedResult offAnchor = off.data().stream().filter(r -> r.artifactId().equals(ANCHOR)).findFirst().orElseThrow();
        assertThat(offAnchor.rank()).isEqualTo(17 + graphRows(off.data()).size());
        assertThat(on.data().get(0)).as("rank 1 is the control-off row").isEqualTo(off.data().get(0));
        assertThat(on.data().get(1).artifactId()).isEqualTo(ANCHOR);
        assertThat(on.data().get(1).rank()).isEqualTo(2);
    }

    @Test
    void theCursorCarriesTheAnchorTokenAndNotAnInertSubjectSeedToken_F15() {
        RetrievalService service = wired(f1Corpus(12), List.of());
        RetrievalControls on = controls().withMaxResults(4).withSubjectAnchor(true); // expansion off: nothing is injected

        AgentNavigationResponse<RankedResult> page = service.searchArtifactsForAgent(F1_QUERY, null, null, on);

        assertThat(anchorCodes(page)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        assertThat(page.continuation()).isNotNull();
        SearchCursor cursor = SearchCursorCodec.decode(page.continuation().cursor()).orElseThrow();
        // Feature 483 (FR-007): the token carries the digest of the exact executed query and the anchored ids.
        String expected = SearchCursorCodec.fingerprint(F1_QUERY, null, null, on.withSubjectSeed(false),
                SearchCursorCodec.subjectAnchorDigest(F1_QUERY, List.of(ANCHOR)));
        assertThat(cursor.parameterFingerprint()).isEqualTo(expected);
        assertThat(cursor.parameterFingerprint()).as("not the bare token")
                .isNotEqualTo(SearchCursorCodec.fingerprint(F1_QUERY, null, null, on.withSubjectSeed(false)));
        assertThat(cursor.parameterFingerprint())
                .isNotEqualTo(SearchCursorCodec.fingerprint(F1_QUERY, null, null, on))
                .isNotEqualTo(SearchCursorCodec.fingerprint(F1_QUERY, null, null,
                        on.withSubjectSeed(false).withSubjectAnchor(false)));
    }

    @Test
    void controlOffMintsTheSameCursorAsAControlThatNeverExisted_F14b() {
        RetrievalService service = wired(f1Corpus(12), List.of());
        RetrievalControls off = controls().withMaxResults(4);

        AgentNavigationResponse<RankedResult> a = service.searchArtifactsForAgent(F1_QUERY, null, null, off);
        AgentNavigationResponse<RankedResult> b = service.searchArtifactsForAgent(F1_QUERY, null, null,
                off.withSubjectAnchor(false));

        assertThat(a.continuation()).isNotNull();
        assertThat(b.continuation().cursor()).isEqualTo(a.continuation().cursor());
        assertThat(anchorCodes(b)).isEmpty();
    }

    // ------------------------------------------------------------------ US2: F2 cap, F3 three files, F9 candidates

    @Test
    void fourAnchoredFilesExceedTheCapAndTheResponseSaysSo_F2() {
        // Single-hump class names: a camel-case name such as AlphaSvc is expanded on the query side into the
        // rare tokens `alpha`/`svc`, which only the short class documents contain, and each class then wins
        // on rare terms in a three-token document whatever the members carry (seen on the first draft).
        List<Artifact> corpus = new ArrayList<>(confirmsChannelMethods(12, "alpha beta gamma delta"));
        for (String name : List.of("Alpha", "Beta", "Gamma", "Delta")) {
            corpus.add(service(name, "src/" + name + ".java"));
        }
        RetrievalService service = wired(corpus, List.of());
        String query = "lost confirms channel Alpha Beta Gamma Delta";
        RetrievalControls paged = controls().withMaxResults(4);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(query, null, null, paged);
        assertThat(off.data()).allMatch(r -> r.matchPhase() == MatchPhase.BM25);
        List<String> offIds = ids(fullList(service, query, paged));
        assertThat(offIds).hasSize(16).contains("java.class:Alpha", "java.class:Beta", "java.class:Gamma",
                "java.class:Delta");
        assertThat(offIds.get(0)).startsWith("java.method:");

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(query, null, null,
                paged.withSubjectAnchor(true));

        assertThat(ids(fullList(service, query, paged.withSubjectAnchor(true)))).containsExactlyElementsOf(offIds);
        assertThat(anchorCodes(on)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_NOT_APPLIED);
        RefinementHint hint = anchorHint(on);
        assertThat(hint.suggestedPatch()).containsOnlyKeys("queryTerms", "reason", "anchoredFileCount", "cap");
        assertThat(hint.suggestedPatch()).containsEntry("reason", "anchor_cap_exceeded")
                .containsEntry("anchoredFileCount", 4).containsEntry("cap", 3);
        assertThat(off.continuation()).isNotNull();
        assertThat(on.continuation().cursor()).isEqualTo(off.continuation().cursor());
    }

    @Test
    void threeNamedClassesApplyAndTheirResolvedMethodIsNotAnAnchor_F3() {
        // Feature 481 anchored all four subjects here (three classes and Gamma#run, three files). Feature 483
        // anchors only named types: Gamma#run resolves, but it is a member, so its row stays where it was and
        // the hint counts it in `unnamedSubjects`. Gamma.java is still one of the three files.
        List<Artifact> corpus = new ArrayList<>(confirmsChannelMethods(12, "alpha beta gamma run"));
        corpus.add(service("Alpha", "src/Alpha.java"));
        corpus.add(service("Beta", "src/Beta.java"));
        corpus.add(service("Gamma", "src/Gamma.java"));
        corpus.add(gammaRun(true));
        RetrievalService service = wiredWithMemberProjection(corpus);
        String query = "lost confirms channel Alpha Beta Gamma Gamma#run";
        String method = "java.method:com.example.Gamma#run";

        ResolveSymbolOutcome resolved = service.resolveSymbol(new ResolveSymbolRequest("Gamma#run", null, null));
        assertThat(resolved.variant()).as("precondition: the member resolves UNIQUE through containingType")
                .isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(resolved.unique().artifactId()).isEqualTo(method);
        List<Artifact> twinCorpus = new ArrayList<>(corpus);
        twinCorpus.set(twinCorpus.size() - 1, gammaRun(false));
        assertThat(wiredWithMemberProjection(twinCorpus).resolveSymbol(new ResolveSymbolRequest("Gamma#run", null, null))
                .variant()).as("sanity twin: without containingType the member does not resolve")
                .isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(query, null, null, controls());
        List<String> offIds = ids(off.data());
        assertThat(off.data()).allMatch(r -> r.matchPhase() == MatchPhase.BM25);
        assertThat(offIds).contains("java.class:Alpha", "java.class:Beta", "java.class:Gamma", method);
        assertThat(offIds.get(0)).startsWith("java.method:com.example.Unrelated#");

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(query, null, null,
                controls().withSubjectAnchor(true));

        Set<String> anchors = Set.of("java.class:Alpha", "java.class:Beta", "java.class:Gamma");
        List<String> expected = new ArrayList<>();
        expected.add(offIds.get(0));
        offIds.stream().skip(1).filter(anchors::contains).forEach(expected::add);
        offIds.stream().skip(1).filter(id -> !anchors.contains(id)).forEach(expected::add);
        assertThat(ids(on.data())).containsExactlyElementsOf(expected);
        assertThat(anchorCodes(on)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        assertThat(anchorHint(on).suggestedPatch().get("anchoredFileCount")).isEqualTo(3);
        assertThat(anchorHint(on).suggestedPatch().get("unnamedSubjects")).isEqualTo(1);
        assertThat(anchorHint(on).suggestedPatch().get("promoted").toString()).doesNotContain(method);
    }

    @Test
    void aNameResolvingToTwoClassesInTwoFilesPromotesBothAndMarksThemCandidates_F9() {
        List<Artifact> corpus = new ArrayList<>(confirmsChannelMethods(12, "widget"));
        corpus.add(widget("a"));
        corpus.add(widget("b"));
        RetrievalService service = wired(corpus, List.of());
        String query = "lost confirms channel Widget";

        ResolveSymbolOutcome resolved = service.resolveSymbol(new ResolveSymbolRequest("Widget", null, null));
        assertThat(resolved.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(resolved.candidates()).hasSize(2);
        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(query, null, null, controls());
        List<String> offIds = ids(off.data());
        assertThat(off.data()).allMatch(r -> r.matchPhase() == MatchPhase.BM25);
        assertThat(offIds).contains("java.class:com.a.Widget", "java.class:com.b.Widget");
        assertThat(offIds.get(0)).startsWith("java.method:");

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(query, null, null,
                controls().withSubjectAnchor(true));

        List<String> widgets = offIds.stream().filter(id -> id.endsWith(".Widget")).toList();
        assertThat(ids(on.data()).get(0)).isEqualTo(offIds.get(0));
        assertThat(ids(on.data()).subList(1, 3)).containsExactlyElementsOf(widgets);
        assertThat(anchorCodes(on)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> promoted = (List<Map<String, Object>>) anchorHint(on).suggestedPatch().get("promoted");
        assertThat(promoted).extracting(m -> m.get("artifactId")).containsExactlyElementsOf(widgets);
        assertThat(promoted).extracting(m -> m.get("resolution")).containsExactly("CANDIDATES", "CANDIDATES");
        assertThat(anchorHint(on).suggestedPatch().get("anchoredFileCount")).isEqualTo(2);
        assertThat(anchorHint(on).suggestedPatch().get("servedResolutions"))
                .isEqualTo(Map.of("UNIQUE", 0, "CANDIDATES", 2));
    }

    // ------------------------------------------------------------------ US3: the no-effect cases and paging

    @Test
    void anAnchorAlreadyFirstIsAlreadyLeadingAndTheCursorIsTheControlOffCursor_F4() {
        RetrievalService service = wired(f1Corpus(12), List.of());
        RetrievalControls paged = controls().withMaxResults(4);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent("Orchestrator", null, null, paged);
        assertThat(off.data().get(0).artifactId()).isEqualTo(ANCHOR);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent("Orchestrator", null, null,
                paged.withSubjectAnchor(true));

        assertNoEffect(off, on, "already_leading");
    }

    @Test
    void removingEveryLexicalRowLeavesNoServedChange_F5() {
        RetrievalService service = wired(f1Corpus(12), List.of());
        RetrievalControls bm25Removed = controls().withPhaseFilter(Set.of(MatchPhase.BM25));

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, null, null, bm25Removed);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(F1_QUERY, null, null,
                bm25Removed.withSubjectAnchor(true));

        assertThat(off.data()).isEmpty();
        assertThat(on.data()).isEmpty();
        assertThat(anchorCodes(on)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_NOT_APPLIED);
        assertThat(anchorHint(on).suggestedPatch()).containsEntry("reason", "no_served_change");
        assertThat(off.continuation()).isNull();
        assertThat(on.continuation()).isNull();
    }

    @Test
    void aMoveTheFiltersMadeMootMintsTheControlOffCursorWhileTheAppendixPages_F5c() {
        // The cursor decision must follow the SERVED outcome, not the step's. F5 cannot tell them apart:
        // with every lexical row removed nothing pages and both continuations are null. Here the step DOES
        // move the anchor, the BM25 phase filter then removes the whole lexical block, and the GRAPH
        // appendix survives it; the reserved window pages that appendix, so a cursor is minted. Sabotage
        // S3a (cursor decided from the step outcome) leaks the anchor token into it and goes RED here.
        // Shape found by the Codex reviewer of the diff gate.
        List<Artifact> corpus = new ArrayList<>(f1Corpus(16));
        List<Link> links = new ArrayList<>();
        corpus.add(testMethod("CoverageProbe"));
        links.add(testsLink("CoverageProbe", ANCHOR));
        for (int i = 1; i <= 6; i++) {
            String probe = "EdgeProbe" + i;
            corpus.add(testMethod(probe));
            links.add(testsLink(probe, String.format("java.method:com.example.Unrelated#confirmsChannel%02d", i)));
        }
        RetrievalService service = wired(corpus, links);
        RetrievalControls moot = controls().withGraphExpand(true).withPhaseFilter(Set.of(MatchPhase.BM25))
                .withAppendixWindow("reserved").withMaxResults(2);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, null, null, moot);
        assertThat(lexical(off.data())).as("precondition: the filter removed every lexical row").isEmpty();
        assertThat(graphRows(off.data())).as("precondition: the reserved window serves one page of appendix rows")
                .hasSize(2);
        AgentNavigationResponse<RankedResult> stepRan = service.searchArtifactsForAgent(F1_QUERY, null, null,
                controls().withGraphExpand(true).withAppendixWindow("reserved").withMaxResults(2)
                        .withSubjectAnchor(true));
        assertThat(anchorCodes(stepRan)).as("precondition: unfiltered, the same request applies the move")
                .containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(F1_QUERY, null, null,
                moot.withSubjectAnchor(true));

        assertNoEffect(off, on, "no_served_change");
    }

    @Test
    void aKindFilterThatExcludesTheClassLeavesNoAnchorRow_F6() {
        RetrievalService service = wired(f1Corpus(12), List.of());
        RetrievalControls paged = controls().withMaxResults(4);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, "java.method", null, paged);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(F1_QUERY, "java.method", null,
                paged.withSubjectAnchor(true));

        assertThat(ids(fullList(service, F1_QUERY, "java.method", paged))).doesNotContain(ANCHOR).hasSize(12);
        assertNoEffect(off, on, "no_anchor_row");
    }

    @Test
    void subjectSeedingOffMeansTheResolverNeverRuns_F10() {
        AtomicInteger resolverCalls = new AtomicInteger();
        RetrievalService service = wiredCounting(f1Corpus(12), resolverCalls);
        RetrievalControls seedOff = controls().withSubjectSeed(false).withMaxResults(4);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, null, null, seedOff);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(F1_QUERY, null, null,
                seedOff.withSubjectAnchor(true));

        assertThat(resolverCalls.get()).as("no production seam: the resolver was never invoked").isZero();
        assertNoEffect(off, on, "subject_seed_off");
    }

    @Test
    void aQueryWithNoIdentifierShapedTokenHasNoSubject_F11() {
        RetrievalService service = wired(f1Corpus(12), List.of());
        RetrievalControls paged = controls().withMaxResults(4);
        String query = "lost confirms channel";

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(query, null, null, paged);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(query, null, null,
                paged.withSubjectAnchor(true));

        assertNoEffect(off, on, "no_subject");
    }

    @Test
    void aBlankQueryEnumeratesNothingSoTheStepNeverRunsAndNoCursorCanCarryTheControl() {
        // The step is gated on a non-blank query, and the read model strips the control from the cursor
        // whenever the step never ran. That strip has no observable witness, because a blank query
        // enumerates nothing (feature 257) and so mints no cursor. This pins the invariant that makes it
        // moot: if a blank query ever pages, this goes red, and the cursor strip then needs a real test.
        RetrievalService service = wired(f1Corpus(12), List.of());
        RetrievalControls on = controls().withMaxResults(2).withSubjectAnchor(true);

        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent(" ", "java.class", null, on);

        assertThat(resp.data()).isEmpty();
        assertThat(resp.continuation()).isNull();
        assertThat(resp.diagnostics()).contains(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        assertThat(anchorCodes(resp)).as("the step never ran, so it reports nothing").isEmpty();
    }

    @Test
    void pageTwoIsServedFromPageOnesCursorWithoutAMismatch_F8() {
        RetrievalService service = wired(f1Corpus(12), List.of());
        RetrievalControls paged = controls().withMaxResults(2).withSubjectAnchor(true);
        List<String> full = ids(fullList(service, F1_QUERY, paged));

        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent(F1_QUERY, null, null, paged);
        AgentNavigationResponse<RankedResult> page2 = service.searchArtifactsForAgent(F1_QUERY, null, null, paged,
                page1.continuation().cursor());

        assertThat(ids(page1.data())).containsExactlyElementsOf(full.subList(0, 2));
        assertThat(ids(page1.data()).get(1)).as("the named class is rank 2").isEqualTo(ANCHOR);
        assertThat(page2.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH,
                SearchDiagnosticCodes.STALE_CURSOR, SearchDiagnosticCodes.INVALID_CURSOR);
        assertThat(ids(page2.data())).containsExactlyElementsOf(full.subList(2, 4));
        AgentNavigationResponse<RankedResult> offPage1 = service.searchArtifactsForAgent(F1_QUERY, null, null,
                paged.withSubjectAnchor(false));
        assertThat(page1.continuation().cursor()).as("applied ⇒ the cursor diverges from control-off")
                .isNotEqualTo(offPage1.continuation().cursor());
        // Feature 481 (US2-2): rank 1 is the control-off row, and page 2 starts with control-off's second row.
        assertThat(page1.data().get(0)).isEqualTo(offPage1.data().get(0));
        assertThat(ids(page2.data()).get(0)).isEqualTo(ids(offPage1.data()).get(1));
    }

    // ------------------------------------------------------------------ feature 481: filtered leading rows, the appendix, old cursors

    @Test
    void theAppendixTakingTheFirstSurvivingRowLeavesTheNextRowLeading_481() {
        // Plan D4. Page size 2, lexical [one, two, cc01, cc02, …, Orchestrator]. The phase filter drops the
        // two CONTENT rows, so cc01 is the first surviving row; it lies beyond the protected first page and
        // calls cc02, so the appendix promotes it out of the lexical block. What remains starts with cc02,
        // and the anchor goes behind cc02. Serving the first arrangement with cc01 merely stripped would put
        // the anchor first.
        List<Artifact> corpus = new ArrayList<>(f1Corpus(16));
        corpus.add(changeset("one"));
        corpus.add(changeset("two"));
        RetrievalService service = wired(corpus, List.of(callsLink(CC01, CC02)));
        RetrievalControls paged = controls().withMaxResults(2).withGraphExpand(true)
                .withPhaseFilter(Set.of(MatchPhase.CONTENT));

        // Preconditions, before any order is asserted.
        List<RankedResult> unfiltered = service.searchArtifactsForAgent(F1_QUERY, null, null,
                controls().withMaxResults(100)).data();
        assertThat(ids(unfiltered).subList(0, 3)).as("precondition: the unfiltered block starts [one, two, cc01]")
                .containsExactly("liquibase.changeset:db::one", "liquibase.changeset:db::two", CC01);
        assertThat(unfiltered).filteredOn(r -> r.matchPhase() == MatchPhase.CONTENT)
                .as("precondition: the filter removes exactly the two leading rows").hasSize(2);
        assertThat(unfiltered.subList(2, unfiltered.size())).allMatch(r -> r.matchPhase() == MatchPhase.BM25);

        List<RankedResult> off = pagedRows(service, F1_QUERY, paged);
        List<RankedResult> on = pagedRows(service, F1_QUERY, paged.withSubjectAnchor(true));

        assertThat(ids(graphRows(off))).as("precondition: the appendix promoted the first surviving row")
                .containsExactly(CC01);
        assertThat(ids(lexical(off))).doesNotContain(CC01);
        assertThat(ids(lexical(off)).get(0)).isEqualTo(CC02);
        assertThat(ids(lexical(off)).indexOf(ANCHOR)).as("precondition: the anchor is last").isEqualTo(15);
        List<String> expected = new ArrayList<>();
        expected.add(CC02);
        expected.add(ANCHOR);
        ids(lexical(off)).stream().skip(1).filter(id -> !id.equals(ANCHOR)).forEach(expected::add);
        assertThat(ids(lexical(on))).containsExactlyElementsOf(expected);
        assertThat(ids(graphRows(on))).containsExactly(CC01);
        assertThat(ids(on)).doesNotHaveDuplicates();
        assertThat(ids(on)).containsExactlyInAnyOrderElementsOf(ids(off));
        assertThat(on.get(0).artifactId()).as("the response head is the same row").isEqualTo(off.get(0).artifactId());
        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent(F1_QUERY, null, null,
                paged.withSubjectAnchor(true));
        assertThat(anchorCodes(page1)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        assertThat(anchorHint(page1).suggestedPatch().get("promoted")).isEqualTo(List.of(Map.of(
                "artifactId", ANCHOR, "resolution", "UNIQUE", "fromRank", 16, "toRank", 2)));
        assertThat(anchorHint(page1).suggestedPatch().get("anchoredFileCount")).as("the anchor set is the one class")
                .isEqualTo(1);
    }

    @Test
    void aFilterThatRemovesTheLeadingRowLeavesTheServedOrderAsControlOff_US2() {
        // US2-1 through the service: lexical [one, cc01, Orchestrator]. Unfiltered, the step would move the
        // anchor behind `one`. With the CONTENT row filtered out, cc01 leads and the anchor is already
        // directly behind it, so nothing a caller sees changes.
        List<Artifact> corpus = new ArrayList<>(f1Corpus(1));
        corpus.add(changeset("one"));
        RetrievalService service = wired(corpus, List.of());
        AgentNavigationResponse<RankedResult> unfilteredOn = service.searchArtifactsForAgent(F1_QUERY, null, null,
                controls().withSubjectAnchor(true));
        assertThat(ids(unfilteredOn.data())).as("precondition: unfiltered, the step moves the anchor")
                .containsExactly("liquibase.changeset:db::one", ANCHOR, CC01);
        assertThat(anchorCodes(unfilteredOn)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        RetrievalControls filtered = controls().withPhaseFilter(Set.of(MatchPhase.CONTENT));

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, null, null, filtered);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(F1_QUERY, null, null,
                filtered.withSubjectAnchor(true));

        assertThat(ids(off.data())).containsExactly(CC01, ANCHOR);
        assertThat(on.data()).isEqualTo(off.data());
        assertThat(anchorCodes(on)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_NOT_APPLIED);
        assertThat(anchorHint(on).suggestedPatch()).containsEntry("reason", "no_served_change");
    }

    @Test
    void aMoveTheAppendixWouldUndoIsWithdrawnAndTheResponseIsControlOffs_481() {
        // Diff gate r2. Lexical [cc01, cc02, Orchestrator, two trailing classes], page size 2, cc02 and the
        // anchor both call cc01. The trailing rows are there so the response pages and a cursor is minted.
        // Control off protects {cc01, cc02} and promotes the anchor into the GRAPH block. Moving the anchor
        // behind cc01 would protect {cc01, anchor} instead and let the appendix take cc02, the one row
        // between them — after which the lexical order [cc01, anchor] looks unmoved. Reporting "no served
        // change" for a response that differs from control-off, with control-off's cursor, would let that
        // cursor page the other list. The move is withdrawn and the request is served exactly as control-off.
        List<Artifact> corpus = new ArrayList<>(f1Corpus(2));
        corpus.add(trailing("Channel"));
        corpus.add(trailing("Confirms"));
        RetrievalService service = wired(corpus, List.of(callsLink(CC02, CC01), callsLink(ANCHOR, CC01)));
        RetrievalControls paged = controls().withMaxResults(2).withGraphExpand(true);
        assertThat(ids(service.searchArtifactsForAgent(F1_QUERY, null, null, controls().withMaxResults(100)).data()))
                .as("precondition: the lexical block").hasSize(5).startsWith(CC01, CC02, ANCHOR);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, null, null, paged);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(F1_QUERY, null, null,
                paged.withSubjectAnchor(true));

        assertThat(ids(graphRows(off.data()))).as("precondition: control-off promotes the anchor")
                .containsExactly(ANCHOR);
        assertThat(off.continuation()).as("precondition: a cursor is minted").isNotNull();
        assertNoEffect(off, on, "no_served_change");
        assertThat(pagedToTheEnd(service, F1_QUERY, paged.withSubjectAnchor(true)))
                .containsExactlyElementsOf(pagedToTheEnd(service, F1_QUERY, paged));
        // The same request with a page wide enough to protect all three rows does apply the move: the
        // withdrawal above is about this page's appendix, not about the step.
        AgentNavigationResponse<RankedResult> wide = service.searchArtifactsForAgent(F1_QUERY, null, null,
                controls().withMaxResults(100).withGraphExpand(true).withSubjectAnchor(true));
        assertThat(anchorCodes(wide)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        assertThat(ids(lexical(wide.data()))).startsWith(CC01, ANCHOR, CC02);
    }

    @Test
    void aWithdrawnMoveWhereControlOffPromotesNothingIsStillControlOffsResponse_481() {
        // Diff gate r3. As above, but the anchor is not a graph neighbour: control-off protects {cc01, cc02}
        // and promotes nothing. The move would protect {cc01, anchor}, the appendix would take cc02, and the
        // lexical order [cc01, anchor, …] would look unmoved. The second pass, under control-off's window,
        // promotes nothing, so the response is control-off's with the anchor third.
        List<Artifact> corpus = new ArrayList<>(f1Corpus(2));
        corpus.add(trailing("Channel"));
        corpus.add(trailing("Confirms"));
        RetrievalService service = wired(corpus, List.of(callsLink(CC02, CC01)));
        RetrievalControls paged = controls().withMaxResults(2).withGraphExpand(true);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, null, null, paged);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(F1_QUERY, null, null,
                paged.withSubjectAnchor(true));

        assertThat(graphRows(off.data())).as("precondition: control-off promotes nothing").isEmpty();
        assertThat(ids(off.data())).startsWith(CC01, CC02);
        assertNoEffect(off, on, "no_served_change");
        List<String> allOff = pagedToTheEnd(service, F1_QUERY, paged);
        assertThat(allOff).as("the anchor is third in control-off's list").startsWith(CC01, CC02, ANCHOR);
        assertThat(pagedToTheEnd(service, F1_QUERY, paged.withSubjectAnchor(true))).containsExactlyElementsOf(allOff);
    }

    @Test
    void aMoveIsWithdrawnOnAWidePageWhenAFilterDropsTheLeadingRows_481() {
        // Diff gate r3: the withdrawal is not a small-page effect. Six CONTENT rows lead the block and the
        // filter drops them, so on a page of eight the first page of the moved block is those six, cc01 and
        // the anchor, where control-off's is those six, cc01 and cc02.
        List<Artifact> corpus = new ArrayList<>(f1Corpus(2));
        for (String name : List.of("one", "two", "three", "four", "five", "six")) {
            corpus.add(changeset(name));
        }
        corpus.add(trailing("Channel"));
        corpus.add(trailing("Confirms"));
        RetrievalService service = wired(corpus, List.of(callsLink(CC02, CC01), callsLink(ANCHOR, CC01)));
        List<RankedResult> unfiltered = service.searchArtifactsForAgent(F1_QUERY, null, null,
                controls().withMaxResults(100)).data();
        assertThat(unfiltered.subList(0, 6)).as("precondition: six CONTENT rows lead")
                .allMatch(r -> r.matchPhase() == MatchPhase.CONTENT);
        assertThat(ids(unfiltered).subList(6, 9)).containsExactly(CC01, CC02, ANCHOR);
        RetrievalControls paged = controls().withMaxResults(8).withGraphExpand(true)
                .withPhaseFilter(Set.of(MatchPhase.CONTENT));

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, null, null, paged);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(F1_QUERY, null, null,
                paged.withSubjectAnchor(true));

        assertThat(ids(graphRows(off.data()))).as("precondition: control-off promotes the anchor").contains(ANCHOR);
        assertThat(on.data()).isEqualTo(off.data());
        assertThat(anchorCodes(on)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_NOT_APPLIED);
        assertThat(anchorHint(on).suggestedPatch()).containsEntry("reason", "no_served_change");
        assertThat(on.continuation() == null ? null : on.continuation().cursor())
                .isEqualTo(off.continuation() == null ? null : off.continuation().cursor());
        assertThat(pagedToTheEnd(service, F1_QUERY, paged.withSubjectAnchor(true)))
                .containsExactlyElementsOf(pagedToTheEnd(service, F1_QUERY, paged));
        // Without the filter the same page protects all of [six CONTENT rows, cc01, anchor]: the step applies.
        AgentNavigationResponse<RankedResult> unfilteredOn = service.searchArtifactsForAgent(F1_QUERY, null, null,
                controls().withMaxResults(100).withGraphExpand(true).withSubjectAnchor(true));
        assertThat(anchorCodes(unfilteredOn)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
    }

    /**
     * A class named after a lower-case query word (so BM25 suppression keeps it and the subject resolver does
     * not resolve it), with a long text that mentions the word once, so it ranks below the anchor.
     */
    static Artifact trailing(String name) {
        String id = "java.class:" + name;
        String path = "src/" + name + ".java";
        return new Artifact(id, "java.class", "root", name, "com.example." + name, "summary",
                name + " is described at length here among many unrelated words about queues, brokers, sockets, "
                        + "buffers, timers and retries so that it scores below every other row", path, Map.of(),
                "test", GEN, List.of(new Evidence("test", path, 1, 1, id, "fixture", Confidence.EXACT)));
    }

    /** US2-6 / US2-7 corpus: lexical [one, cc01, cc02, Orchestrator]; the anchor calls cc01; a probe tests cc02. */
    private RetrievalService wiredForTheNamedException() {
        List<Artifact> corpus = new ArrayList<>(f1Corpus(2));
        corpus.add(changeset("one"));
        corpus.add(testMethod("EdgeProbe"));
        return wired(corpus, List.of(callsLink(ANCHOR, CC01), testsLink("EdgeProbe", CC02)));
    }

    @Test
    void theNamedExceptionAGraphLedResponseCanStartWithADifferentGraphRow_FR002b() {
        // US2-6, pinned. Page size 3 puts the reserved GRAPH block right behind the first lexical row. The
        // filter drops that row (the CONTENT changeset), so the response starts with a GRAPH row. With the
        // control off the anchor lies beyond the first page and is an appendix candidate (it calls cc01);
        // with the control on it is a protected first-page row, so the appendix starts with the probe.
        RetrievalService service = wiredForTheNamedException();
        RetrievalControls paged = controls().withMaxResults(3).withGraphExpand(true);
        assertThat(ids(lexical(pagedRows(service, F1_QUERY, paged)))).as("precondition: the unfiltered block")
                .containsExactly("liquibase.changeset:db::one", CC01, CC02);
        RetrievalControls filtered = paged.withPhaseFilter(Set.of(MatchPhase.CONTENT));

        List<RankedResult> off = pagedRows(service, F1_QUERY, filtered);
        List<RankedResult> on = pagedRows(service, F1_QUERY, filtered.withSubjectAnchor(true));

        assertThat(off.get(0).matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(off.get(0).artifactId()).isEqualTo(ANCHOR);
        assertThat(on.get(0).matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(on.get(0).artifactId()).isEqualTo("test.junit.method:EdgeProbe");
        // The lexical rule still holds inside each response: the first lexical row is cc01 in both.
        assertThat(ids(lexical(off))).containsExactly(CC01, CC02);
        assertThat(ids(lexical(on))).containsExactly(CC01, ANCHOR, CC02);
        assertThat(ids(on)).doesNotHaveDuplicates();
        assertThat(ids(on)).containsExactlyInAnyOrderElementsOf(ids(off));
    }

    @Test
    void withTheGraphRowsFilteredTooBothArmsStartWithTheLeadingRowAndWithEverythingFilteredBothAreEmpty_FR002b() {
        // US2-7 (b) and (c).
        RetrievalService service = wiredForTheNamedException();
        RetrievalControls paged = controls().withMaxResults(3).withGraphExpand(true);
        RetrievalControls noGraph = paged.withPhaseFilter(Set.of(MatchPhase.CONTENT, MatchPhase.GRAPH));

        List<RankedResult> off = pagedRows(service, F1_QUERY, noGraph);
        List<RankedResult> on = pagedRows(service, F1_QUERY, noGraph.withSubjectAnchor(true));

        assertThat(off).isNotEmpty();
        assertThat(off.get(0).artifactId()).isEqualTo(CC01);
        assertThat(on.get(0).artifactId()).isEqualTo(CC01);
        assertThat(ids(on).get(1)).as("the anchor follows the leading row").isEqualTo(ANCHOR);

        RetrievalControls nothing = paged.withPhaseFilter(Set.of(MatchPhase.CONTENT, MatchPhase.GRAPH, MatchPhase.BM25));
        assertThat(pagedRows(service, F1_QUERY, nothing)).isEmpty();
        assertThat(pagedRows(service, F1_QUERY, nothing.withSubjectAnchor(true))).isEmpty();
    }

    @Test
    void aFilteredOutLexicalBlockWithASurvivingAppendixTailServesTheSameGraphRowInBothArms_FR002b() {
        // US2-7, page size 1: the reserved budget is zero, placement is [one, EdgeProbe], and the filter
        // drops only the lexical row. Both arms serve the appendix tail.
        List<Artifact> corpus = new ArrayList<>();
        corpus.add(changeset("one"));
        corpus.add(testMethod("EdgeProbe"));
        RetrievalService service = wired(corpus, List.of(testsLink("EdgeProbe", "liquibase.changeset:db::one")));
        RetrievalControls paged = controls().withMaxResults(1).withGraphExpand(true);
        assertThat(ids(pagedRows(service, F1_QUERY, paged))).as("precondition: unfiltered, lexical then appendix")
                .containsExactly("liquibase.changeset:db::one", "test.junit.method:EdgeProbe");
        RetrievalControls filtered = paged.withPhaseFilter(Set.of(MatchPhase.CONTENT));

        assertThat(ids(pagedRows(service, F1_QUERY, filtered))).containsExactly("test.junit.method:EdgeProbe");
        assertThat(ids(pagedRows(service, F1_QUERY, filtered.withSubjectAnchor(true))))
                .containsExactly("test.junit.method:EdgeProbe");
    }

    /**
     * Cursors minted by the build before feature 481 (production tree of master {@code 408436f34}), captured
     * through this class's fixtures with a temporary test and pinned. Regenerating them with this build would
     * defeat the test: they are the earlier build's bytes.
     * <ul>
     *   <li>{@link #LEGACY_APPLIED_12}: {@code f1Corpus(12)}, {@code maxResults=2}, control on; the earlier
     *       build applied the head insertion and served {@code [Orchestrator, confirmsChannel01]}.</li>
     *   <li>{@link #LEGACY_APPLIED_1}: {@code f1Corpus(1)}, {@code maxResults=1}, control on; the earlier
     *       build applied and served {@code [Orchestrator]}. This build reports {@code already_leading}.</li>
     *   <li>{@link #LEGACY_OFF_1}: the same request with the control off.</li>
     * </ul>
     */
    private static final String LEGACY_APPLIED_12 =
            "MQlnZW4tNDAyCTJmYjc4MGU2N2I3MWNjMTgyMTZhMWYyYTQwMTAxYjQ1NDVkM2YxZDVhZGNhMWYxYTdkY2NlNzAxZTRhNjRmNDAJMgk3YTViZTZiZWIyNWU1Yzll";
    private static final String LEGACY_APPLIED_1 =
            "MQlnZW4tNDAyCTJmYjc4MGU2N2I3MWNjMTgyMTZhMWYyYTQwMTAxYjQ1NDVkM2YxZDVhZGNhMWYxYTdkY2NlNzAxZTRhNjRmNDAJMQliMDkwMThjNTE1ZjJjNDRh";
    private static final String LEGACY_OFF_1 =
            "MQlnZW4tNDAyCWE1NjYxYWU5ZWRjYWRiNzE1MzdjN2IxNGFkZjllZjI4MmUzOGJiODk2NmJhMTk5ZTlkZjJlM2M3ODk2NDRmNjUJMQkyY2ZjNDYxMDdmNjBlMWE2";

    @Test
    void anEarlierBuildsAppliedCursorIsRefusedWhereThisBuildAppliesToo_FR009() {
        RetrievalService service = wired(f1Corpus(12), List.of());
        RetrievalControls paged = controls().withMaxResults(2).withSubjectAnchor(true);
        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent(F1_QUERY, null, null, paged);
        assertThat(anchorCodes(page1)).as("precondition: this build applies the step to the request")
                .containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        SearchCursor legacy = SearchCursorCodec.decode(LEGACY_APPLIED_12).orElseThrow();
        SearchCursor current = SearchCursorCodec.decode(page1.continuation().cursor()).orElseThrow();
        assertThat(legacy.generationId()).as("precondition: same index generation").isEqualTo(current.generationId());
        assertThat(legacy.offset()).isEqualTo(current.offset());
        assertThat(current.parameterFingerprint()).isNotEqualTo(legacy.parameterFingerprint());

        AgentNavigationResponse<RankedResult> replay = service.searchArtifactsForAgent(F1_QUERY, null, null, paged,
                LEGACY_APPLIED_12);

        assertThat(replay.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        // Positive control: this build's own cursor for the same request pages without a mismatch.
        assertThat(service.searchArtifactsForAgent(F1_QUERY, null, null, paged, page1.continuation().cursor())
                .diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    @Test
    void anEarlierBuildsAppliedCursorIsRefusedWhereThisBuildNoLongerApplies_FR009() {
        // [confirmsChannel01, Orchestrator]: the earlier build moved the anchor to the head; this build
        // finds it already directly behind the leading row.
        RetrievalService service = wired(f1Corpus(1), List.of());
        RetrievalControls paged = controls().withMaxResults(1).withSubjectAnchor(true);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(F1_QUERY, null, null, paged);
        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, null, null,
                paged.withSubjectAnchor(false));
        assertThat(anchorHint(on).suggestedPatch()).containsEntry("reason", "already_leading");
        // The control-off cursor is the earlier build's control-off cursor, byte for byte, and the
        // not-applied cursor equals it.
        assertThat(off.continuation().cursor()).isEqualTo(LEGACY_OFF_1);
        assertThat(on.continuation().cursor()).isEqualTo(LEGACY_OFF_1);

        AgentNavigationResponse<RankedResult> replay = service.searchArtifactsForAgent(F1_QUERY, null, null, paged,
                LEGACY_APPLIED_1);

        assertThat(replay.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
    }

    static final String CC01 = "java.method:com.example.Unrelated#confirmsChannel01";
    static final String CC02 = "java.method:com.example.Unrelated#confirmsChannel02";

    /**
     * A changeset whose content token is the query word {@code confirms}: it matches at the CONTENT phase,
     * ahead of every BM25 row, and the subject resolver does not resolve a plain lower-case word, so it is
     * never an anchor. A {@code phaseFilter} of CONTENT drops it while the BM25 rows behind it survive —
     * the shape an all-BM25 block cannot give (402 research R9).
     */
    static Artifact changeset(String name) {
        String id = "liquibase.changeset:db::" + name;
        return new Artifact(id, "liquibase.changeset", "root", name, "db::" + name, "summary", "changeset " + name,
                "src/db/" + name + ".xml", Map.of(SearchContentTokens.FIELD, List.of("confirms")), "test", GEN,
                List.of(new Evidence("test", "src/db/" + name + ".xml", 1, 1, id, "fixture", Confidence.EXACT)));
    }

    /** Every served row, following the cursor from page 1 until there is no continuation. */
    private static List<RankedResult> pagedRows(RetrievalService service, String query, RetrievalControls paged) {
        List<RankedResult> all = new ArrayList<>();
        AgentNavigationResponse<RankedResult> page = service.searchArtifactsForAgent(query, null, null, paged);
        for (int guard = 0; guard < 100; guard++) {
            all.addAll(page.data());
            assertThat(page.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH,
                    SearchDiagnosticCodes.STALE_CURSOR, SearchDiagnosticCodes.INVALID_CURSOR);
            if (page.continuation() == null) {
                return all;
            }
            page = service.searchArtifactsForAgent(query, null, null, paged, page.continuation().cursor());
        }
        throw new AssertionError("paging did not terminate");
    }

    // ------------------------------------------------------------------ FR-013: the exempt early-return paths

    @Test
    void aBlankQueryAnswersWithItsOwnRootCauseAndNothingElse() {
        RetrievalService service = wired(f1Corpus(12), List.of());

        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent("  ", null, null,
                controls().withSubjectAnchor(true));

        assertThat(resp.diagnostics()).containsExactly(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);
        assertThat(resp.refinementHints()).noneMatch(h -> h.reason().startsWith("subject_anchor."));
    }

    @Test
    void aQueryOverTheCeilingIsRefusedWithoutReachingTheStep() {
        RetrievalService service = wired(f1Corpus(12), List.of());
        String overCeiling = "Orchestrator " + "x".repeat(25_000);

        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent(overCeiling, null, null,
                controls().withSubjectAnchor(true));

        assertThat(resp.diagnostics()).containsExactly(SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED);
        assertThat(resp.refinementHints()).hasSize(1);
        assertThat(resp.refinementHints().get(0).reason()).isEqualTo(SearchDiagnosticCodes.QUERY_CEILING_EXCEEDED);
    }

    @Test
    void anAllMalformedPathFilterReturnsBeforeTheStep() {
        RetrievalService service = wired(f1Corpus(12), List.of());
        RetrievalControls malformed = controls().withSubjectAnchor(true)
                .withQueryFilters(new QueryFilters(Set.of(), null, Set.of(), Set.of(), null, Set.of("/abs/**")));

        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent(F1_QUERY, null, null, malformed);

        assertThat(resp.diagnostics()).containsExactly(SearchDiagnosticCodes.INVALID_PATH_FILTER);
        assertThat(resp.data()).isEmpty();
        assertThat(resp.refinementHints()).noneMatch(h -> h.reason().startsWith("subject_anchor."));
    }

    @Test
    void theLegacyTableFastPathReturnsBeforeTheStep() {
        List<Artifact> corpus = new ArrayList<>(f1Corpus(12));
        corpus.add(salesOrdersTable());
        RetrievalService service = wired(corpus, List.of());

        AgentNavigationResponse<RankedResult> resp = service.searchArtifactsForAgent("db.table:orders", null, null,
                controls().withSubjectAnchor(true));

        // The fast path actually fired: one EXACT row resolved from the legacy id, no cursor.
        assertThat(resp.data()).hasSize(1);
        assertThat(resp.data().get(0).matchPhase()).isEqualTo(MatchPhase.EXACT);
        assertThat(resp.data().get(0).matchedFields()).contains("legacyId");
        assertThat(resp.data().get(0).artifactId()).isEqualTo(salesOrdersTable().id());
        assertThat(resp.continuation()).isNull();
        assertThat(resp.diagnostics()).noneMatch(code -> code.startsWith("subject_anchor."));
        assertThat(resp.refinementHints()).noneMatch(h -> h.reason().startsWith("subject_anchor."));
    }

    // ------------------------------------------------------------------ feature 473 (contract D6')

    /**
     * Feature 473 fixture: two seeds, {@code cc01} and {@code cc02}, each with one incoming caller whose
     * lexical copy is beyond a 12-row page: the anchor itself (position 17) calls {@code cc01}, and
     * {@code cc14} (position 14) calls {@code cc02}.
     */
    private RetrievalService wiredForWindowedDedup() {
        String cc01 = "java.method:com.example.Unrelated#confirmsChannel01";
        String cc02 = "java.method:com.example.Unrelated#confirmsChannel02";
        String cc14 = "java.method:com.example.Unrelated#confirmsChannel14";
        return wired(f1Corpus(16), List.of(callsLink(ANCHOR, cc01), callsLink(cc14, cc02)));
    }

    @Test
    void anAnchorLiftedFromBeyondThePageStaysLexicalAtRankTwoAndIsNeverPromoted_473() {
        // FR-007 / TQ-001a bullet 1 / mutant 8. The protected window is measured on the SERVED block, after
        // the anchor step moved the anchor to rank 2. Measured on the un-promoted list the anchor (position
        // 17) would be a deferred neighbour of cc01, its GRAPH row would be promoted, and its lexical copy at
        // rank 2 would be removed.
        RetrievalService service = wiredForWindowedDedup();
        RetrievalControls page = controls().withMaxResults(12).withGraphExpand(true);

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(F1_QUERY, null, null, page);
        assertThat(ids(graphRows(off.data()))).as("precondition: control-off promotes both deep neighbours")
                .containsExactlyInAnyOrder(ANCHOR, "java.method:com.example.Unrelated#confirmsChannel14");
        assertThat(ids(lexical(off.data()))).doesNotContain(ANCHOR);

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(F1_QUERY, null, null,
                page.withSubjectAnchor(true));

        assertThat(on.data().get(0)).as("rank 1 is the control-off row").isEqualTo(off.data().get(0));
        assertThat(on.data().get(1).artifactId()).isEqualTo(ANCHOR);
        assertThat(on.data().get(1).matchPhase()).isNotEqualTo(MatchPhase.GRAPH);
        assertThat(ids(graphRows(on.data()))).containsExactly("java.method:com.example.Unrelated#confirmsChannel14");
        assertThat(on.data()).filteredOn(r -> r.artifactId().equals(ANCHOR)).hasSize(1);
        assertThat(anchorCodes(on)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_APPLIED);
        // Feature 481 (US2-3): paged to the end, each arm serves every artifact once, and both serve the
        // same artifacts.
        List<String> allOff = pagedToTheEnd(service, F1_QUERY, page);
        List<String> allOn = pagedToTheEnd(service, F1_QUERY, page.withSubjectAnchor(true));
        assertThat(allOff).doesNotHaveDuplicates();
        assertThat(allOn).doesNotHaveDuplicates();
        assertThat(allOn).containsExactlyInAnyOrderElementsOf(allOff);
        assertThat(allOn.get(0)).isEqualTo(allOff.get(0));
    }

    @Test
    void aPromotedRowLeavesTheAnchorsComparisonReferenceToo_473() {
        // FR-007 bullet 3 / mutant 9. cc14 is promoted under both settings, so it leaves the served lexical
        // block. 402 compares the served block with its un-promoted reference and reports the anchor's
        // fromRank in that reference's frame; the reference must lose cc14 too, so the anchor's fromRank is
        // its position in the control-off served lexical block (16), not in a list nobody served (17).
        RetrievalService service = wiredForWindowedDedup();
        RetrievalControls page = controls().withMaxResults(12).withGraphExpand(true);
        AgentNavigationResponse<RankedResult> unpaged = service.searchArtifactsForAgent(F1_QUERY, null, null,
                controls().withMaxResults(50));
        assertThat(ids(unpaged.data()).indexOf(ANCHOR)).as("precondition: the anchor is lexical row 17").isEqualTo(16);

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(F1_QUERY, null, null,
                page.withSubjectAnchor(true));

        assertThat(ids(graphRows(on.data()))).as("precondition: cc14 is promoted")
                .containsExactly("java.method:com.example.Unrelated#confirmsChannel14");
        assertThat(ids(lexical(on.data()))).doesNotContain("java.method:com.example.Unrelated#confirmsChannel14");
        assertThat(anchorHint(on).suggestedPatch().get("promoted")).isEqualTo(List.of(Map.of(
                "artifactId", ANCHOR, "resolution", "UNIQUE", "fromRank", 16, "toRank", 2)));
    }

    static Link callsLink(String source, String target) {
        return new Link(source + "|calls|" + target, source, target, "calls", Confidence.EXACT, "fixture",
                Map.of(), "test", GEN, List.of(new Evidence("test", "src/Graph.java", 1, 1, "x", "fixture",
                Confidence.EXACT)));
    }

    // ------------------------------------------------------------------ helpers

    /** Served rows equal, exactly one not-applied code with the given reason, and the SAME cursor string. */
    private static void assertNoEffect(AgentNavigationResponse<RankedResult> off,
            AgentNavigationResponse<RankedResult> on, String reason) {
        assertThat(on.data()).isEqualTo(off.data());
        assertThat(anchorCodes(off)).isEmpty();
        assertThat(anchorCodes(on)).containsExactly(SearchDiagnosticCodes.SUBJECT_ANCHOR_NOT_APPLIED);
        assertThat(anchorHint(on).suggestedPatch()).containsEntry("reason", reason);
        assertThat(off.continuation()).as("a cursor must have been minted for the comparison to mean anything").isNotNull();
        assertThat(on.continuation().cursor()).isEqualTo(off.continuation().cursor());
    }

    private static List<String> anchorCodes(AgentNavigationResponse<RankedResult> resp) {
        return resp.diagnostics().stream().filter(c -> c.startsWith("subject_anchor.")).toList();
    }

    private static RefinementHint anchorHint(AgentNavigationResponse<RankedResult> resp) {
        List<RefinementHint> hits = resp.refinementHints().stream()
                .filter(h -> h.reason().startsWith("subject_anchor.")).toList();
        assertThat(hits).as("exactly one subject_anchor hint").hasSize(1);
        return hits.get(0);
    }

    private static RefinementHint hintNamed(AgentNavigationResponse<RankedResult> resp, String reason) {
        return resp.refinementHints().stream().filter(h -> h.reason().equals(reason)).findFirst().orElseThrow();
    }

    private static List<RankedResult> lexical(List<RankedResult> rows) {
        return rows.stream().filter(r -> r.matchPhase() != MatchPhase.GRAPH).toList();
    }

    private static List<RankedResult> graphRows(List<RankedResult> rows) {
        return rows.stream().filter(r -> r.matchPhase() == MatchPhase.GRAPH).toList();
    }

    private static List<Integer> graphPositions(List<RankedResult> rows) {
        List<Integer> positions = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).matchPhase() == MatchPhase.GRAPH) {
                positions.add(i);
            }
        }
        return positions;
    }

    /** Every served artifact id, following the cursor from page 1 until there is no continuation. */
    private static List<String> pagedToTheEnd(RetrievalService service, String query, RetrievalControls paged) {
        return ids(pagedRows(service, query, paged));
    }

    /** The whole ordered list behind a paged request, at one page per call, for list-level assertions. */
    private static List<RankedResult> fullList(RetrievalService service, String query, RetrievalControls paged) {
        return fullList(service, query, null, paged);
    }

    private static List<RankedResult> fullList(RetrievalService service, String query, String kind,
            RetrievalControls paged) {
        return service.searchArtifactsForAgent(query, kind, null, paged.withMaxResults(100)).data();
    }

    static Artifact service(String name, String path) {
        String id = "java.class:" + name;
        return new Artifact(id, "java.class", "root", name, "com.example." + name, "summary",
                name + " coordinates the " + name.toLowerCase(java.util.Locale.ROOT) + " pipeline", path, Map.of(), "test", GEN,
                List.of(new Evidence("test", path, 1, 1, id, "fixture", Confidence.EXACT)));
    }

    /**
     * {@code Gamma#run}: resolvable as a MEMBER only through its {@code containingType} attribute, which the
     * index emits as an {@code attr.*} term only when a structural projection declares it for
     * {@code java.method} — see {@link #wiredWithMemberProjection}. A bare {@code index(...)} with no
     * projection never indexes it, which is why the first draft of this fixture resolved NONE.
     */
    static Artifact gammaRun(boolean withContainingType) {
        String id = "java.method:com.example.Gamma#run";
        Map<String, Object> fields = withContainingType ? Map.of("containingType", "com.example.Gamma") : Map.of();
        return new Artifact(id, "java.method", "root", "run", "com.example.Gamma#run", "summary",
                "run coordinates the gamma pipeline", "src/Gamma.java", fields, "test", GEN,
                List.of(new Evidence("test", "src/Gamma.java", 5, 5, id, "fixture", Confidence.EXACT)));
    }

    /** The resolver's own projection for members: {@code containingType}, SINGLE, exact. */
    private static final Map<String, List<StructuralAttribute>> MEMBER_PROJECTION = Map.of(
            "java.method", List.of(new StructuralAttribute("java.method", "containingType",
                    Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT)));

    RetrievalService wiredWithMemberProjection(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(MEMBER_PROJECTION);
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(), "2026-11-08T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    static Artifact widget(String pkg) {
        String id = "java.class:com." + pkg + ".Widget";
        String path = "src/" + pkg + "/Widget.java";
        return new Artifact(id, "java.class", "root", "Widget", "com." + pkg + ".Widget", "summary",
                "Widget coordinates the widget pipeline in " + pkg, path, Map.of(), "test", GEN,
                List.of(new Evidence("test", path, 1, 1, id, "fixture", Confidence.EXACT)));
    }

    static Artifact testMethod(String name) {
        String id = "test.junit.method:" + name;
        String path = "src/" + name + ".java";
        return new Artifact(id, "test.junit.method", "root", name, "com.example." + name, "summary",
                "unrelated coverage text", path, Map.of(), "test", GEN,
                List.of(new Evidence("test", path, 1, 1, id, "fixture", Confidence.EXACT)));
    }

    static Link testsLink(String testName, String targetId) {
        String source = "test.junit.method:" + testName;
        return new Link(source + "|tests|" + targetId, source, targetId, "tests", Confidence.EXACT, "fixture",
                Map.of(), "test", GEN, List.of(new Evidence("test", "src/" + testName + ".java", 1, 1, "x",
                "fixture", Confidence.EXACT)));
    }

    /** A canonical {@code db.table} artifact whose legacy id {@code db.table:orders} resolves to it. */
    static Artifact salesOrdersTable() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(null, "SALES", "ORDERS", "test");
        return new Artifact(identity.id(), "db.table", "orders", "ORDERS", identity.qualifiedName(),
                "table " + identity.qualifiedName(), "search " + identity.qualifiedName(), "db/schema.sql:L1-L1",
                identity.fields(), "test", GEN, List.of(new Evidence("test", "db/schema.sql", 1, 1, "ORDERS",
                "fixture", Confidence.EXACT)));
    }

    /** A service whose search-side {@code resolveSymbolForSearch} counts its calls — an anonymous subclass. */
    RetrievalService wiredCounting(List<Artifact> artifacts, AtomicInteger calls) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(), "2026-11-08T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot) {
            @Override
            protected ResolveSymbolOutcome resolveSymbolForSearch(ResolveSymbolRequest request) {
                calls.incrementAndGet();
                return super.resolveSymbolForSearch(request);
            }
        };
    }

    // ------------------------------------------------------------------ fixtures

    static RetrievalControls controls() {
        // subjectSeed ON (the served default) so the resolver runs; expansion OFF unless a fixture asks.
        return new RetrievalControls(0.0, 50, 1 << 20, 8, 8, 200, true, Set.of(), Set.of()).withSubjectSeed(true);
    }

    static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    /** The F1 corpus: the anchor class plus {@code n} non-anchor methods named after the query's tokens. */
    static List<Artifact> f1Corpus(int nonAnchors) {
        List<Artifact> corpus = new ArrayList<>(nonAnchors + 1);
        corpus.add(anchorClass());
        corpus.addAll(confirmsChannelMethods(nonAnchors));
        return corpus;
    }

    /** The anchor: resolvable by the name "Orchestrator"; its text carries its own name token (R9). */
    static Artifact anchorClass() {
        return new Artifact(ANCHOR, "java.class", "root", "Orchestrator", "com.example.Orchestrator",
                "summary", "Orchestrator coordinates the orchestrator pipeline", "src/Orchestrator.java",
                Map.of(), "test", GEN, List.of(new Evidence("test", "src/Orchestrator.java", 1, 1, ANCHOR,
                "fixture", Confidence.EXACT)));
    }

    /**
     * Non-anchors that outrank the class on the F1 query: named after the query tokens
     * ({@code confirms}, {@code channel}) so BM25 suppression keeps them, never after the leading token,
     * and carrying four of the query's tokens in their text against the class's one.
     */
    static List<Artifact> confirmsChannelMethods(int count) {
        return confirmsChannelMethods(count, "orchestrator");
    }

    /**
     * {@code extraText} carries the anchors' name tokens for the fixtures whose anchors are rare single
     * tokens (F2, F3, F9): a class matching only its own rare name would otherwise outrank a member that
     * matches three common ones, and the fixture's "a non-anchor above the first anchor" precondition is
     * what makes the move real rather than already-leading.
     */
    static List<Artifact> confirmsChannelMethods(int count, String extraText) {
        List<Artifact> methods = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            String suffix = String.format("%02d", i);
            String id = "java.method:com.example.Unrelated#confirmsChannel" + suffix;
            String path = "src/Unrelated.java";
            methods.add(new Artifact(id, "java.method", "root", "confirmsChannel" + suffix,
                    "com.example.Unrelated#confirmsChannel" + suffix, "summary",
                    "lost confirms channel " + extraText + " lost confirms channel", path,
                    Map.of("containingType", "com.example.Unrelated"), "test", GEN,
                    List.of(new Evidence("test", path, i, i, id, "fixture", Confidence.EXACT))));
        }
        return methods;
    }

    RetrievalService wired(List<Artifact> artifacts, List<Link> links) {
        return wiredSplit(artifacts, artifacts, links);
    }

    RetrievalService wiredSplit(List<Artifact> luceneArtifacts, List<Artifact> graphArtifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(luceneArtifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, graphArtifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, luceneArtifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-11-08T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static String golden() throws IOException {
        try (InputStream in = RetrievalServiceSubjectAnchorTest.class.getResourceAsStream(F1_CONTROL_OFF_GOLDEN)) {
            if (in == null) {
                throw new IllegalStateException("Missing committed golden " + F1_CONTROL_OFF_GOLDEN
                        + " — captured ONCE at the pre-wiring commit (T015a); regeneration is forbidden");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
