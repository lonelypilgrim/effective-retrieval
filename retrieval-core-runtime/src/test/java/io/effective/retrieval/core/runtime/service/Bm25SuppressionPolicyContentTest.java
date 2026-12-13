package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 144 (T010): the FR-011 identity-anchor refinement of {@link Bm25SuppressionPolicy}. A set
 * WITHOUT an EXACT/PROBE identity anchor is processed over its BM25 subset even when deterministic
 * {@link MatchPhase#CONTENT} rows are present — so adding CONTENT rows never strips the HEURISTIC cap
 * or suppression from the genuine BM25 rows. CONTENT rows themselves pass through untouched.
 *
 * <p>Feature 289 (FR-001/FR-004): an EXACT/PROBE-anchored set no longer leaves a co-existing BM25 row's
 * confidence untouched — the anchored-MIXED branch re-bands it to {@code HEURISTIC} (membership, order,
 * rank, and every non-BM25 row's confidence stay untouched; see
 * {@link #identityAnchorWithContentAndBm25DemotesOnlyTheBm25Confidence()}).
 */
class Bm25SuppressionPolicyContentTest {

    private final Bm25SuppressionPolicy policy = new Bm25SuppressionPolicy();

    private static RankedResult row(String id, String name, MatchPhase phase, Confidence confidence,
            String kind) {
        return new RankedResult(id, id, name, name, phase, 1, 1.0, List.of("contentToken"),
                "src/" + name, true, "explanation", confidence, List.of(), kind, null, null, null);
    }

    private static RankedResult content(String id, String name) {
        return row(id, name, MatchPhase.CONTENT, Confidence.EXACT, "liquibase.changeset");
    }

    private static RankedResult bm25(String id, String name, Confidence band, String kind) {
        return new RankedResult(id, id, name, name, MatchPhase.BM25, 1, 0.5, List.of("searchableText"),
                "src/" + name, true, "explanation", band, List.of(), kind, null, null, null);
    }

    @Test
    void contentRowAndBm25TailWithoutIdentityAnchorCapsBm25KeepsContentUntouched() {
        RankedResult c = content("liquibase.changeset:c1", "global_property");
        // A suppressible-kind BM25 row whose name token "savePatient" the query supports → kept, capped.
        RankedResult supported = bm25("java.method:com.acme.PatientServiceImpl#savePatient()",
                "savePatient", Confidence.EXACT, "java.method");
        // A suppressible-kind BM25 row with NO query-token support → dropped.
        RankedResult unsupported = bm25("java.method:com.acme.AccessGuard#authorizeUser()",
                "authorizeUser", Confidence.EXACT, "java.method");

        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(c, supported, unsupported), "savePatient", false);

        assertThat(result.suppressed()).isTrue();
        assertThat(result.droppedCount()).isEqualTo(1);
        assertThat(result.results()).extracting(RankedResult::artifactId)
                .containsExactly("liquibase.changeset:c1",
                        "java.method:com.acme.PatientServiceImpl#savePatient()");
        // CONTENT row untouched (band EXACT, rank 1); kept BM25 row capped HEURISTIC, rank 2 (contiguous).
        assertThat(result.results().get(0).matchPhase()).isEqualTo(MatchPhase.CONTENT);
        assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(result.results().get(0).rank()).isEqualTo(1);
        assertThat(result.results().get(1).matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(result.results().get(1).confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(result.results().get(1).rank()).isEqualTo(2);
    }

    @Test
    void contentOnlySetIsReturnedUntouchedNeverSuppressed() {
        RankedResult c1 = content("liquibase.changeset:c1", "global_property");
        RankedResult c2 = content("liquibase.changeset:c2", "concept_class");

        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(c1, c2), "global_property", false);

        assertThat(result.suppressed()).isFalse();
        assertThat(result.droppedCount()).isZero();
        assertThat(result.results()).extracting(RankedResult::confidence)
                .containsExactly(Confidence.EXACT, Confidence.EXACT);
    }

    @Test
    void identityAnchorWithContentAndBm25DemotesOnlyTheBm25Confidence() {
        RankedResult exact = new RankedResult("java.method:com.acme.Foo#bar()", "java.method:com.acme.Foo#bar()",
                "bar", "com.acme.Foo#bar()", MatchPhase.EXACT, 1, 1.0, List.of("id"), "src/Foo.java", true,
                "explanation", Confidence.EXACT, List.of(), "java.method", null, null, null);
        RankedResult c = content("liquibase.changeset:c1", "global_property");
        RankedResult bm25 = bm25("java.method:com.acme.Other#zzz()", "zzz", Confidence.EXACT, "java.method");

        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(exact, c, bm25), "nonexistentquery", false);

        // Feature 289 (FR-001/FR-004): membership/order/suppressed/droppedCount are untouched (nothing
        // dropped); only the BM25 row's reported confidence is honestly re-banded to HEURISTIC (it no
        // longer leaks the matched artifact's intrinsic EXACT band just because an identity anchor
        // confers set-wide trust on membership).
        assertThat(result.suppressed()).isFalse();
        assertThat(result.droppedCount()).isZero();
        assertThat(result.results()).extracting(RankedResult::artifactId)
                .containsExactly(exact.artifactId(), c.artifactId(), bm25.artifactId());
        assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(result.results().get(1).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(result.results().get(2).confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(result.results()).extracting(RankedResult::rank).containsExactly(1, 2, 3);
    }

    @Test
    void fuzzyOptInKeepsAllBm25CappedAndContentUntouched() {
        RankedResult c = content("liquibase.changeset:c1", "global_property");
        RankedResult unsupported = bm25("java.method:com.acme.AccessGuard#authorizeUser()",
                "authorizeUser", Confidence.EXACT, "java.method");

        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(c, unsupported), "NoSuchXyz", true);

        assertThat(result.suppressed()).isFalse();
        assertThat(result.droppedCount()).isZero();
        assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.EXACT);       // CONTENT untouched
        assertThat(result.results().get(1).confidence()).isEqualTo(Confidence.HEURISTIC);   // BM25 capped, kept
    }

    @Test
    void pre144AllBm25BehaviorIsByteIdentical() {
        // No CONTENT rows: a no-identity-anchor set is exactly all-BM25, so behavior matches feature 133.
        RankedResult supported = bm25("java.method:com.acme.PatientServiceImpl#savePatient()",
                "savePatient", Confidence.EXACT, "java.method");
        RankedResult unsupported = bm25("java.method:com.acme.AccessGuard#authorizeUser()",
                "authorizeUser", Confidence.EXACT, "java.method");

        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(supported, unsupported), "savePatient", false);

        assertThat(result.suppressed()).isTrue();
        assertThat(result.droppedCount()).isEqualTo(1);
        assertThat(result.results()).extracting(RankedResult::artifactId)
                .containsExactly("java.method:com.acme.PatientServiceImpl#savePatient()");
        assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.HEURISTIC);
    }
}
