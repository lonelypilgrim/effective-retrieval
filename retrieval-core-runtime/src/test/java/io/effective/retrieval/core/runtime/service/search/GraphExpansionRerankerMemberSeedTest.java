package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 309 — the reranker side of member seeding (contract C3, C6, C10).
 *
 * <p>The load-bearing assertion is C6: a neighbour reached from a MEMBER seed is attributed to the
 * member's declaring TYPE, because that is the subject the user named. Stamping the walk's start node
 * would make {@code seedSubjectId} mean two different things depending on a flag.
 */
class GraphExpansionRerankerMemberSeedTest {

    private static final String GEN = "gen-309";
    private final GraphExpansionReranker reranker = new GraphExpansionReranker(new GraphTraversalService());
    private static final RetrievalControls GRAPH_ON = RetrievalControls.defaults().withGraphExpand(true);

    // ─── C6: provenance ──

    @Test
    void memberDerivedRowCarriesTheTypeIdNotTheMemberId() {
        GraphSnapshot snapshot = snapshot(
                calls("java.method:Caller#x()", "java.method:Svc#save()"));

        List<RankedResult> appendix = reranker.expand(List.of(), List.of(), Set.of(), null, snapshot,
                GRAPH_ON, List.of(memberSeed("java.method:Svc#save()", "java.class:Svc")));

        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactly("java.method:Caller#x()");
        assertThat(appendix.get(0).seedSubjectId()).isEqualTo("java.class:Svc");
        assertThat(appendix.get(0).seedSubjectId()).isNotEqualTo("java.method:Svc#save()");
    }

    @Test
    void theMemberRemainsVisibleInTheRowExplanationEvenThoughProvenanceNamesTheType() {
        // FR-013: attribution answers "which subject brought this in"; the member is the derivation
        // detail, and it must not be lost — it stays in the human-readable proof trace.
        GraphSnapshot snapshot = snapshot(calls("java.method:Caller#x()", "java.method:Svc#save()"));

        List<RankedResult> appendix = reranker.expand(List.of(), List.of(), Set.of(), null, snapshot,
                GRAPH_ON, List.of(memberSeed("java.method:Svc#save()", "java.class:Svc")));

        assertThat(appendix.get(0).explanation())
                .isEqualTo("graph-expanded from java.method:Svc#save() via calls (EXACT)");
    }

    @Test
    void typeSeededRowProvenanceIsUnchangedFrom299() {
        // A priority seed with NO attribution of its own still stamps its own artifactId — the feature
        // 299 contract, which this feature must not redefine.
        GraphSnapshot snapshot = snapshot(calls("java.class:Caller", "java.class:Subject"));

        List<RankedResult> appendix = reranker.expand(List.of(), List.of(), Set.of(), null, snapshot,
                GRAPH_ON, List.of(subjectSeed("java.class:Subject")));

        assertThat(appendix.get(0).seedSubjectId()).isEqualTo("java.class:Subject");
    }

    @Test
    void aNeighbourReachableFromBothSeedKindsIsAttributedByTheWinningProvenance() {
        // The neighbour is reachable from the type seed (score 1.0) and from the member seed (score 0.5).
        // The higher-scoring provenance wins, so attribution follows it — and both attribute to the type
        // here, which is exactly the point: the served row never has to say which lane won.
        GraphSnapshot snapshot = snapshot(
                calls("java.method:Caller#x()", "java.class:Svc"),
                calls("java.method:Caller#x()", "java.method:Svc#save()"));

        List<RankedResult> appendix = reranker.expand(List.of(), List.of(), Set.of(), null, snapshot,
                GRAPH_ON, List.of(subjectSeed("java.class:Svc"),
                        memberSeed("java.method:Svc#save()", "java.class:Svc", 0.5)));

        assertThat(appendix).hasSize(1);
        assertThat(appendix.get(0).seedSubjectId()).isEqualTo("java.class:Svc");
    }

    // ─── C10: the lexical seed list is never modified ──

    @Test
    void lexicalSeedRowsAreUnchangedWhenMemberSeedsAreAdmitted() {
        GraphSnapshot snapshot = snapshot(calls("java.method:Caller#x()", "java.method:Svc#save()"));
        List<RankedResult> lexicalSeeds = new ArrayList<>(List.of(bm25("java.class:Lex1", 0.9),
                bm25("java.class:Lex2", 0.8)));
        List<RankedResult> snapshotOfSeeds = List.copyOf(lexicalSeeds);

        reranker.expand(lexicalSeeds, List.of(), Set.of(), null, snapshot, GRAPH_ON,
                List.of(memberSeed("java.method:Svc#save()", "java.class:Svc")));

        assertThat(lexicalSeeds).isEqualTo(snapshotOfSeeds);
    }

