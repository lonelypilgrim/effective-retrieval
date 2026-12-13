package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class McpServerMainWiredIndexingTest {
    @TempDir
    Path projectRoot;

    @Test
    void indexProjectUsesRuntimeFactoryAndReturnsStructuredGenerationStatus() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("orders"));
        write(projectRoot.resolve("orders/pom.xml"), pom());
        write(projectRoot.resolve("orders/src/main/java/OrderService.java"), "class OrderService {}");
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())), true);

        JsonNode result = McpEntrypointFixture.toolCallContent(response(gateway, """
                {"jsonrpc":"2.0","id":"index","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"reindex","projectRoot":"%s"}}}
                """.formatted(projectRoot.toString().replace("\\", "\\\\"))));

        assertThat(result.path("state").textValue()).isEqualTo("RUNNING");
        assertThat(result.path("freshness").textValue()).isEqualTo("INDEXING");
        assertThat(result.path("jobId").textValue()).startsWith("index-job-");
        // Feature 358: this site was ALREADY released by the awaitSucceeded below -- the guard
        // accepts that shape, and an earlier comment here wrongly implied a release had been
        // missing. Kept as an explicit, named release so the site does not depend on a helper whose
        // purpose is asserting the indexed payload rather than releasing the job.
        AsyncIndexReleaseFixture.awaitTerminal(gateway, projectRoot);
        JsonNode indexed = awaitSucceeded(gateway, result.path("jobId").textValue());

        assertThat(indexed.path("artifactGenerationId").textValue()).startsWith("generation-");
        assertThat(indexed.path("graphGenerationId").textValue())
                .isEqualTo(indexed.path("artifactGenerationId").textValue());
        assertThat(indexed.path("freshness").textValue()).isEqualTo("FRESH");
        // FR-009: INFO diagnostics are filtered; both emitted diagnostics are INFO → filtered list is empty
        assertThat(indexed.path("diagnostics")).hasSize(0);
        // diagnosticCount carries the full pre-filter count. Feature 157: a first index has no fact
        // cache → the named index.incremental_fallback INFO is added (reason=no_cache), so the count is 3.
        assertThat(indexed.path("diagnosticCount").intValue()).isEqualTo(3);
        assertThat(indexed.path("validationSummary").path("diagnosticSummaries")).hasSize(2);
        assertThat(indexed.path("validationSummary").path("diagnosticSummaries").get(0).path("code").textValue())
                .isEqualTo("java.ambiguous_call_reference");
        assertThat(indexed.path("validationSummary").path("diagnosticSummaries").get(0).path("sampledCount").intValue())
                .isEqualTo(10);
        assertThat(indexed.path("validationSummary").path("diagnosticSummaries").get(0).path("omittedCount").intValue())
                .isEqualTo(15);
        assertThat(indexed.path("validationSummary").path("diagnosticSummaries").get(0).path("totalCount").intValue())
                .isEqualTo(25);
        assertThat(indexed.path("validationSummary").path("diagnosticSummaries").get(1).path("code").textValue())
                .isEqualTo("java.call_resolution_fallback");
        assertThat(indexed.path("validationSummary").path("diagnosticSummaries").get(1).path("sampledCount").intValue())
                .isEqualTo(10);
        assertThat(indexed.path("validationSummary").path("diagnosticSummaries").get(1).path("omittedCount").intValue())
                .isEqualTo(90);
        assertThat(indexed.path("validationSummary").path("diagnosticSummaries").get(1).path("totalCount").intValue())
                .isEqualTo(100);
        IndexingManifest manifest = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(projectRoot))
                .orElseThrow();
        assertThat(manifest.kindCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("java.class", 1));
        assertThat(new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)).artifacts())
                .extracting(Artifact::id)
                .containsExactly("java.class:orders.OrderService");

        JsonNode status = McpEntrypointFixture.toolCallContent(response(gateway, """
                {"jsonrpc":"2.0","id":"status","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"inspect","verbose":true}}}
                """));

        assertThat(status.path("freshness").textValue()).isEqualTo("FRESH");
        assertThat(status.path("artifactGenerationId").textValue())
                .isEqualTo(indexed.path("artifactGenerationId").textValue());
        assertThat(status.path("validationSummary").path("diagnosticSummaries")).hasSize(2);
        assertThat(status.path("validationSummary").path("diagnosticSummaries").get(0).path("code").textValue())
                .isEqualTo("java.ambiguous_call_reference");
        assertThat(status.path("validationSummary").path("diagnosticSummaries").get(0).path("sampledCount").intValue())
                .isEqualTo(10);
        assertThat(status.path("validationSummary").path("diagnosticSummaries").get(0).path("omittedCount").intValue())
                .isEqualTo(15);
        assertThat(status.path("validationSummary").path("diagnosticSummaries").get(0).path("totalCount").intValue())
                .isEqualTo(25);
        assertThat(status.path("validationSummary").path("diagnosticSummaries").get(1).path("code").textValue())
                .isEqualTo("java.call_resolution_fallback");
        assertThat(status.path("validationSummary").path("diagnosticSummaries").get(1).path("sampledCount").intValue())
                .isEqualTo(10);
        assertThat(status.path("validationSummary").path("diagnosticSummaries").get(1).path("omittedCount").intValue())
                .isEqualTo(90);
        assertThat(status.path("validationSummary").path("diagnosticSummaries").get(1).path("totalCount").intValue())
                .isEqualTo(100);

        Files.deleteIfExists(IndexingCoordinator.graphSnapshotPath(projectRoot));
        // Inspect the damaged snapshot without scheduling its repair. The compact diagnostic
        // projection below is independent of whether an ordinary reindex would repair it.
        JsonNode staleStatus = McpEntrypointFixture.toolCallContent(response(gateway, """
                {"jsonrpc":"2.0","id":"stale-status","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"inspect","verbose":true,"projectRoot":"%s"}}}
                """.formatted(projectRoot.toString().replace("\\", "\\\\"))));

        assertThat(staleStatus.path("state").textValue()).isEqualTo("INCOMPATIBLE");
        assertThat(staleStatus.toString()).doesNotContain("evidence").doesNotContain("details");
        // 130: absent ≡ null/empty (FR-018) — this INCOMPATIBLE diagnostic has no affected artifacts
        // (empty affectedArtifactIds) and no sourceLocation, so both are omitted from the compact
        // payload. Insertion order of the surviving canonical fields is preserved.
        assertThat(staleStatus.path("diagnostics").get(0).fieldNames()).toIterable()
                .containsExactly("code", "severity", "message",
                        "recommendedAction", "generationId", "producer");
    }

    @Test
    void manageProjectIndexReindexRejectsMissingProjectRoot() throws Exception {
        // Feature 176: reindex without projectRoot returns a structured invalid_parameters envelope.
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())), true);

        // async-index-release-exempt: a missing projectRoot is rejected as invalid_parameters
        // before any coordinator call, so no job is created.
        JsonNode result = McpEntrypointFixture.toolCallContent(response(gateway, """
                {"jsonrpc":"2.0","id":"index","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"reindex"}}}
                """));

        assertThat(result.path("error").textValue()).isEqualTo("invalid_parameters");
        assertThat(result.path("message").textValue()).contains("projectRoot");
    }

    @Test
    void defaultGatewayUsesRuntimeFactoryWithSqlSchemaPluginOnClasspath() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom());
        write(projectRoot.resolve("db/schema.sql"), """
                CREATE TABLE SALES.ORDERS (
                  ID BIGINT PRIMARY KEY,
                  STATUS VARCHAR(32)
                );
                """);

        McpToolGateway gateway = McpServerMain.gatewayForTier(true); // Feature 177: Advanced (manage_project_index).
        JsonNode result = McpEntrypointFixture.toolCallContent(response(gateway, """
                {"jsonrpc":"2.0","id":"index","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"reindex","projectRoot":"%s"}}}
                """.formatted(projectRoot.toString().replace("\\", "\\\\"))));
        JsonNode indexed = awaitSucceeded(gateway, result.path("jobId").textValue());

        JsonNode summary = indexed.path("validationSummary");
        assertThat(summary.path("activePlugins")).extracting(JsonNode::textValue)
                // Feature 100: struts-xml and freemarker added to test classpath for introspection tests.
                .contains("java-source", "jpa-hibernate", "mybatis", "spring-beans", "sql-schema");
        assertThat(summary.path("artifactKindCounts").path("db.table").intValue()).isEqualTo(1);
        // Feature 130 Rule 3 (ArrayDefaultsHoister): once pluginStatuses reaches the hoist threshold
        // (DEFAULT_MIN_ARRAY_SIZE = 8 elements — crossed here because feature 249 adds the 8th producing
        // plugin, annotation-entrypoint), any field that is CONSTANT across every element (here every
        // plugin COMPLETED, version 0.1.0, linkCount 0) is losslessly hoisted out of the per-element maps
        // into the sibling `pluginStatusesDefaults` and merged back per-element as `{...defaults, ...record}`.
        // So runStatus is read with that merge semantics: it lives on the element OR on the defaults. This
        // pins the TRUE COMPLETED runStatus regardless of array size / hoisting — never weakened.
        JsonNode defaults = summary.path("pluginStatusesDefaults");
        assertThat(summary.path("pluginStatuses")).anySatisfy(status -> {
            assertThat(status.path("pluginId").textValue()).isEqualTo("sql-schema");
            assertThat(mergedRunStatus(status, defaults)).isEqualTo("COMPLETED");
            assertThat(status.path("artifactCount").intValue()).isEqualTo(1);
            assertThat(status.path("diagnosticCount").intValue()).isEqualTo(1);
        });
    }

    @Test
    void statusDiagnosticsFilterRetainsErrorThenWarnUpToCap() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("module-d"));
        write(projectRoot.resolve("module-d/pom.xml"), pom());
        write(projectRoot.resolve("module-d/src/main/java/DiagnosticsSubject.java"), "class DiagnosticsSubject {}");
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new BulkDiagnosticsPlugin())), true);

        JsonNode result = McpEntrypointFixture.toolCallContent(response(gateway, """
                {"jsonrpc":"2.0","id":"index","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"reindex","projectRoot":"%s"}}}
                """.formatted(projectRoot.toString().replace("\\", "\\\\"))));
        awaitSucceeded(gateway, result.path("jobId").textValue());

        JsonNode statusPayload = McpEntrypointFixture.toolCallContent(response(gateway, """
                {"jsonrpc":"2.0","id":"status","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"inspect","verbose":true}}}
                """));

        JsonNode diagnostics = statusPayload.path("diagnostics");
        int diagnosticCount = statusPayload.path("diagnosticCount").intValue();
        // 25 ERROR + 25 WARN + 500 INFO from plugin + 2 INFO from framework profile/role resolution
        assertThat(diagnosticCount).isGreaterThanOrEqualTo(550);
        assertThat(diagnostics).hasSize(30);
        long errorCount = countBySeverity(diagnostics, "ERROR");
        long warnCount = countBySeverity(diagnostics, "WARN");
        assertThat(errorCount).isEqualTo(25);
        assertThat(warnCount).isEqualTo(5);
    }

    @Test
    void validationSummaryAbsentMidSessionPresentOnSucceeded() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("module-e"));
        write(projectRoot.resolve("module-e/pom.xml"), pom());
        write(projectRoot.resolve("module-e/src/main/java/SummarySubject.java"), "class SummarySubject {}");
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())), true);

        JsonNode submitted = McpEntrypointFixture.toolCallContent(response(gateway, """
                {"jsonrpc":"2.0","id":"index","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"reindex","projectRoot":"%s"}}}
                """.formatted(projectRoot.toString().replace("\\", "\\\\"))));
        assertThat(submitted.path("state").textValue()).isEqualTo("RUNNING");
        // The submitted state itself has no validationSummary (non-terminal).
        // 130: absent ≡ null (FR-018) — the null validationSummary is omitted from the compact payload.
        assertThat(submitted.path("validationSummary").isMissingNode()
                || submitted.path("validationSummary").isNull())
                .as("validationSummary must be absent on the initial RUNNING index_project response")
                .isTrue();

        // Poll until SUCCEEDED; assert validationSummary absent on any non-terminal state, present on SUCCEEDED
        for (int attempt = 0; attempt < 50; attempt++) {
            JsonNode status = McpEntrypointFixture.toolCallContent(response(gateway, """
                    {"jsonrpc":"2.0","id":"status","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"inspect","verbose":true}}}
                    """));
            String state = status.path("state").textValue();
            if ("RUNNING".equals(state) || "ACCEPTED".equals(state)) {
                // 130: absent ≡ null (FR-018) — non-terminal states omit the null validationSummary.
                assertThat(status.path("validationSummary").isMissingNode()
                        || status.path("validationSummary").isNull())
                        .as("validationSummary must be absent while indexing is in progress (state=%s)", state)
                        .isTrue();
            }
            if ("SUCCEEDED".equals(state)) {
                assertThat(status.path("validationSummary").isNull())
                        .as("validationSummary must be present and non-null on SUCCEEDED")
                        .isFalse();
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for SUCCEEDED in validationSummary test");
    }

    /**
     * Feature 130 Rule 3 merge semantics: a hoisted constant field (e.g. {@code runStatus} when every
     * plugin element shares the same value and the array is ≥ the hoist threshold) is removed from each
     * element and written once into the sibling {@code <arrayKey>Defaults}. The per-element value is
     * therefore {@code {...defaults, ...record}} — read the element first, fall back to the defaults.
     */
    private static String mergedRunStatus(JsonNode element, JsonNode defaults) {
        JsonNode onElement = element.path("runStatus");
        if (!onElement.isMissingNode() && !onElement.isNull()) {
            return onElement.textValue();
        }
        return defaults.path("runStatus").textValue();
    }

    private long countBySeverity(JsonNode diagnostics, String severity) {
        long count = 0;
        for (JsonNode d : diagnostics) {
            if (severity.equals(d.path("severity").asText())) {
                count++;
            }
        }
        return count;
    }

    private JsonNode response(McpToolGateway gateway, String json) throws Exception {
        return McpEntrypointFixture.responses(McpEntrypointFixture.invoke(
                gateway, McpEntrypointFixture.frame(json)).stdout()).get(0);
    }

    private JsonNode awaitSucceeded(McpToolGateway gateway, String jobId) throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            JsonNode status = McpEntrypointFixture.toolCallContent(response(gateway, """
                    {"jsonrpc":"2.0","id":"status","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"inspect","verbose":true}}}
                    """));
            if ("SUCCEEDED".equals(status.path("state").textValue())) {
                assertThat(status.path("jobId").textValue()).isEqualTo(jobId);
                return status;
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

    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("fixture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                context.summarize(new DiagnosticSummary("java.call_resolution_fallback", 10, 90, 100));
                context.summarize(new DiagnosticSummary("java.ambiguous_call_reference", 10, 15, 25));
                return List.of(new Artifact("java.class:orders.OrderService",
                        "java.class", "orders", "OrderService", "orders.OrderService", "OrderService",
                        "OrderService", "orders/src/main/java/OrderService.java:L1-L1", Map.of(), "fixture",
                        "fixture-generation", List.of(new Evidence("fixture",
                        "orders/src/main/java/OrderService.java", 1, 1, "class OrderService", "fixture",
                        Confidence.EXACT))));
            });
        }
    }

    private static final class BulkDiagnosticsPlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("bulk-diagnostics", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                IntStream.range(0, 25).forEach(i ->
                        context.emit(new Diagnostic("bulk.error_" + i, DiagnosticSeverity.ERROR,
                                "Synthetic ERROR " + i, List.of(), null, List.of(), "fix it",
                                "bulk-gen", "bulk-diagnostics")));
                IntStream.range(0, 25).forEach(i ->
                        context.emit(new Diagnostic("bulk.warn_" + i, DiagnosticSeverity.WARN,
                                "Synthetic WARN " + i, List.of(), null, List.of(), "fix it",
                                "bulk-gen", "bulk-diagnostics")));
                IntStream.range(0, 500).forEach(i ->
                        context.emit(new Diagnostic("bulk.info_" + i, DiagnosticSeverity.INFO,
                                "Synthetic INFO " + i, List.of(), null, List.of(), "ignore",
                                "bulk-gen", "bulk-diagnostics")));
                return List.of(new Artifact("java.class:module-d.DiagnosticsSubject",
                        "java.class", "module-d", "DiagnosticsSubject", "module-d.DiagnosticsSubject",
                        "DiagnosticsSubject", "DiagnosticsSubject",
                        "module-d/src/main/java/DiagnosticsSubject.java:L1-L1", Map.of(),
                        "bulk-diagnostics", "bulk-generation", List.of(new Evidence("bulk-diagnostics",
                        "module-d/src/main/java/DiagnosticsSubject.java", 1, 1, "class DiagnosticsSubject",
                        "fixture", Confidence.EXACT))));
            });
        }
    }
}
