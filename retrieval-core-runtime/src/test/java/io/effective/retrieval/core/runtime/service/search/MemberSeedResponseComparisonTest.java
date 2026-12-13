package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 309 — the equivalence helper must strip the member-seed diagnostic and <b>nothing else</b>.
 *
 * <p>Without this test the helper is the weakest link in every FR-006 no-op assertion: a helper that
 * over-stripped would let a genuine behaviour change pass as "result-equivalent", which is precisely the
 * false-green TQ-008a exists to prevent one level up.
 */
class MemberSeedResponseComparisonTest {

    @Test
    void stripsBothMemberSeedCodesAndTheirHints() {
        AgentNavigationResponse<RankedResult> response = response(
                List.of(SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED,
                        SearchDiagnosticCodes.SUBJECT_SEED_APPLIED,
                        SearchDiagnosticCodes.MEMBER_SEED_APPLIED),
                List.of(hint(SearchDiagnosticCodes.MEMBER_SEED_APPLIED),
                        hint(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED),
                        hint(SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED)),
                List.of(row("java.class:A")));

        AgentNavigationResponse<RankedResult> stripped =
                MemberSeedResponseComparison.withoutMemberSeedDiagnostic(response);

        assertThat(stripped.diagnostics()).containsExactly(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED);
        assertThat(stripped.refinementHints()).extracting(RefinementHint::reason)
                .containsExactly(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED);
    }

    @Test
    void aResponseDifferingInAnyOtherFieldStillComparesAsDifferent() {
        AgentNavigationResponse<RankedResult> base = response(
                List.of(SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED), List.of(),
                List.of(row("java.class:A")));

        // Differs only in a RANKED ROW — the field the equivalence check exists to protect.
        AgentNavigationResponse<RankedResult> differentRows = response(
                List.of(SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED), List.of(),
                List.of(row("java.class:B")));
        // Differs only in a NON-member-seed diagnostic.
        AgentNavigationResponse<RankedResult> differentDiagnostic = response(
                List.of(SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED,
                        SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY),
                List.of(), List.of(row("java.class:A")));
        // Differs only in a NON-member-seed hint.
        AgentNavigationResponse<RankedResult> differentHint = response(
                List.of(SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED),
                List.of(hint(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED)), List.of(row("java.class:A")));

        assertThat(MemberSeedResponseComparison.withoutMemberSeedDiagnostic(differentRows))
                .isNotEqualTo(MemberSeedResponseComparison.withoutMemberSeedDiagnostic(base));
        assertThat(MemberSeedResponseComparison.withoutMemberSeedDiagnostic(differentDiagnostic))
                .isNotEqualTo(MemberSeedResponseComparison.withoutMemberSeedDiagnostic(base));
        assertThat(MemberSeedResponseComparison.withoutMemberSeedDiagnostic(differentHint))
                .isNotEqualTo(MemberSeedResponseComparison.withoutMemberSeedDiagnostic(base));
    }

    @Test
    void twoResponsesDifferingOnlyInTheMemberSeedDiagnosticCompareAsEqual() {
        AgentNavigationResponse<RankedResult> withCode = response(
                List.of(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED,
                        SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED),
                List.of(hint(SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED)), List.of(row("java.class:A")));
        AgentNavigationResponse<RankedResult> withoutCode = response(
                List.of(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED), List.of(), List.of(row("java.class:A")));

        assertThat(MemberSeedResponseComparison.withoutMemberSeedDiagnostic(withCode))
                .isEqualTo(MemberSeedResponseComparison.withoutMemberSeedDiagnostic(withoutCode));
    }

    @Test
    void nullIsToleratedRatherThanThrown() {
        assertThat(MemberSeedResponseComparison.<RankedResult>withoutMemberSeedDiagnostic(null)).isNull();
    }

    // ─────────────────────────────────────────── fixtures ──

    private static AgentNavigationResponse<RankedResult> response(List<String> diagnostics,
            List<RefinementHint> hints, List<RankedResult> rows) {
        return new AgentNavigationResponse<>("gen-309", rows, "summary", List.of(), false, 100, null,
                diagnostics, ResponseConfidence.neutral(), hints, new PageInfo(rows.size(), rows.size(),
                false, 0, null, 100, 25));
    }

    private static RefinementHint hint(String reason) {
        return new RefinementHint(reason, Map.of("k", "v"), reason + " message");
    }

    private static RankedResult row(String artifactId) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.BM25, 1, 0.5,
                List.of("text"), "", false, "bm25", Confidence.HEURISTIC, List.of(), "java.class",
                null, null, null, null, null);
    }
}
