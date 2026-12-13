package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Artifact;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 483 (T014, plan D5): two {@code search_artifacts} pages served by this build through the real
 * registration and the real {@code tools/call} seam, committed as the fixtures the Bench4BL reader
 * ({@code benchmarks/iqloc-bench4bl/scripts/test_er_anchor_pages.py}) reads its field paths from: one
 * {@code subject_anchor.applied} page and one {@code unnamed_subject} page carrying {@code unnamedSubjects}.
 *
 * <p>Each fixture also records {@code gatewayMeasure}, {@link McpResponseSizer}'s measure of the same
 * result object, the number the gateway decides truncation on. The Python test asserts the reader's
 * {@code envelopeBytes} (UTF-8 length of the served text) equals it, so the two languages agree on what
 * "near the budget" means. This test fails when the committed fixture is stale; regenerate with
 * {@code ./mvnw -o -pl retrieval-mcp test -Dtest=SubjectAnchorLivePageFixtureTest -Danchor483.regen=true}.
 */
class SubjectAnchorLivePageFixtureTest {

    private static final Path FIXTURES = Path.of("..", "tests", "fixtures", "public-inputs", "adapter-goldens", "483");
    private static final Map<String, String> QUERIES = Map.of(
            "applied", "lost confirms channel Orchestrator",
            "unnamed", "lost confirms channel Gamma#run");

    @TempDir
    Path projectRoot;

    @ParameterizedTest
    @ValueSource(strings = {"applied", "unnamed"})
    void theCommittedLivePageIsWhatThisBuildServes(String which) throws Exception {
        Map<String, Object> request = AnchorServedFixture.request(QUERIES.get(which), true);
        AnchorServedFixture.Served served = liveSeam();
        String text = served.text(request);
        int measure = served.gatewayMeasure(request);
        JsonNode page = McpEntrypointFixture.JSON.readTree(text);
        JsonNode hint = anchorHint(page);
        if ("applied".equals(which)) {
            assertThat(hint.path("reason").asText()).as("%s", hint).isEqualTo("subject_anchor.applied");
            assertThat(hint.path("suggestedPatch").path("unnamedSubjects").isInt()).isTrue();
        } else {
            assertThat(hint.path("suggestedPatch").path("reason").asText()).isEqualTo("unnamed_subject");
            assertThat(hint.path("suggestedPatch").path("unnamedSubjects").asInt()).isPositive();
        }
        assertThat(page.has("truncation")).as("an unbounded page: the measure is the whole envelope").isFalse();

        ObjectNode fixture = McpEntrypointFixture.JSON.createObjectNode();
        fixture.put("feature", "483");
        fixture.put("source", getClass().getSimpleName());
        fixture.set("request", McpEntrypointFixture.JSON.valueToTree(request));
        fixture.put("text", text);
        fixture.put("gatewayMeasure", measure);
        String rendered = McpEntrypointFixture.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(fixture) + "\n";
        Path file = FIXTURES.resolve("live-" + which + ".json");
        if (Boolean.getBoolean("anchor483.regen")) {
            Files.createDirectories(FIXTURES);
            Files.writeString(file, rendered, StandardCharsets.UTF_8);
        }
        assertThat(Files.readString(file, StandardCharsets.UTF_8))
                .as("stale %s: regenerate with -Danchor483.regen=true", file).isEqualTo(rendered);
    }

    private static JsonNode anchorHint(JsonNode page) {
        for (JsonNode hint : page.path("refinementHints")) {
            if (hint.path("reason").asText().startsWith("subject_anchor.")) {
                return hint;
            }
        }
        throw new AssertionError("no subject_anchor hint on the served page: " + page);
    }

    private AnchorServedFixture.Served liveSeam() {
        List<Artifact> corpus = new ArrayList<>(AnchorServedFixture.fillerMethods(12, "orchestrator gamma run"));
        corpus.add(AnchorServedFixture.type("Orchestrator"));
        corpus.add(AnchorServedFixture.method("Gamma", "run", "run coordinates the gamma pipeline", 5));
        return AnchorServedFixture.seam(projectRoot, corpus);
    }
}
