package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 345 (T018a, FR-036) — the active extractor set for a generation is EXACTLY the plugin ids on
 * its persisted manifest, and never the reading process's live plugin set.
 *
 * <p>FR-036 is what FR-017's determinism buys, and it is load-bearing for the headline FR-015 case: a
 * plugin that was loaded but never ran (or whose source root did not resolve) still carries a
 * {@link PluginStatus} with {@code artifactCount == 0}, so it IS active and DOES satisfy FR-015's
 * second conjunct. An evaluator that filtered zero-artifact statuses out of the roster would pass
 * every other test in this feature while silently deleting the headline demotion.
 */
class CoverageActiveExtractorRosterTest {

    private static final String GENERATION = "gen-roster";

    private static PluginStatus status(String pluginId, PluginRunStatus runStatus, int artifactCount) {
        return new PluginStatus(pluginId, "1.0.0", runStatus, artifactCount, 0, List.of());
    }

    private static CoverageCensus.ExtractorRow matched(String pluginId, int matchedFileCount,
            int artifactCount, PluginRunStatus runStatus) {
        return new CoverageCensus.ExtractorRow(pluginId, matchedFileCount, artifactCount, runStatus,
                matchedFileCount > 0 ? CoverageCensus.DOMAIN_MATCHED_NONZERO
                        : CoverageCensus.DOMAIN_MATCHED_ZERO);
    }

    private static IndexingManifest persisted(List<PluginStatus> statuses,
            List<CoverageCensus.ExtractorRow> rows, int artifactCount, int numerator, int denominator) {
        CoverageCensus census =
                new CoverageCensus(GENERATION, rows, numerator, denominator, false, false, Map.of());
        return new IndexingManifest(GENERATION, artifactCount, Map.of(), statuses, List.of(), List.of(),
                "2026-08-16T00:00:00Z", Map.of(), Map.of(), 0, Map.of(),
                statuses.stream().map(PluginStatus::pluginId).toList(), 0L, null, Map.of(), null, null, null,
                CoverageCensus.CENSUS_SCHEMA_VERSION, census);
    }

    /** A live, loaded plugin — the thing FR-036 says the evaluator must NOT consult. */
    private static RetrievalPlugin live(String id) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of());
            }
        };
    }

    private static IndexingCoordinator processWith(RetrievalPlugin... plugins) {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(plugins));
    }

    @SuppressWarnings("unchecked")
    private static List<String> namedExtractors(CoverageVerdictEvaluator.Verdict verdict) {
        Diagnostic violation = verdict.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.COVERAGE_VIOLATION.equals(d.code()))
                .findFirst().orElseThrow();
        return ((List<Map<String, Object>>) violation.details()
                .get(IndexDiagnosticCodes.COVERAGE_DETAIL_EXTRACTORS)).stream()
                .map(row -> (String) row.get("pluginId")).toList();
    }

    private static String violationKind(CoverageVerdictEvaluator.Verdict verdict) {
        return (String) verdict.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.COVERAGE_VIOLATION.equals(d.code()))
                .findFirst().orElseThrow().details()
                .get(IndexDiagnosticCodes.COVERAGE_DETAIL_VIOLATION_KIND);
    }

    @Test
    void oneManifestReadUnderTwoDifferentLivePluginSetsYieldsOneVerdict() {
        // The manifest names alpha and ghost. Process A loads alpha only; process B loads a plugin the
        // manifest has never heard of and does NOT load ghost. Same persisted generation, same answer.
        IndexingManifest manifest = persisted(
                List.of(status("alpha", PluginRunStatus.COMPLETED, 0),
                        status("ghost", PluginRunStatus.COMPLETED, 0)),
                List.of(matched("alpha", 40, 0, PluginRunStatus.COMPLETED),
                        matched("ghost", 22, 0, PluginRunStatus.COMPLETED)),
                0, 0, 62);

        IndexingCoordinator processA = processWith(live("alpha"));
        IndexingCoordinator processB = processWith(live("newcomer"));
        assertThat(processA).isNotSameAs(processB);

        CoverageVerdictEvaluator.Verdict first = CoverageVerdictEvaluator.evaluate(manifest);
        CoverageVerdictEvaluator.Verdict second = CoverageVerdictEvaluator.evaluate(manifest);

        assertThat(second).isEqualTo(first);
        assertThat(violationKind(second)).isEqualTo(violationKind(first)).isEqualTo("whole_index_zero");
        assertThat(namedExtractors(second)).isEqualTo(namedExtractors(first));
    }

    @Test
    void theRosterIsTheManifestsAndOnlyTheManifests() {
        // The falsifier for an implementation that intersects with, or unions in, a live plugin set:
        //   - "ghost" exists in NO live registry anywhere in this JVM and must still be named;
        //   - "newcomer" is loaded live and named by no manifest row, and must NOT appear.
        IndexingManifest manifest = persisted(
                List.of(status("alpha", PluginRunStatus.COMPLETED, 0),
                        status("ghost", PluginRunStatus.COMPLETED, 0)),
                List.of(matched("alpha", 40, 0, PluginRunStatus.COMPLETED),
                        matched("ghost", 22, 0, PluginRunStatus.COMPLETED)),
                0, 0, 62);
        processWith(live("newcomer"), live("alpha"));

        List<String> named = namedExtractors(CoverageVerdictEvaluator.evaluate(manifest));

        assertThat(named).containsExactly("alpha", "ghost");
        assertThat(named).doesNotContain("newcomer");
    }

    @Test
    void aPluginThatWasLoadedButNeverRanIsStillActiveAndStillCountsTowardFr015() {
        // THE Liferay cell. Both plugins carry a PluginStatus with artifactCount == 0 — that is what
        // IndexingCoordinator.java:3099-3103 builds for a plugin whose source root did not resolve —
        // and beta's type domain matched 262 walked files. Filtering zero-artifact statuses out of the
        // roster would leave FR-015's second conjunct unsatisfiable on exactly the shape it was
        // written for, and this feature would ship demoting nothing.
        IndexingManifest manifest = persisted(
                List.of(status("alpha", PluginRunStatus.COMPLETED, 0),
                        status("beta", PluginRunStatus.COMPLETED, 0)),
                List.of(matched("alpha", 0, 0, PluginRunStatus.COMPLETED),
                        matched("beta", 262, 0, PluginRunStatus.COMPLETED)),
                0, 0, 262);

        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest);

        assertThat(verdict.demotesToInvalid()).isTrue();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("INVALID");
        assertThat(violationKind(verdict)).isEqualTo("whole_index_zero");
        // alpha matched ZERO files (FR-012), so it is active but not a violator.
        assertThat(namedExtractors(verdict)).containsExactly("beta");
    }

    @Test
    void aPluginAbsentFromTheManifestIsNotActiveForThatGeneration() {
        // The other direction of FR-036: the generation was produced without "beta", so no rule of this
        // feature may speak about beta for that generation even though beta is loaded now.
        IndexingManifest manifest = persisted(
                List.of(status("alpha", PluginRunStatus.COMPLETED, 0)),
                List.of(matched("alpha", 262, 0, PluginRunStatus.COMPLETED)),
                0, 0, 262);
        processWith(live("alpha"), live("beta"));

        assertThat(manifest.activePlugins()).containsExactly("alpha");
        assertThat(namedExtractors(CoverageVerdictEvaluator.evaluate(manifest))).containsExactly("alpha");
    }
}
