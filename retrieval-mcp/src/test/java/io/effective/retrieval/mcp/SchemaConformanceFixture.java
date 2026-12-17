package io.effective.retrieval.mcp;

import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.testsupport.AwaitUntil;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;

/**
 * Feature 398 (T004a) — one indexed, bound project and a real {@link McpToolGateway} over it.
 *
 * <p>Shared by all three conformance guards so they observe the SAME serving conditions; a
 * per-guard fixture would let a tool be unservable in one guard and servable in another, and the
 * P-DEFAULT witness partition would then depend on which guard asked.
 *
 * <p>Dispatch goes through the real {@code McpServerMain} gateway rather than through individual
 * tool records, so registration wiring is under test too.
 */
public final class SchemaConformanceFixture {

    private final McpToolGateway gateway;
    private final Path root;

    private SchemaConformanceFixture(McpToolGateway gateway, Path root) {
        this.gateway = gateway;
        this.root = root;
    }

    /**
     * Package-private on purpose: every conformance guard must go through {@link #invoke}, which
     * holds the monitor. A public accessor is a silent bypass of the serialization below.
     */
    McpToolGateway gateway() {
        return gateway;
    }

    /**
     * Serve one call, SERIALIZED across every conformance guard in the JVM.
     *
     * <p>These guards share one indexed project and one gateway, and class-level parallelism is on
     * ({@code parallel.mode.classes.default=concurrent}). Feature 398's
     * {@code search_artifacts.includeRankExplanation} witness was observed to vanish under the full
     * reactor and never in isolation — three isolated runs, a whole-module run and repeated full
     * verifies on one side, two full-reactor failures on the other.
     *
     * <p><b>Concurrent interleaving on this shared gateway is the leading HYPOTHESIS, not a
     * demonstrated mechanism.</b> Order-dependent shared state would produce the same signature, and
     * nothing here distinguishes the two; serialization addresses both only if the perturbation is
     * concurrent. What is recorded is the correlation and the fix, not a proof.
     */
    public synchronized Object invoke(String tool, java.util.Map<String, Object> request) {
        return gateway.invoke(tool, request);
    }

    public Path root() {
        return root;
    }

    private static SchemaConformanceFixture shared;

    /**
     * One indexed, bound project per JVM. Shared so every conformance guard observes the SAME
     * serving conditions — a per-guard fixture would let a tool be servable in one guard and not in
     * another, and the P-DEFAULT witness partition would then depend on which guard asked.
     */
    public static synchronized SchemaConformanceFixture shared() throws Exception {
        if (shared == null) {
            Path root = Files.createTempDirectory("schema-conformance").resolve("fixture");
            shared = boundTo(root);
        }
        return shared;
    }

    private static String sharedArtifactId;

    /** An artifact id from the shared fixture, resolved once. */
    public static synchronized String sharedArtifactId() throws Exception {
        if (sharedArtifactId == null) {
            sharedArtifactId = shared().anArtifactId();
        }
        return sharedArtifactId;
    }

    /** Index and bind a small Java project, returning a gateway with that project active. */
    @SuppressWarnings("unchecked")
    public static SchemaConformanceFixture boundTo(Path root) throws Exception {
        writeProject(root);
        // F1 intentionally exercises find_unreferenced.no_evidence_producers in no_test mode.
        // Keep this synthetic catalog independent of test producers added for gateway integration.
        var plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(plugin -> !plugin.descriptor().linkTypes().contains("tests"))
                .toList();
        var runtime = RetrievalRuntimeFactory.withPlugins(plugins);
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(runtime);
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, facade, runtime);
        gateway.invoke("manage_project_index",
                Map.of("action", "reindex", "projectRoot", root.toString()));
        AwaitUntil.awaitUntil(() -> {
            Map<String, Object> status = (Map<String, Object>) gateway.invoke("manage_project_index",
                    Map.of("action", "inspect", "projectRoot", root.toString()));
            return "SUCCEEDED".equals(status.get("state"));
        }, Duration.ofSeconds(30));
        facade.switchProject(root);
        return new SchemaConformanceFixture(gateway, root);
    }

    /** An artifact id that really exists in the fixture, for the tools that require one. */
    @SuppressWarnings("unchecked")
    public synchronized String anArtifactId() {
        Map<String, Object> page = (Map<String, Object>) gateway.invoke("search_artifacts",
                Map.of("query", "Greeter", "maxResults", 5));
        List<Map<String, Object>> data = (List<Map<String, Object>>) page.get("data");
        if (data == null || data.isEmpty()) {
            throw new IllegalStateException("fixture returned no artifacts; the conformance guards "
                    + "cannot build a well-formed request without one");
        }
        return String.valueOf(data.get(0).get("id"));
    }

    private static void writeProject(Path root) throws Exception {
        write(root.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>jar</packaging>
                  <groupId>example</groupId>
                  <artifactId>fixture</artifactId>
                  <version>1.0</version>
                </project>
                """);
        write(root.resolve("src/main/java/example/Greeter.java"), """
                package example;

                public class Greeter {
                    private final String name;

                    public Greeter(String name) {
                        this.name = name;
                    }

                    public String greet() {
                        return "hello " + name;
                    }

                    public String shout() {
                        return greet().toUpperCase();
                    }
                }
                """);
        write(root.resolve("src/main/java/example/GreeterUser.java"), """
                package example;

                public class GreeterUser {
                    public String run() {
                        return new Greeter("world").greet();
                    }
                }
                """);
        write(root.resolve("src/test/java/example/GreeterTest.java"), """
                package example;

                class GreeterTest {
                    void greets() {
                        new Greeter("x").greet();
                    }
                }
                """);
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }
}
