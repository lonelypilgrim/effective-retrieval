package io.effective.retrieval.core.runtime.workflow;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.workflow.WorkflowDiagnostic;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class Bm25RecoveryHintTest {
    @Test
    void bm25OnlyResultsSuggestExactOrProbeNarrowing() {
        // Feature 054 T020 janitor: the explanation literal below was
        // previously produced by RetrievalService.java:602-603's
        // "Query-local BM25 text match" branch. After FR-008 removed that
        // branch, the string is no longer emitted by production code. The
        // test still constructs the literal explicitly because the test
        // exercises the recovery-hint logic (which fires on any
        // MatchPhase.BM25 row regardless of who produced it). After
        // Feature 054, real BM25 rows come from Lucene's BM25 phase at
        // LuceneArtifactSearch.java:447 with the same explanation string.
        // Kept as-is to preserve the test's behavioral coverage of the
        // diagnostic logic; the literal is a stand-in for any BM25 row.
        RankedResult bm25 = new RankedResult("java.method:OrderDao.save", "java.method:OrderDao.save",
                MatchPhase.BM25, 1, 0.5, List.of("searchableText"), "Query-local BM25 text match");

        WorkflowDiagnostic diagnostic = new RetrievalFailureDiagnosticService().bm25FalsePositiveRisk(List.of(bm25));

        assertThat(diagnostic.code()).isEqualTo("retrieval.bm25_false_positive_risk");
        assertThat(diagnostic.recoveryHints()).singleElement().satisfies(hint -> {
            assertThat(hint.type().name()).isEqualTo("NARROW_QUERY");
            assertThat(hint.suggestedParameters()).containsEntry("prefer_match_phases", List.of("EXACT", "PROBE"));
            assertThat(hint.confidence()).isEqualTo(0.88);
        });
    }

    @Test
    void mixedSetScopesAffectedArtifactsAndMessageToTheBm25SubsetOnly() {
        // Feature 144: a mixed CONTENT+BM25 set still warns about its BM25 rows, but the deterministic
        // CONTENT row must NOT be mislabeled as at-risk, and the message must not claim "BM25-only".
        RankedResult content = new RankedResult("liquibase.changeset:c1", "liquibase.changeset:c1",
                MatchPhase.CONTENT, 1, 1.0, List.of("contentToken"),
                "Deterministic structured-content token match");
        RankedResult bm25 = new RankedResult("java.method:com.acme.Other#zzz()",
                "java.method:com.acme.Other#zzz()", MatchPhase.BM25, 2, 0.5, List.of("searchableText"),
                "Query-local BM25 text match");

        WorkflowDiagnostic diagnostic =
                new RetrievalFailureDiagnosticService().bm25FalsePositiveRisk(List.of(content, bm25));

        assertThat(diagnostic.affectedArtifactIds()).containsExactly("java.method:com.acme.Other#zzz()");
        assertThat(diagnostic.message()).doesNotContain("BM25-only");
    }
}
