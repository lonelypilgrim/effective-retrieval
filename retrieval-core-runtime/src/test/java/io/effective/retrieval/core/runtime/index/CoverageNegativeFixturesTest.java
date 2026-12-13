package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T025, TQ-007) — the three shapes that look like a coverage failure and are not.
 *
 * <p>Each cell asserts the aggregate is UNCHANGED, not merely that some error is absent: a feature that
 * demoted here would make the index-state surface useless on healthy corpora, and "no ERROR was
 * emitted" is satisfied by an implementation that emits nothing at all.
 */
class CoverageNegativeFixturesTest {

    private static final String PRODUCING = "coverage-producing";

    /** FR-012 — an extractor whose declared domain matched ZERO walked files. */
    @Test
    void matchedZeroIsNotAViolation(@TempDir Path root) {
        CoverageFixtures.writeJava(root, "src/app/Alpha.java");
        IndexingManifest manifest = CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(PRODUCING, List.of("*.java"), "src"),
                        // *.kt matches nothing in this tree.
                        CoverageFixtures.readingFrom("coverage-kotlin", List.of("*.kt"), "src"))
                .index(root);

        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest);

        assertThat(row(manifest, "coverage-kotlin").domainState())
                .isEqualTo(CoverageCensus.DOMAIN_MATCHED_ZERO);
        assertThat(row(manifest, "coverage-kotlin").matchedFileCount()).isZero();
        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
        assertThat(codes(verdict)).doesNotContain(IndexDiagnosticCodes.COVERAGE_VIOLATION,
                IndexDiagnosticCodes.COVERAGE_EMPTY_EXTRACTOR);
    }

    /** FR-013 — an UNDETERMINABLE domain: matchedFileCount is ABSENT, never {@code 0}. */
    @Test
    void anUndeterminableDomainPublishesNoMatchCountAndDoesNotDemote(@TempDir Path root) {
        CoverageFixtures.writeJava(root, "src/app/Alpha.java");
        IndexingManifest manifest = CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(PRODUCING, List.of("*.java"), "src"),
                        // Declares no filePatterns at all — the shape java-source and properties are
                        // actually in, because they declare theirs as a bare String rather than a List.
                        CoverageFixtures.withoutDeclaredDomain("coverage-domainless", "generated"))
                .index(root);

        CoverageCensus.ExtractorRow undeterminable = row(manifest, "coverage-domainless");

        // A `0` here would collapse FR-013 into FR-012: an undeterminable domain did not match zero
        // files, it cannot be asked.
        assertThat(undeterminable.domainState()).isEqualTo(CoverageCensus.DOMAIN_UNKNOWN);
        assertThat(undeterminable.matchedFileCount()).isNull();
        assertThat(manifest.coverageCensus().domainUnknownExtractors()).contains("coverage-domainless");

        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest);
        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
    }

    /** FR-016 — the honest zero: nothing produced, and nothing any active domain claimed. */
    @Test
    void theHonestZeroFixtureIsInfoNotAViolation(@TempDir Path root) {
        CoverageFixtures.copyFixture("honest-zero", root);
        IndexingManifest manifest = CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(PRODUCING, List.of("*.java"), "src"))
                .index(root);

        assertThat(manifest.artifactCount()).isZero();
        assertThat(manifest.coverageCensus().completenessDenominator()).isZero();

        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest);

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
        // "No ERROR" alone is vacuous — an implementation that produced no diagnostics at all would
        // satisfy it. The INFO code and the census boolean are what make the zero readable as honest.
        assertThat(verdict.diagnostics()).singleElement().satisfies(info -> {
            assertThat(info.code()).isEqualTo(IndexDiagnosticCodes.HONEST_ZERO);
            assertThat(info.severity()).isEqualTo(DiagnosticSeverity.INFO);
        });
        assertThat(verdict.censusSummary().honestZero()).isTrue();
        assertThat(verdict.completeness().value()).isEqualTo(Completeness.UNKNOWN);
        assertThat(verdict.completeness().numerator()).isZero();
        assertThat(verdict.completeness().denominator()).isZero();
    }

    private static CoverageCensus.ExtractorRow row(IndexingManifest manifest, String pluginId) {
        return manifest.coverageCensus().extractorRows().stream()
                .filter(r -> pluginId.equals(r.pluginId()))
                .findFirst().orElseThrow();
    }

    private static List<String> codes(CoverageVerdictEvaluator.Verdict verdict) {
        return verdict.diagnostics().stream().map(Diagnostic::code).toList();
    }
}
