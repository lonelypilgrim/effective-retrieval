package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.Bm25fFixtures.byId;
import static io.effective.retrieval.index.lucene.Bm25fFixtures.docSection;
import static io.effective.retrieval.index.lucene.Bm25fFixtures.indexOf;
import static io.effective.retrieval.index.lucene.Bm25fFixtures.search;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.RankedResult;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 092 — User Story 3 (FR-009/FR-010/FR-015): deterministic, configurable, round-trip-safe
 * weighting. Round-trip uses a REAL FSDirectory save→load (the 094/149 lesson — not an in-memory
 * stand-in), including a multi-element codeRefs case to prove newline re-tokenization on load.
 */
class Bm25fDeterminismRoundTripTest {

    @TempDir
    Path tempDir;

    // T020: the same doc query run twice yields identical ranks + scores.
    @Test
    void sameQueryRunTwiceIsIdentical() {
        LuceneArtifactSearch search = indexOf(
                docSection("a", "Alpha", "Pipeline Stages", "Top > Pipeline Stages",
                        List.of("flushBuffer"), "alpha body about staging"),
                docSection("b", "Beta", "Beta Heading", "Top > Beta",
                        List.of(), "beta body mentions pipeline once"));

        List<RankedResult> first = search(search, "pipeline");
        List<RankedResult> second = search(search, "pipeline");

        assertThat(first).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(second.stream().map(RankedResult::artifactId).toList());
        for (int i = 0; i < first.size(); i++) {
            assertThat(first.get(i).rank()).isEqualTo(second.get(i).rank());
            assertThat(first.get(i).score()).isCloseTo(second.get(i).score(), within(1e-12));
        }
    }

    // T020: two BM25 candidates with EQUAL combined scores break ties by artifact id (FR-009). Two
    // identically-scoring body-only sections (same body, no heading/codeRefs) tie on score → ordered by
    // ascending artifact id.
    @Test
    void equalScoreBm25CandidatesBreakTiesByArtifactId() {
        LuceneArtifactSearch search = indexOf(
                docSection("zzz_high_id", "NameTwo", "", "", List.of(), "shared body token quorum here"),
                docSection("aaa_low_id", "NameOne", "", "", List.of(), "shared body token quorum here"));

        List<RankedResult> results = search(search, "quorum");

        // Both BM25, equal score → the lexicographically smaller artifactId ranks first.
        assertThat(results).hasSize(2);
        assertThat(results.get(0).score()).isCloseTo(results.get(1).score(), within(1e-9));
        assertThat(results.get(0).artifactId()).isEqualTo("doc.section:aaa_low_id");
        assertThat(results.get(1).artifactId()).isEqualTo("doc.section:zzz_high_id");
    }

    // T-C (T021): index docs → save → fresh load → weighted-field ranking equals the in-memory ranking
    // AND heading/body/codeRefs are queryable post-load; includes a MULTI-element codeRefs case to prove
    // newline re-tokenization survives the round-trip.
    @Test
    void weightedRankingSurvivesRealSaveLoadRoundTripIncludingMultiElementCodeRefs() {
        Artifact a = docSection("a_coderefs", "Alpha", "Alpha Heading", "Top > Alpha",
                List.of("serializeWidget", "parseConfig", "loadModule"), "alpha body prose without the term");
        Artifact b = docSection("b_body", "Beta", "Beta Heading", "Top > Beta",
                List.of(), "beta section body that mentions serializewidget within ordinary prose here");
        Artifact c = docSection("c_other", "Gamma", "Gamma Heading", "Top > Gamma",
                List.of("renderView", "buildIndex"), "gamma body other matters");

        LuceneArtifactSearch inMemory = indexOf(a, b, c);
        List<RankedResult> memResults = search(inMemory, "serializewidget");

        LuceneArtifactSearch toSave = indexOf(a, b, c);
        toSave.save(tempDir);
        // Feature 351 (FR-025): pin `legacy` EXPLICITLY rather than inheriting the default. This
        // suite's invariant is "scores/rows do not drift", and a deliberate default flip to
        // identifier-aware would drift them for a reason that is not a regression. Inheriting the
        // default would turn that into a red build about the wrong thing; pinning keeps this
        // oracle measuring what it was written to measure.
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.configure(TokenizationFixtures.profileWith(TokenizationMode.LEGACY), d -> { });
        reloaded.load(tempDir);
        List<RankedResult> loadedResults = search(reloaded, "serializewidget");

        // Ranking (ids + ranks + scores) on the reloaded index equals the in-memory index.
        assertThat(loadedResults).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(memResults.stream().map(RankedResult::artifactId).toList());
        for (int i = 0; i < memResults.size(); i++) {
            assertThat(loadedResults.get(i).rank()).isEqualTo(memResults.get(i).rank());
            assertThat(loadedResults.get(i).score())
                    .isCloseTo(memResults.get(i).score(), within(1e-9));
        }
        // The codeRefs match still outranks the body match post-load (the weighted fields were re-derived).
        assertThat(byId(loadedResults, "doc.section:a_coderefs").rank())
                .isLessThan(byId(loadedResults, "doc.section:b_body").rank());
        // A SECOND codeRefs element ("parseconfig") is independently queryable post-load (proves the
        // newline-joined codeRefsText re-tokenized into separate terms on load).
        List<RankedResult> secondRef = search(reloaded, "parseconfig");
        assertThat(byId(secondRef, "doc.section:a_coderefs").matchPhase()).isEqualTo(MatchPhase.BM25);
        // The heading field is queryable post-load too.
        List<RankedResult> headingQuery = search(reloaded, "zzznoname gamma");
        assertThat(headingQuery).isNotEmpty();
    }

