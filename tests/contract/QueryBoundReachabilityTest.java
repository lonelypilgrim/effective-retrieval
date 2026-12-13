package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 385 (T018/T024, SC-002/SC-008): recovery asserted on the surfaces where the defect is
 * actually live, and a control recording which surface was already fixed by somebody else.
 *
 * <h2>Why the entry point is the whole test</h2>
 *
 * <p>Feature 384 reduces any query over 1,000 code points on the agent search path, and all 134
 * archived failing queries pass that guard and then succeed. A recovery test entering
 * {@code search_artifacts} is therefore green before a line of this feature is written — it would
 * assert 384's extractor and report it as 385's fix.
 *
 * <p>So recovery is asserted through the two entries that reach the bounded code without reducing
 * first: {@code assemble_related_context}'s seed port, whose prompt is explicitly free-form pasted
 * text and is the live production path, and the service's unguarded artifact search. The agent path
 * is exercised too, but as a CONTROL: it must succeed with every bound switched off, which is what
 * records that this suite knows the difference between the surface it fixed and the surface that
 * was already fixed.
 */
class QueryBoundReachabilityTest {

    @TempDir
    Path projectRoot;

    private static final RetrievalControls CONTROLS =
            new RetrievalControls(0.0, 20, 1_000_000, 8, 8, 200, true, Set.of(), Set.of());

    /** The named archived determinization failure. Pinned by archive key, not by position. */
    private static String automatonQuery() throws Exception {
        return QueryBoundCorpus.byKey(QueryBoundCorpus.AUTOMATON_KEY);
    }

    /** The named archived clause-count failure. */
    private static String clauseQuery() throws Exception {
        return QueryBoundCorpus.byKey(QueryBoundCorpus.CLAUSE_KEY);
    }

    /**
     * An artifact named after a real identifier from {@code query}, so "the search found something"
     * is a claim about ranking rather than about an arbitrary fixture that happens to sit in the
     * index. The token is chosen deterministically: the first alphabetic word of six or more
     * characters.
     */
    private static String plantedToken(String query) {
        for (String raw : query.split("\\s+")) {
            String token = raw.replaceAll("[^A-Za-z]", "");
            if (token.length() >= 6) {
                return token;
            }
        }
        throw new IllegalStateException("no plantable identifier in the archived query");
    }

    private RetrievalService serviceFor(String query) {
        String token = plantedToken(query);
        String fqn = "com.example.planted." + token;
        Evidence evidence = new Evidence("fixture", "src/main/java/planted/" + token + ".java",
                1, 40, token, "fixture", Confidence.EXACT);
        Artifact planted = new Artifact("java.class:" + fqn, "java.class", "planted", token, fqn,
                "summary of " + token, token + " " + fqn, "src/main/java/planted/" + token + ".java",
                Map.of(), "fixture", "artifacts-1", List.of(evidence));
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        List<Artifact> corpus = new java.util.ArrayList<>(QueryGuardBaselineFixture.artifacts());
        corpus.add(planted);
        lucene.index(corpus, "generation-385-reach");
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
    }

    @Test
    void theDeterminizationFailureReturnsThroughAssembleRelatedContext() throws Exception {
        String query = automatonQuery();
        assertThat(query).hasSize(QueryBoundCorpus.AUTOMATON_CHARS);
        RetrievalService service = serviceFor(query);

        RelatedContextResponse response = service.assembleRelatedContext(new RelatedContextRequest(
                query, List.of(), null, 20, 10, 3, 1_000_000, 5, 3, false, false,
                "standard", List.of(), List.of()));

        // The live production path: this call raised TooComplexToDeterminize before the bound, and
        // the caller got nothing at all. It now returns.
        assertThat(response).isNotNull();
        assertThat(response.prompt()).isEqualTo(query);

        // MEASURED, and worth stating plainly rather than papering over: the packet comes back EMPTY,
        // with the assembler's own honest-empty diagnostic. Seed suppression drops every candidate a
        // 20,000-character prompt produces. So this bound fixes the CRASH, not the retrieval quality
        // of a pasted bug report — and the two must not be confused, because a reader who saw only
        // "assemble_related_context now returns" would reasonably assume it now answers.
        assertThat(response.rankedResources()).isEmpty();
        assertThat(response.diagnostics())
                .extracting(d -> d.code())
                .as("the honest-empty signal, and the bound that let the call get far enough to emit it")
                .containsExactly("related.low_signal",
                        io.effective.retrieval.core.api.model.SearchDiagnosticCodes
                                .QUERY_BOUND_CONTAINS_TIER_SKIPPED,
                        io.effective.retrieval.core.api.model.SearchDiagnosticCodes
                                .QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED);

        // And the emptiness is the assembler's suppression, not a retrieval failure: the SAME query
        // against the SAME index retrieves the planted artifact at rank 1 one layer down. Without
        // this half, the assertion above would be indistinguishable from "the bound broke search".
        List<RankedResult> direct = service.searchArtifacts(query, null, null, CONTROLS);
        assertThat(direct.getFirst().artifactId())
                .isEqualTo("java.class:com.example.planted." + plantedToken(query));
        assertThat(direct.getFirst().rank()).isEqualTo(1);
    }

