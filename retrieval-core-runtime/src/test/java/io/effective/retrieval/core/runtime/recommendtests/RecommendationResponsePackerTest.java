package io.effective.retrieval.core.runtime.recommendtests;

import static io.effective.retrieval.core.runtime.recommendtests.RecommendationPackerFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.runtime.output.CompactJsonSizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RecommendationResponsePackerTest {
    @Test
    void completeFittingValueIsReturnedWithoutAnyDeliveryMetadataOrCopy() {
        var input = source(List.of(row("test:one", Tier.CALL_EVIDENCE, "Tests.java")));
        var actual = new RecommendationResponsePacker().pack(input);
        assertThat(actual).isSameAs(input);
        assertThat(actual.delivery()).isNull();
        assertThat(RecommendationPayload.toPayload(actual)).isEqualTo(RecommendationPayload.toPayload(input));
    }

    @ParameterizedTest
    @ValueSource(ints = {4096, 12000, 30000})
    void everyLargerCompletePrefixIsIndependentlyProvenTooLarge(int limit) throws Exception {
        List<RecommendedTest> rows = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            Tier tier = i < 15 ? Tier.CALL_EVIDENCE : i < 25 ? Tier.CLASS_NAMING : Tier.IMPACT_RADIUS;
            rows.add(row("test:%03d".formatted(i), tier, "path-" + i + "界".repeat(700)));
        }
        RecommendTestsResult input = source(rows);
        String before = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(RecommendationPayload.toPayload(input));
        assertThat(bytes(RecommendationPayload.toPayload(input))).isGreaterThan(limit);
        RecommendTestsResult actual = new RecommendationResponsePacker(limit, CompactJsonSizer::measure).pack(input);
        assertThat(actual.ok()).isTrue();
        int keep = actual.totalDistinct(); assertThat(keep).isBetween(1, 39);
        assertThat(all(actual)).containsExactlyElementsOf(rows.subList(0, keep));
        assertThat(json(RecommendationPayload.toPayload(actual))).isEqualTo(json(oraclePrefix(input, keep)));
        assertThat(bytes(RecommendationPayload.toPayload(actual))).isLessThanOrEqualTo(limit);
        for (int bigger = keep + 1; bigger <= rows.size(); bigger++)
            assertThat(bytes(oraclePrefix(input, bigger))).as("larger prefix %s", bigger).isGreaterThan(limit);
        assertThat(actual.coverageGaps()).isEqualTo(input.coverageGaps());
        assertThat(actual.changeSet()).isEqualTo(input.changeSet());
        assertThat(actual.caveat()).isEqualTo(input.caveat());
        assertThat(actual.truncated()).isTrue(); assertThat(actual.followupHandle()).isNull();
        assertThat(actual.omittedCount()).isEqualTo(rows.size() - keep);
        assertThat(actual.delivery().materializedTests()).isEqualTo(40);
        assertThat(actual.delivery().knownCountsByTier()).isEqualTo(Map.of("call-evidence", 15, "class-naming", 10, "impact-radius", 15));
        assertThat(io.effective.retrieval.core.runtime.output.ResponseJson.toJson(RecommendationPayload.toPayload(input))).isEqualTo(before);
        assertThat(new RecommendationResponsePacker(limit, CompactJsonSizer::measure).pack(input)).isEqualTo(actual);
    }

    @Test
    void eightRowHoistingWitnessFitsEvenThoughSevenRowsDoNot() throws Exception {
        List<RecommendedTest> rows = new ArrayList<>();
        List<CoversEntry> associations = List.of(new CoversEntry("java.method:" + "界".repeat(600), Tier.CALL_EVIDENCE));
        for (int i = 0; i < 9; i++) {
            var row = row("test:" + i, Tier.CALL_EVIDENCE, i == 8 ? "x".repeat(7000) : "Tests.java");
            rows.add(new RecommendedTest(row.testId(), row.testClass(), row.method(), row.selector(), row.tier(), row.confidence(),
                    associations, row.sourcePath(), row.module(), row.command(), row.itHint()));
        }
        var input = source(rows); int limit = 6000;
        assertThat(bytes(oraclePrefix(input, 9))).isGreaterThan(limit);
        assertThat(bytes(oraclePrefix(input, 7))).isGreaterThan(limit);
        assertThat(bytes(oraclePrefix(input, 8))).isLessThanOrEqualTo(limit);
        var result = new RecommendationResponsePacker(limit, CompactJsonSizer::measure).pack(input);
        assertThat(result.totalDistinct()).isEqualTo(8);
        assertThat(all(result)).containsExactlyElementsOf(rows.subList(0, 8));
        assertThat(json(RecommendationPayload.toPayload(result))).isEqualTo(json(oraclePrefix(input, 8)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"x", "界", "😀", "\"\\\n", "\uD800"})
    void actualUtf8ContentControlsTheBoundary(String unit) {
        var base = source(List.of(row("test:unicode", Tier.CALL_EVIDENCE, unit.repeat(1000))));
        int initial = bytes(RecommendationPayload.toPayload(base));
        String path = unit.repeat(1000) + "a".repeat(262144 - initial);
        var exact = source(List.of(row("test:unicode", Tier.CALL_EVIDENCE, path)));
        assertThat(bytes(RecommendationPayload.toPayload(exact))).isEqualTo(262144);
        assertThat(new RecommendationResponsePacker().pack(exact)).isSameAs(exact);
        var over = source(List.of(row("test:unicode", Tier.CALL_EVIDENCE, path + "a")));
        assertThat(bytes(RecommendationPayload.toPayload(over))).isEqualTo(262145);
        var refused = new RecommendationResponsePacker().pack(over);
        assertThat(refused.status()).isEqualTo("recommend_tests.delivery_refused");
        assertThat(refused.delivery().reason()).isEqualTo("first_test_too_large");
        assertThat(refused.delivery().materializedTests()).isEqualTo(1);
        assertThat(bytes(RecommendationPayload.toPayload(refused))).isLessThanOrEqualTo(4096);
    }

    @Test
    void bytePartialPreservesAllRecallDetailsAndNestedAssociations() {
        List<RecommendedTest> rows = new ArrayList<>();
        List<CoversEntry> covers = new ArrayList<>();
        for (int i = 0; i < 12; i++) covers.add(new CoversEntry("java.method:Target#" + i, i < 6 ? Tier.CALL_EVIDENCE : Tier.CLASS_NAMING));
        for (int i = 0; i < 12; i++) {
            var t = row("test:" + i, Tier.CALL_EVIDENCE, i + "界".repeat(900));
            rows.add(new RecommendedTest(t.testId(), t.testClass(), t.method(), t.selector(), t.tier(), t.confidence(),
                    covers, t.sourcePath(), t.module(), t.command(), "integration advisory"));
        }
        Diagnostic diagnostic = new Diagnostic("test_coverage.recall_lower_bound", DiagnosticSeverity.WARN,
                "Incomplete extracted links", List.of("java.method:Target#0"), "Source.java", List.of(), "Inspect index diagnostics",
                "artifact-gen", "fixture", Map.of("cause", "fixture.recall_incomplete"));
        var input = source(rows).withRecallDiagnostics(List.of(diagnostic));
        var result = new RecommendationResponsePacker(12000, CompactJsonSizer::measure).pack(input);
        assertThat(result.ok()).isTrue(); assertThat(result.totalDistinct()).isBetween(1, 11);
        assertThat(result.recallDiagnostics()).containsExactly(diagnostic);
        assertThat(result.coverageGaps()).isEqualTo(input.coverageGaps());
        assertThat(all(result)).allSatisfy(t -> {
            assertThat(t.coversArtifacts()).containsExactlyElementsOf(covers);
            assertThat(t.itHint()).isEqualTo("integration advisory");
            assertThat(t.confidence()).isEqualTo("INFERRED");
        });
        assertThat(result.delivery().recallDiagnosticCount()).isEqualTo(1);
        assertThat(result.delivery().coverageGapCount()).isEqualTo(1);
        assertThat(result.artifactGenerationId()).isEqualTo("artifact-gen");
        assertThat(result.graphGenerationId()).isEqualTo("graph-gen");
        assertThat(bytes(RecommendationPayload.toPayload(result))).isLessThanOrEqualTo(12000);
    }
}
