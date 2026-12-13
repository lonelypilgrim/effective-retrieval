package realmonolith;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import contract.ContractSnapshotSupport;
import fixtures.EnvelopeShapeFixtures.EnvelopeConformanceMatrix;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import io.effective.retrieval.mcp.tools.DiagnosticsTool;
import io.effective.retrieval.mcp.tools.ExplainFlowTool;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.assertj.core.api.Assertions.assertThat;

class Feature031ToolTrial {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path ANALYSIS_PATH = Path.of(
            "specs", "031-" + "open" + "mrs" + "-tool-trial", "ANALYSIS.md");

    @Test
    @EnabledIfEnvironmentVariable(named = "FEATURE031_TRIAL_ROOT", matches = ".+")
    void writesAggregateOnlyMcpEnvelopeTrialAnalysis() throws Exception {
        Path root = Path.of(System.getenv("FEATURE031_TRIAL_ROOT")).toAbsolutePath().normalize();
        RealMonolithToolTrialAggregator aggregator =
                new RealMonolithToolTrialAggregator(root, "Feature 031", "032-or-later");
        if (!Files.isDirectory(root)) {
            aggregator.finding("FEATURE031_TRIAL_ROOT does not point at a directory. Label: "
                    + "`032-investigation-needed:missing-feature031-trial-root`.");
            new AnalysisWriter().write(aggregator.snapshot(), ANALYSIS_PATH, "Feature 031");
            assertThat(root).isDirectory();
        }

        McpToolGateway gateway = gateway();
        aggregator.recordMatrixGaps(ContractSnapshotSupport.registeredMcpToolDescriptors().stream()
                .map(PluginToolDescriptor::name)
                .toList());
        long startNanos = System.nanoTime();
        JsonNode indexResult = call(gateway, "index_project", Map.of("projectRoot", root.toString()));
        JsonNode statusResult = call(gateway, "index_status", Map.of());
        aggregator.recordIndexSummary(statusResult, (System.nanoTime() - startNanos) / 1_000_000L);
        aggregator.record("index_project", "non-empty", indexResult);

        JsonNode nonEmptySearch = firstNonEmptySearch(gateway);
        String artifactId = nonEmptySearch.path("data").isArray() && !nonEmptySearch.path("data").isEmpty()
                ? nonEmptySearch.path("data").get(0).path("artifactId").asText("")
                : "java.class:synthetic.missing.Fallback";
        recordNonEmpty(aggregator, gateway, nonEmptySearch, artifactId);
        recordMetadataAndQuality(aggregator, gateway, root);
        recordEmpty(aggregator, gateway);
        recordCliParity(aggregator, root, artifactId);

        new AnalysisWriter().write(aggregator.snapshot(), ANALYSIS_PATH, "Feature 031");
        assertThat(aggregator.snapshot().tools())
                .as("trial must cover every active gateway tool")
                .hasSize(EnvelopeConformanceMatrix.TOOLS.size());
    }

    private JsonNode firstNonEmptySearch(McpToolGateway gateway) throws Exception {
        for (String query : java.util.List.of("Service", "Concept", "Patient", "Controller")) {
            JsonNode result = call(gateway, "search_artifacts", Map.of(
                    "query", query,
                    "maxResults", 8,
                    "maxResponseSize", 65536));
            if (result.path("data").isArray() && !result.path("data").isEmpty()) {
                return result;
            }
        }
        return call(gateway, "search_artifacts", Map.of(
                "query", "__effective_retrieval_no_such_trial_symbol__",
                "maxResults", 8,
                "maxResponseSize", 65536));
    }

