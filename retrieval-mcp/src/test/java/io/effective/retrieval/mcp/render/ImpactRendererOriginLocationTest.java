package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.SourceLocation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 512 (T007, FR-009): the Markdown and plain renderers print {@code origin location:} right after the
 * header on a resolved subject, in the CLI's form, and nothing on an unresolved one. The depth diagnostic prints
 * through the existing diagnostics list, with its remedy.
 */
class ImpactRendererOriginLocationTest {

    private static final String ORIGIN = "java.class:com.acme.inventory.InventoryService";
    private static final String FILE = "src/main/java/com/acme/inventory/InventoryService.java";

    @Test
    void theLocationLineFollowsTheHeaderInBothFormats() {
        ImpactResult result = base().withOriginLocation(new SourceLocation(FILE, 5, 48,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE));

        for (ResponseFormat format : List.of(ResponseFormat.MARKDOWN, ResponseFormat.PLAIN)) {
            assertThat(new ImpactRenderer(format).render(result))
                    .startsWith("# impact — origin=" + ORIGIN + " — 0 hop(s) — freshness=CURRENT\n\n"
                            + "origin location: " + FILE + ":5-48\n\n");
        }
    }

    @Test
    void theShorterFormsMatchTheCli() {
        assertThat(render(new SourceLocation(FILE, 9, 9, RangePrecision.DECLARATION_LINE,
                CoordinateSource.PRIMARY_EVIDENCE))).contains("origin location: " + FILE + ":9\n");
        assertThat(render(new SourceLocation(FILE, null, null, RangePrecision.FILE_ONLY,
                CoordinateSource.SOURCE_LOCATION_STRING))).contains("origin location: " + FILE + "\n");
        assertThat(render(new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE)))
                .contains("origin location: unknown\n");
    }

    @Test
    void anUnresolvedSubjectPrintsNoLocation() {
        assertThat(new ImpactRenderer(ResponseFormat.MARKDOWN).render(base())).doesNotContain("origin location");
    }

    @Test
    void theDepthDiagnosticPrintsWithItsRemedy() {
        Diagnostic limit = new Diagnostic("impact.depth_limit_reached", DiagnosticSeverity.INFO,
                "Impact walk stopped at maxDepth 2: 1 artifact(s) at that depth have dependents not walked",
                List.of(ORIGIN), null, List.of(), "Raise maxDepth above 2 to see the dependents beyond that depth",
                "g", "core-runtime", Map.of("maxDepth", 2, "frontierNodes", 1));
        ImpactResult result = new ImpactResult(ORIGIN, List.of(), GenerationFreshnessState.CURRENT, null,
                List.of(limit), ResponseConfidence.neutral());

        assertThat(new ImpactRenderer(ResponseFormat.MARKDOWN).render(result))
                .contains("- impact.depth_limit_reached: Impact walk stopped at maxDepth 2: 1 artifact(s) at that"
                        + " depth have dependents not walked\n")
                .contains("  - remedy: Raise maxDepth above 2 to see the dependents beyond that depth\n");
    }

    private static String render(SourceLocation location) {
        return new ImpactRenderer(ResponseFormat.MARKDOWN).render(base().withOriginLocation(location));
    }

    private static ImpactResult base() {
        return new ImpactResult(ORIGIN, List.of(), GenerationFreshnessState.CURRENT, null, List.of(),
                ResponseConfidence.neutral());
    }
}
