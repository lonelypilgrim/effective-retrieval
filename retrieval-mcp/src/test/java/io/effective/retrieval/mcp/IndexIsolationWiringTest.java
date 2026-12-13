package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.ChildTestSupport.FACTORY;
import static io.effective.retrieval.mcp.ChildTestSupport.masked;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.index.ChildIndexLauncher;
import io.effective.retrieval.mcp.index.IndexExecution;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 532 (T022; FR-001, FR-002, FR-003a): the production builder reads the isolation setting from the
 * server's environment, once; no tool argument can change it; and the opt-out serves exactly HEAD's payloads.
 */
class IndexIsolationWiringTest {
    @TempDir
    Path root;

    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @Test
    void anEmptyEnvironmentIndexesInAChildSilently() {
        McpRetrievalFacade facade = McpServerMain.defaultFacade(key -> null, stderr(), FACTORY);

        assertThat(facade.indexExecution()).isEqualTo(IndexExecution.CHILD);
        assertThat(err.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void offRestoresInProcessIndexing() {
        McpRetrievalFacade facade =
                McpServerMain.defaultFacade(Map.of("ER_INDEX_ISOLATION", "off")::get, stderr(), FACTORY);

        assertThat(facade.indexExecution()).isEqualTo(IndexExecution.IN_PROCESS);
        assertThat(err.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ER_INDEX_ISOLATION", "ER_INDEX_JAVA_OPTS", "ER_INDEX_TIMEOUT_SECONDS"})
    void aToolArgumentNamedLikeASettingIsRefusedAsAnyUnknownKey(String key) throws Exception {
        ChildTestSupport.writeMultiPluginProject(root);
        McpRetrievalFacade facade = McpServerMain.defaultFacade(key2 -> null, stderr(), FACTORY);
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, facade, FACTORY);
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("action", "reindex");
        input.put("projectRoot", root.toString());
        input.put(key, "off");

        Object refused = gateway.invoke("manage_project_index", input);
        Object unknown = gateway.invoke("manage_project_index",
                Map.of("action", "reindex", "projectRoot", root.toString(), "notASetting", "off"));

        assertThat(masked(refused)).contains("invalid_parameters")
                .isEqualTo(masked(unknown).replace("notASetting", key));
        assertThat(facade.indexExecution()).isEqualTo(IndexExecution.CHILD);
    }

    /** Observed, not read back: only a child run prepares {@code index-child/} under the workspace. */
    @ParameterizedTest(name = "ER_INDEX_ISOLATION={0} -> child directory: {1}")
    @CsvSource({"off, false", "'', true"})
    void everyAcceptedKeyLeavesTheExecutionAsConfigured(String isolation, boolean child) throws Exception {
        ChildTestSupport.writeMultiPluginProject(root);
        McpRetrievalFacade facade =
                McpServerMain.defaultFacade(Map.of("ER_INDEX_ISOLATION", isolation)::get, stderr(), FACTORY);
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, facade, FACTORY);

        Object submitted = gateway.invoke("manage_project_index", Map.of("action", "reindex",
                "projectRoot", root.toString(), "force", true, "freshnessTtlSeconds", 60));
        AsyncIndexReleaseFixture.awaitTerminal(facade, root, Duration.ofSeconds(120), jobId(submitted));
        Object inspected = gateway.invoke("manage_project_index", Map.of("action", "inspect",
                "projectRoot", root.toString(), "verbose", true, "freshnessTtlSeconds", 60));

        assertThat(masked(inspected)).contains("\"state\":\"SUCCEEDED\"");
        assertThat(Files.isDirectory(ChildIndexLauncher.childDirectory(root))).isEqualTo(child);
        assertThat(facade.indexExecution()).isEqualTo(child ? IndexExecution.CHILD : IndexExecution.IN_PROCESS);
    }

    @Test
    void theOptOutServesHeadsPayloads() throws Exception {
        ChildTestSupport.writeMultiPluginProject(root);

        List<String> head = session(McpRetrievalFacade.withRuntimeFactory(FACTORY));
        ChildTestSupport.deleteWorkspace(root);
        List<String> optOut = session(
                McpServerMain.defaultFacade(Map.of("ER_INDEX_ISOLATION", "off")::get, stderr(), FACTORY));

        assertThat(optOut).containsExactlyElementsOf(head);
    }

    private List<String> session(McpRetrievalFacade facade) {
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, facade, FACTORY);
        List<String> out = new ArrayList<>();
        Object submitted = gateway.invoke("manage_project_index",
                Map.of("action", "reindex", "projectRoot", root.toString()));
        AsyncIndexReleaseFixture.awaitTerminal(facade, root, Duration.ofSeconds(120), jobId(submitted));
        out.add(masked(submitted));
        out.add(masked(gateway.invoke("manage_project_index",
                Map.of("action", "inspect", "projectRoot", root.toString(), "verbose", true))));
        out.add(masked(gateway.invoke("manage_project_index",
                Map.of("action", "reindex", "projectRoot", root.toString()))));
        AsyncIndexReleaseFixture.awaitTerminal(gateway, root, Duration.ofSeconds(120));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static String jobId(Object payload) {
        Object id = ((Map<String, Object>) payload).get("jobId");
        assertThat(id).as("a job was submitted: %s", payload).isNotNull();
        return String.valueOf(id);
    }

    private PrintStream stderr() {
        return new PrintStream(err, true, StandardCharsets.UTF_8);
    }
}
