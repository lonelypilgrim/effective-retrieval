package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 134: MCP {@code index_status} is concise by default (status scalars + diagnosticCount +
 * a compact {@code summaryCounts}), with the heavy {@code diagnostics[]} + {@code validationSummary}
 * behind {@code verbose:true}. The bulk-diagnostics fixture makes the verbose payload large so the
 * size-reduction assertion is non-vacuous.
 */
class IndexStatusConciseProjectionTest {
    @TempDir
    Path projectRoot;

    private McpToolGateway indexedGateway() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("mod"));
        write(projectRoot.resolve("mod/pom.xml"), pom());
        write(projectRoot.resolve("mod/src/main/java/Subject.java"), "class Subject {}");
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new BulkPlugin())), true);
        JsonNode submitted = McpEntrypointFixture.toolCallContent(response(gateway,
                """
                {"jsonrpc":"2.0","id":"i","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"reindex","projectRoot":"%s"}}}
                """.formatted(projectRoot.toString().replace("\\", "\\\\"))));
        awaitSucceeded(gateway, submitted.path("jobId").textValue());
        return gateway;
    }

    private JsonNode status(McpToolGateway gateway, String args) throws Exception {
        // Feature 176: index_status → manage_project_index action=inspect. Merge the action into the
        // caller's argument object ("{}" → {"action":"inspect"}; "{...}" → {"action":"inspect",...}).
        String merged = args.trim().equals("{}")
                ? "{\"action\":\"inspect\"}"
                : "{\"action\":\"inspect\"," + args.trim().substring(1);
        return McpEntrypointFixture.toolCallContent(response(gateway,
                """
                {"jsonrpc":"2.0","id":"s","method":"tools/call","params":{"name":"manage_project_index","arguments":%s}}
                """.formatted(merged)));
    }

    @Test
    void conciseDefaultOmitsHeavyDetailAndIncludesSummaryCounts() throws Exception {
        JsonNode concise = status(indexedGateway(), "{}");

        assertThat(concise.path("state").textValue()).isEqualTo("SUCCEEDED");
        assertThat(concise.path("freshness").textValue()).isEqualTo("FRESH");
        assertThat(concise.path("artifactGenerationId").textValue()).startsWith("generation-");
        assertThat(concise.has("diagnosticCount")).isTrue();
        assertThat(concise.has("summaryCounts")).isTrue();
        // Heavy detail is omitted by default.
        assertThat(concise.has("diagnostics")).isFalse();
        assertThat(concise.has("validationSummary")).isFalse();
        // summaryCounts carries the scalar counts.
        JsonNode counts = concise.path("summaryCounts");
        assertThat(counts.path("artifactCount").intValue()).isEqualTo(1);
        assertThat(counts.has("artifactKindCount")).isTrue();
        assertThat(counts.has("generatedLinkCount")).isTrue();
        assertThat(counts.has("elapsedMillis")).isTrue();
        assertThat(counts.has("activePluginCount")).isTrue();
        assertThat(counts.path("truncated").isBoolean()).isTrue();
    }

    @Test
    void verboseRestoresFullDiagnosticsAndValidationSummary() throws Exception {
        JsonNode verbose = status(indexedGateway(), "{\"verbose\":true}");

        assertThat(verbose.has("diagnostics")).isTrue();
        assertThat(verbose.has("validationSummary")).isTrue();
        assertThat(verbose.path("validationSummary").path("artifactCount").intValue()).isEqualTo(1);
        // The cap (30) ERROR/WARN samples are present (INFO filtered out); summaryCounts is NOT in verbose.
        assertThat(verbose.path("diagnostics").size()).isGreaterThan(0);
        assertThat(verbose.has("summaryCounts")).isFalse();
    }

    @Test
    void summaryCountsMatchTheVerboseValidationSummary() throws Exception {
        McpToolGateway gateway = indexedGateway();
        JsonNode concise = status(gateway, "{}");
        JsonNode verbose = status(gateway, "{\"verbose\":true}");
        JsonNode vs = verbose.path("validationSummary");

        assertThat(concise.path("summaryCounts").path("artifactCount").intValue())
                .isEqualTo(vs.path("artifactCount").intValue());
        assertThat(concise.path("summaryCounts").path("artifactKindCount").intValue())
                .isEqualTo(vs.path("artifactKindCounts").size());
        assertThat(concise.path("summaryCounts").path("generatedLinkCount").intValue())
                .isEqualTo(vs.path("generatedLinkCount").intValue());
        assertThat(concise.path("summaryCounts").path("activePluginCount").intValue())
                .isEqualTo(vs.path("activePlugins").size());
    }

    @Test
    void conciseIsAtLeast60PercentSmallerThanVerbose() throws Exception {
        McpToolGateway gateway = indexedGateway();
        int conciseLen = status(gateway, "{}").toString().length();
        int verboseLen = status(gateway, "{\"verbose\":true}").toString().length();
        assertThat((double) conciseLen).isLessThanOrEqualTo(0.40 * verboseLen);
    }

    @Test
    void notIndexedStatusIsConciseWithNoSummaryCounts() throws Exception {
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new BulkPlugin())), true);
        JsonNode concise = status(gateway, "{}");

        assertThat(concise.path("state").textValue()).isEqualTo("NOT_INDEXED");
        assertThat(concise.has("diagnostics")).isFalse();
        assertThat(concise.has("validationSummary")).isFalse();
        // No terminal summary ⇒ summaryCounts is null and stripped from the compact wire payload.
        assertThat(concise.path("summaryCounts").isMissingNode() || concise.path("summaryCounts").isNull()).isTrue();
        assertThat(concise.has("diagnosticCount")).isTrue();
    }

    @Test
    void conciseDefaultIsDeterministic() throws Exception {
        McpToolGateway gateway = indexedGateway();
        assertThat(status(gateway, "{}").toString()).isEqualTo(status(gateway, "{}").toString());
    }

    // --- helpers ---

    private JsonNode response(McpToolGateway gateway, String json) throws Exception {
        return McpEntrypointFixture.responses(McpEntrypointFixture.invoke(
                gateway, McpEntrypointFixture.frame(json)).stdout()).get(0);
    }

    private void awaitSucceeded(McpToolGateway gateway, String jobId) throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            JsonNode s = status(gateway, "{}");
            if ("SUCCEEDED".equals(s.path("state").textValue())) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for SUCCEEDED");
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private String pom(String... modules) {
        StringBuilder xml = new StringBuilder("<project><modelVersion>4.0.0</modelVersion><packaging>pom</packaging><modules>");
        for (String module : modules) {
            xml.append("<module>").append(module).append("</module>");
        }
        return xml.append("</modules></project>").toString();
    }

    /** Emits 25 ERROR + 25 WARN + 500 INFO diagnostics so the verbose payload is realistically large. */
    private static final class BulkPlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("bulk", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                IntStream.range(0, 25).forEach(i -> context.emit(new Diagnostic("bulk.error_" + i,
                        DiagnosticSeverity.ERROR, "Synthetic ERROR " + i, List.of(), null, List.of(),
                        "fix it", "bulk-gen", "bulk")));
                IntStream.range(0, 25).forEach(i -> context.emit(new Diagnostic("bulk.warn_" + i,
                        DiagnosticSeverity.WARN, "Synthetic WARN " + i, List.of(), null, List.of(),
                        "fix it", "bulk-gen", "bulk")));
                IntStream.range(0, 500).forEach(i -> context.emit(new Diagnostic("bulk.info_" + i,
                        DiagnosticSeverity.INFO, "Synthetic INFO " + i, List.of(), null, List.of(),
                        "ignore", "bulk-gen", "bulk")));
                return List.of(new Artifact("java.class:mod.Subject", "java.class", "mod", "Subject",
                        "mod.Subject", "Subject", "Subject", "mod/src/main/java/Subject.java:L1-L1", Map.of(),
                        "bulk", "bulk-generation", List.of(new Evidence("bulk",
                        "mod/src/main/java/Subject.java", 1, 1, "class Subject", "fixture", Confidence.EXACT))));
            });
        }
    }
}
