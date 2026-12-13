package io.effective.retrieval.mcp.schema;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 398 (T003) — the seam agrees with the served catalog, and its populations are DERIVED.
 *
 * <p>The population sizes are recorded in the assertion messages rather than pinned as magic
 * numbers: this feature's spec publishes 10 / 3 as MEASURED values, and a test that froze them would
 * redden on an unrelated new tool while telling a reader nothing about why.
 */
class ServedSchemasSelfTest {

    private final ServedSchemas seam = ServedSchemas.served();

    @Test
    void enumeratesTheServedCatalog() {
        assertThat(seam.names())
                .as("the seam's catalog IS the served catalog (feature 372 pins it at 30<->30)")
                .isEqualTo(ToolDocsService.toolNames())
                .isNotEmpty();
    }

    @Test
    void distinguishesAnAbsentDefaultFromANullOne() {
        // graphExpand declares one; appendixPlacement declares none BY CONTRACT (P-EXEMPT).
        assertThat(seam.declaredDefault("search_artifacts", "graphExpand")).isPresent();
        assertThat(seam.declaredDefault("search_artifacts", "appendixPlacement")).isEmpty();
        assertThat(seam.declaredDefault("search_artifacts", "no_such_property_at_all")).isEmpty();
    }

    @Test
    void derivesPInputFromTheDeclaredProjectRootProperty() {
        List<String> pInput = seam.pInput();

        assertThat(pInput)
                .as("P-INPUT is every tool DECLARING a projectRoot property, derived not transcribed")
                .contains("search_source")
                .allSatisfy(t -> assertThat(seam.inputProperties(t)).containsKey("projectRoot"));
        assertThat(seam.names())
                .filteredOn(t -> !pInput.contains(t))
                .allSatisfy(t -> assertThat(seam.inputProperties(t)).doesNotContainKey("projectRoot"));
    }

    @Test
    void derivesPOutputFromTheDeclaredDataProperty() {
        List<String> pOutput = seam.pOutput();

        assertThat(pOutput)
                .as("P-OUTPUT is every tool with an output branch declaring a top-level data property")
                .contains("search_artifacts")
                .allSatisfy(t -> assertThat(seam.successBranch(t).declaresData()).isTrue());
        assertThat(seam.names())
                .filteredOn(t -> !pOutput.contains(t))
                .allSatisfy(t -> assertThat(seam.outputBranches(t))
                        .noneMatch(ServedSchemas.OutputBranch::declaresData));
    }

    @Test
    void countsNestedRequiredSeparatelyFromTopLevel() {
        // FR-008: both populations are emitted by the seam, and the nested figure is >= the
        // top-level one by construction. ROADMAP #299 counted the nested one.
        for (String tool : seam.names()) {
            assertThat(seam.nestedRequiredCount(tool))
                    .as("nested required count for %s must include its top-level keys", tool)
                    .isGreaterThanOrEqualTo(seam.topLevelRequiredCount(tool));
        }
    }
}
