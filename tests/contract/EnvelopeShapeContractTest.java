package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fixtures.EnvelopeShapeFixtures.ContractFamily;
import fixtures.EnvelopeShapeFixtures.EnvelopeConformanceMatrix;
import fixtures.EnvelopeShapeFixtures.Expectation;
import fixtures.EnvelopeShapeFixtures;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import io.effective.retrieval.mcp.tools.DiagnosticsTool;
import io.effective.retrieval.mcp.tools.ExplainRelatedTool;
import io.effective.retrieval.mcp.tools.GetArtifactTool;
import io.effective.retrieval.mcp.tools.ImpactTool;
import io.effective.retrieval.mcp.tools.PluginMetadataTools;
import io.effective.retrieval.mcp.tools.QualityReportTool;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Drift guard for the conformance matrix: asserts the committed Markdown matrix at
 * the feature 030 envelope-conformance matrix is
 * equivalent to its Java mirror at {@link EnvelopeConformanceMatrix#CELLS}.
 *
 * <p>Per spec FR-008 + SC-002 + the post-analyze C1/C3 remediations, every cell
 * change to one side must be reflected in the other in the same commit.
 */
class EnvelopeShapeContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void matrixAndJavaMirrorAgree() throws Exception {
        Map<String, Map<ContractFamily, Expectation>> markdown =
                EnvelopeConformanceMatrixParser.parseCanonical();

        assertThat(markdown.keySet())
                .as("matrix tools (in row order) must match the Java mirror's TOOLS list")
                .containsExactlyElementsOf(EnvelopeConformanceMatrix.TOOLS);

        for (String tool : EnvelopeConformanceMatrix.TOOLS) {
            Map<ContractFamily, Expectation> markdownRow = markdown.get(tool);
            Map<ContractFamily, Expectation> javaRow =
                    EnvelopeConformanceMatrix.CELLS.get(tool);
            assertThat(markdownRow)
                    .as("Markdown row for tool '%s' must equal Java mirror row", tool)
                    .isEqualTo(javaRow);
        }
    }

    @Test
    void everyCellIsOneOfTheFourLegendValues() {
        for (Map.Entry<String, Map<ContractFamily, Expectation>> row :
                EnvelopeConformanceMatrix.CELLS.entrySet()) {
            for (Map.Entry<ContractFamily, Expectation> cell : row.getValue().entrySet()) {
                assertThat(cell.getValue())
                        .as("cell %s/%s", row.getKey(), cell.getKey())
                        .isIn(Expectation.M_SCHEMA,
                                Expectation.M_WHEN_APPLICABLE,
                                Expectation.OPTIONAL,
                                Expectation.NOT_APPLICABLE);
            }
        }
    }

    @Test
    void everyToolHasSixContractFamilyCells() {
        for (Map.Entry<String, Map<ContractFamily, Expectation>> row :
                EnvelopeConformanceMatrix.CELLS.entrySet()) {
            assertThat(row.getValue().keySet())
                    .as("tool '%s' must define all six contract families", row.getKey())
                    .containsExactlyInAnyOrder(
                            ContractFamily.RC,
                            ContractFamily.RH,
                            ContractFamily.SDC,
                            ContractFamily.DS,
                            ContractFamily.TM,
                            ContractFamily.CH);
        }
    }

    @Test
    void synthetic_perToolNonEmptyResultEnvelopesConformToMatrix() throws Exception {
        EnvelopeShapeFixtures.writeSyntheticProject(projectRoot);
        McpToolGateway gateway = gateway();

        JsonNode indexResult = call(gateway, "index_project", Map.of("projectRoot", projectRoot.toString()));
        awaitSucceeded(gateway, indexResult.path("jobId").asText());
        JsonNode searchResult = call(gateway, "search_artifacts", Map.of(
                "query", "Trial",
                "maxResults", 8,
                "maxResponseSize", 65536));
        String artifactId = searchResult.path("data").get(0).path("artifactId").textValue();

        Map<String, JsonNode> envelopes = Map.ofEntries(
                Map.entry("index_project", indexResult),
                Map.entry("index_status", call(gateway, "index_status", Map.of())),
                Map.entry("diagnostics", call(gateway, "diagnostics", Map.of())),
                Map.entry("list_plugins", call(gateway, "list_plugins", Map.of())),
                Map.entry("list_plugin_tools", call(gateway, "list_plugin_tools", Map.of())),
                Map.entry("get_plugin_docs", call(gateway, "get_plugin_docs", Map.of(
                        "pluginId", "java-source",
                        "sectionId", "overview"))),
                Map.entry("quality_report", call(gateway, "quality_report", Map.of(
                        "project_root", projectRoot.toString(),
                        "base_ref", "synthetic-base"))),
                Map.entry("search_artifacts", searchResult),
                Map.entry("get_artifact", call(gateway, "get_artifact", Map.of("artifactId", artifactId))),
                Map.entry("trace_path", call(gateway, "trace_path", Map.of("fromArtifactId", artifactId, "toArtifactId", artifactId))),
                Map.entry("impact", call(gateway, "impact", Map.of("artifactId", artifactId))),
                Map.entry("explain_related", call(gateway, "explain_related", Map.of("from", artifactId))));

        assertThat(envelopes.keySet()).containsExactlyInAnyOrderElementsOf(EnvelopeConformanceMatrix.TOOLS);
        assertTracePathAgentEnvelope(envelopes.get("trace_path"), artifactId);
        envelopes.forEach(this::assertConformsToMatrix);
    }

    @Test
    void synthetic_perToolEmptyResultEnvelopesConformToMatrix() throws Exception {
        EnvelopeShapeFixtures.writeSyntheticProject(projectRoot);
        McpToolGateway gateway = gateway();

        JsonNode indexResult = call(gateway, "index_project", Map.of("projectRoot", projectRoot.toString()));
        awaitSucceeded(gateway, indexResult.path("jobId").asText());
        Map<String, JsonNode> envelopes = Map.ofEntries(
                Map.entry("index_project", indexResult),
                Map.entry("index_status", call(gateway, "index_status", Map.of())),
                Map.entry("diagnostics", call(gateway, "diagnostics", Map.of())),
                Map.entry("list_plugins", call(gateway, "list_plugins", Map.of())),
                Map.entry("list_plugin_tools", call(gateway, "list_plugin_tools", Map.of("pluginId", "missing-plugin"))),
                Map.entry("get_plugin_docs", call(gateway, "get_plugin_docs", Map.of(
                        "pluginId", "missing-plugin",
                        "sectionId", "overview"))),
                Map.entry("quality_report", call(gateway, "quality_report", Map.of(
                        "project_root", projectRoot.toString(),
                        "base_ref", "synthetic-base"))),
                Map.entry("search_artifacts", call(gateway, "search_artifacts", Map.of(
                        // A SINGLE opaque token. `NoSuchSyntheticArtifactToken` was fine while the
                        // analyzer kept it whole, but identifier-aware tokenization splits it into
                        // no/such/synthetic/artifact/token -- several of which DO occur in the
                        // synthetic fixture -- so the "empty result" this contract is about stopped
                        // being empty. One unsplittable nonsense token is empty under either mode.
                        "query", "zzzunmatchabletoken",
                        "maxResults", 8,
                        "maxResponseSize", 65536))),
                Map.entry("get_artifact", call(gateway, "get_artifact", Map.of(
                        "artifactId", "java.class:org.synthetic.trial.NoSuchSyntheticArtifact"))),
                Map.entry("trace_path", call(gateway, "trace_path", Map.of(
                        "fromArtifactId", "java.class:org.synthetic.trial.NoSuchSyntheticArtifact",
                        "toArtifactId", "db.table:catalog=@missing;schema=u:SYNTHETIC_SCHEMA;table=u:NO_SUCH_TABLE"))),
                Map.entry("impact", call(gateway, "impact", Map.of(
                        "artifactId", "java.class:org.synthetic.trial.NoSuchSyntheticArtifact"))),
                Map.entry("explain_related", call(gateway, "explain_related", Map.of(
                        "from", "java.class:org.synthetic.trial.NoSuchSyntheticArtifact"))));

        assertThat(envelopes.keySet()).containsExactlyInAnyOrderElementsOf(EnvelopeConformanceMatrix.TOOLS);
        assertEmptySearchHasActionableHint(envelopes.get("search_artifacts"));
        assertThat(envelopes.get("trace_path").path("diagnostics").get(0).asText())
                .as("empty trace_path should expose the no-path diagnostic")
                .isEqualTo("retrieval.no_path_found");
        envelopes.forEach(this::assertConformsToMatrix);
    }

    @Test
    void syntheticFixtureProducesEveryObservedKindAndLinkType() throws Exception {
        EnvelopeShapeFixtures.SyntheticProject fixture = EnvelopeShapeFixtures.writeSyntheticProject(projectRoot);
        McpToolGateway gateway = gateway();

        JsonNode indexResult = call(gateway, "index_project", Map.of("projectRoot", projectRoot.toString()));
        JsonNode indexed = awaitSucceeded(gateway, indexResult.path("jobId").asText());
        JsonNode summary = indexed.path("validationSummary");

        assertThat(summary.path("artifactKindCounts").fieldNames())
                .toIterable()
                .containsAll(fixture.expectedArtifactKinds());
        assertThat(summary.path("linkTypeCounts").fieldNames())
                .toIterable()
                .containsAll(fixture.expectedLinkTypes());
    }

    @Test
    void syntheticFixtureTriggersTruncationAndCursor() throws Exception {
        EnvelopeShapeFixtures.SyntheticProject fixture = EnvelopeShapeFixtures.writeSyntheticProject(projectRoot);
        McpToolGateway gateway = gateway();
        JsonNode indexResult = call(gateway, "index_project", Map.of("projectRoot", projectRoot.toString()));
        awaitSucceeded(gateway, indexResult.path("jobId").asText());

        JsonNode searchResult = call(gateway, fixture.truncationTool(), Map.of(
                "query", "GeneratedShape",
                "maxResults", 3,
                "maxResponseSize", 512));

        assertThat(fixture.truncationTool()).isEqualTo("search_artifacts");
        assertThat(fixture.cursorTool()).isEqualTo("search_artifacts");
        assertThat(searchResult.path("truncated").booleanValue())
                .as("search_artifacts should report truncation when the result count exceeds maxResults")
                .isTrue();
        assertThat(searchResult.path("continuation").path("cursor").asText())
                .as("search_artifacts continuation cursor")
                .isNotBlank();
        assertThat(searchResult.path("continuation").path("offset").intValue())
                .as("next offset is deterministic after response-size truncation")
                .isEqualTo(1);
    }

    private void assertTracePathAgentEnvelope(JsonNode tracePath, String seedArtifactId) {
        assertThat(tracePath.path("generationId").asText())
                .as("trace_path generationId")
                .isNotBlank();
        assertThat(tracePath.path("data").isArray())
                .as("trace_path data must be an array per schema")
                .isTrue();
        assertThat(tracePath.path("summary").asText())
                .as("trace_path summary")
                .isEqualTo("1 trace path(s), 1 hop(s)");
        // 130: absent ≡ empty (FR-018) — trace_path emits no follow-up handles, so the empty
        // followupHandles array is omitted from the compact payload.
        assertThat(tracePath.path("followupHandles").isMissingNode()
                || tracePath.path("followupHandles").isArray())
                .as("trace_path followupHandles is absent (≡ empty) or an array")
                .isTrue();
        assertThat(tracePath.path("truncated").booleanValue())
                .as("synthetic trace_path result fits in the MCP response budget")
                .isFalse();
        assertThat(tracePath.path("responseSizeBytes").intValue())
                .as("trace_path responseSizeBytes")
                .isGreaterThan(0);
        // trace_path was seeded with from==to==the top "Trial" search result, so the single-hop
        // path begins at that seed artifact. Asserting against the captured seed (rather than a
        // hard-coded id) keeps this envelope-shape contract independent of search ranking — which
        // feature 066 legitimately changed by promoting the affixed TrialEntity above TRIAL_RECORD.
        assertThat(tracePath.path("paths").get(0).get(0).asText())
                .as("legacy trace_path paths remain available inside MCP response")
                .isEqualTo(seedArtifactId);
    }

    private void assertEmptySearchHasActionableHint(JsonNode searchResult) {
        assertThat(searchResult.path("data")).isEmpty();
        assertThat(searchResult.path("refinementHints").isArray())
                .as("empty search_artifacts responses keep the refinement-hint channel")
                .isTrue();
    }

    private void assertConformsToMatrix(String tool, JsonNode envelope) {
        Map<ContractFamily, Expectation> row = EnvelopeConformanceMatrix.CELLS.get(tool);
        assertThat(row).as("matrix row for %s", tool).isNotNull();
        row.forEach((family, expectation) -> {
            boolean present = familyPresent(family, envelope);
            if (expectation == Expectation.M_SCHEMA) {
                assertThat(present)
                        .as("%s must expose schema-required family %s in %s", tool, family, envelope)
                        .isTrue();
            }
            if (expectation == Expectation.NOT_APPLICABLE) {
                assertThat(present)
                        .as("%s must not expose inapplicable family %s in %s", tool, family, envelope)
                        .isFalse();
            }
        });
    }

    private boolean familyPresent(ContractFamily family, JsonNode envelope) {
        return switch (family) {
            case RC -> present(envelope, "responseConfidence");
            case RH -> present(envelope, "refinementHints");
            case SDC -> hasDiagnosticWithPrefix(envelope, "search.");
            case DS -> present(envelope, "diagnosticSummaries")
                    || present(envelope.path("validationSummary"), "diagnosticSummaries");
            case TM -> present(envelope, "truncated") || present(envelope, "truncation")
                    || present(envelope.path("validationSummary"), "truncated")
                    || present(envelope.path("validationSummary"), "truncation");
            case CH -> present(envelope, "continuation");
        };
    }

    private boolean present(JsonNode envelope, String field) {
        JsonNode value = envelope.path(field);
        return !value.isMissingNode() && !value.isNull();
    }

    private boolean hasDiagnosticWithPrefix(JsonNode envelope, String prefix) {
        JsonNode diagnostics = envelope.path("diagnostics");
        if (!diagnostics.isArray()) {
            diagnostics = envelope.path("validationSummary").path("diagnosticCounts");
            if (diagnostics.isObject()) {
                return diagnostics.fieldNames().hasNext()
                        && java.util.stream.StreamSupport.stream(
                                java.util.Spliterators.spliteratorUnknownSize(diagnostics.fieldNames(), 0), false)
                        .anyMatch(code -> code.startsWith(prefix));
            }
            return false;
        }
        for (JsonNode diagnostic : diagnostics) {
            if (diagnostic.isTextual() && diagnostic.textValue().startsWith(prefix)) {
                return true;
            }
            if (diagnostic.path("code").asText("").startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private McpToolGateway gateway() {
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        PluginMetadataTools pluginMetadata = new PluginMetadataTools();
        QualityReportTool qualityReport = new QualityReportTool();
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(descriptor("index_project"), input -> facade.indexProject(Path.of(String.valueOf(input.get("projectRoot")))));
        gateway.registerSearchArtifacts(new SearchArtifactsTool(facade));
        gateway.registerGetArtifact(new GetArtifactTool(facade));
        gateway.register(mcpOnlyDescriptor("list_plugins"), input -> Map.of("plugins", pluginMetadata.pluginSummaries()));
        gateway.register(mcpOnlyDescriptor("list_plugin_tools"),
                input -> Map.of("tools", pluginMetadata.pluginToolSummaries(string(input, "pluginId", ""))));
        gateway.register(mcpOnlyDescriptor("get_plugin_docs"), input -> pluginMetadata.docsResponse(
                string(input, "pluginId", ""),
                string(input, "sectionId", "")).summary());
        gateway.register(mcpOnlyDescriptor("quality_report"), input -> qualityReport.report(
                Path.of(string(input, "projectRoot", string(input, "project_root", ""))),
                string(input, "baseRef", string(input, "base_ref", "synthetic-base"))));
        gateway.register(descriptor("trace_path"), input -> facade.tracePath(
                string(input, "fromArtifactId", string(input, "from", "")),
                string(input, "toArtifactId", string(input, "to", ""))));
        gateway.registerImpact(new ImpactTool(facade));
        ExplainRelatedTool explainRelatedTool = new ExplainRelatedTool(facade);
        gateway.register(explainRelatedTool.descriptor(), input -> {
            Object result = explainRelatedTool.handle(input);
            // Forward-flow (no to) preserves the prior explain_flow record envelope verbatim (the matrix
            // RC/TM families were calibrated on the raw FlowExplanationResult record). The proof-trace
            // (with to) serializes via ExplainRelatedTool.toPayload.
            if (result instanceof io.effective.retrieval.core.runtime.explain.ProofTrace trace) {
                return ExplainRelatedTool.toPayload(trace);
            }
            return result;
        });
        gateway.register(descriptor("index_status"), input -> facade.indexStatus());
        gateway.register(descriptor("diagnostics"), input -> Map.of(
                "recoveryHintTypes", new DiagnosticsTool().recoveryHintTypes()));
        return gateway;
    }

    private PluginToolDescriptor descriptor(String name) {
        return new PluginToolDescriptor(name, "Core MCP entrypoint tool " + name,
                "mcp/tools/" + name + ".schema.json", "mcp/tools/" + name + ".schema.json",
                65_536, "FAST", java.util.List.of(), java.util.List.of("mcp-entrypoint"), "SUPPORTED", "");
    }

    private PluginToolDescriptor mcpOnlyDescriptor(String name) {
        return new PluginToolDescriptor(name, "Core MCP entrypoint tool " + name,
                "mcp/tools/" + name + ".schema.json", "mcp/tools/" + name + ".schema.json",
                65_536, "FAST", java.util.List.of(), java.util.List.of("mcp-entrypoint"), "MCP_ONLY",
                "No CLI equivalent in feature 034 MCP tool-surface reconciliation.");
    }

    private JsonNode call(McpToolGateway gateway, String name, Map<String, Object> arguments) throws Exception {
        String body = JSON.writeValueAsString(Map.of(
                "jsonrpc", "2.0",
                "id", name,
                "method", "tools/call",
                "params", Map.of("name", name, "arguments", arguments)));
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream in = new ByteArrayInputStream(
                ("Content-Length: " + payload.length + "\r\n\r\n" + body).getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int exit = McpServerMain.serve(in, out, new PrintStream(OutputStream.nullOutputStream()), gateway);
        assertThat(exit).isZero();
        String framed = out.toString(StandardCharsets.UTF_8);
        String json = framed.substring(framed.indexOf("\r\n\r\n") + 4);
        JsonNode response = JSON.readTree(json);
        assertThat(response.path("error").isMissingNode())
                .as("%s call should not return JSON-RPC error: %s", name, response)
                .isTrue();
        JsonNode content = response.path("result").path("content");
        assertThat(content.get(0).path("type").textValue())
                .as("%s result.content[0].type must be 'text'", name)
                .isEqualTo("text");
        String text = content.get(0).path("text").textValue();
        java.util.Objects.requireNonNull(text, "result.content[0].text is null for tool: " + name);
        return JSON.readTree(text);
    }

    private JsonNode awaitSucceeded(McpToolGateway gateway, String jobId) throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            JsonNode status = call(gateway, "index_status", Map.of());
            if ("SUCCEEDED".equals(status.path("state").asText())) {
                assertThat(status.path("jobId").asText()).isEqualTo(jobId);
                return status;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for SUCCEEDED");
    }

    private static String string(Map<String, Object> input, String key, String fallback) {
        Object value = input == null ? null : input.get(key);
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value);
    }
}
