package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.Bm25fFixtures.byId;
import static io.effective.retrieval.index.lucene.Bm25fFixtures.docSection;
import static io.effective.retrieval.index.lucene.Bm25fFixtures.indexOf;
import static io.effective.retrieval.index.lucene.Bm25fFixtures.search;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;
import org.junit.jupiter.api.Test;

/**
 * Feature 092 — User Story 2 (FR-002/FR-005/FR-006/FR-007/FR-014): no ranking drift on typed-symbol /
 * code queries. For a candidate set with NO heading/codeRefs-bearing doc rows, BM25F degenerates to the
 * single body field (= searchableText) at weight 1.0, so the normalized score / rank / tier are exactly
 * the pre-feature single-field behavior. Mixed code+doc set behavior (set-relative renormalization) is
 * pinned by T-G.
 */
class Bm25fNoDriftTest {

    // T-B (FR-014 WHITEBOX GUARD — the real double-count guard): walk the actual per-token BM25 query and
    // assert its Term field set is EXACTLY {headingText, bodyText, codeRefsText} with NO searchableText
    // clause. A behavioral double-count oracle is IMPOSSIBLE here: bodyText content is byte-identical to
    // searchableText for every artifact, so additionally querying searchableText would scale every doc's
    // body contribution by a normalization-INVARIANT uniform factor — no observable ranking/score change
    // could ever detect the regression. This structural guard FAILS the instant anyone re-adds a
    // searchableText SHOULD clause to the weighted query.
    @Test
    void bm25FieldQueryTargetsOnlyTheWeightedFieldsAndNeverSearchableText() {
        BooleanQuery query = LuceneArtifactSearch.buildBm25FieldQuery(
                List.of("service", "handler"), SearchSettings.FieldWeights.DEFAULT);

        Set<String> fields = new LinkedHashSet<>();
        for (BooleanClause clause : query.clauses()) {
            assertThat(clause.occur()).isEqualTo(BooleanClause.Occur.SHOULD);
            Query inner = clause.query();
            assertThat(inner).isInstanceOf(BoostQuery.class);
            Query boosted = ((BoostQuery) inner).getQuery();
            assertThat(boosted).isInstanceOf(TermQuery.class);
            Term term = ((TermQuery) boosted).getTerm();
            fields.add(term.field());
        }
        assertThat(fields).containsExactlyInAnyOrder(
                LuceneIndexSchema.HEADING_TEXT, LuceneIndexSchema.BODY_TEXT, LuceneIndexSchema.CODE_REFS_TEXT);
        assertThat(fields).doesNotContain(LuceneIndexSchema.SEARCHABLE_TEXT);
        // Two tokens × three weighted fields = six SHOULD clauses; no extra (e.g. searchableText) clause.
        assertThat(query.clauses()).hasSize(6);
    }

