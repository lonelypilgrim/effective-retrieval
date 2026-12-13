package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Feature 339 — the six surfaces must DECLARE one block, not six lookalikes.
 *
 * <p>This test exists because divergence already happened once. The first implementation gave
 * {@code assemble_related_context} a typed component that Jackson serialized on its own terms, and that
 * surface emitted {@code "state":"EMPTY"} — the enum name — alongside an empty {@code bounds} array and an
 * explicit {@code "posture":null}, while the other five emitted {@code "state":"empty"} and omitted both.
 * A per-surface test cannot catch that class of defect: each one passed against its own expectation. Only
 * a cross-surface comparison does.
 *
 * <p>It compares the published contract schemas rather than live payloads deliberately — the schema is
 * what a generated client is built against, and a schema that describes a shape production does not emit
 * is a false promise to every such client. Feature 338 shipped exactly that defect and had to fix it in
 * review.
 */
class CompletenessCrossSurfaceShapeTest {

    private static final List<String> SURFACES = List.of("impact", "traverse", "query_graph",
            "explain_related", "assemble_related_context", "assemble_review_context");

    @Test
    void everySurfaceDeclaresTheBlockWithIdenticalStateVocabulary() throws Exception {
        List<String> missing = new ArrayList<>();
        for (String tool : SURFACES) {
            JsonNode block = findCompleteness(schema(tool));
            if (block == null) {
                missing.add(tool);
                continue;
            }
            Set<String> states = new TreeSet<>();
            block.path("properties").path("state").path("enum").forEach(n -> states.add(n.asText()));
            assertThat(states)
                    .as("%s must offer the SAME three states — a surface that quietly supports a fourth, "
                            + "or spells one differently, is a block an agent cannot parse uniformly", tool)
                    .containsExactly("budget-partial", "empty", "truncated");
        }
        assertThat(missing).as("every FR-001 surface declares the block").isEmpty();
    }

    @Test
    void everySurfaceDeclaresTheSamePostureVocabularyAndRequiresOnlyState() throws Exception {
        for (String tool : SURFACES) {
            JsonNode block = findCompleteness(schema(tool));
            assertThat(block).as("%s declares completeness", tool).isNotNull();

            Set<String> postures = new TreeSet<>();
            block.path("properties").path("posture").path("enum").forEach(n -> postures.add(n.asText()));
            assertThat(postures)
                    .as("%s: the posture vocabulary is the whole point of the #162 half; a surface with a "
                            + "third value would be making a claim the registry cannot express", tool)
                    .containsExactly("closed", "open");

            Set<String> required = new TreeSet<>();
            block.path("required").forEach(n -> required.add(n.asText()));
            assertThat(required)
                    .as("%s: only 'state' is mandatory. Requiring 'posture' would force a value on a "
                            + "query that traversed no typed relation, and requiring 'bounds' would force "
                            + "one on a plain empty result", tool)
                    .containsExactly("state");
        }
    }

    @Test
    void everySurfaceDeclaresRelaxableOnItsBoundEntries() throws Exception {
        for (String tool : SURFACES) {
            JsonNode items = findCompleteness(schema(tool)).path("properties").path("bounds")
                    .path("items");
            Set<String> required = new TreeSet<>();
            items.path("required").forEach(n -> required.add(n.asText()));
            assertThat(required)
                    .as("%s: 'relaxable' is mandatory because its absence would default an agent to "
                            + "assuming every bound can be raised — and for the server-side node budget "
                            + "that sends it into a retry loop it cannot win", tool)
                    .contains("name", "relaxable");
        }
    }

    private static JsonNode schema(String tool) throws Exception {
        try (InputStream in = CompletenessCrossSurfaceShapeTest.class.getClassLoader()
                .getResourceAsStream("mcp/tools/" + tool + ".schema.json")) {
            assertThat(in).as("schema for %s on the classpath", tool).isNotNull();
            return new ObjectMapper().readTree(in);
        }
    }

    /** Finds the completeness block wherever the tool happens to declare it (inline branch or $defs). */
    private static JsonNode findCompleteness(JsonNode root) {
        if (root.has("completeness") && root.path("completeness").has("properties")) {
            return root.get("completeness");
        }
        for (JsonNode child : root) {
            JsonNode found = findCompleteness(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }
}
