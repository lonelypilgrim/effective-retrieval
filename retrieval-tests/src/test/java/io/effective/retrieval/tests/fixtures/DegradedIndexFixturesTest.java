package io.effective.retrieval.tests.fixtures;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.DegradationCauses;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.tests.fixtures.DegradedIndexFixtures.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 533 (T005, T006, T007): every fixture reaches its state through a real run, and the derived cause list is
 * exactly the fixture's.
 */
class DegradedIndexFixturesTest {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Kind.class)
    void aFreshlyBoundServiceReportsTheFixturesStateAndExactCauses(Kind kind, @TempDir Path dir) {
        var prepared = DegradedIndexFixtures.prepare(kind, dir);
        RetrievalService service = prepared.bind();
        try {
            RetrievalStatus status = service.status();
            assertThat(status.freshness()).as(kind + " served state; codes " + codes(status))
                    .isEqualTo(kind.served());
            assertThat(DegradationCauses.of(status)).as(kind + " causes")
                    .containsExactlyElementsOf(DegradationCauses.isDegraded(kind.served()) ? kind.causes() : List.of());
        } finally {
            service.release();
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Kind.class, names = {"CLEAN", "EXTRACTION_INCOMPLETE", "IMPLAUSIBLE", "COVERAGE_VIOLATION",
            "DEGRADED_IMPORT", "FAILED_INDEX", "FAILED_IMPORT"})
    void theProducingCommandReturnsTheStateAndExactCauses(Kind kind, @TempDir Path dir) {
        RetrievalStatus producing = DegradedIndexFixtures.prepare(kind, dir).producing();
        assertThat(producing.freshness()).as(kind + " producing state; codes " + codes(producing))
                .isEqualTo(kind.producing());
        assertThat(DegradationCauses.of(producing)).as(kind + " producing causes")
                .containsExactlyElementsOf(DegradationCauses.isDegraded(kind.producing()) ? kind.causes() : List.of());
    }

    @Test
    void everyKindWithAProducingCommandIsCoveredByTheProducingTest() {
        assertThat(java.util.Arrays.stream(Kind.values()).filter(k -> k.producing() != null).map(Kind::name))
                .containsExactlyInAnyOrder("CLEAN", "EXTRACTION_INCOMPLETE", "IMPLAUSIBLE", "COVERAGE_VIOLATION",
                        "DEGRADED_IMPORT", "FAILED_INDEX", "FAILED_IMPORT");
    }

    /**
     * T006: the import surfaces read their status through {@code RetrievalService.importSnapshot}, which merges the
     * stored-index load, and that already carries the bundle manifest's own extraction-incomplete diagnostic. The
     * cause is the exporter's, copied with the manifest; nothing re-evaluates it.
     */
    @Test
    void aDegradedImportCarriesTheExportersCauseExactlyOnceInItsCauseList(@TempDir Path dir) {
        RetrievalStatus producing = DegradedIndexFixtures.prepare(Kind.DEGRADED_IMPORT, dir).producing();
        assertThat(producing.diagnostics()).extracting(Diagnostic::code)
                .contains("snapshot.imported", "index.artifact_extraction_incomplete");
        assertThat(DegradationCauses.of(producing)).containsExactly("index.artifact_extraction_incomplete");
    }

    private static List<String> codes(RetrievalStatus status) {
        return status.diagnostics().stream().map(Diagnostic::code).toList();
    }
}
