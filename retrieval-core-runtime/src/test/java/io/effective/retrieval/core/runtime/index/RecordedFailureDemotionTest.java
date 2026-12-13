package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T023, spec US1 AS5 / FR-014) — a RECORDED extractor failure demotes the whole generation
 * even when other extractors produced artifacts.
 *
 * <p>The throw has to be taken at ARTIFACT extraction. {@code PluginRunStatus.FAILED} is only reachable
 * when {@code failures != 0 && artifactCount == 0 && linkCount == 0}, and the link-extraction catch
 * reinstates the plugin's cached links before recording the failure — so a link-extractor throw
 * normally yields {@code PARTIAL} and this test would be asserting against a status the predicate never
 * sees.
 */
class RecordedFailureDemotionTest {

    private static final String HEALTHY = "coverage-healthy";
    private static final String THROWING = "coverage-throwing";

    private static IndexingManifest indexTreeWithOneThrowingExtractor(Path root) {
        CoverageFixtures.writeJava(root, "src/app/Alpha.java");
        CoverageFixtures.writeJava(root, "src/app/Beta.java");
        return CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(HEALTHY, List.of("*.java"), "src"),
                        CoverageFixtures.throwing(THROWING, List.of("*.java")))
                .index(root);
    }

    @Test
    void theThrowingExtractorIsRecordedFailedWithZeroArtifactsAndZeroLinks(@TempDir Path root) {
        IndexingManifest manifest = indexTreeWithOneThrowingExtractor(root);

        PluginStatus failed = manifest.pluginStatuses().stream()
                .filter(status -> THROWING.equals(status.pluginId()))
                .findFirst().orElseThrow();

        // The precondition the whole cell rests on. Asserted rather than assumed: if the coordinator
        // ever recorded this as PARTIAL the demotion below would be testing a different rule.
        assertThat(failed.runStatus()).isEqualTo(PluginRunStatus.FAILED);
        assertThat(failed.artifactCount()).isZero();
        assertThat(failed.linkCount()).isZero();
    }

    @Test
    void aRecordedFailureDemotesEvenThoughAnotherExtractorProducedArtifacts(@TempDir Path root) {
        IndexingManifest manifest = indexTreeWithOneThrowingExtractor(root);

        // AS5's precondition: this is NOT a zero-artifact generation. Without this the cell would be
        // indistinguishable from FR-015 and would pass on a build that implemented only whole-index-zero.
        assertThat(manifest.artifactCount()).isPositive();

        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest);

        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("INVALID");

        Diagnostic diagnostic = verdict.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.COVERAGE_VIOLATION.equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(diagnostic.details())
                .containsEntry(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND,
                        IndexDiagnosticCodes.COVERAGE_KIND_RECORDED_FAILURE);
        // Only the extractor that failed is named. Naming every matcher here would turn a report about
        // one throwing extractor into an accusation against the healthy one.
        assertThat(namedExtractors(diagnostic)).containsExactly(THROWING);
    }

    @SuppressWarnings("unchecked")
    private static List<String> namedExtractors(Diagnostic diagnostic) {
        return ((List<Map<String, Object>>)
                diagnostic.details().get(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS)).stream()
                .map(row -> String.valueOf(row.get(IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID)))
                .sorted()
                .toList();
    }
}
