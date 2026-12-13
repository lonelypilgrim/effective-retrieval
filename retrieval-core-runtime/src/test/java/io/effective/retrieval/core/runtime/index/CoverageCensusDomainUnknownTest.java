package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.CensusSummary;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T044, FR-005 / FR-013) — an extractor whose type domain cannot be ASKED is rendered as
 * neither clean nor violated.
 *
 * <p>The failure this guards against is a single character: writing {@code 0} where the answer is
 * absent. {@code matchedFileCount == 0} is FR-012 ("the domain resolved and matched nothing", never a
 * violation); an undeterminable domain did not match zero files, it cannot be asked at all. Collapsing
 * the two would let a plugin with no declared {@code filePatterns} be reported as having been offered
 * nothing, which is a claim the census has no evidence for.
 */
class CoverageCensusDomainUnknownTest {

    private static final String DECLARED = "cov-declared";
    private static final String UNDECLARED = "cov-undeclared";

    private static IndexingManifest index(Path root) {
        CoverageFixtures.copyFixture("mixed-extension", root);
        return CoverageFixtures.coordinator(
                        CoverageFixtures.readingFrom(DECLARED, List.of("*.java"), "src/main/java"),
                        CoverageFixtures.withoutDeclaredDomain(UNDECLARED, "src/main/java"))
                .index(root);
    }

    private static CoverageCensus.ExtractorRow row(CoverageCensus census, String pluginId) {
        return census.extractorRows().stream().filter(r -> pluginId.equals(r.pluginId()))
                .findFirst().orElseThrow(() -> new AssertionError("no census row for " + pluginId));
    }

    @Test
    void anUndeterminableDomainPublishesNoMatchCountRatherThanZero(@TempDir Path root) {
        CoverageCensus census = index(root).coverageCensus();

        assertThat(row(census, UNDECLARED).matchedFileCount()).isNull();
        assertThat(row(census, UNDECLARED).domainState()).isEqualTo(CoverageCensus.DOMAIN_UNKNOWN);
        // The control: a resolved domain on the SAME run publishes its count, so "null" here is the
        // undeterminable answer and not a projector that forgot to fill the field in.
        assertThat(row(census, DECLARED).matchedFileCount()).isEqualTo(3);
        assertThat(row(census, DECLARED).domainState()).isEqualTo(CoverageCensus.DOMAIN_MATCHED_NONZERO);
    }

    @Test
    void theRosterCarriesIdsOnlyAndItsMembershipIsExactlyTheDomainUnknownRows(@TempDir Path root) {
        CoverageCensus census = index(root).coverageCensus();

        // Ids only — the roster is a List<String>, so there is no field a count could be added to
        // without changing the type. Membership is the iff the contract states, asserted in both
        // directions: the undeclared plugin is on it and the declared one is not.
        assertThat(census.domainUnknownExtractors()).containsExactly(UNDECLARED);
        assertThat(census.extractorRows().stream()
                .filter(r -> CoverageCensus.DOMAIN_UNKNOWN.equals(r.domainState()))
                .map(CoverageCensus.ExtractorRow::pluginId).toList())
                .isEqualTo(census.domainUnknownExtractors());
    }

    @Test
    void theServeTimeSummaryKeepsTheAbsentCountAbsent(@TempDir Path root) {
        CensusSummary summary =
                CoverageVerdictEvaluator.evaluate(index(root)).censusSummary();

        CensusSummary.ExtractorRow undeclared = summary.extractorRows().stream()
                .filter(r -> UNDECLARED.equals(r.pluginId())).findFirst().orElseThrow();
        // The wire projection is where a null is most likely to be "helpfully" defaulted to 0, and the
        // summary — not the persisted census — is what an agent reads.
        assertThat(undeclared.matchedFileCount()).isNull();
        assertThat(undeclared.domainState()).isEqualTo(CensusSummary.ExtractorRow.DOMAIN_UNKNOWN);
        assertThat(summary.domainUnknownExtractors()).containsExactly(UNDECLARED);
    }

    @Test
    void anUndeterminableDomainNeverDemotesTheGeneration(@TempDir Path root) {
        IndexingManifest manifest = index(root);

        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest);

        // FR-013: "neither clean nor violated". The undeclared plugin produced three artifacts here, but
        // even the demotion rules cannot reach it — FR-014/FR-015 both require a MATCHED file, and a
        // domain that cannot be asked never supplies that conjunct.
        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(CoverageVerdictEvaluator.aggregate("FRESH", verdict)).isEqualTo("FRESH");
    }
}
