package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 269 (US4, FR-012/SC-005): the byte-parity oracle. For every (tool ∈ the 26 callable tools OTHER
 * than {@code get_tool_docs}) × (pre-existing section ∈ {@code params,output,manual,examples,all}) the SERVED
 * compact bytes — {@code ResponseJson.toJson(ToolDocsService.docs(tool, section))} — must be byte-identical
 * to the committed golden, including intentional documented changes since the original capture (T001).
 * The guard also pins {@code get_tool_docs}'s own {@code manual} and {@code examples}.
 * {@code get_tool_docs}'s {@code params}/{@code output}/{@code all} intentionally change and are asserted for
 * their deltas by {@link GetToolDocsSchemaDeltaTest}, not here.
 */
class GetToolDocsParityTest {

    private static final List<String> PRE_EXISTING_SECTIONS =
            List.of("params", "output", "manual", "examples", "all");

    private static TreeSet<String> registered() {
        return McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(PluginToolDescriptor::name)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    void everyPreExistingSectionIsByteIdenticalToItsGolden() throws IOException {
        TreeSet<String> tools = registered();
        // Feature 272: + structural_search → 28; Feature 292: + resolve_symbol → 29.
        assertThat(tools).as("live Advanced surface must be exactly 30").hasSize(30);

        int checked = 0;
        for (String tool : tools) {
            if (tool.equals("get_tool_docs")) {
                checked += assertGolden(tool, "manual");
                checked += assertGolden(tool, "examples");
                continue;
            }
            for (String section : PRE_EXISTING_SECTIONS) {
                checked += assertGolden(tool, section);
            }
        }
        // 29 x 5 + get_tool_docs.{manual,examples} = 147 (Feature 321 adds check_facts = +5).
        assertThat(checked).as("must check all 147 golden parity pairs").isEqualTo(147);
    }

    private static int assertGolden(String tool, String section) throws IOException {
        String golden = readGolden(tool + "." + section + ".json");
        String live = ResponseJson.toJson(ToolDocsService.docs(tool, section));
        assertThat(live)
                .as("byte-parity for %s[%s] (pre-existing section must not change)", tool, section)
                .isEqualTo(golden);
        return 1;
    }

    private static String readGolden(String fileName) throws IOException {
        String ref = "toolDocsParity/" + fileName;
        try (InputStream in = GetToolDocsParityTest.class.getClassLoader().getResourceAsStream(ref)) {
            assertThat(in).as("golden resource %s must exist", ref).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
