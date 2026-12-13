package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T046, **A7**, F3a / F3b / FR-037) — the fast no-op re-index republishes the PRIOR
 * generation, so it must republish the prior generation's evidence too.
 *
 * <p>{@code noOpManifest}'s prior branch does not return the prior record by reference: it rebuilds it
 * component by component. A component omitted from that rebuild is silently dropped, and the census
 * that existed one poll earlier vanishes with nothing saying so — the generation then reads
 * marker-absent, i.e. FR-021 legacy {@code UNKNOWN}, which is the answer reserved for generations
 * written before this feature existed.
 *
 * <p>The no-prior branch is the opposite failure. It synthesizes an empty manifest under a FRESH
 * generation id backed by nothing on disk. It must fail closed (FR-037: marker stamped, census absent,
 * {@code INVALID}) and must NOT be routed to FR-021, whose exemption is scoped to generations persisted
 * before this feature.
 */
class NoOpCensusCarryThroughTest {

    private static final String JAVA_PLUGIN = "cov-java";

    private static IndexingCoordinator coordinator() {
        return CoverageFixtures.coordinator(
                CoverageFixtures.perFileSafeReadingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java"));
    }

    private static void seedTree(Path root) {
        CoverageFixtures.writeJava(root, "src/main/java/Alpha.java");
        CoverageFixtures.writeJava(root, "src/main/java/Beta.java");
    }

    private static boolean isNoOp(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .anyMatch(d -> IndexDiagnosticCodes.INCREMENTAL_NOOP.equals(d.code()));
    }

    @Test
    void aNoOpReIndexKeepsThePriorCensusAndTheGenerationIdItDescribes(@TempDir Path root) {
        seedTree(root);
        IndexingManifest first = coordinator().index(root);

        IndexingManifest noop = coordinator().index(root);

        assertThat(isNoOp(noop)).as("second index of an unchanged tree must take the NOOP branch").isTrue();
        assertThat(noop.generationId()).isEqualTo(first.generationId());
        assertThat(noop.censusSchemaVersion()).isEqualTo(CoverageCensus.CENSUS_SCHEMA_VERSION);
        assertThat(noop.coverageCensus()).isNotNull();
        // Bound to the generation it describes — a census carried through under a NEW generation id
        // would be a census of a run that never happened.
        assertThat(noop.coverageCensus().generationId()).isEqualTo(first.generationId());
        assertThat(noop.coverageCensus().completenessDenominator())
                .isEqualTo(first.coverageCensus().completenessDenominator());
        assertThat(noop.coverageCensus().completenessNumerator())
                .isEqualTo(first.coverageCensus().completenessNumerator());
        assertThat(noop.coverageCensus().extensionCounts())
                .isEqualTo(first.coverageCensus().extensionCounts());
    }

    @Test
    void aNoOpReIndexIsNotDemotedAndReportsTheSameCompletenessAsTheGenerationItRepublishes(
            @TempDir Path root) {
        seedTree(root);
        IndexingManifest first = coordinator().index(root);

        CoverageVerdictEvaluator.Verdict noop = CoverageVerdictEvaluator.evaluate(coordinator().index(root));

        // The D3 hazard, stated as an equality: reindex and inspect must not disagree about one
        // generation. A dropped census here would publish UNKNOWN for the very generation the persisted
        // manifest reports with a real ratio.
        assertThat(noop.demotesToInvalid()).isFalse();
        assertThat(noop.completeness())
                .isEqualTo(CoverageVerdictEvaluator.evaluate(first).completeness());
    }

    @Test
    void missingManifestRequiresARebuildEvenWhenFactCacheSurvives(@TempDir Path root) throws IOException {
        seedTree(root);
        IndexingManifest first = coordinator().index(root);
        Files.delete(IndexingCoordinator.manifestPath(root));

        IndexingManifest recovered = coordinator().index(root);

        assertThat(isNoOp(recovered)).isFalse();
        assertThat(recovered.generationId()).isNotEqualTo(first.generationId());
        assertThat(recovered.coverageCensus()).usingRecursiveComparison().ignoringFields("generationId")
                .isEqualTo(first.coverageCensus());
        assertThat(new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root)))
                .contains(recovered);
        assertThat(isNoOp(coordinator().index(root))).isTrue();
    }

    private static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }
}