    @Test
    void theClauseCountFailureReturnsThePlantedArtifactAtRankOneOnTheUnguardedSearch() throws Exception {
        // SC-002's SECOND reproduction. An earlier edit to this class deleted it while rewriting the
        // method above, so `clauseQuery()` was defined and never called and the clause-count half of
        // the fix rested on the replay's no-throw census alone. Found by the diff gate.
        String query = clauseQuery();
        assertThat(query).hasSize(QueryBoundCorpus.CLAUSE_CHARS);
        RetrievalService service = serviceFor(query);

        List<RankedResult> results = service.searchArtifacts(query, null, null, CONTROLS);

        assertThat(results).isNotEmpty();
        // An exact rank, not a containment check. TQ-004: "returned something" is the assertion this
        // feature's own spec forbids as a sole verification.
        assertThat(results.getFirst().artifactId())
                .isEqualTo("java.class:com.example.planted." + plantedToken(query));
        assertThat(results.getFirst().rank()).isEqualTo(1);
    }

    @Test
    void theClauseCountFailureAlsoReturnsThroughAssembleRelatedContext() throws Exception {
        String query = clauseQuery();
        RetrievalService service = serviceFor(query);

        RelatedContextResponse response = service.assembleRelatedContext(new RelatedContextRequest(
                query, List.of(), null, 20, 10, 3, 1_000_000, 5, 3, false, false,
                "standard", List.of(), List.of()));

        assertThat(response.prompt()).isEqualTo(query);
        assertThat(response.diagnostics()).extracting(d -> d.code())
                .as("the live production surface must name the bound that let it get this far")
                .contains(io.effective.retrieval.core.api.model.SearchDiagnosticCodes
                        .QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED);
    }

    @Test
    void theAgentSearchPathWasAlreadyGreenBeforeThisFeatureAndStaysGreenWithoutIt() throws Exception {
        // The anti-vacuity control. Feature 384's guard reduces these queries before they reach the
        // bounded code, so the agent path succeeds with every bound of this feature switched OFF.
        // Recording that here is what stops a future reader pointing at a green search_artifacts
        // test as evidence for 385.
        String query = automatonQuery();
        RetrievalService service = serviceFor(query);

        try {
            for (String bound : QueryBoundCorpus.allBoundCodes()) {
                assertThat(QueryBoundCorpus.disable(bound))
                        .as("every bound must actually be disabled: the seam accumulates, and an "
                                + "earlier version replaced its set, so this loop left exactly one off "
                                + "and the control below was asserting the contains-tier bound rather "
                                + "than 384's guard")
                        .isTrue();
            }
            assertThat(QueryBoundCorpus.enabledCount())
                    .as("no bound of this feature may still be active for the control to mean anything")
                    .isZero();
            assertThat(service.searchArtifactsForAgent(query, null, null, CONTROLS))
                    .as("with every 385 bound disabled the agent path still succeeds — 384 closed it")
                    .isNotNull();
        } finally {
            QueryBoundCorpus.enableAll();
        }

        // And the same query on an unreducing entry does NOT survive without the bounds, which is
        // what makes the line above a statement about 384 rather than about nothing being wrong.
        try {
            assertThat(QueryBoundCorpus.disable(
                    io.effective.retrieval.core.api.model.SearchDiagnosticCodes
                            .QUERY_BOUND_CONTAINS_TIER_SKIPPED)).isTrue();
            assertThat(catchThrowable(() -> service.searchArtifacts(query, null, null, CONTROLS)))
                    .as("the unguarded entry is the one this feature fixes")
                    .isInstanceOf(
                            org.apache.lucene.util.automaton.TooComplexToDeterminizeException.class);
        } finally {
            QueryBoundCorpus.enableAll();
        }
    }

    private static Throwable catchThrowable(Runnable action) {
        try {
            action.run();
            return null;
        } catch (Throwable ex) {
            return ex;
        }
    }
}