    // T-B: a single code artifact (no doc in the set) — only bodyText is populated (heading/codeRefs
    // empty), so its single weight-1.0 SHOULD clause reproduces the old single-field score. Min-max
    // normalization makes the sole match exactly 1.0 and rank 1. Retained as a sanity check; the REAL
    // FR-014 double-count guard is the whitebox query-field test above (a behavioral oracle is impossible
    // because bodyText ≡ searchableText, making any double-count a normalization-invariant uniform scale).
    @Test
    void singleCodeArtifactScoresNormalizedOneAtRankOneBm25() {
        LuceneArtifactSearch search = indexOf(
                docSectionCodeOnly());
        List<RankedResult> results = search(search, "throttle");
        // Only the code artifact matches.
        RankedResult row = byId(results, "java.method:com.example.Svc#rateController");
        assertThat(row.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(row.rank()).isEqualTo(1);
        assertThat(row.score()).isCloseTo(1.0, within(1e-9));
    }

    // T-B (multi-doc code set): a pure-code corpus ranks identically to the documented single-field
    // baseline — the heaviest mention is the rank-1 hit at 1.0, descending order, all in [0,1].
    @Test
    void pureCodeCorpusBm25RankingMatchesSingleFieldBaseline() {
        // Bodies of EQUAL length (5 tokens each) so the ranking is driven purely by term frequency —
        // identical to the pre-092 single-field path, with no field-length-norm confound.
        // Feature 351 (FR-025): pin `legacy` EXPLICITLY rather than inheriting the default. This
        // suite's invariant is "scores/rows do not drift", and a deliberate default flip to
        // identifier-aware would drift them for a reason that is not a regression. Inheriting the
        // default would turn that into a red build about the wrong thing; pinning keeps this
        // oracle measuring what it was written to measure.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(TokenizationFixtures.profileWith(TokenizationMode.LEGACY), d -> { });
        search.index(List.of(
                artifact("java.class:com.example.Heavy", "java.class", "m", "AlphaService",
                        "com.example.AlphaService", "coverage coverage coverage marker report", "src/main/A.java"),
                artifact("java.class:com.example.Mid", "java.class", "m", "BetaService",
                        "com.example.BetaService", "coverage coverage report detail here", "src/main/B.java"),
                artifact("java.class:com.example.Low", "java.class", "m", "GammaService",
                        "com.example.GammaService", "coverage report detail summary here", "src/main/C.java")));

        List<RankedResult> results = search.searchCandidates("coverage", null, null, DEFAULT_CONTROLS);

        assertThat(results).allSatisfy(r -> assertThat(r.matchPhase()).isEqualTo(MatchPhase.BM25));
        // Identical baseline as the pre-092 single-field path: most term occurrences ⇒ rank 1 at 1.0.
        assertThat(results.get(0).artifactId()).isEqualTo("java.class:com.example.Heavy");
        assertThat(results.get(0).score()).isCloseTo(1.0, within(1e-9));
        // Strictly descending normalized scores; all in [0,1].
        for (int i = 0; i < results.size(); i++) {
            assertThat(results.get(i).score()).isBetween(0.0, 1.0);
            if (i > 0) {
                assertThat(results.get(i).score()).isLessThanOrEqualTo(results.get(i - 1).score());
            }
        }
        // tf ordering: Heavy(3) > Mid(2) > Low(1).
        assertThat(results).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.Heavy", "java.class:com.example.Mid", "java.class:com.example.Low");
    }

    // T-B determinism: identical inputs → identical output across repeated runs (no double-count
    // nondeterminism introduced).
    @Test
    void pureCodeRankingIsStableAcrossRepeatedQueries() {
        // Feature 351 (FR-025): pin `legacy` EXPLICITLY rather than inheriting the default. This
        // suite's invariant is "scores/rows do not drift", and a deliberate default flip to
        // identifier-aware would drift them for a reason that is not a regression. Inheriting the
        // default would turn that into a red build about the wrong thing; pinning keeps this
        // oracle measuring what it was written to measure.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(TokenizationFixtures.profileWith(TokenizationMode.LEGACY), d -> { });
        search.index(List.of(
                artifact("java.class:com.example.Heavy", "java.class", "m", "AlphaService",
                        "com.example.AlphaService", "coverage coverage marker", "src/main/A.java"),
                artifact("java.class:com.example.Low", "java.class", "m", "BetaService",
                        "com.example.BetaService", "coverage", "src/main/B.java")));

        List<RankedResult> first = search.searchCandidates("coverage", null, null, DEFAULT_CONTROLS);
        List<RankedResult> second = search.searchCandidates("coverage", null, null, DEFAULT_CONTROLS);

        assertThat(first).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(second.stream().map(RankedResult::artifactId).toList());
        for (int i = 0; i < first.size(); i++) {
            assertThat(first.get(i).score()).isCloseTo(second.get(i).score(), within(1e-12));
        }
    }

    // The weak code row's renormalized score against this fixture is deterministically ~0.49 (the
    // heading-weighted doc is the 1.0 max); a 0.5 floor therefore drops it while keeping the doc.
    private static final io.effective.retrieval.core.api.model.RetrievalControls FLOOR_CONTROLS =
            new io.effective.retrieval.core.api.model.RetrievalControls(
                    0.5, 20, 32768, 8, 8, 200, true, java.util.Set.of(), java.util.Set.of());

    // T-G: a shared token matches one code artifact's body AND one doc's heading. Assert (a) both surviving
    // rows at BM25, (b) the doc outranks the code row, (c) the documented minScore-floor outcome PINNED
    // deterministically: with an explicit 0.5 minScore the heading-weighted doc (the 1.0 max) renormalizes
    // the single weak code body match (~0.49) BELOW the floor, so the weak code row is DROPPED (intended
    // set-relative behavior, not a regression). The fixture is engineered so the doc heading match
    // dominates and the single code row's normalized score is deterministically under 0.5.
    @Test
    void mixedCodeAndDocSetDocOutranksCodeAndWeakCodeRowDropsBelowFloor() {
        LuceneArtifactSearch search = indexOf(
                // A doc whose HEADING carries the shared token "service" (name differs → BM25 tier). The
                // ×3.0 heading boost makes this the dominant match, renormalizing the lone code body match.
                docSection("doc_heading", "Architecture Notes", "Service Layer", "Top > Service Layer",
                        List.of(), "architecture body prose unrelated"),
                // A code artifact whose BODY carries "service" once amid long unrelated prose (a weak match).
                artifact("java.class:com.example.Weak", "java.class", "m", "BetaImpl",
                        "com.example.BetaImpl", "service in a long body with much other unrelated prose here",
                        "src/main/B.java"));

        List<RankedResult> results = search.search("service", null, null, FLOOR_CONTROLS);

        // (a) every SURVIVING row is at BM25; (b) the heading-weighted doc is the top hit at 1.0.
        assertThat(results).allSatisfy(r -> assertThat(r.matchPhase()).isEqualTo(MatchPhase.BM25));
        RankedResult doc = byId(results, "doc.section:doc_heading");
        assertThat(doc.rank()).isEqualTo(1);
        assertThat(doc.score()).isCloseTo(1.0, within(1e-9));
        // (c) the weak code row's renormalized score is below the 0.25 floor → DROPPED (deterministic).
        assertThat(results).extracting(RankedResult::artifactId)
                .containsExactly("doc.section:doc_heading");
        assertThat(results).allSatisfy(r -> assertThat(r.score()).isBetween(0.0, 1.0));
    }

    // T-G companion: with the floor at 0.0 the SAME mixed set keeps BOTH the doc and the code row, the doc
    // still outranks the code row, and code rows keep their relative order — the no-drop branch, pinned.
    @Test
    void mixedCodeAndDocSetKeepsBothWhenFloorIsZeroAndDocOutranksCode() {
        LuceneArtifactSearch search = indexOf(
                docSection("doc_heading", "Architecture Notes", "Service Layer", "Top > Service Layer",
                        List.of(), "architecture body prose unrelated"),
                artifact("java.class:com.example.Strong", "java.class", "m", "AlphaImpl",
                        "com.example.AlphaImpl", "service service service handler", "src/main/A.java"),
                artifact("java.class:com.example.Weak", "java.class", "m", "BetaImpl",
                        "com.example.BetaImpl", "service in a long body with much other unrelated prose here",
                        "src/main/B.java"));

        List<RankedResult> results = search(search, "service");

        RankedResult doc = byId(results, "doc.section:doc_heading");
        RankedResult strong = byId(results, "java.class:com.example.Strong");
        RankedResult weak = byId(results, "java.class:com.example.Weak");
        assertThat(doc.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(strong.matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(weak.matchPhase()).isEqualTo(MatchPhase.BM25);
        // The heading-weighted doc (×3.0) outranks both code body matches.
        assertThat(doc.rank()).isLessThan(strong.rank());
        assertThat(doc.rank()).isLessThan(weak.rank());
        // Code rows keep their relative order (Strong's 3 occurrences before Weak's 1).
        assertThat(strong.rank()).isLessThan(weak.rank());
        assertThat(doc.score()).isCloseTo(1.0, within(1e-9));
        assertThat(results).allSatisfy(r -> assertThat(r.score()).isBetween(0.0, 1.0));
    }

    // T-F (suppression non-regression, index-layer half): the 133 negative-control token matches nothing
    // even with a BM25 doc in the corpus → empty result (no spurious BM25 doc row), so the downstream
    // suppression/advisory sees the same tier/kind/name composition it did pre-092. (The
    // RetrievalService-level suppression/advisory tests in retrieval-core-runtime key on tier/kind/name,
    // not score, and run unchanged in the full verify.)
    @Test
    void negativeControlTokenMatchesNothingEvenWithDocRowsInCorpus() {
        LuceneArtifactSearch search = indexOf(
                docSection("d1", "Guide One", "Caching Strategy", "Top > Caching Strategy",
                        List.of("evictAll"), "guide one body about caching"),
                docSection("d2", "Guide Two", "Retry Strategy", "Top > Retry Strategy",
                        List.of(), "guide two body about retries"));

        List<RankedResult> results = search(search, "NoSuchOpenmrsMethodXYZ");

        assertThat(results).isEmpty();
    }

    // T-F (the other half): a doc that DOES match a BM25 token surfaces at MatchPhase.BM25 (never a
    // higher tier through the weighted fields), so the downstream policy still treats it as a BM25-only
    // row eligible for suppression/advisory.
    @Test
    void matchingDocRowSurfacesAtBm25TierForDownstreamSuppression() {
        LuceneArtifactSearch search = indexOf(
                docSection("d1", "Guide One", "Caching Strategy", "Top > Caching Strategy",
                        List.of(), "guide one body discussing eviction policy"));

        List<RankedResult> results = search(search, "eviction");

        assertThat(byId(results, "doc.section:d1").matchPhase()).isEqualTo(MatchPhase.BM25);
    }

    // FR-014 edge: an empty or blank query against a populated (now multi-field) BM25 corpus returns empty
    // with no error — the weighted-field fan-out never sees a token, so no empty-Term/NaN path is hit.
    @Test
    void emptyAndBlankQueriesReturnEmptyWithNoErrorAgainstMultiFieldCorpus() {
        LuceneArtifactSearch search = indexOf(
                docSection("d1", "Guide One", "Caching Strategy", "Top > Caching Strategy",
                        List.of("evictAll"), "guide one body about caching"),
                artifact("java.class:com.example.Svc", "java.class", "m", "CacheService",
                        "com.example.CacheService", "service body about caching", "src/main/Svc.java"));

        assertThat(search(search, "")).isEmpty();
        assertThat(search(search, "   ")).isEmpty();
    }

    private static io.effective.retrieval.core.api.model.Artifact docSectionCodeOnly() {
        // The query token "throttle" is in the BODY only (NOT the name, which is "RateController"), so it
        // resolves at BM25, not PROBE.
        return artifact("java.method:com.example.Svc#rateController", "java.method", "core",
                "RateController", "com.example.Svc#rateController", "throttle rate limiter logic",
                "module/src/main/java/com/example/Svc.java");
    }
}