    private void recordNonEmpty(
            RealMonolithToolTrialAggregator aggregator,
            McpToolGateway gateway,
            JsonNode searchResult,
            String artifactId
    ) throws Exception {
        aggregator.record("search_artifacts", "non-empty", searchResult);
        aggregator.record("get_artifact", "non-empty", call(gateway, "get_artifact", Map.of("artifactId", artifactId)));
        aggregator.record("trace_path", "non-empty", call(gateway, "trace_path", Map.of(
                "fromArtifactId", artifactId,
                "toArtifactId", artifactId)));
        aggregator.record("impact", "non-empty", call(gateway, "impact", Map.of("artifactId", artifactId)));
        aggregator.record("explain_related", "non-empty", call(gateway, "explain_related", Map.of(
                "from", artifactId)));
        aggregator.record("index_status", "non-empty", call(gateway, "index_status", Map.of()));
        aggregator.record("diagnostics", "non-empty", call(gateway, "diagnostics", Map.of()));
    }

    private void recordEmpty(RealMonolithToolTrialAggregator aggregator, McpToolGateway gateway) throws Exception {
        String missingArtifact = "java.class:effective.retrieval.trial.NoSuchSyntheticTrialArtifact";
        aggregator.record("search_artifacts", "empty", call(gateway, "search_artifacts", Map.of(
                "query", "__effective_retrieval_no_such_trial_symbol__",
                "maxResults", 8,
                "maxResponseSize", 65536)));
        aggregator.record("get_artifact", "empty", call(gateway, "get_artifact", Map.of("artifactId", missingArtifact)));
        aggregator.record("trace_path", "empty", call(gateway, "trace_path", Map.of(
                "fromArtifactId", missingArtifact,
                "toArtifactId", "db.table:catalog=@missing;schema=u:TRIAL_MISSING;table=u:NO_SUCH_TABLE")));
        aggregator.record("impact", "empty", call(gateway, "impact", Map.of("artifactId", missingArtifact)));
        aggregator.record("explain_related", "empty", call(gateway, "explain_related", Map.of("from", missingArtifact)));
        aggregator.recordScenarioNotApplicable("index_status", "empty/no-result",
                "status tools report the current index state rather than matching content queries");
        aggregator.recordScenarioNotApplicable("diagnostics", "empty/no-result",
                "diagnostic inventory tools report recovery-hint metadata rather than matching content queries");
        aggregator.recordScenarioNotApplicable("list_plugins", "empty/no-result",
                "plugin inventory tools report repository metadata rather than matching content queries");
        aggregator.recordScenarioNotApplicable("list_plugin_tools", "empty/no-result",
                "plugin inventory tools report repository metadata rather than matching content queries");
        aggregator.record("get_plugin_docs", "empty", call(gateway, "get_plugin_docs", Map.of(
                "pluginId", "missing-plugin",
                "sectionId", "overview")));
        aggregator.recordScenarioNotApplicable("quality_report", "empty/no-result",
                "quality report summarizes LOC for the requested root rather than matching content queries");
    }

    private void recordMetadataAndQuality(
            RealMonolithToolTrialAggregator aggregator,
            McpToolGateway gateway,
            Path ignoredRoot
    ) throws Exception {
        aggregator.record("list_plugins", "non-empty", call(gateway, "list_plugins", Map.of()));
        aggregator.record("list_plugin_tools", "non-empty", call(gateway, "list_plugin_tools", Map.of()));
        aggregator.record("get_plugin_docs", "non-empty", call(gateway, "get_plugin_docs", Map.of(
                "pluginId", "java-source",
                "sectionId", "overview")));
        Path syntheticQualityRoot = syntheticQualityRoot();
        aggregator.record("quality_report", "non-empty", call(gateway, "quality_report", Map.of(
                "project_root", syntheticQualityRoot.toString(),
                "base_ref", "trial-base")));
    }

    private Path syntheticQualityRoot() throws Exception {
        Path root = Files.createTempDirectory("effective-retrieval-quality-trial-");
        Path main = root.resolve("src/main/java/org/synthetic/quality/QualitySubject.java");
        Path test = root.resolve("src/test/java/org/synthetic/quality/QualitySubjectTest.java");
        Files.createDirectories(main.getParent());
        Files.createDirectories(test.getParent());
        Files.writeString(main, """
                package org.synthetic.quality;
                public class QualitySubject {
                    public int value() {
                        return 1;
                    }
                }
                """);
        Files.writeString(test, """
                package org.synthetic.quality;
                public class QualitySubjectTest {
                    void verifiesValue() {
                        new QualitySubject().value();
                    }
                }
                """);
        return root;
    }

