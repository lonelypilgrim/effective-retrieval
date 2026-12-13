package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.ImpactCommand;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SourceLocation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 512 (T007, FR-009): the CLI text names the subject's own location on a line right after
 * {@code Impact analysis for:}, in each of its four forms, and has no such line for an unresolved subject.
 */
class ImpactOriginLocationRenderTest {

    private static final String FILE = "src/main/java/com/acme/inventory/InventoryService.java";
    private final ImpactCommand command = new ImpactCommand("java.class:com.acme.inventory.InventoryService", null,
            null, 8, 0.25, 20, 32768);

    @Test
    void aRangeRendersAsPathStartEnd() {
        assertThat(lines(located(new SourceLocation(FILE, 5, 48, RangePrecision.ARTIFACT_RANGE,
                CoordinateSource.PRIMARY_EVIDENCE))))
                .startsWith("Impact analysis for: java.class:com.acme.inventory.InventoryService",
                        "Location: " + FILE + ":5-48", "Freshness: CURRENT");
    }

    @Test
    void aSingleLineRendersAsPathLine() {
        assertThat(lines(located(new SourceLocation(FILE, 22, 22, RangePrecision.DECLARATION_LINE,
                CoordinateSource.PRIMARY_EVIDENCE)))).element(1).isEqualTo("Location: " + FILE + ":22");
    }

    @Test
    void aFileOnlyLocationRendersAsThePath() {
        assertThat(lines(located(new SourceLocation(FILE, null, null, RangePrecision.FILE_ONLY,
                CoordinateSource.SOURCE_LOCATION_STRING)))).element(1).isEqualTo("Location: " + FILE);
    }

    @Test
    void noKnownCoordinateRendersAsUnknown() {
        assertThat(lines(located(new SourceLocation(null, null, null, RangePrecision.UNKNOWN,
                CoordinateSource.NONE)))).element(1).isEqualTo("Location: unknown");
    }

    @Test
    void anUnresolvedSubjectHasNoLocationLine() {
        ImpactResult unresolved = new ImpactResult("java.class:com.acme.inventory.Missing", List.of(),
                GenerationFreshnessState.CURRENT, null, List.of());

        assertThat(command.render(unresolved)).doesNotContain("Location:");
        assertThat(lines(unresolved)).element(1).isEqualTo("Freshness: CURRENT");
    }

    private static ImpactResult located(SourceLocation location) {
        return new ImpactResult("java.class:com.acme.inventory.InventoryService", List.of(),
                GenerationFreshnessState.CURRENT, null, List.of()).withOriginLocation(location);
    }

    private List<String> lines(ImpactResult result) {
        return List.of(command.render(result).split("\n"));
    }
}
