package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T053, US3 Independent Test / FR-019 / FR-030) — freshness and completeness are two
 * answers, and neither is derived from the other.
 *
 * <p>The {@code partial-coverage} fixture is a generation that is genuinely current and genuinely
 * incomplete at the same time: five {@code .java} files sit under the project root, so a {@code *.java}
 * type domain matches all five on the FR-007 project-root walk, while the declared source root reaches
 * only two of them. 40% covered, nothing failed, nothing stale.
 *
 * <p>Both directions of the independence matter and both are asserted. A build that demoted on a low
 * ratio would call a correct index broken (FR-030 forbids it — a low-but-non-zero ratio is a
 * completeness fact, not a coverage violation). A build that derived the ratio from the aggregate would
 * publish "1.0000" for anything it called FRESH, which is the confident empty wearing a number.
 */
class CompletenessIndependentOfFreshnessTest {

    private static final String JAVA_PLUGIN = "coverage-java";

    private static RetrievalStatus statusAfterIndexing(Path projectRoot) {
        CoverageFixtures.copyFixture("partial-coverage", projectRoot);
        RetrievalService service = RetrievalRuntimeFactory
                .withPlugins(List.of(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java")))
                .create(projectRoot);
        service.indexProject(projectRoot);
        return service.status();
    }

    @Test
    void aPartiallyCoveredGenerationKeepsTheAggregateItWouldHaveHadWithoutThisFeature(
            @TempDir Path projectRoot) {
        RetrievalStatus status = statusAfterIndexing(projectRoot);

        // Not INVALID, not PARTIAL: 40% coverage with artifacts published and nothing recorded failed is
        // the state this feature explicitly declines to demote.
        assertThat(status.freshness()).isEqualTo("FRESH");
    }

    @Test
    void theCompletenessGroupCarriesTheRatioItsUntruncatedPairAndItsBasis(@TempDir Path projectRoot) {
        RetrievalStatus status = statusAfterIndexing(projectRoot);

        Completeness completeness = status.completeness();
        assertThat(completeness).isNotNull();
        assertThat(completeness.numerator()).isEqualTo(2);
        assertThat(completeness.denominator()).isEqualTo(5);
        // Exact string equality, not a numeric tolerance: FR-026 makes these characters the contract.
        assertThat(completeness.value()).isEqualTo("0.4000");
        assertThat(completeness.basisLabel()).isEqualTo(Completeness.BASIS_LABEL);
        assertThat(completeness.partialWalk()).isFalse();
    }

    @Test
    void theRoutinePollCarriesTheCensusSummaryWithoutLoadingTheSnapshot(@TempDir Path projectRoot) {
        RetrievalStatus status = statusAfterIndexing(projectRoot);

        // status() deliberately omits validationSummary on a routine poll because building it loads the
        // graph snapshot. The census summary must NOT inherit that omission — it is persisted scalars
        // and bounded lists on the manifest the poll already read, and it is the only honest-zero
        // carrier on the MCP wire.
        assertThat(status.validationSummary()).isNull();
        assertThat(status.censusSummary()).isNotNull();
        assertThat(status.censusSummary().completenessNumerator()).isEqualTo(2);
        assertThat(status.censusSummary().completenessDenominator()).isEqualTo(5);
        assertThat(status.censusSummary().honestZero()).isFalse();
    }

    @Test
    void theValueIsNotDerivedFromTheAggregateAndTheAggregateIsNotInferredFromTheValue(
            @TempDir Path projectRoot) {
        RetrievalStatus status = statusAfterIndexing(projectRoot);

        // The two axes disagree on this generation, which is the whole claim: "FRESH" alongside a ratio
        // well below 1. If either were computed from the other one of these two assertions is
        // unsatisfiable, so they cannot both be true by accident.
        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.completeness().value()).isNotEqualTo("1.0000");
        assertThat(status.completeness().value()).isNotEqualTo(Completeness.UNKNOWN);
    }

    @Test
    void anUnboundProjectPublishesTheGroupAsUnknownRatherThanOmittingIt(@TempDir Path projectRoot) {
        RetrievalService service = RetrievalRuntimeFactory
                .withPlugins(List.of(
                        CoverageFixtures.readingFrom(JAVA_PLUGIN, List.of("*.java"), "src/main/java")))
                .create(projectRoot);

        RetrievalStatus status = service.status();

        // FR-022 on the NOT_INDEXED return. An omitted completeness field reads as "fine", which is the
        // inference SC-009 forbids — so the key is published with the literal UNKNOWN and both scalars
        // as 0 even when there is no generation at all.
        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(status.completeness()).isNotNull();
        assertThat(status.completeness().value()).isEqualTo(Completeness.UNKNOWN);
        assertThat(status.completeness().numerator()).isZero();
        assertThat(status.completeness().denominator()).isZero();
        assertThat(status.censusSummary()).isNull();
    }
}