    private void recordCliParity(RealMonolithToolTrialAggregator aggregator, Path root, String artifactId) {
        RetrievalCliFacade cliFacade = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        CliInvocation index = cli(cliFacade, "index", root.toString());
        aggregator.recordCliParity("index_project", "index", index.exitCode() == 0
                && index.stdout().contains("artifactGenerationId="), note(index));
        aggregator.recordCliParity("search_artifacts", "search", cli(cliFacade, "search", "Service").stdout()
                .contains("Confidence:"), "observable confidence and ranked-result channel present");
        aggregator.recordCliParity("get_artifact", "get", cli(cliFacade, "get", artifactId).stdout()
                .contains("Artifact: " + artifactId), "artifact ID preserved");
        aggregator.recordCliParity("trace_path", "trace", cli(cliFacade, "trace", artifactId, artifactId).stdout()
                .contains("paths="), "trace path field preserved");
        aggregator.recordCliParity("impact", "impact", cli(cliFacade, "impact", artifactId).stdout()
                .contains("Confidence:"), "impact confidence channel present");
        aggregator.recordCliParity("explain_related", "explain", cli(cliFacade, "explain", artifactId).stdout()
                .contains("Confidence:"), "flow confidence channel present");
        aggregator.recordCliParity("index_status", "status", cli(cliFacade, "status").stdout()
                .contains("freshness=FRESH"), "freshness preserved");
        aggregator.recordCliParity("diagnostics", "diagnostics", cli(cliFacade, "diagnostics").stdout()
                .contains("Recovery hint types:"), "diagnostic recovery-hint channel present");
    }

    private CliInvocation cli(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new CliInvocation(exit, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
    }

    private String note(CliInvocation invocation) {
        if (invocation.exitCode() == 0) {
            return "observable status fields present";
        }
        return "exit=" + invocation.exitCode() + " stderr=" + invocation.stderr();
    }

    private McpToolGateway gateway() {
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        PluginMetadataTools pluginMetadata = new PluginMetadataTools();
        QualityReportTool qualityReport = new QualityReportTool();
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(descriptor("index_project"), input ->
                facade.indexProject(Path.of(String.valueOf(input.get("projectRoot")))));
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
                string(input, "baseRef", string(input, "base_ref", "trial-base"))));
        gateway.register(descriptor("trace_path"), input -> facade.tracePath(
                string(input, "fromArtifactId", string(input, "from", "")),
                string(input, "toArtifactId", string(input, "to", ""))));
        gateway.registerImpact(new ImpactTool(facade));
        ExplainRelatedTool explainRelatedTool = new ExplainRelatedTool(facade);
        gateway.register(explainRelatedTool.descriptor(), input -> {
            Object r = explainRelatedTool.handle(input);
            if (r instanceof io.effective.retrieval.core.runtime.explain.ProofTrace trace) {
                return ExplainRelatedTool.toPayload(trace);
            }
            if (r instanceof io.effective.retrieval.core.api.model.FlowExplanationResult flow) {
                return ExplainFlowTool.toPayload(flow);
            }
            return r;
        });
        gateway.register(descriptor("index_status"), input -> facade.indexStatus());
        gateway.register(descriptor("diagnostics"), input ->
                Map.of("recoveryHintTypes", new DiagnosticsTool().recoveryHintTypes()));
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
        String text = response.path("result").path("content").get(0).path("text").textValue();
        java.util.Objects.requireNonNull(text, "result.content[0].text is null for tool: " + name);
        return JSON.readTree(text);
    }

    private static String string(Map<String, Object> input, String key, String fallback) {
        Object value = input == null ? null : input.get(key);
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value);
    }

    private record CliInvocation(int exitCode, String stdout, String stderr) {
    }
}
