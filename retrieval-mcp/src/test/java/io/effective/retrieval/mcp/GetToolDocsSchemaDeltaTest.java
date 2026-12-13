package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 269 (US4, FR-007/FR-014/FR-016): the INTENDED-delta assertions for {@code get_tool_docs}'s OWN
 * schema — which (unlike the 26-tool parity oracle) is deliberately edited by this feature. Asserts the
 * served {@code section} enum now includes the three new sections, the {@code toolName} description no longer
 * hard-codes a tool count, and {@code section=all} for {@code get_tool_docs} embeds NO routing fields
 * (the FR-007 no-fold rule, enforced for the one tool whose {@code all} is outside the golden set).
 */
class GetToolDocsSchemaDeltaTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void servedSectionEnumContainsTheThreeNewSections() {
        JsonNode params = JSON.valueToTree(ToolDocsService.docs("get_tool_docs", "params"));
        JsonNode enumNode = params.path("properties").path("section").path("enum");
        List<String> sections = new ArrayList<>();
        enumNode.forEach(n -> sections.add(n.asText()));
        assertThat(sections)
                .as("section enum must additively contain the three new sections")
                .contains("catalog", "workflows", "routing")
                .contains("params", "output", "manual", "examples", "all");
    }

    @Test
    void toolNameDescriptionNoLongerHardCodesAToolCount() {
        JsonNode params = JSON.valueToTree(ToolDocsService.docs("get_tool_docs", "params"));
        String description = params.path("properties").path("toolName").path("description").asText();
        assertThat(description)
                .as("toolName description must not hard-code a stale tool count (FR-016)")
                .doesNotContain("20 tools")
                .doesNotContain("21 tools")
                .doesNotContain("27 tools")
                .doesNotContain("9 tools");
    }

    @Test
    void getToolDocsAllDoesNotEmbedAnyRoutingFieldsAtTopLevel() {
        JsonNode all = JSON.valueToTree(ToolDocsService.docs("get_tool_docs", "all"));
        // FR-007: routing metadata must NOT be folded into the `all` payload as live values (that would break
        // `all` byte-parity for the other 26 too). The check is structural — the `all` top-level keys are
        // EXACTLY the 5 pre-existing ones, with no routing field hoisted up. (The outputSchema nested inside
        // `output` may legitimately DOCUMENT the routing field names for section=routing; that is a schema
        // description, not folded data, so a substring scan would false-fail.)
        List<String> keys = new ArrayList<>();
        all.fieldNames().forEachRemaining(keys::add);
        assertThat(keys)
                .as("section=all must carry exactly its 5 pre-existing keys, no routing fields hoisted")
                .containsExactly("toolName", "manual", "params", "output", "examples");
    }
}
