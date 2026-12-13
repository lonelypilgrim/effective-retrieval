package io.effective.retrieval.mcp;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Feature 389 (D3, T020): regenerates the {@code search_artifacts} docs goldens THROUGH the serving
 * path — {@code ResponseJson.toJson(ToolDocsService.docs(tool, section))}, the exact expression
 * {@link GetToolDocsParityTest} compares against — so a golden can never be hand-edited into
 * agreement. Runs only under {@code -Dtooldocs.regen=true}; otherwise it is skipped (it is a tool,
 * not an oracle — the oracle is the parity test).
 *
 * <pre>
 * ./mvnw -q -o -pl retrieval-mcp test -Dtest=ToolDocsGoldenRegenTest -Dtooldocs.regen=true
 * </pre>
 */
class ToolDocsGoldenRegenTest {

    // Feature 411: -Dtooldocs.regen.tool=impact regenerates another tool's goldens through the same path.
    static final String TOOL = System.getProperty("tooldocs.regen.tool", "search_artifacts");
    // Feature 390: "output" added -- a production edit to the OUTPUT schema (390's suggestedPatch
    // description) moved search_artifacts.output.json, and a regen tool that cannot reach the section a
    // schema edit moves leaves the parity gate red with no honest way to green it.
    static final List<String> SECTIONS = List.of("params", "manual", "all", "output");
    static final Path GOLDENS = Path.of("src", "test", "resources", "toolDocsParity");

    @Test
    void regenerateTheGoldensThroughTheServingPath() throws IOException {
        assumeTrue(Boolean.getBoolean("tooldocs.regen"), "regeneration only under -Dtooldocs.regen=true");
        assertThat(GOLDENS).as("run from the retrieval-mcp module directory").isDirectory();
        for (String section : SECTIONS) {
            Path golden = GOLDENS.resolve(TOOL + "." + section + ".json");
            String live = ResponseJson.toJson(ToolDocsService.docs(TOOL, section));
            Files.writeString(golden, live, StandardCharsets.UTF_8);
            assertThat(Files.readString(golden, StandardCharsets.UTF_8)).isEqualTo(live);
        }
    }
}
