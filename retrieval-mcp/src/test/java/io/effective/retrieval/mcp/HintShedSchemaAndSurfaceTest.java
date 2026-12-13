package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 394 — the declared surface (C3a, FR-009) and the surface that is deliberately NOT on this
 * path (C10).
 *
 * <p>{@code BoundedPageSchemaContractTest} asserts only that the {@code truncation} description
 * CONTAINS feature 387's survivor-set literal, so an empty schema edit would still pass it. These
 * cases are what make FR-009 falsifiable: they name the code and the wording a caller needs in order
 * to tell "the gateway removed the hints" from "the producer emitted none".
 */
class HintShedSchemaAndSurfaceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SHED_CODE = "retrieval.refinement_hints_shed";
    private static final List<String> SEARCH_SCHEMAS =
            List.of("mcp/tools/search_artifacts.schema.json", "mcp/tools/structural_search.schema.json");

    private static JsonNode schema(String resource) {
        try (InputStream in = HintShedSchemaAndSurfaceTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as("schema resource %s", resource).isNotNull();
            return JSON.readTree(in);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Every description string anywhere in the schema, flattened — the wording may live on either key. */
    private static String allText(JsonNode node) {
        return node.toString();
    }

    @Test
    @DisplayName("C3a/FR-009: both search schemas name the shed code and say the hints may be absent because the GATEWAY removed them")
    void bothSearchSchemasDocumentTheShedByName() {
        for (String resource : SEARCH_SCHEMAS) {
            JsonNode root = schema(resource);
            assertThat(allText(root)).as("%s declares refinementHints, so it must document the shed", resource)
                    .contains("refinementHints");

            String truncation = allText(branch(root, "truncation"));
            String diagnostics = allText(branch(root, "diagnostics"));

            assertThat(truncation + diagnostics).as("%s names the code", resource).contains(SHED_CODE);
            assertThat(truncation).as("%s truncation description explains the absent key", resource)
                    .contains("refinementHints")
                    .contains("response_too_large");
            assertThat(diagnostics).as("%s diagnostics description names the code", resource)
                    .contains(SHED_CODE);
        }
    }

    @Test
    @DisplayName("the traverse schema declares no refinementHints and gains no shed wording")
    void theTraverseSchemaGainsNothing() {
        JsonNode root = schema("mcp/tools/traverse.schema.json");

        assertThat(allText(root)).as("traverse has no refinementHints to shed").doesNotContain(SHED_CODE);
    }

    @Test
    @DisplayName("C10: no CLI source reaches the gateway truncator, so `er search` still prints the producer's hints")
    void noCliSourceReachesTheGatewayTruncator() throws IOException {
        Path cliMain = Path.of("..", "retrieval-cli", "src", "main");
        Path resolved = Files.isDirectory(cliMain) ? cliMain : Path.of("retrieval-cli", "src", "main");
        assertThat(Files.isDirectory(resolved)).as("located retrieval-cli sources at %s", resolved).isTrue();

        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(resolved)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (Files.readString(file, StandardCharsets.UTF_8).contains("McpResponseTruncator")) {
                    offenders.add(file.toString());
                }
            }
        }

        assertThat(offenders)
                .as("the shed is a gateway behaviour; a CLI that reached the truncator would need its own contract")
                .isEmpty();
    }

    /** The sub-tree under a property name, wherever the schema nests it (the two shapes differ). */
    private static JsonNode branch(JsonNode root, String property) {
        List<JsonNode> found = new ArrayList<>();
        collect(root, property, found);
        assertThat(found).as("property %s is declared", property).isNotEmpty();
        StringBuilder all = new StringBuilder();
        for (JsonNode node : found) {
            all.append(node.toString());
        }
        return JSON.getNodeFactory().textNode(all.toString());
    }

    private static void collect(JsonNode node, String property, List<JsonNode> into) {
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> {
                if (entry.getKey().equals(property)) {
                    into.add(entry.getValue());
                }
                collect(entry.getValue(), property, into);
            });
        } else if (node.isArray()) {
            node.forEach(child -> collect(child, property, into));
        }
    }
}
