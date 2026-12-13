package io.effective.retrieval.cli;

import io.effective.retrieval.cli.commands.RecommendTestsCommand;
import io.effective.retrieval.core.runtime.recommendtests.CoverageGap;
import io.effective.retrieval.core.runtime.recommendtests.CoversEntry;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.core.runtime.recommendtests.Tier;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 152 T039 — the {@code recommend-tests} CLI renderer (text): tiers, run hints, gaps, caveat, errors. */
class RecommendTestsCommandTest {

    private final RecommendTestsCommand command = new RecommendTestsCommand();

    @Test
    void usageLineNamesTheCommandAndHonesty() {
        assertThat(RecommendTestsCommand.usageLine()).contains("recommend-tests")
                .contains("--no-extended").contains("NEVER that no test exists");
    }

    @Test
    void rendersTiersRunHintsGapsAndCaveat() {
        RecommendedTest test = new RecommendedTest("test.junit.method:org.x.T#t", "org.x.T", "t", "T#t",
                Tier.CALL_EVIDENCE, "INFERRED",
                List.of(new CoversEntry("java.method:org.x.Svc#m()", Tier.CALL_EVIDENCE)),
                "api/src/test/java/org/x/T.java", "api", "./mvnw -pl api test -Dtest=T#t", null);
        RecommendTestsResult result = new RecommendTestsResult(RecommendTestsResult.STATUS_OK, null,
                List.of("java.method:org.x.Svc#m()"), List.of(test), List.of(),
                List.of(CoverageGap.noTestLink("java.method:org.x.Bare#b()")),
                Map.of("call-evidence", 1), 1, Map.of(), false, 0, false, 0, null,
                RecommendTestsResult.CAVEAT, "gen-a", "gen-g");
        String out = command.render(result);
        assertThat(out).contains("directEvidenceTests (1)").contains("[call-evidence]")
                .contains("T#t").contains("(INFERRED)").contains("./mvnw -pl api test -Dtest=T#t")
                .contains("covers: java.method:org.x.Svc#m()@call-evidence")
                .contains("coverageGaps (1)").contains("[no-test-link]")
                .contains("caveat:");
    }

    @Test
    void rendersErrorStatusWithRecoveryHint() {
        RecommendTestsResult err = new RecommendTestsResult(RecommendTestsResult.STATUS_TOO_MANY_ARTIFACTS,
                RecommendTestsResult.TOO_MANY_ARTIFACTS_HINT, List.of(), List.of(), List.of(), List.of(),
                Map.of(), 0, Map.of(), false, 0, false, 0, null, null, null, null);
        assertThat(command.render(err)).contains("validation.too_many_artifacts").contains("50");
    }

    @Test
    void rendersExtendedTierAndTruncationLineAndNullCommand() {
        RecommendedTest ext = new RecommendedTest("test.junit.method:org.x.R#t", "org.x.R", "t", "R#t",
                Tier.IMPACT_RADIUS, "HEURISTIC",
                List.of(new CoversEntry("java.method:org.x.Svc#m()", Tier.IMPACT_RADIUS)),
                "no-src-dir/R.java", null, null, null); // null module ⇒ no command rendered.
        RecommendTestsResult result = new RecommendTestsResult(RecommendTestsResult.STATUS_OK, null,
                List.of("java.method:org.x.Svc#m()"), List.of(), List.of(ext), List.of(),
                Map.of("impact-radius", 1), 1, Map.of("impact-radius", 5), true, 5, true, 172, "after=x",
                RecommendTestsResult.CAVEAT, "g", "g");
        String out = command.render(result);
        assertThat(out).contains("extendedTests (1)").contains("[impact-radius]").contains("(HEURISTIC)")
                .doesNotContain("./mvnw"); // null module → no command.
        assertThat(out).contains("output-omitted=5").contains("radius-omitted=172").contains("after=x");
    }

    @Test
    void rendersNotIndexedStatus() {
        RecommendTestsResult err = new RecommendTestsResult(RecommendTestsResult.STATUS_NOT_INDEXED,
                RecommendTestsResult.NOT_INDEXED_HINT, List.of(), List.of(), List.of(), List.of(),
                Map.of(), 0, Map.of(), false, 0, false, 0, null, null, null, null);
        assertThat(command.render(err)).contains("recommend_tests.not_indexed").contains("index");
    }
    @Test
    void typedRefusalNamesKnownCountsAndNeverRendersSuccessfulEmptyTiers() {
        var delivery = new RecommendTestsResult.Delivery("envelope_too_large", 50, 0, 50, 7,
                Map.of("call-evidence", 30, "class-naming", 20), 49, 2, List.of("coverageGaps", "recallDiagnostics"));
        String out = command.render(refused(delivery));
        assertThat(out).contains("recommend_tests.delivery_refused", "envelope_too_large", "materialized=50", "returned=0",
                "byte-omitted=50", "cap-omitted=7", "radius-omitted=11", "call-evidence=30", "class-naming=20",
                "coverage gaps=49", "recall diagnostics=2", "Inspect smaller queries", "NEVER");
        assertThat(out).doesNotContain("directEvidenceTests (0)", "extendedTests (0)", "followup=");
    }

    @Test
    void unavailableRefusalKnowledgeIsPrintedAsUnknownInsteadOfZeroOrEmptyTiers() {
        var delivery = new RecommendTestsResult.Delivery("inconsistent_result", null, 0, null, null, Map.of(), null, null,
                List.of("materializedTests", "byteOmittedCount", "capOmittedCount", "knownCountsByTier", "coverageGapCount",
                        "recallDiagnosticCount", "radiusOmittedCount"));
        String out = command.render(refused(delivery));
        assertThat(out).contains("materialized=unknown", "returned=0", "byte-omitted=unknown", "cap-omitted=unknown",
                "radius-omitted=unknown", "known tiers=unknown", "coverage gaps=unknown", "recall diagnostics=unknown");
        assertThat(out).doesNotContain("known tiers={}", "materialized=0");
    }

    private static RecommendTestsResult refused(RecommendTestsResult.Delivery delivery) {
        return new RecommendTestsResult("recommend_tests.delivery_refused", "Inspect smaller queries", List.of(), List.of(),
                List.of(), List.of(), Map.of(), 0, Map.of(), false, 0, true, 11, null, RecommendTestsResult.CAVEAT,
                null, null, null, List.of(), delivery);
    }
}
