package io.effective.retrieval.mcp.schema;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 398 (FR-009, SC-007 sabotage S4) — the seam reads the SERVED view, not the resource file.
 *
 * <p>This is the permanent form of sabotage S4. It substitutes a doctored served view while the
 * {@code mcp/tools/*.schema.json} resource on disk is untouched, and asserts the seam reports the
 * substitute. Asserting the seam AGREES with the resource file would prove the opposite of what is
 * wanted — the two agree today, so such a test passes whichever source the seam actually reads.
 */
class ServedSchemasSourceTest {

    /** A served view that disagrees with every resource on disk. */
    private static ServedSchemas doctored() {
        Map<String, Object> params = Map.of(
                "type", "object",
                "properties", Map.of(
                        "projectRoot", Map.of("type", "string"),
                        "invented", Map.of("type", "string", "default", "planted")),
                "required", List.of("invented"));
        Map<String, Object> output = Map.of(
                "properties", Map.of("data", Map.of("type", "array")),
                "required", List.of("data", "plantedKey"));
        return ServedSchemas.over(
                (tool, section) -> "params".equals(section) ? params : output,
                List.of("planted_tool"));
    }

    @Test
    void readsTheSubstitutedViewAndNotTheResourceFile() {
        ServedSchemas seam = doctored();

        assertThat(seam.inputRequired("planted_tool"))
                .as("the seam must report the SERVED view; no resource on disk requires 'invented'")
                .containsExactly("invented");
        assertThat(seam.declaredDefault("planted_tool", "invented"))
                .isPresent()
                .get()
                .satisfies(n -> assertThat(n.asText()).isEqualTo("planted"));
    }

    @Test
    void derivedPopulationsFollowTheSubstitutedView() {
        ServedSchemas seam = doctored();

        assertThat(seam.pInput())
                .as("pInput is derived from the served properties, so a planted projectRoot enters it")
                .containsExactly("planted_tool");
        assertThat(seam.pOutput())
                .as("pOutput is derived from the served branches, so a planted data property enters it")
                .containsExactly("planted_tool");
    }

    @Test
    void theRealSeamAndTheDoctoredSeamDisagree() {
        // The plant is only meaningful if it differs from what is really served. Without this, a
        // seam hardwired to the resource file could still pass the two tests above by coincidence.
        assertThat(doctored().names())
                .as("the plant must not coincide with the real served catalog")
                .isNotEqualTo(ToolDocsService.toolNames());
        assertThat(ToolDocsService.toolNames()).doesNotContain("planted_tool");
    }
}
