package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 257 (US1 AS4 / FR-008): drive the REAL CLI argv path {@code search "" --kind <kind>} end-to-end
 * — through {@link JavaRetrievalCli#execute} (subcommand dispatch + {@code --kind} arg parsing + the shared
 * {@code SearchArtifactsTool.toPayload} JSON renderer), against a REAL indexed runtime (no stub facade) —
 * and assert the rendered {@code diagnostics} + {@code refinementHints} carry the same
 * {@code search.empty_query_no_enumeration} code + coupled {@code get_architecture} hint that MCP emits.
 *
 * <p>This closes the literal US1 AS4 path that {@code SearchEmptyQueryPayloadParityTest} (which calls
 * {@code RetrievalCliFacade.searchForAgent} directly) does not exercise: the positional empty query and the
 * {@code --kind} option must survive argv parsing and reach the trigger. A real index (not a stub) is used
 * so the assertion proves the trigger actually FIRES on the argv path, not merely that a canned payload
 * round-trips through the renderer.
 */
class CliEmptyQueryEnumerationArgvTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String POPULATED_KIND = "java.method";

    @TempDir
    Path projectRoot;

    @Test
    void searchEmptyQueryWithKindFlagViaArgvEmitsEnumerationCodeAndHint() throws Exception {
        // Given a real project indexed through the CLI argv path (a plugin contributes one java.method
        // artifact so --kind java.method names a populated kind).
        writeProject(projectRoot);
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new SingleMethodPlugin())));
        Invocation indexInv = invoke(facade, "index", projectRoot.toString(), "--format", "plain");
        assertThat(indexInv.exitCode()).as("index must succeed: %s", indexInv.stderr()).isZero();

        // When the EMPTY positional query is searched with --kind via the real argv dispatch, in json mode.
        Invocation searchInv = invoke(facade,
                "search", "", "--kind", POPULATED_KIND, "--format", "json");

        // Then the argv path returns success and the rendered diagnostics carry exactly the new code ...
        assertThat(searchInv.exitCode()).as("search must succeed: %s", searchInv.stderr()).isZero();
        JsonNode tree = MAPPER.readTree(searchInv.stdout().strip());

        JsonNode diagnostics = tree.get("diagnostics");
        assertThat(diagnostics).as("diagnostics array present").isNotNull();
        assertThat(diagnostics.isArray()).isTrue();
        List<String> diagnosticCodes = MAPPER.convertValue(diagnostics,
                MAPPER.getTypeFactory().constructCollectionType(List.class, String.class));
        assertThat(diagnosticCodes)
                .as("argv search \"\" --kind must emit exactly the empty-query enumeration code")
                .containsExactly(SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION);

        // ... and the coupled get_architecture refinement hint (same contract as the MCP surface).
        JsonNode hints = tree.get("refinementHints");
        assertThat(hints).as("refinementHints array present").isNotNull();
        assertThat(hints.isArray()).isTrue();
        JsonNode enumerationHint = null;
        for (JsonNode hint : hints) {
            if (SearchDiagnosticCodes.EMPTY_QUERY_NO_ENUMERATION.equals(hint.path("reason").asText())) {
                assertThat(enumerationHint).as("exactly one enumeration hint").isNull();
                enumerationHint = hint;
            }
        }
        assertThat(enumerationHint).as("coupled get_architecture hint present on the argv path").isNotNull();
        assertThat(MAPPER.convertValue(enumerationHint.get("suggestedPatch"), Map.class))
                .isEqualTo(Map.of("tool", "get_architecture"));
        assertThat(enumerationHint.path("expectedEffect").asText()).contains("get_architecture");

        // And empty query returns zero results (the trigger's precondition held on the real index). The
        // compact projection omits an empty data array (absent ≡ empty), so treat absent as zero results.
        JsonNode data = tree.get("data");
        assertThat(data == null ? 0 : data.size())
                .as("empty query must return zero results")
                .isZero();
    }

    private Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    private void writeProject(Path root) throws Exception {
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
        write(root.resolve("module-a/src/main/java/SyntheticService.java"),
                "class SyntheticService { void placeOrder() {} }");
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }

    /** Contributes exactly one {@code java.method} artifact so {@code --kind java.method} is populated. */
    private static final class SingleMethodPlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("single-method-fixture", "0.1.0", List.of(), List.of(),
                    List.of(POPULATED_KIND), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact(
                    "java.method:module-a.SyntheticService#placeOrder()", POPULATED_KIND, "module-a",
                    "placeOrder", "module-a.SyntheticService#placeOrder()", "placeOrder",
                    "placeOrder", "module-a/src/main/java/SyntheticService.java:L1-L1", Map.of(),
                    "single-method-fixture", "fixture-generation", List.of(new Evidence("single-method-fixture",
                    "module-a/src/main/java/SyntheticService.java", 1, 1, "void placeOrder() {}",
                    "fixture", Confidence.EXACT)))));
        }
    }
}
