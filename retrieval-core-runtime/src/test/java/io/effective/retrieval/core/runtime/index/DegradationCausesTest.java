package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DegradationCausesTest {

    private static final List<String> SIX = List.of(
            "index.artifact_extraction_incomplete", "index.implausible_histogram", "chain.generation_drift",
            "index.partial_index", "index.coverage_violation", "index.census_missing");

    private static Diagnostic diagnostic(String code, DiagnosticSeverity severity) {
        return new Diagnostic(code, severity, "m", List.of(), null, List.of(), null, "g1", "test");
    }

    private static RetrievalStatus status(String freshness, String... codes) {
        List<Diagnostic> diagnostics = Arrays.stream(codes).map(c -> diagnostic(c, DiagnosticSeverity.WARN)).toList();
        return new RetrievalStatus("g1", "g1", freshness, diagnostics, null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"FRESH", "CURRENT", "STALE", "FAILED", "INCOMPATIBLE", "NOT_INDEXED"})
    void aStateThatIsNotDegradedHasNoCausesEvenWithLeftoverCauseCodes(String freshness) {
        assertThat(DegradationCauses.of(status(freshness, SIX.toArray(String[]::new)))).isEmpty();
        assertThat(DegradationCauses.of(status(freshness))).isEmpty();
        assertThat(DegradationCauses.isDegraded(freshness)).isFalse();
    }

    @Test
    void aNullStatusHasNoCauses() {
        assertThat(DegradationCauses.of(null)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"index.artifact_extraction_incomplete", "index.implausible_histogram",
            "chain.generation_drift", "index.partial_index", "index.coverage_violation", "index.census_missing"})
    void eachCauseCodeAloneIsTheWholeList(String code) {
        assertThat(DegradationCauses.of(status("PARTIAL", code))).containsExactly(code);
        assertThat(DegradationCauses.of(status("INVALID", code))).containsExactly(code);
    }

    @Test
    void causesKeepTheOrderOfFirstAppearanceAndDropDuplicates() {
        RetrievalStatus s = status("PARTIAL", "index.partial_index", "index.unrelated_warning",
                "index.artifact_extraction_incomplete", "index.partial_index", "chain.generation_drift",
                "index.artifact_extraction_incomplete");
        assertThat(DegradationCauses.of(s)).containsExactly(
                "index.partial_index", "index.artifact_extraction_incomplete", "chain.generation_drift");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PARTIAL", "INVALID"})
    void aDegradedStatusWithNoCauseCodeNamesTheGap(String freshness) {
        assertThat(DegradationCauses.of(status(freshness))).containsExactly("index.degraded_cause_unrecorded");
        assertThat(DegradationCauses.of(status(freshness, "index.unrelated_warning", "java.parse_failure")))
                .containsExactly("index.degraded_cause_unrecorded");
        assertThat(DegradationCauses.isDegraded(freshness)).isTrue();
    }

    @Test
    void aNullDiagnosticListOnADegradedStatusNamesTheGap() {
        assertThat(DegradationCauses.of(new RetrievalStatus("g1", "g1", "INVALID", null, null)))
                .containsExactly("index.degraded_cause_unrecorded");
    }

    @Test
    void theCauseSetIsExactlyTheSixCodes() {
        assertThat(DegradationCauses.CAUSE_CODES).containsExactlyInAnyOrderElementsOf(SIX);
    }
}