    // T022: overriding the heading weight to 1.0 (= body) collapses the heading advantage in the T011
    // heading-vs-body fixture; the default profile restores it.
    @Test
    void overridingHeadingWeightCollapsesTheHeadingAdvantage() {
        Artifact headingDoc = docSection("h_heading", "Gamma", "Reconciliation Strategy",
                "Top > Reconciliation Strategy", List.of(), "gamma section body prose");
        Artifact bodyDoc = docSection("h_body", "Delta", "Delta Heading", "Top > Delta",
                List.of(), "delta section discusses reconciliation reconciliation reconciliation in body");

        // Default weights: heading 3.0 — the heading match wins.
        LuceneArtifactSearch defaultSearch = indexOf(headingDoc, bodyDoc);
        List<RankedResult> defaultResults = search(defaultSearch, "zzznotaname reconciliation");
        assertThat(byId(defaultResults, "doc.section:h_heading").rank())
                .isLessThan(byId(defaultResults, "doc.section:h_body").rank());

        // Override heading weight to 1.0 (== body). The body row, which mentions the term THREE times,
        // now outranks the single-heading-occurrence row (the heading advantage is gone).
        LuceneArtifactSearch overriddenSearch = indexOf(headingDoc, bodyDoc);
        overriddenSearch.configure(profileWithHeadingWeight(1.0), d -> { });
        List<RankedResult> overridden = search(overriddenSearch, "zzznotaname reconciliation");
        assertThat(byId(overridden, "doc.section:h_body").rank())
                .as("with heading weight == body weight, the heading no longer wins")
                .isLessThan(byId(overridden, "doc.section:h_heading").rank());
    }

    // T023: empty heading/codeRefs → body-only score, no NaN/exception; single-token AND multi-token.
    @Test
    void emptyHeadingAndCodeRefsScoreExactlyTheBodyOnlyScore() {
        // Two sections with empty heading/codeRefs and the SAME body → identical body-only scores (tie
        // broken by id), no NaN, no exception. Single-token path.
        LuceneArtifactSearch search = indexOf(
                docSection("e1", "One", "", "", List.of(), "shared identical body token cadence here"),
                docSection("e2", "Two", "", "", List.of(), "shared identical body token cadence here"));

        List<RankedResult> single = search(search, "cadence");
        assertThat(single).hasSize(2);
        assertThat(single.get(0).score()).isCloseTo(single.get(1).score(), within(1e-9));
        assertThat(single).allSatisfy(r -> assertThat(r.score()).isBetween(0.0, 1.0));

        // Multi-token path: a 2-token query that falls through to BM25 (leading token in no name).
        List<RankedResult> multi = search(search, "zzznoname cadence");
        assertThat(multi).hasSize(2);
        assertThat(multi.get(0).score()).isCloseTo(multi.get(1).score(), within(1e-9));
        assertThat(multi).allSatisfy(r -> assertThat(r.matchPhase()).isEqualTo(MatchPhase.BM25));
    }

    private static ProjectProfile profileWithHeadingWeight(double weight) {
        // Carries the SAME `legacy` pin as Bm25fFixtures.indexOf. A reconfigure that omits the
        // tokenization key inherits the DEFAULT, so once the default became identifier-aware this
        // helper silently changed the index shape out from under a legacy-built index and the stamp
        // guard refused it. The suite's invariant is field-weight behaviour, not tokenization.
        Map<String, Object> pluginSettings = Map.of(
                "search", Map.of("fieldWeights", Map.of("heading", weight),
                        "tokenization", TokenizationMode.LEGACY.wireValue()));
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), null);
    }
}