    @Test
    void lexicalWindowStillTruncatesAtMaxSeedsWhenMemberSeedsArePresent() {
        // MAX_SEEDS+2 lexical seeds, each with one caller. Only the first MAX_SEEDS expand; the member
        // seed is exempt from that window and expands regardless — so the appendix is bounded by the
        // window plus the priority lane, not widened by it.
        List<Link> links = new ArrayList<>();
        List<RankedResult> lexicalSeeds = new ArrayList<>();
        for (int i = 0; i < GraphExpansionReranker.MAX_SEEDS + 2; i++) {
            String id = "java.class:Lex" + String.format("%02d", i);
            lexicalSeeds.add(bm25(id, 0.99 - i * 0.001));
            links.add(calls("java.class:LexCaller" + String.format("%02d", i), id));
        }
        links.add(calls("java.method:MemberCaller#x()", "java.method:Svc#save()"));
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> appendix = reranker.expand(lexicalSeeds, List.of(), Set.of(), null, snapshot,
                GRAPH_ON, List.of(memberSeed("java.method:Svc#save()", "java.class:Svc")));

        List<String> ids = appendix.stream().map(RankedResult::artifactId).toList();
        assertThat(ids).contains("java.method:MemberCaller#x()");
        assertThat(ids).doesNotContain("java.class:LexCaller15", "java.class:LexCaller16");
        assertThat(ids).contains("java.class:LexCaller00");
    }

    // ─── the score plateau: what the cap actually selects when every candidate ties ──

