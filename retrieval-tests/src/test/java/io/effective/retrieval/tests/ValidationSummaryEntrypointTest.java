package io.effective.retrieval.tests;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class ValidationSummaryEntrypointTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void cliIndexOutputExposesBoundedValidationSummaryWithoutSyntheticSecrets() throws Exception {
        RuntimeEntrypointFixture fixture = syntheticProject(tempDir.resolve("cli-summary"));
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new SummaryFixturePlugin())));
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        // 126: use --format plain for the text rendering with validationSummary (default is now JSON)
        int exitCode = JavaRetrievalCli.execute(
                new String[] {"index", fixture.projectRoot().toString(), "--format", "plain"}, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));

        String output = stdout.toString(StandardCharsets.UTF_8);
        assertThat(exitCode).isZero();
        assertThat(stderr.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(output)
                .contains("validationSummary=")
                .contains("generationId=generation-")
                .contains("artifactGenerationId=generation-")
                .contains("graphGenerationId=generation-")
                .contains("freshness=CURRENT")
                .contains("elapsedMillis=")
                .contains("artifactKindCounts={java.class:1}")
                .contains("linkTypeCounts={}")
                // Feature 157 (FR-010): a first index has no fact cache → the named
                // index.incremental_fallback INFO is added (reason=no_cache).
                .contains("diagnosticCounts={index.incremental_fallback:1|profile.source_root_inferred:1|role.classification_unknown:1|summary.fixture_warning:1}")
                .contains("pluginStatuses=[summary-fixture:0.1.0:COMPLETED:1:0:2]")
                .contains("rootOriginCounts={maven-inferred:1}")
                .contains("truncation={maxItems=100;originalItems=0;returnedItems=0;omittedItems=0;reason=null}")
                .contains("followUpHints=[Use index_status to compare artifact and graph freshness.]")
                .contains("artifactCount=1")
                .contains("generatedLinkCount=0")
                .contains("graphLinkCount=0")
                .contains("droppedLinkCount=0")
                .contains("activePlugins=[summary-fixture]")
                .contains("truncated=false")
                .doesNotContain("synthetic-secret-token")
                .doesNotContain("PRIVATE KEY");
    }

    @Test
    void mcpIndexProjectResultExposesFullValidationSummaryContract() throws Exception {
        RuntimeEntrypointFixture fixture = syntheticProject(tempDir.resolve("mcp-summary"));
        McpToolGateway gateway = gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new SummaryFixturePlugin())));

        JsonNode result = toolCallContent(gateway, """
                {"jsonrpc":"2.0","id":"index","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"reindex","projectRoot":"%s"}}}
                """.formatted(fixture.projectRoot().toString().replace("\\", "\\\\")));
        JsonNode indexed = awaitSucceeded(gateway, result.path("jobId").asText());

        JsonNode summary = indexed.path("validationSummary");
        // 130: absent ≡ null/empty (FR-018) — for this single-class fixture with zero links the
        // null linkCountReason, empty linkTypeCounts {} and empty diagnosticSummaries [] are omitted
        // from the compact payload. The surviving fields keep insertion order.
        assertThat(fieldNames(summary)).containsExactly(
                "generationId",
                "artifactGenerationId",
                "graphGenerationId",
                "freshness",
                "elapsedMillis",
                "activePlugins",
                "artifactCount",
                "artifactKindCounts",
                "generatedLinkCount",
                "graphLinkCount",
                "droppedLinkCount",
                "diagnosticCounts",
                "pluginStatuses",
                "rootOriginCounts",
                "truncated",
                "truncation",
                "followUpHints");
        assertThat(summary.path("generationId").textValue()).startsWith("generation-");
        assertThat(summary.path("artifactGenerationId").textValue()).isEqualTo(summary.path("generationId").textValue());
        assertThat(summary.path("graphGenerationId").textValue()).isEqualTo(summary.path("generationId").textValue());
        assertThat(summary.path("freshness").textValue()).isEqualTo("CURRENT");
        assertThat(summary.path("elapsedMillis").longValue()).isGreaterThanOrEqualTo(0);
        assertThat(summary.path("activePlugins")).hasSize(1);
        assertThat(summary.path("activePlugins").get(0).textValue()).isEqualTo("summary-fixture");
        assertThat(summary.path("artifactCount").intValue()).isEqualTo(1);
        assertThat(summary.path("artifactKindCounts").path("java.class").intValue()).isEqualTo(1);
        assertThat(summary.path("generatedLinkCount").intValue()).isZero();
        assertThat(summary.path("graphLinkCount").intValue()).isZero();
        assertThat(summary.path("droppedLinkCount").intValue()).isZero();
        assertThat(summary.path("diagnosticCounts").path("profile.source_root_inferred").intValue()).isEqualTo(1);
        assertThat(summary.path("diagnosticCounts").path("role.classification_unknown").intValue()).isEqualTo(1);
        assertThat(summary.path("diagnosticCounts").path("summary.fixture_warning").intValue()).isEqualTo(1);
        assertThat(summary.path("diagnosticSummaries")).isEmpty();
        assertThat(summary.path("pluginStatuses")).hasSize(1);
        JsonNode pluginStatus = summary.path("pluginStatuses").get(0);
        assertThat(fieldNames(pluginStatus)).containsExactly("pluginId", "version", "runStatus", "artifactCount",
                "linkCount", "diagnosticCount");
        assertThat(pluginStatus.path("pluginId").textValue()).isEqualTo("summary-fixture");
        assertThat(pluginStatus.path("version").textValue()).isEqualTo("0.1.0");
        assertThat(pluginStatus.path("runStatus").textValue()).isEqualTo("COMPLETED");
        assertThat(pluginStatus.path("artifactCount").intValue()).isEqualTo(1);
        assertThat(pluginStatus.path("linkCount").intValue()).isZero();
        assertThat(pluginStatus.path("diagnosticCount").intValue()).isEqualTo(2);
        assertThat(summary.path("rootOriginCounts").path("maven-inferred").intValue()).isEqualTo(1);
        assertThat(summary.path("truncated").booleanValue()).isFalse();
        // 130: truncation.reason is null here (no truncation) and is omitted; the four numeric
        // fields (including the preserved 0s) remain in insertion order.
        assertThat(fieldNames(summary.path("truncation"))).containsExactly("maxItems", "originalItems",
                "returnedItems", "omittedItems");
        assertThat(summary.path("truncation").path("maxItems").intValue()).isEqualTo(100);
        assertThat(summary.path("truncation").path("originalItems").intValue()).isZero();
        assertThat(summary.path("truncation").path("returnedItems").intValue()).isZero();
        assertThat(summary.path("truncation").path("omittedItems").intValue()).isZero();
        assertThat(summary.path("truncation").path("reason").isMissingNode()
                || summary.path("truncation").path("reason").isNull()).isTrue();
        assertThat(summary.path("followUpHints")).hasSize(1);
        assertThat(summary.path("followUpHints").get(0).textValue())
                .isEqualTo("Use index_status to compare artifact and graph freshness.");
        // FR-009: INFO-severity diagnostics are filtered from the payload;
        // only WARN/ERROR entries are retained. SummaryFixturePlugin emits 1 WARN + 2 INFO from framework.
        assertThat(indexed.path("diagnostics")).hasSize(1);
        assertThat(indexed.path("diagnosticCount").intValue()).isGreaterThanOrEqualTo(3);
        JsonNode fixtureDiagnostic = StreamSupport.stream(indexed.path("diagnostics").spliterator(), false)
                .filter(diagnostic -> "summary.fixture_warning".equals(diagnostic.path("code").asText()))
                .findFirst()
                .orElseThrow();
        assertThat(fieldNames(fixtureDiagnostic)).containsExactly("code", "severity", "message",
                "affectedArtifactIds", "sourceLocation", "recommendedAction", "generationId", "producer");
        assertThat(fixtureDiagnostic.path("code").asText()).isEqualTo("summary.fixture_warning");
        assertThat(fixtureDiagnostic.path("severity").asText()).isEqualTo("WARN");
        assertThat(fixtureDiagnostic.path("message").asText()).isEqualTo("Synthetic fixture warning.");
        assertThat(fixtureDiagnostic.path("affectedArtifactIds")).hasSize(1);
        assertThat(fixtureDiagnostic.path("sourceLocation").asText())
                .isEqualTo("summary-module/src/main/java/SummaryEndpoint.java:L1-L1");
        assertThat(fixtureDiagnostic.path("recommendedAction").asText()).isEqualTo("Review synthetic fixture.");
        assertThat(fixtureDiagnostic.path("producer").asText()).isEqualTo("summary-fixture");
        assertThat(indexed.toString())
                .doesNotContain("evidence")
                .doesNotContain("details")
                .doesNotContain("synthetic-secret-token")
                .doesNotContain("PRIVATE KEY");
    }

    @Test
    void cliAndMcpExposeGradleAndComponentRootOriginCountsInValidationSummary() throws Exception {
        RuntimeEntrypointFixture cliFixture = syntheticMultiLayoutProject(tempDir.resolve("cli-gradle-component-summary"));
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new SummaryFixturePlugin())));
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        // 126: use --format plain for the text rendering with rootOriginCounts
        int exitCode = JavaRetrievalCli.execute(
                new String[] {"index", cliFixture.projectRoot().toString(), "--format", "plain"}, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));

        assertThat(exitCode).isZero();
        assertThat(stderr.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(stdout.toString(StandardCharsets.UTF_8))
                .contains("rootOriginCounts={component-inferred:1|gradle-inferred:1}")
                .doesNotContain("synthetic-secret-token")
                .doesNotContain("PRIVATE KEY");

        RuntimeEntrypointFixture mcpFixture = syntheticMultiLayoutProject(tempDir.resolve("mcp-gradle-component-summary"));
        McpToolGateway gateway = gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new SummaryFixturePlugin())));

        JsonNode result = toolCallContent(gateway, """
                {"jsonrpc":"2.0","id":"index","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"reindex","projectRoot":"%s"}}}
                """.formatted(mcpFixture.projectRoot().toString().replace("\\", "\\\\")));
        JsonNode indexed = awaitSucceeded(gateway, result.path("jobId").asText());

        JsonNode rootOriginCounts = indexed.path("validationSummary").path("rootOriginCounts");
        assertThat(rootOriginCounts.path("gradle-inferred").intValue()).isEqualTo(1);
        assertThat(rootOriginCounts.path("component-inferred").intValue()).isEqualTo(1);
        assertThat(indexed.toString())
                .doesNotContain("gradle-summary/src/main/java/SummaryEndpoint.java")
                .doesNotContain("framework/summary/src/main/java/SummaryComponent.java")
                .doesNotContain("synthetic-secret-token")
                .doesNotContain("PRIVATE KEY");
    }

    private RuntimeEntrypointFixture syntheticProject(Path projectRoot) throws Exception {
        RuntimeEntrypointFixture fixture = RuntimeEntrypointFixture.at(projectRoot);
        fixture.writeFile("pom.xml", pom("summary-module"));
        fixture.writeFile("summary-module/pom.xml", pom());
        fixture.writeFile("summary-module/src/main/java/SummaryEndpoint.java",
                "class SummaryEndpoint { String password = \"synthetic-secret-token\"; }");
        return fixture;
    }

    private RuntimeEntrypointFixture syntheticMultiLayoutProject(Path projectRoot) throws Exception {
        RuntimeEntrypointFixture fixture = RuntimeEntrypointFixture.at(projectRoot);
        fixture.writeFile("settings.gradle", """
                include "gradle-summary"
                """);
        fixture.writeFile("gradle-summary/src/main/java/SummaryEndpoint.java",
                "class SummaryEndpoint { String password = \"synthetic-secret-token\"; }");
        fixture.writeFile("framework/summary/src/main/java/SummaryComponent.java",
                "class SummaryComponent {}");
        return fixture;
    }

    /**
     * Feature 120 (G2): strips at-most-one {@code MCP serve loop exited (...)} shutdown-diagnostic line and
     * returns the remaining stderr. Throws if more than one shutdown line appears.
     */
    private static String stderrWithoutShutdownDiagnostic(String stderr) {
        List<String> remainder = new java.util.ArrayList<>();
        int shutdownLines = 0;
        for (String line : stderr.split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            if (line.startsWith("MCP serve loop exited (")) {
                shutdownLines++;
            } else {
                remainder.add(line);
            }
        }
        if (shutdownLines > 1) {
            throw new AssertionError("expected at most one shutdown-diagnostic line, saw " + shutdownLines
                    + ": " + stderr);
        }
        return String.join("\n", remainder);
    }

    private JsonNode response(McpToolGateway gateway, String json) throws Exception {
        String frame = "Content-Length: " + json.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + json;
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = McpServerMain.serve(
                new ByteArrayInputStream(frame.getBytes(StandardCharsets.UTF_8)),
                stdout,
                new PrintStream(stderr, true, StandardCharsets.UTF_8),
                gateway);
        assertThat(exitCode).isZero();
        // Feature 120 (G2): each serve invocation ends in EOF and now emits exactly one low-noise STDERR
        // shutdown-diagnostic line. Assert the ONLY stderr content is that single shutdown line (no other
        // noise); stdout framing is unchanged.
        assertThat(stderrWithoutShutdownDiagnostic(stderr.toString(StandardCharsets.UTF_8))).isEmpty();
        String output = stdout.toString(StandardCharsets.UTF_8);
        int headerEnd = output.indexOf("\r\n\r\n");
        int bodyStart = headerEnd + 4;
        int contentLength = Integer.parseInt(output.substring("Content-Length: ".length(), headerEnd).trim());
        return JSON.readTree(output.substring(bodyStart, bodyStart + contentLength));
    }

    private JsonNode toolCallContent(McpToolGateway gateway, String json) throws Exception {
        JsonNode raw = response(gateway, json);
        String text = raw.path("result").path("content").get(0).path("text").textValue();
        java.util.Objects.requireNonNull(text, "result.content[0].text is null in: " + raw);
        return JSON.readTree(text);
    }

    private JsonNode awaitSucceeded(McpToolGateway gateway, String jobId) throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            // Feature 134: these tests read the full validationSummary from the index_status poll, which is
            // now behind verbose=true (the concise default emits diagnosticCount + summaryCounts only).
            JsonNode status = toolCallContent(gateway, """
                    {"jsonrpc":"2.0","id":"status","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"inspect","verbose":true}}}
                    """);
            if ("SUCCEEDED".equals(status.path("state").asText())) {
                assertThat(status.path("jobId").asText()).isEqualTo(jobId);
                return status;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for SUCCEEDED");
    }

    private McpToolGateway gatewayWithRuntimeFactory(RetrievalRuntimeFactory factory) throws Exception {
        // Feature 177: Advanced-tier gateway (this test invokes manage_project_index, an Advanced tool).
        Method method = McpServerMain.class.getDeclaredMethod("gatewayWithRuntimeFactory",
                RetrievalRuntimeFactory.class, boolean.class);
        method.setAccessible(true);
        return (McpToolGateway) method.invoke(null, factory, true);
    }

    private List<String> fieldNames(JsonNode node) {
        Iterator<String> names = node.fieldNames();
        java.util.ArrayList<String> fields = new java.util.ArrayList<>();
        while (names.hasNext()) {
            fields.add(names.next());
        }
        return fields;
    }

    private String pom(String... modules) {
        StringBuilder xml = new StringBuilder("""
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                """);
        for (String module : modules) {
            xml.append("    <module>").append(module).append("</module>\n");
        }
        xml.append("""
                  </modules>
                </project>
                """);
        return xml.toString();
    }

    private static final class SummaryFixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("summary-fixture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                Evidence secretEvidence = new Evidence("summary-fixture",
                        "summary-module/src/main/java/SummaryEndpoint.java", 1, 1,
                        "synthetic-secret-token PRIVATE KEY", "fixture", Confidence.EXACT);
                context.emit(new Diagnostic("summary.fixture_warning", DiagnosticSeverity.WARN,
                        "Synthetic fixture warning.", List.of("java.class:summary.SummaryEndpoint"),
                        "summary-module/src/main/java/SummaryEndpoint.java:L1-L1", List.of(secretEvidence),
                        "Review synthetic fixture.", "fixture-generation", "summary-fixture",
                        Map.of("secret", "synthetic-secret-token", "privateKey", "PRIVATE KEY synthetic fixture")));
                return List.of(new Artifact("java.class:summary.SummaryEndpoint",
                        "java.class", "summary-module", "SummaryEndpoint", "summary.SummaryEndpoint",
                        "SummaryEndpoint", "SummaryEndpoint synthetic-secret-token",
                        "summary-module/src/main/java/SummaryEndpoint.java:L1-L1",
                        Map.of("privateKey", "PRIVATE KEY synthetic fixture"),
                        "summary-fixture", "fixture-generation", List.of(secretEvidence)));
            });
        }
    }
}
