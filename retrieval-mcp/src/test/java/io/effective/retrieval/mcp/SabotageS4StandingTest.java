package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Feature 398 (SC-007 sabotage S4, standing form) — every guard reads the SERVED view.
 *
 * <p>{@code ServedSchemasSourceTest} proves the seam itself follows a substituted view. That is not
 * enough, and the diff gate said so: a guard that bypassed the seam and read
 * {@code mcp/tools/*.schema.json} directly would satisfy the seam's self-test while defeating FR-009
 * entirely. This test plants a doctored served view and asserts that the THREE CONFORMANCE GUARDS
 * change their verdicts because of it, with the resource files on disk untouched.
 *
 * <p>The plant: {@code projectRoot} is stripped from every input {@code required} list, a key no page
 * carries is appended to every output {@code required}, and every boolean {@code default} is flipped.
 */
class SabotageS4StandingTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PLANTED_KEY = "plantedKeyNoPageCarries";

    @BeforeAll
    static void index() throws Exception {
        SchemaConformanceFixture.shared();
    }

    private static ServedSchemas doctored() {
        return ServedSchemas.over((tool, section) -> {
            JsonNode node = JSON.valueToTree(ToolDocsService.docs(tool, section));
            mutate(node);
            return JSON.convertValue(node, Object.class);
        }, ToolDocsService.toolNames());
    }

    private static void mutate(JsonNode node) {
        if (node instanceof ObjectNode object) {
            JsonNode required = object.get("required");
            if (required != null && required.isArray()) {
                ArrayNode kept = JSON.createArrayNode();
                required.forEach(n -> {
                    if (!"projectRoot".equals(n.asText())) {
                        kept.add(n);
                    }
                });
                if (object.has("properties") && object.get("properties").has("data")) {
                    kept.add(PLANTED_KEY);
                }
                object.set("required", kept);
            }
            JsonNode declared = object.get("default");
            if (declared != null && declared.isBoolean()) {
                object.put("default", !declared.booleanValue());
            }
            object.fields().forEachRemaining(e -> mutate(e.getValue()));
        } else if (node != null && node.isArray()) {
            node.forEach(SabotageS4StandingTest::mutate);
        }
    }

    @Test
    void theRealSeamIsGreenSoTheRedsBelowAreCausedByThePlant() {
        assertThat(InputRequiredConformanceTest.mismatches(InputRequiredConformanceTest.SEAM))
                .as("baseline: the input guard is green on the real served view")
                .isEmpty();
        assertThat(OutputRequiredConformanceTest.violations(OutputRequiredConformanceTest.SEAM))
                .as("baseline: the output guard is green on the real served view")
                .isEmpty();
    }

    @Test
    void theInputGuardFollowsTheDoctoredView() {
        assertThat(InputRequiredConformanceTest.mismatches(doctored()))
                .as("projectRoot was stripped from search_source's served `required` while the file "
                        + "on disk still lists it; a guard reading the resource would stay green")
                .isNotEmpty();
    }

    @Test
    void theOutputGuardFollowsTheDoctoredView() {
        assertThat(OutputRequiredConformanceTest.violations(doctored()))
                .as("a key no page carries was appended to every served success branch; a guard "
                        + "reading the resource would stay green")
                .isNotEmpty()
                .allSatisfy((page, missing) -> assertThat(missing).contains(PLANTED_KEY));
    }

    /**
     * The default-parity guard also follows the served view — but NOT by reporting a parity
     * mismatch, and the difference is worth stating because it is a real limitation of that guard.
     *
     * <p>{@code alternateValue} derives the witness from the DECLARED default. Flip the declared
     * default and the alternate flips with it, so the witness call now serves the same value as the
     * omitted call, the difference vanishes, and the property drops OUT of P-DEFAULT-W instead of
     * failing parity. A wrong declared default can therefore make a property unwitnessable rather
     * than red. That is why sabotage S1 plants the PARSE FALLBACK rather than the declared value —
     * S1 does redden this guard.
     *
     * <p>What is observable here, and what this asserts, is that the partition itself moves: the
     * witnessed set under the doctored view differs from the witnessed set under the real one. A
     * guard reading {@code mcp/tools/*.schema.json} directly would produce an identical partition.
     */
    @Test
    void theDefaultParityGuardFollowsTheDoctoredView() {
        List<String> real = DeclaredDefaultParityTest.partition(DeclaredDefaultParityTest.SEAM).stream()
                .filter(DeclaredDefaultParityTest.Row::witnessed)
                .map(DeclaredDefaultParityTest.Row::id)
                .sorted()
                .toList();
        List<String> planted = DeclaredDefaultParityTest.partition(doctored()).stream()
                .filter(DeclaredDefaultParityTest.Row::witnessed)
                .map(DeclaredDefaultParityTest.Row::id)
                .sorted()
                .toList();

        assertThat(planted)
                .as("every boolean default was flipped in the served view while the files on disk "
                        + "were untouched; the witnessed population must move as a result. A guard "
                        + "reading the resource would return an identical partition.")
                .isNotEqualTo(real);
    }

    /**
     * Feature 399 (S6): the residual guard follows the doctored view too. Without this the new
     * guard's use of the served view is assumed rather than shown, and a guard reading
     * {@code mcp/tools/*.schema.json} directly would pass every other check in that feature.
     */
    @Test
    void theResidualGuardFollowsTheDoctoredView() {
        assertThat(OutputRequiredResidualTest.violations(OutputRequiredResidualTest.SEAM))
                .as("baseline: green on the real served view")
                .isEmpty();
        assertThat(OutputRequiredResidualTest.violations(doctored()))
                .as("a key no page carries was appended to every served branch declaring `data`; a "
                        + "guard reading the resource file would stay green")
                .isNotEmpty();
    }

    @Test
    void theResourceFilesOnDiskAreUntouchedByThePlant() {
        // Without this the three reds above could come from a real edit rather than from the plant.
        ServedSchemas real = ServedSchemas.served();
        assertThat(real.inputRequired("search_source"))
                .as("the real served view still requires projectRoot")
                .contains("projectRoot");
        assertThat(real.successBranch("search_artifacts").required())
                .as("the real served view carries no planted key")
                .doesNotContain(PLANTED_KEY);
    }
}
