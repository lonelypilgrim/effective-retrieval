package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 194 (FR-018): the {@code manage_project_index} MANUAL prose documents the four
 * project-root-guard codes and the force-override semantics (doc-only; the shared
 * {@code ToolDocsService} catalog backs both {@code get_tool_docs} and the CLI
 * {@code tool-docs} command, so one pin covers both surfaces).
 */
class ToolDocsGuardManualTest {

    @Test
    void manageProjectIndexManualDocumentsTheGuardCodesAndForceSemantics() {
        // section=manual returns the raw prose string (the GetToolDocsTool/ToolDocsService contract).
        Object result = new GetToolDocsTool().handle(
                Map.of("toolName", "manage_project_index", "section", "manual"));
        assertThat(result).isInstanceOf(String.class);
        String manual = (String) result;

        assertThat(manual).contains("index.root_not_found");
        assertThat(manual).contains("index.root_suspicious");
        assertThat(manual).contains("index.root_empty_dir");
        assertThat(manual).contains("index.root_no_project_markers");
        assertThat(manual).contains("force:true overrides ONLY the empty-dir refusal");
        assertThat(manual).contains("not_found and suspicious are never overridable");
        assertThat(manual).contains("documentation-only corpora are supported");
        // The pre-194 first sentence is preserved (additive prose, no rewrite).
        assertThat(manual).startsWith(
                "Manage the project index lifecycle: inspect, reindex, bind, or diagnose via a required "
                        + "action.");
    }
}
