package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (final review round 4, I1) — the values {@code manage_project_index} actually PUTS on the
 * wire must be members of the enums it PUBLISHES.
 *
 * <h2>Why this cell exists</h2>
 *
 * <p>Round 3 added {@code INVALID} to the served aggregate. {@code manage_project_index.schema.json}
 * declares closed {@code enum}s for {@code state} and {@code freshness}, and neither listed it — so the
 * one tool whose {@code inspect}/{@code reindex} pair is this feature's headline surface told every
 * agent, in its own advertised {@code outputSchema} (served verbatim by {@code get_tool_docs}), that
 * the value it was about to emit could not occur. An MCP client that validates {@code structuredContent}
 * against the advertised schema rejects the response for exactly the generations the feature exists to
 * describe.
 *
 * <p>The failure was invisible to every existing mechanism for one reason: a JSON-Schema {@code enum} is
 * the strictest freshness consumer in the repo — a hard validation predicate over the value — and it
 * lives in {@code src/main/resources}, while the consumer inventory
 * ({@code InvalidFreshnessConsumerInventoryTest}) walks {@code src/main/java} only. That inventory now
 * derives the schema resources too, which closes the DECLARATION side. This file closes the EMISSION
 * side: it drives the real gateway over three postures and pins every emitted token against the
 * declaration, so a sixth aggregate value cannot ship undeclared even if someone re-states the pin.
 *
 * <p>Deliberately emission-driven rather than literal-driven: asserting {@code enum contains "INVALID"}
 * would be a subset assertion of exactly the kind that let this through on {@code traverse}. The
 * expected set here is COLLECTED FROM THE WIRE.
 */
class PublishedFreshnessEnumEmissionTest {

    private static final String ALPHA = "coverage-alpha";

    // ===== the emitted values, collected from the real gateway =====

    /** One posture's emitted {@code (state, freshness)} pair, with the posture named for diagnosis. */
    private record Emitted(String posture, String field, String value) {
    }

    @Test
    void everyStateAndFreshnessTokenTheToolEmitsIsDeclaredInItsPublishedOutputSchema(
            @TempDir Path invalidRoot, @TempDir Path healthyRoot, @TempDir Path unboundRoot)
            throws Exception {
        List<Emitted> emitted = new ArrayList<>();
        emitted.addAll(inspectAndReindex("whole_index_zero", invalidRoot, true));
        emitted.addAll(inspectAndReindex("healthy", healthyRoot, false));
        emitted.addAll(inspectOnly("never_indexed", unboundRoot));

        JsonNode schema = schema("mcp/tools/manage_project_index.schema.json");
        Set<String> declaredState = declared(schema, "state");
        Set<String> declaredFreshness = declared(schema, "freshness");

        // The scan must actually observe INVALID, or the assertion below is green about a posture set
        // that never reached the value this feature added.
        assertThat(emitted).extracting(Emitted::value)
                .as("the posture set must actually drive the tool into the INVALID aggregate; without "
                        + "that this cell cannot fail for the defect it exists to catch")
                .contains("INVALID");

        List<String> undeclared = new ArrayList<>();
        for (Emitted e : emitted) {
            Set<String> declaredForField = "state".equals(e.field()) ? declaredState : declaredFreshness;
            if (!declaredForField.contains(e.value())) {
                undeclared.add(e.posture() + " emitted " + e.field() + "=\"" + e.value()
                        + "\", which /outputSchema/properties/" + e.field() + "/enum does not declare "
                        + declaredForField);
            }
        }

        assertThat(undeclared)
                .as("manage_project_index publishes a CLOSED enum for these fields and get_tool_docs "
                        + "serves it verbatim. A value on the wire that the declaration denies is a "
                        + "response a validating MCP client rejects, and a contract that tells an agent "
                        + "the state it is looking at cannot occur")
                .isEmpty();
    }

