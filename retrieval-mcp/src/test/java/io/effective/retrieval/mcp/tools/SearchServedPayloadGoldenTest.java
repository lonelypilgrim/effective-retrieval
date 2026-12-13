package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.GroupByGoldenFixtureAccess;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 407 (T021, FR-017) — byte goldens of the SERVED {@code search_artifacts} page, flat and
 * {@code groupBy=file}, over the ≥ 9-file {@code GroupByGoldenFixture}.
 *
 * <p>The precondition comes first: a grouped golden without {@code filesDefaults} or without
 * {@code artifactDefaults} would pin a page that never exercises the two-level merge, so the test
 * fails before comparing bytes. Regenerate with {@code -Der.regen.golden} (writes the files under
 * {@code src/test/resources/407/}); a regen is a reviewed diff, never a way to turn a red green.
 */
class SearchServedPayloadGoldenTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void theFlatPageMatchesItsGolden() throws Exception {
        String served = served(Map.of("query", GroupByGoldenFixtureAccess.query()));
        JsonNode page = JSON.readTree(served);
        assertThat(page.has("data")).isTrue();
        assertThat(page.has("files")).isFalse();
        assertGolden(served, "search-flat.golden.json");
    }

    @Test
    void theGroupedPageMatchesItsGoldenAndCarriesBothDefaultsBlocks() throws Exception {
        String served = served(Map.of("query", GroupByGoldenFixtureAccess.query(), "groupBy", "file"));
        JsonNode page = JSON.readTree(served);
        assertThat(page.has("data")).isFalse();
        assertThat(page.path("files").size()).as("≥ 8 file objects, so the files array hoists").isGreaterThanOrEqualTo(8);
        assertThat(page.has("filesDefaults")).as("precondition: the common file header is hoisted").isTrue();
        assertThat(page.path("filesDefaults").has("module")).isTrue();
        assertThat(page.has("artifactDefaults")).as("precondition: page-wide member constants").isTrue();
        assertGolden(served, "search-grouped.golden.json");
    }

    @Test
    void bothGoldensServeTheSameRowsInTheSameRankOrder() throws Exception {
        String flat = served(Map.of("query", GroupByGoldenFixtureAccess.query()));
        String grouped = served(Map.of("query", GroupByGoldenFixtureAccess.query(), "groupBy", "file"));
        assertThat(GroupedPageReconstruction.flatRowsFromWire(grouped))
                .isEqualTo(GroupedPageReconstruction.flatRowsFromWire(flat));
    }

    private static String served(Map<String, Object> request) throws Exception {
        String json = ResponseJson.toJson(GroupByGoldenFixtureAccess.invoke("search_artifacts", request));
        // generationId is fresh per index build by contract, and queryGrounding's statement quotes it.
        return json.replaceAll("\"generationId\":\"[^\"]*\"", "\"generationId\":\"<gen>\"")
                .replaceAll("generation-[0-9a-f-]{36}", "generation-<gen>");
    }

    private static void assertGolden(String served, String name) throws Exception {
        // Feature 507 (T013): the goldens are pre-507 pages; the marker and pointer are validated, then stripped.
        served = io.effective.retrieval.mcp.HonestNegativeDelta.strip(served);
        Path golden = Path.of("src/test/resources/407").resolve(name);
        if (Boolean.getBoolean("er.regen.golden")) {
            Files.writeString(golden, served + "\n", StandardCharsets.UTF_8);
            System.out.println("REGEN " + golden.toAbsolutePath());
        }
        assertThat(golden).as("golden %s (regenerate with -Der.regen.golden)", name).exists();
        assertThat(served).isEqualTo(Files.readString(golden, StandardCharsets.UTF_8).strip());
    }
}