    @Test
    void onAScorePlateauTheGlobalCapSelectsByArtifactIdAndCanDropAHigherValueRow() {
        // Feature 309 evidence § 4 / ROADMAP #91, pinned offline so the claim does not rest on a
        // corpus run. 26 member-derived candidates all score 1.0 (EXACT subject x EXACT calls edge),
        // so feature 280's (score desc, artifactId asc) cap degenerates to ALPHABETICAL: the 26th by
        // name is dropped, and so is a genuinely lower-scored row that a human might well have wanted.
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 26; i++) {
            links.add(calls("java.method:Caller" + String.format("%02d", i) + "#x()",
                    "java.method:Svc#m" + i + "()"));
        }
        links.add(link("java.method:HeuristicCaller#x()", "java.class:Svc", "calls", Confidence.HEURISTIC));
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));
        List<RankedResult> seeds = new ArrayList<>();
        seeds.add(subjectSeed("java.class:Svc"));
        for (int i = 0; i < 26; i++) {
            seeds.add(memberSeed("java.method:Svc#m" + i + "()", "java.class:Svc"));
        }

        List<RankedResult> appendix = reranker.expand(List.of(), List.of(), Set.of(), null, snapshot,
                GRAPH_ON, seeds);

        assertThat(appendix).hasSize(GraphExpansionReranker.MAX_INJECTED);
        // Alphabetically first 25 of the 26 tied candidates survive; Caller25 and the 0.55 row do not.
        assertThat(appendix).extracting(RankedResult::artifactId)
                .contains("java.method:Caller00#x()", "java.method:Caller24#x()")
                .doesNotContain("java.method:Caller25#x()", "java.method:HeuristicCaller#x()");
    }

    // ─── C3: the walk is untouched ──

    @Test
    void traversalScopeExcludesDeclaresInEveryControlCombination() {
        assertThat(GraphExpansionReranker.effectiveScope(RetrievalControls.defaults().withGraphExpand(true), Set.of()))
                .isEqualTo(GraphExpansionReranker.SCOPED_LINK_TYPES)
                .doesNotContain(SubjectMemberSeedExpander.DECLARES_LINK_TYPE);
        assertThat(GraphExpansionReranker.effectiveScope(RetrievalControls.defaults().withImplExpand(true), Set.of()))
                .isEqualTo(GraphExpansionReranker.IMPL_SCOPED_LINK_TYPES)
                .doesNotContain(SubjectMemberSeedExpander.DECLARES_LINK_TYPE);
        Set<String> both = GraphExpansionReranker.effectiveScope(
                RetrievalControls.defaults().withGraphExpand(true).withImplExpand(true).withMemberSeed(true), Set.of());
        assertThat(both).doesNotContain(SubjectMemberSeedExpander.DECLARES_LINK_TYPE);
        assertThat(both).containsExactlyInAnyOrderElementsOf(union());
    }

    @Test
    void aDeclaresEdgeIsNeverCrossedByTheWalkEvenWhenItPointsAtTheSeed() {
        // The only reverse edge into the seed is a `declares` edge. Crossing it would inject the
        // declaring type of a lexically matched member — an unrelated behaviour change.
        GraphSnapshot snapshot = snapshot(
                link("java.class:Svc", "java.method:Svc#save()", "declares", Confidence.EXACT));

        List<RankedResult> appendix = reranker.expand(List.of(), List.of(), Set.of(), null, snapshot,
                GRAPH_ON, List.of(memberSeed("java.method:Svc#save()", "java.class:Svc")));

        assertThat(appendix).isEmpty();
    }

    @Test
    void preExistingRerankerBoundsAreUnchanged() {
        assertThat(GraphExpansionReranker.MAX_SEEDS).isEqualTo(15);
        assertThat(GraphExpansionReranker.MAX_HOPS).isEqualTo(1);
        assertThat(GraphExpansionReranker.MAX_PER_SEED).isEqualTo(5);
        assertThat(GraphExpansionReranker.MAX_INJECTED).isEqualTo(25);
        assertThat(GraphExpansionReranker.DEFAULT_MIN_EDGE_CONFIDENCE).isEqualTo(0.55);
    }

    // ─── the provenance accessor the service uses to tell the two lanes apart ──

    @Test
    void expandWithProvenanceNamesTheWinningSeedPerInjectedRow() {
        GraphSnapshot snapshot = snapshot(
                calls("java.method:MemberCaller#x()", "java.method:Svc#save()"),
                calls("java.class:TypeCaller", "java.class:Other"));

        GraphExpansionReranker.Appendix appendix = reranker.expandWithProvenance(List.of(), List.of(),
                Set.of(), null, snapshot, GRAPH_ON,
                List.of(memberSeed("java.method:Svc#save()", "java.class:Svc"),
                        subjectSeed("java.class:Other")));

        assertThat(appendix.winningSeedByArtifactId())
                .containsEntry("java.method:MemberCaller#x()", "java.method:Svc#save()")
                .containsEntry("java.class:TypeCaller", "java.class:Other");
        assertThat(appendix.rows()).extracting(RankedResult::artifactId)
                .containsExactlyInAnyOrder("java.method:MemberCaller#x()", "java.class:TypeCaller");
    }

    @Test
    void expandDelegatesToExpandWithProvenanceAndReturnsTheSameRows() {
        GraphSnapshot snapshot = snapshot(calls("java.method:Caller#x()", "java.method:Svc#save()"));
        List<RankedResult> seeds = List.of(memberSeed("java.method:Svc#save()", "java.class:Svc"));

        assertThat(reranker.expand(List.of(), List.of(), Set.of(), null, snapshot, GRAPH_ON, seeds))
                .isEqualTo(reranker.expandWithProvenance(List.of(), List.of(), Set.of(), null, snapshot,
                        GRAPH_ON, seeds).rows());
    }

    // ─────────────────────────────────────────── fixtures ──

    private static Set<String> union() {
        Set<String> all = new java.util.LinkedHashSet<>(GraphExpansionReranker.SCOPED_LINK_TYPES);
        all.addAll(GraphExpansionReranker.IMPL_SCOPED_LINK_TYPES);
        return all;
    }

    private static RankedResult subjectSeed(String artifactId) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.EXACT, 1, 1.0,
                List.of("name"), "", false, "subject seed", Confidence.EXACT, List.of(), "java.class",
                null, null, null, null, null);
    }

    private static RankedResult memberSeed(String artifactId, String parentTypeId) {
        return memberSeed(artifactId, parentTypeId, 1.0);
    }

    private static RankedResult memberSeed(String artifactId, String parentTypeId, double score) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.EXACT, 1, score,
                List.of("declares"), "", false, "member seed", Confidence.EXACT, List.of(), "java.method",
                null, null, null, null, null, List.of(), 0, parentTypeId);
    }

    private static RankedResult bm25(String artifactId, double score) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.BM25, 1, score,
                List.of("text"), "", false, "bm25", Confidence.HEURISTIC, List.of(), "java.class",
                null, null, null, null, null);
    }

    private static Link calls(String caller, String callee) {
        return link(caller, callee, "calls", Confidence.EXACT);
    }

    private static Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "test", GEN, List.of(evidence));
    }

    private static GraphSnapshot snapshot(Link... links) {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        for (Link l : links) {
            artifacts.computeIfAbsent(l.sourceId(), GraphExpansionRerankerMemberSeedTest::artifact);
            artifacts.computeIfAbsent(l.targetId(), GraphExpansionRerankerMemberSeedTest::artifact);
        }
        return new GraphSnapshotStore().build(GEN, GEN, new ArrayList<>(artifacts.values()), List.of(links));
    }

    private static Artifact artifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, name, "summary", "", "src/" + name + ".java",
                Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, id, "fixture", Confidence.EXACT)));
    }
}