    /**
     * The same question for {@code manage_snapshot}, whose {@code freshness} enum is the same closed
     * aggregate vocabulary.
     *
     * <p>Export cannot reach {@code INVALID} — {@code IndexingCoordinator.exportSnapshot} returns only
     * {@code FRESH} or {@code FAILED}. Import can: {@code RetrievalService.importSnapshot} returns the
     * {@code loadStoredIndex} result on any non-{@code FAILED} import, and that routes through
     * {@code status()}, where the coverage verdict is joined. This cell drives the round trip on a
     * coverage-violating corpus rather than asserting the reachability from the source, because the
     * whole finding is that an argued-but-unexercised contract is what shipped wrong.
     */
    @Test
    void everyFreshnessTokenManageSnapshotEmitsIsDeclaredInItsPublishedOutputSchema(
            @TempDir Path sourceRoot, @TempDir Path targetRoot, @TempDir Path bundleDir) throws Exception {
        CoverageFixtures.copyFixture("whole-index-zero", sourceRoot);
        McpToolGateway source = gateway(sourceRoot);
        call(source, "manage_project_index", """
                {"action":"reindex","projectRoot":"%s"}
                """.formatted(json(sourceRoot)));
        Path bundle = bundleDir.resolve("invalid.bundle");
        JsonNode exported = call(source, "manage_snapshot", """
                {"action":"export","snapshotPath":"%s"}
                """.formatted(json(bundle)));
        assertThat(exported.path("ok").booleanValue()).as("export must succeed: %s", exported).isTrue();

        JsonNode imported = call(gateway(targetRoot), "manage_snapshot", """
                {"action":"import","snapshotPath":"%s","overwrite":true}
                """.formatted(json(bundle)));

        Set<String> declared = declared(schema("mcp/tools/manage_snapshot.schema.json"), "freshness");
        assertThat(imported.path("freshness").asText())
                .as("importing a coverage-violating generation reports the served aggregate, and "
                        + "manage_snapshot's declared enum must admit whatever that is: %s", imported)
                .isIn(declared);
        // ...and the round trip must actually reach the demoted value, or the line above is green about
        // a posture that never exercised it.
        assertThat(imported.path("freshness").asText()).isEqualTo("INVALID");
    }

    // ===== drivers =====

    private static String json(Path path) {
        return path.toString().replace("\\", "\\\\");
    }

    private static List<Emitted> inspectAndReindex(String posture, Path projectRoot, boolean useFixture)
            throws Exception {
        if (useFixture) {
            CoverageFixtures.copyFixture("whole-index-zero", projectRoot);
        } else {
            CoverageFixtures.writeJava(projectRoot, "src/main/java/com/example/Alpha.java");
        }
        McpToolGateway gateway = gateway(projectRoot);
        List<Emitted> out = new ArrayList<>();
        collect(out, posture + "/reindex", call(gateway, "manage_project_index", """
                {"action":"reindex","projectRoot":"%s"}
                """.formatted(json(projectRoot))));
        collect(out, posture + "/inspect", call(gateway, "manage_project_index", "{\"action\":\"inspect\"}"));
        return out;
    }

    private static List<Emitted> inspectOnly(String posture, Path projectRoot) throws Exception {
        List<Emitted> out = new ArrayList<>();
        collect(out, posture + "/inspect",
                call(gateway(projectRoot), "manage_project_index", "{\"action\":\"inspect\"}"));
        return out;
    }

    private static void collect(List<Emitted> out, String posture, JsonNode payload) {
        if (payload.hasNonNull("state")) {
            out.add(new Emitted(posture, "state", payload.path("state").asText()));
        }
        if (payload.hasNonNull("freshness")) {
            out.add(new Emitted(posture, "freshness", payload.path("freshness").asText()));
        }
    }

    private static McpToolGateway gateway(Path projectRoot) {
        RetrievalService service = RetrievalRuntimeFactory
                .withPlugins(List.of(CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src/main/java")))
                .create(projectRoot);
        return McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
    }

    private static JsonNode call(McpToolGateway gateway, String tool, String arguments) throws Exception {
        String json = """
                {"jsonrpc":"2.0","id":"x","method":"tools/call","params":{"name":"%s",\
                "arguments":%s}}
                """.formatted(tool, arguments);
        return McpEntrypointFixture.toolCallContent(McpEntrypointFixture.responses(
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(json)).stdout()).get(0));
    }

    // ===== the declaration =====

    private static Set<String> declared(JsonNode schema, String field) {
        JsonNode output = schema.path("outputSchema");
        if (output.has("oneOf")) {
            output = output.path("oneOf").get(0); // Feature 518: manage_project_index's status reply is branch 0
        }
        JsonNode values = output.path("properties").path(field).path("enum");
        assertThat(values.isArray()).as(field + " must publish a closed enum").isTrue();
        Set<String> out = new LinkedHashSet<>();
        values.forEach(node -> out.add(node.asText()));
        return out;
    }

    private static JsonNode schema(String resource) throws Exception {
        try (InputStream in = PublishedFreshnessEnumEmissionTest.class.getClassLoader()
                .getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            return new ObjectMapper().readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
