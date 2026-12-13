package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 345 (diff-gate Important 2 + Optional 3) — the ONE bounded projection both operational
 * surfaces render: which verdicts it recognises, what it copies, and the stable human string.
 */
class CoverageViolationPayloadTest {

    private static Diagnostic violation() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID, "coverage-alpha");
        row.put(IndexDiagnosticCodes.COVERAGE_DETAIL_MATCHED_FILE_COUNT, 3);
        row.put(IndexDiagnosticCodes.COVERAGE_DETAIL_ARTIFACT_COUNT, 0);
        row.put(IndexDiagnosticCodes.COVERAGE_DETAIL_RUN_STATUS, "COMPLETED");
        row.put(IndexDiagnosticCodes.COVERAGE_DETAIL_SAMPLE_PATHS, List.of("src/A.java", "src/B.java"));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND,
                IndexDiagnosticCodes.COVERAGE_KIND_WHOLE_INDEX_ZERO);
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_GENERATION_ARTIFACT_COUNT, 0);
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_NUMERATOR, 0);
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_DENOMINATOR, 3);
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS, List.of(row));
        return diagnostic(IndexDiagnosticCodes.COVERAGE_VIOLATION, details);
    }

    private static Diagnostic censusMissing() {
        // As CoverageVerdictEvaluator builds it: an ERROR with NO details at all. There is nothing
        // measured to report — which is precisely why the code has to reach the wire on its own.
        return diagnostic(IndexDiagnosticCodes.CENSUS_MISSING, Map.of());
    }

    private static Diagnostic diagnostic(String code, Map<String, Object> details) {
        return new Diagnostic(code, DiagnosticSeverity.ERROR, "message", List.of(), null, List.of(),
                "action", "gen-1", "core-runtime", details);
    }

    @Test
    void theCensusMissingVerdictIsProjectedWithItsOwnCode() {
        Map<String, Object> payload = CoverageViolationPayload.of(List.of(censusMissing()));

        assertThat(payload).isNotNull();
        assertThat(payload.get("code")).isEqualTo(IndexDiagnosticCodes.CENSUS_MISSING);
        // Nothing invented: an FR-037 verdict carries no numerator, no denominator, no roster.
        assertThat(payload).containsOnlyKeys("code");
    }

    @Test
    void aMeasuredViolationStillWinsWhenBothVerdictsAreSomehowPresent() {
        // The evaluator emits exactly one of the two, but the projection must not become order-dependent
        // on a status assembled from more than one source: the measured verdict carries strictly more
        // information, so it is the one an operator should see.
        Map<String, Object> payload =
                CoverageViolationPayload.of(List.of(censusMissing(), violation()));

        assertThat(payload.get("code")).isEqualTo(IndexDiagnosticCodes.COVERAGE_VIOLATION);
        assertThat(payload.get(IndexDiagnosticCodes.COVERAGE_DETAIL_DENOMINATOR)).isEqualTo(3);
    }

    @Test
    void aWarningLevelObservationIsNotAVerdict() {
        // The control: index.coverage_empty_extractor is an OBSERVATION (FR-009), not a verdict, and a
        // healthy generation can carry several. Projecting one as `coverageViolation` would tell every
        // such project it had failed.
        Diagnostic observation = new Diagnostic(IndexDiagnosticCodes.COVERAGE_EMPTY_EXTRACTOR,
                DiagnosticSeverity.WARN, "message", List.of(), null, List.of(), "action", "gen-1",
                "core-runtime", Map.of(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID, "coverage-alpha"));

        assertThat(CoverageViolationPayload.of(List.of(observation))).isNull();
        assertThat(CoverageViolationPayload.of(List.of())).isNull();
        assertThat(CoverageViolationPayload.of(null)).isNull();
    }

    @Test
    void theExtractorRowsCarryTheirSamplePathsOntoTheWire() {
        // FR-010's path sample is what turns "this plugin produced nothing" into something an operator
        // can check. It exists on the in-memory Diagnostic; this pins that it survives the projection.
        Map<String, Object> payload = CoverageViolationPayload.of(List.of(violation()));

        Object rows = payload.get(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS);
        assertThat(rows).isInstanceOf(List.class);
        Map<?, ?> row = (Map<?, ?>) ((List<?>) rows).get(0);
        assertThat(row.get(IndexDiagnosticCodes.COVERAGE_DETAIL_SAMPLE_PATHS))
                .isEqualTo(List.of("src/A.java", "src/B.java"));
    }

    @Test
    void thePathSampleIsBoundedAtTheCensusOwnLimit() {
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < CoverageViolationPayload.MAX_SAMPLE_PATHS + 10; i++) {
            tooMany.add("src/File" + i + ".java");
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID, "coverage-alpha");
        row.put(IndexDiagnosticCodes.COVERAGE_DETAIL_SAMPLE_PATHS, tooMany);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS, List.of(row));

        Map<String, Object> payload =
                CoverageViolationPayload.of(List.of(diagnostic(IndexDiagnosticCodes.COVERAGE_VIOLATION, details)));

        Object rows = payload.get(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS);
        Map<?, ?> projected = (Map<?, ?>) ((List<?>) rows).get(0);
        assertThat((List<?>) projected.get(IndexDiagnosticCodes.COVERAGE_DETAIL_SAMPLE_PATHS))
                .hasSize(CoverageViolationPayload.MAX_SAMPLE_PATHS);
    }

    @Test
    void theHumanRenderingIsPinnedRatherThanInheritedFromMapToString() {
        // Before this, the CLI's human line was `Map.toString()` — deterministic by accident (a
        // LinkedHashMap iterates in insertion order) and pinned by nothing, so any future switch of the
        // payload's map type would silently reshape an operator-facing line. This is the contract.
        assertThat(CoverageViolationPayload.render(CoverageViolationPayload.of(List.of(violation()))))
                .isEqualTo("code=index.coverage_violation; violationKind=whole_index_zero; "
                        + "generationArtifactCount=0; completenessNumerator=0; completenessDenominator=3; "
                        + "extractors=[pluginId=coverage-alpha, matchedFileCount=3, artifactCount=0, "
                        + "runStatus=COMPLETED, samplePaths=[src/A.java, src/B.java]]");
    }

    @Test
    void theHumanRenderingOfTheCensusMissingVerdictIsJustItsCode() {
        assertThat(CoverageViolationPayload.render(CoverageViolationPayload.of(List.of(censusMissing()))))
                .isEqualTo("code=index.census_missing");
        assertThat(CoverageViolationPayload.render(null)).isNull();
    }

    @Test
    void aNullRowValueRendersAsNullRatherThanDisappearing() {
        // FR-013: matchedFileCount is deliberately null for an undeterminable domain. A renderer that
        // dropped null-valued keys would turn "we could not determine this" into "we did not look".
        Map<String, Object> row = new LinkedHashMap<>();
        row.put(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID, "coverage-alpha");
        row.put(IndexDiagnosticCodes.COVERAGE_DETAIL_MATCHED_FILE_COUNT, null);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS, List.of(row));

        String rendered = CoverageViolationPayload.render(CoverageViolationPayload
                .of(List.of(diagnostic(IndexDiagnosticCodes.COVERAGE_VIOLATION, details))));

        assertThat(rendered).isEqualTo("code=index.coverage_violation; "
                + "extractors=[pluginId=coverage-alpha, matchedFileCount=null]");
    }
}
