package io.effective.retrieval.mcp.trace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.testsupport.AwaitUntil;
import io.effective.retrieval.mcp.McpToolGateway;
import io.effective.retrieval.mcp.RuntimeWiredServer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 442 (US1, FR-006, SC-001): on the production wiring and the real JSON-RPC loop, each trace
 * entry carries the generation its binding was SERVED from:
 * <ul>
 *   <li>after an out-of-band reindex that a read picks up;
 *   <li>after a project switch;
 *   <li>unchanged across a failed switch;
 *   <li>unchanged by a reindex that is only RUNNING;
 *   <li>{@code null}, never another binding's connect-time label, for a bound root that has served nothing.
 * </ul>
 * Tracing invokes the status supplier zero times.
 */
class TraceServedGenerationTest {
    private static final String SEARCH = "{\"query\":\"SyntheticService\",\"maxResults\":5}";
    private static final String DOCS = "{}";

    @TempDir
    Path dir;

    private static TraceServerFixture.Run trace(Path traceDir, McpToolGateway gateway, String... calls) {
        return TraceServerFixture.run(traceDir, new TraceServerFixture.SteppingClock(1L, 1L), gateway, calls);
    }

    private static List<String> generations(TraceServerFixture.Run run) throws Exception {
        return run.entries().stream()
                .map(entry -> entry.path("generationId"))
                .map(node -> node.isNull() ? null : node.asText())
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> manage(McpToolGateway gateway, Map<String, Object> arguments) {
        return (Map<String, Object>) gateway.invoke("manage_project_index", arguments);
    }

    private static String indexAndAwait(McpToolGateway gateway, Path root, boolean force) {
        Map<String, Object> accepted = manage(gateway,
                Map.of("action", "reindex", "projectRoot", root.toString(), "force", force));
        String jobId = String.valueOf(accepted.get("jobId"));
        AwaitUntil.awaitUntil(() -> {
            Map<String, Object> status = inspect(gateway, root);
            return "SUCCEEDED".equals(status.get("state")) && jobId.equals(String.valueOf(status.get("jobId")));
        }, Duration.ofSeconds(10));
        return String.valueOf(inspect(gateway, root).get("artifactGenerationId"));
    }

    private static Map<String, Object> inspect(McpToolGateway gateway, Path root) {
        return manage(gateway, Map.of("action", "inspect", "projectRoot", root.toString()));
    }

    /** An out-of-band reindex through a separate runtime service, as an external {@code er index} would. */
    private static String reindexExternally(Path root) {
        return RetrievalRuntimeFactory.withPlugins(List.of(new LatchPlugin())).create(root).indexProject(root)
                .artifactGenerationId();
    }

    @Test
    void anOutOfBandReindexIsLabelledFromTheFirstCallServedFromIt() throws Exception {
        Path project = project("p");
        RuntimeWiredServer server = RuntimeWiredServer.advanced(RetrievalRuntimeFactory.withPlugins(
                List.of(new LatchPlugin())));
        String first = indexAndAwait(server.gateway(), project, false);

        TraceServerFixture.Run before = trace(dir.resolve("before"), server.gateway(),
                TraceServerFixture.call(1, "search_artifacts", SEARCH));
        assertThat(generations(before)).containsExactly(first);

        String second = reindexExternally(project);
        assertThat(second).as("sabotage applied: a new generation was published out of band").isNotEqualTo(first);

        TraceServerFixture.Run after = trace(dir.resolve("after"), server.gateway(),
                TraceServerFixture.call(1, "get_tool_docs", DOCS),
                TraceServerFixture.call(2, "search_artifacts", SEARCH),
                TraceServerFixture.call(3, "get_tool_docs", DOCS));

        assertThat(generations(after))
                .as("a call that reads nothing keeps the served label; the first read served from B moves it")
                .containsExactly(first, second, second);
    }

    @Test
    void aSwitchIsLabelledWithTheNewBindingAndAFailedSwitchKeepsTheOld() throws Exception {
        Path p = project("p");
        Path q = project("q");
        Path unindexed = project("unindexed");
        RuntimeWiredServer server = RuntimeWiredServer.advanced(RetrievalRuntimeFactory.withPlugins(
                List.of(new LatchPlugin())));
        String pGeneration = indexAndAwait(server.gateway(), p, false);
        String qGeneration = reindexExternally(q);
        assertThat(qGeneration).isNotEqualTo(pGeneration);

        TraceServerFixture.Run run = trace(dir.resolve("switch"), server.gateway(),
                TraceServerFixture.call(1, "search_artifacts", SEARCH),
                TraceServerFixture.call(2, "manage_project_index",
                        "{\"action\":\"bind\",\"projectRoot\":\"" + json(q) + "\"}"),
                TraceServerFixture.call(3, "get_tool_docs", DOCS),
                TraceServerFixture.call(4, "manage_project_index",
                        "{\"action\":\"bind\",\"projectRoot\":\"" + json(unindexed) + "\"}"),
                TraceServerFixture.call(5, "get_tool_docs", DOCS));

        assertThat(generations(run)).containsExactly(pGeneration, qGeneration, qGeneration, qGeneration,
                qGeneration);
        assertThat(server.facade().servedGeneration())
                .isEqualTo(new McpToolGateway.ServedGeneration(true, qGeneration));
    }

    @Test
    void aRunningReindexDoesNotMoveTheLabelAndAFreshBoundRootRecordsNull() throws Exception {
        Path p = project("p");
        Path fresh = project("fresh");
        LatchPlugin plugin = new LatchPlugin();
        RuntimeWiredServer server = RuntimeWiredServer.advanced(RetrievalRuntimeFactory.withPlugins(List.of(plugin)));
        assertThat(server.facade().servedGeneration()).isEqualTo(McpToolGateway.ServedGeneration.UNBOUND);
        String served = indexAndAwait(server.gateway(), p, false);
        trace(dir.resolve("warm"), server.gateway(), TraceServerFixture.call(1, "search_artifacts", SEARCH));
        assertThat(server.facade().servedGeneration())
                .isEqualTo(new McpToolGateway.ServedGeneration(true, served));

        AtomicInteger probes = new AtomicInteger();
        server.gateway().installStatusSupplier(() -> {
            probes.incrementAndGet();
            return server.facade().connectTimeIndexStatus();
        });
        assertThat(server.gateway().statusOrNull().artifactGenerationId())
                .as("what initialize caches: the bound generation").isEqualTo(served);
        probes.set(0);

        plugin.block();
        try {
            Map<String, Object> running = manage(server.gateway(),
                    Map.of("action", "reindex", "projectRoot", p.toString(), "force", true));
            assertThat(running.get("state")).as("sabotage applied: the reindex is held RUNNING")
                    .isEqualTo("RUNNING");
            plugin.awaitStarted(2);

            TraceServerFixture.Run during = trace(dir.resolve("during"), server.gateway(),
                    TraceServerFixture.call(1, "search_artifacts", SEARCH),
                    TraceServerFixture.call(2, "get_tool_docs", DOCS));
            assertThat(during.entries().get(0).path("outcome").asText())
                    .as("the read during the RUNNING job was actually served").isEqualTo(TraceEntry.OUTCOME_OK);
            assertThat(generations(during)).as("a RUNNING job's target is not a served generation")
                    .containsExactly(served, served);
        } finally {
            plugin.release();
        }
        AwaitUntil.awaitUntil(() -> "SUCCEEDED".equals(inspect(server.gateway(), p).get("state")),
                Duration.ofSeconds(10));

        plugin.block();
        try {
            Map<String, Object> binding = manage(server.gateway(),
                    Map.of("action", "reindex", "projectRoot", fresh.toString(), "force", false));
            assertThat(binding.get("state")).isEqualTo("RUNNING");
            assertThat(server.facade().servedGeneration())
                    .as("bound to the fresh root, which has served nothing")
                    .isEqualTo(new McpToolGateway.ServedGeneration(true, null));

            TraceServerFixture.Run unserved = trace(dir.resolve("unserved"), server.gateway(),
                    TraceServerFixture.call(1, "get_tool_docs", DOCS));
            assertThat(generations(unserved))
                    .as("never the connect-time label of the previous binding").containsExactly((String) null);
        } finally {
            plugin.release();
        }
        // Let the fresh root's job finish writing before the temp directory is deleted.
        AwaitUntil.awaitUntil(() -> "SUCCEEDED".equals(inspect(server.gateway(), fresh).get("state")),
                Duration.ofSeconds(10));
        assertThat(probes).as("tracing invoked the status supplier").hasValue(0);
    }

    private Path project(String name) throws Exception {
        Path root = dir.resolve("projects").resolve(name).toAbsolutePath().normalize();
        write(root.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                    <module>module-a</module>
                  </modules>
                </project>
                """);
        write(root.resolve("module-a/pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>jar</packaging>
                </project>
                """);
        write(root.resolve("module-a/src/main/java/SyntheticService.java"), "class SyntheticService {}");
        return root;
    }

    private static String json(Path path) {
        return path.toString().replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    /** One artifact per run; {@link #block()} holds the next runs until {@link #release()}. */
    private static final class LatchPlugin implements RetrievalPlugin {
        private final AtomicInteger started = new AtomicInteger();
        private volatile CountDownLatch gate = new CountDownLatch(0);

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("served-generation-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                started.incrementAndGet();
                try {
                    if (!gate.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("fixture indexer was never released");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                return List.of(new Artifact("java.class:module-a.SyntheticService", "java.class", "module-a",
                        "SyntheticService", "module-a.SyntheticService", "SyntheticService", "SyntheticService",
                        "module-a/src/main/java/SyntheticService.java:L1-L1", Map.of(), "served-generation-fixture",
                        "fixture-generation", List.of(new Evidence("served-generation-fixture",
                        "module-a/src/main/java/SyntheticService.java", 1, 1, "class SyntheticService", "fixture",
                        Confidence.EXACT))));
            });
        }

        void block() {
            gate = new CountDownLatch(1);
        }

        void release() {
            gate.countDown();
        }

        void awaitStarted(int expected) {
            AwaitUntil.awaitUntil(() -> started.get() >= expected, Duration.ofSeconds(10));
        }
    }
}
