package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ContractMcpCliSurfaceSnapshotTest {

    /**
     * Feature 158 (FR-011, RC-003) — the {@code get_architecture} schema declares the new
     * {@code scheduledEntrypoints} section with its {@code entries} array capped at {@code maxItems == 25}.
     * Positive assertion mirroring the existing {@code modules} guard (the schema test uses {@code .contains}).
     */
    @Test
    void getArchitectureSchemaDeclaresScheduledEntrypointsSectionCappedAt25() throws Exception {
        JsonNode schema = new ObjectMapper().readTree(Files.readString(
                ContractSnapshotSupport.projectRoot()
                        .resolve("retrieval-mcp/src/main/resources/mcp/tools/get_architecture.schema.json")));
        JsonNode props = schema.path("outputSchema").path("properties");
        assertThat(props.fieldNames()).toIterable().contains("scheduledEntrypoints");
        assertThat(props.path("scheduledEntrypoints").path("properties").path("entries").path("maxItems").asInt())
                .isEqualTo(25);
    }

    @Test
    void representativeMcpAndCliSurfaceFieldContractStaysStable() {
        List<Map<String, Object>> snapshot = ContractSnapshotSupport.sortBy(List.of(
                surface("diagnostics", "diagnostics", "recoveryHintTypes", "diagnostic codes"),
                // Feature 182: explain_flow replaced by explain_related (any→any proof trace). MCP + CLI
                // share the same ProofTrace payload (ExplainRelatedTool.toPayload) byte-for-byte.
                surface("explain_related", "explain", "from", "to", "generationId", "freshness", "style",
                        "paths", "truncated", "diagnostics"),
                // Feature 193: stack-trace ingester; MCP + CLI share ExplainStackTraceTool.toPayload verbatim.
                surface("explain_stack_trace", "explain-stack-trace", "status", "generationId",
                        "freshness", "exceptionChain", "frames", "recommendation", "unmappedSummary",
                        "parseStats", "diagnostics"),
                // Feature 191: negative search; MCP + CLI share FindUnreferencedTool.toPayload verbatim.
                surface("find_unreferenced", "find-unreferenced", "status", "generationId", "freshness",
                        "mode", "scopeEcho", "totalMatched", "results", "caveat", "provenance",
                        "diagnostics"),
                surface("get_architecture", "architecture", "status", "totals", "kinds", "roles",
                        "entrypoints", "persistence", "tests", "clusters", "uncertainty", "modules",
                        "scheduledEntrypoints"),
                surface("get_artifact", "get", "generation", "diagnostics", "truncated",
                        "truncation", "responseConfidence", "result", "error"),
                surface("get_code_fragment", "get-fragment", "artifactId", "generationId", "path",
                        "lineStart", "lineEnd", "evidenceIndex", "content", "truncated", "note", "diagnostics"),
                surface("get_test_coverage", "test-coverage", "status", "subjectId", "subjectKind",
                        "direction", "entries", "notes", "truncated", "omittedCount", "followupHandle"),
                surface("export_snapshot", "snapshot export", "bundlePath", "freshness",
                        "generationId", "diagnostics"),
                surface("import_snapshot", "snapshot import", "bundlePath", "freshness",
                        "generationId", "diagnostics"),
                surface("impact", "impact", "originArtifactId", "impacted", "freshnessState",
                        "diagnostics", "responseConfidence"),
                surface("index_project", "index", "artifactGenerationId", "graphGenerationId",
                        "freshness", "diagnostics", "validationSummary"),
                surface("index_status", "status", "artifactGenerationId", "graphGenerationId",
                        "freshness", "diagnostics"),
                surface("plugin_metadata", "plugins", "pluginId", "version", "artifactKinds",
                        "linkTypes", "toolNames"),
                surface("recommend_tests", "recommend-tests", "status", "directEvidenceTests",
                        "extendedTests", "coverageGaps", "truncated", "omittedCount", "radiusTruncated",
                        "radiusOmittedCount", "caveat"),
                // 083 (Gate-2 C1): search_artifacts now surfaces the unified pageInfo envelope and no longer
                // emits responseSizeBytes (a single byte number lives in pageInfo.byteEstimate).
                surface("search_artifacts", "search", "generationId", "data", "summary",
                        "followupHandles", "truncated", "pageInfo", "continuation",
                        "diagnostics", "responseConfidence", "refinementHints"),
                surface("search_source", "source-search", "hits", "total", "returned", "hasMore",
                        "followupHandles", "diagnostics"),
                surface("switch_project", "switch-project", "artifactGenerationId", "graphGenerationId",
                        "freshness", "diagnostics", "validationSummary"),
                surface("trace_from_entrypoint", "trace-from-entrypoint", "subject", "candidates",
                        "downstreamCalls", "tables", "tests", "freshnessState", "diagnostics",
                        "responseConfidence"),
                surface("trace_from_table", "trace-from-table", "subject", "statementReadersWriters",
                        "entityRepositoryMappers", "tests", "freshnessState", "diagnostics",
                        "responseConfidence"),
                surface("trace_path", "trace", "generationId", "data", "summary",
                        "followupHandles", "truncated", "responseSizeBytes", "continuation", "diagnostics"),
                surface("validate_refactoring", "validate-refactoring", "status", "subject", "changeType",
                        "overall", "findings", "findingsTruncated", "omittedCount", "uncheckedDomains",
                        "missingEvidence")
        ), "mcpTool");

        ContractSnapshotSupport.assertSnapshot("MCP/CLI surface fields", """
                [
                  {
                    cliCommand: "diagnostics",
                    mcpTool: "diagnostics",
                    sharedFields: [
                      "recoveryHintTypes",
                      "diagnostic codes"
                    ]
                  },
                  {
                    cliCommand: "explain",
                    mcpTool: "explain_related",
                    sharedFields: [
                      "from",
                      "to",
                      "generationId",
                      "freshness",
                      "style",
                      "paths",
                      "truncated",
                      "diagnostics"
                    ]
                  },
                  {
                    cliCommand: "explain-stack-trace",
                    mcpTool: "explain_stack_trace",
                    sharedFields: [
                      "status",
                      "generationId",
                      "freshness",
                      "exceptionChain",
                      "frames",
                      "recommendation",
                      "unmappedSummary",
                      "parseStats",
                      "diagnostics"
                    ]
                  },
                  {
                    cliCommand: "snapshot export",
                    mcpTool: "export_snapshot",
                    sharedFields: [
                      "bundlePath",
                      "freshness",
                      "generationId",
                      "diagnostics"
                    ]
                  },
                  {
                    cliCommand: "find-unreferenced",
                    mcpTool: "find_unreferenced",
                    sharedFields: [
                      "status",
                      "generationId",
                      "freshness",
                      "mode",
                      "scopeEcho",
                      "totalMatched",
                      "results",
                      "caveat",
                      "provenance",
                      "diagnostics"
                    ]
                  },
                  {
                    cliCommand: "architecture",
                    mcpTool: "get_architecture",
                    sharedFields: [
                      "status",
                      "totals",
                      "kinds",
                      "roles",
                      "entrypoints",
                      "persistence",
                      "tests",
                      "clusters",
                      "uncertainty",
                      "modules",
                      "scheduledEntrypoints"
                    ]
                  },
                  {
                    cliCommand: "get",
                    mcpTool: "get_artifact",
                    sharedFields: [
                      "generation",
                      "diagnostics",
                      "truncated",
                      "truncation",
                      "responseConfidence",
                      "result",
                      "error"
                    ]
                  },
                  {
                    cliCommand: "get-fragment",
                    mcpTool: "get_code_fragment",
                    sharedFields: [
                      "artifactId",
                      "generationId",
                      "path",
                      "lineStart",
                      "lineEnd",
                      "evidenceIndex",
                      "content",
                      "truncated",
                      "note",
                      "diagnostics"
                    ]
                  },
                  {
                    cliCommand: "test-coverage",
                    mcpTool: "get_test_coverage",
                    sharedFields: [
                      "status",
                      "subjectId",
                      "subjectKind",
                      "direction",
                      "entries",
                      "notes",
                      "truncated",
                      "omittedCount",
                      "followupHandle"
                    ]
                  },
                  {
                    cliCommand: "impact",
                    mcpTool: "impact",
                    sharedFields: [
                      "originArtifactId",
                      "impacted",
                      "freshnessState",
                      "diagnostics",
                      "responseConfidence"
                    ]
                  },
                  {
                    cliCommand: "snapshot import",
                    mcpTool: "import_snapshot",
                    sharedFields: [
                      "bundlePath",
                      "freshness",
                      "generationId",
                      "diagnostics"
                    ]
                  },
                  {
                    cliCommand: "index",
                    mcpTool: "index_project",
                    sharedFields: [
                      "artifactGenerationId",
                      "graphGenerationId",
                      "freshness",
                      "diagnostics",
                      "validationSummary"
                    ]
                  },
                  {
                    cliCommand: "status",
                    mcpTool: "index_status",
                    sharedFields: [
                      "artifactGenerationId",
                      "graphGenerationId",
                      "freshness",
                      "diagnostics"
                    ]
                  },
                  {
                    cliCommand: "plugins",
                    mcpTool: "plugin_metadata",
                    sharedFields: [
                      "pluginId",
                      "version",
                      "artifactKinds",
                      "linkTypes",
                      "toolNames"
                    ]
                  },
                  {
                    cliCommand: "recommend-tests",
                    mcpTool: "recommend_tests",
                    sharedFields: [
                      "status",
                      "directEvidenceTests",
                      "extendedTests",
                      "coverageGaps",
                      "truncated",
                      "omittedCount",
                      "radiusTruncated",
                      "radiusOmittedCount",
                      "caveat"
                    ]
                  },
                  {
                    cliCommand: "search",
                    mcpTool: "search_artifacts",
                    sharedFields: [
                      "generationId",
                      "data",
                      "summary",
                      "followupHandles",
                      "truncated",
                      "pageInfo",
                      "continuation",
                      "diagnostics",
                      "responseConfidence",
                      "refinementHints"
                    ]
                  },
                  {
                    cliCommand: "source-search",
                    mcpTool: "search_source",
                    sharedFields: [
                      "hits",
                      "total",
                      "returned",
                      "hasMore",
                      "followupHandles",
                      "diagnostics"
                    ]
                  },
                  {
                    cliCommand: "switch-project",
                    mcpTool: "switch_project",
                    sharedFields: [
                      "artifactGenerationId",
                      "graphGenerationId",
                      "freshness",
                      "diagnostics",
                      "validationSummary"
                    ]
                  },
                  {
                    cliCommand: "trace-from-entrypoint",
                    mcpTool: "trace_from_entrypoint",
                    sharedFields: [
                      "subject",
                      "candidates",
                      "downstreamCalls",
                      "tables",
                      "tests",
                      "freshnessState",
                      "diagnostics",
                      "responseConfidence"
                    ]
                  },
                  {
                    cliCommand: "trace-from-table",
                    mcpTool: "trace_from_table",
                    sharedFields: [
                      "subject",
                      "statementReadersWriters",
                      "entityRepositoryMappers",
                      "tests",
                      "freshnessState",
                      "diagnostics",
                      "responseConfidence"
                    ]
                  },
                  {
                    cliCommand: "trace",
                    mcpTool: "trace_path",
                    sharedFields: [
                      "generationId",
                      "data",
                      "summary",
                      "followupHandles",
                      "truncated",
                      "responseSizeBytes",
                      "continuation",
                      "diagnostics"
                    ]
                  },
                  {
                    cliCommand: "validate-refactoring",
                    mcpTool: "validate_refactoring",
                    sharedFields: [
                      "status",
                      "subject",
                      "changeType",
                      "overall",
                      "findings",
                      "findingsTruncated",
                      "omittedCount",
                      "uncheckedDomains",
                      "missingEvidence"
                    ]
                  }
                ]
                """, snapshot);
    }

    private Map<String, Object> surface(String mcpTool, String cliCommand, String... sharedFields) {
        return ContractSnapshotSupport.orderedMap(
                "mcpTool", mcpTool,
                "cliCommand", cliCommand,
                "sharedFields", List.of(sharedFields));
    }
}
