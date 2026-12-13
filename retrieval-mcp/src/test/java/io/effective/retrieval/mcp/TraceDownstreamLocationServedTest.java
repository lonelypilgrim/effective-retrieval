package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Feature 525 (US1, FR-001) — served through the real gateway on 523's BOUNDARY fixture. The resolved route's handler
 * {@code OwnerController#find} calls {@code OwnerMapper#findById} and 24 {@code OwnerSteps} helpers. Read to its last
 * page, every {@code downstreamCalls} row's {@code (sourcePath, sourceLine, sourceLineEnd)} is its callee's own
 * declaration in the fixture's written sources, found here by text search. Before 525 each row paired the callee's
 * path with the line of the call inside {@code OwnerController.java} and carried no end line. The markdown twin
 * renders the same location in its unchanged {@code path:line} shape (no range; spec Edge Cases).
 */
class TraceDownstreamLocationServedTest {

    private static final String TOOL = "trace_boundary_flow";
    private static final String MAPPER_ID = "java.method:example.persistence.OwnerMapper#findById(long)";
    private static final String MAPPER_PATH = "src/main/java/example/persistence/OwnerMapper.java";
    private static final String STEPS_PATH = "src/main/java/example/web/OwnerSteps.java";
    private static Path root;
    private static ServedReplyBoundaryFixture fixture;

    @BeforeAll
    static void open() throws Exception {
        root = Files.createTempDirectory("served-reply-525-location");
        fixture = new ServedReplyBoundaryFixture(root);
    }

    @AfterAll
    static void close() throws Exception {
        fixture.close();
    }

    private record Location(String path, int start, int end) {
    }

    private static Map<String, Object> forward() {
        return Map.of("entrypoint", ServedReplyBoundaryFixture.ROUTE, "method", "GET");
    }

    /** Every downstreamCalls row across the cursor chain, keyed by artifact id in served order. */
    private static Map<String, JsonNode> downstreamRows() throws Exception {
        Map<String, JsonNode> rows = new LinkedHashMap<>();
        String cursor = null;
        int pages = 0;
        do {
            Map<String, Object> args = new LinkedHashMap<>(forward());
            if (cursor != null) {
                args.put("cursor", cursor);
            }
            JsonNode reply = ServedReplyFixture.call(fixture.gateway, TOOL, args).restored();
            reply.path("downstreamCalls").forEach(row -> rows.put(row.path("artifactId").asText(), row));
            cursor = reply.path("continuation").path("cursor").asText(null);
        } while (cursor != null && ++pages < 20);
        return rows;
    }

    /** The 1-based line of the only line in {@code path} containing {@code text}. */
    private static int lineOf(String path, String text) throws Exception {
        List<String> lines = Files.readAllLines(root.resolve(path));
        List<Integer> hits = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(text)) {
                hits.add(i + 1);
            }
        }
        assertThat(hits).as("%s in %s", text, path).hasSize(1);
        return hits.get(0);
    }

    private static Map<String, Location> expected() throws Exception {
        Map<String, Location> expected = new LinkedHashMap<>();
        int mapper = lineOf(MAPPER_PATH, "Owner findById(long id);");
        expected.put(MAPPER_ID, new Location(MAPPER_PATH, mapper, mapper));
        for (int i = 1; i <= ServedReplyBoundaryFixture.STEPS; i++) {
            String name = String.format("step%02d", i);
            int start = lineOf(STEPS_PATH, "public void " + name + "() {");
            expected.put("java.method:example.web.OwnerSteps#" + name + "()", new Location(STEPS_PATH, start,
                    start + 1));
        }
        return expected;
    }

    @Test
    void everyDownstreamRowServesItsCalleesOwnDeclarationRange() throws Exception {
        Map<String, JsonNode> rows = downstreamRows();
        Map<String, Location> expected = expected();

        assertThat(rows.keySet()).containsExactlyElementsOf(expected.keySet());
        for (Map.Entry<String, Location> entry : expected.entrySet()) {
            JsonNode row = rows.get(entry.getKey());
            Location served = new Location(row.path("sourcePath").asText(), row.path("sourceLine").asInt(),
                    row.path("sourceLineEnd").asInt());
            assertThat(served).as(entry.getKey()).isEqualTo(entry.getValue());
        }
    }

    @Test
    void theMapperRowIsLine6OfOwnerMapperNotTheCallSiteInTheController() throws Exception {
        JsonNode row = downstreamRows().get(MAPPER_ID);

        assertThat(row.path("sourcePath").asText()).isEqualTo(MAPPER_PATH);
        assertThat(row.path("sourceLine").asInt()).isEqualTo(6);
        assertThat(row.path("sourceLineEnd").asInt()).isEqualTo(6);
    }

    @Test
    void theMarkdownTwinRendersTheCalleeLocationInItsPathLineShape() throws Exception {
        Map<String, Object> args = new LinkedHashMap<>(forward());
        args.put("responseFormat", "markdown");
        String served = new ObjectMapper().readTree(ServedReplyFixture.callText(fixture.gateway, TOOL, args))
                .path("rendered").asText();

        String mapperLine = served.lines().filter(l -> l.startsWith("- " + MAPPER_ID + " "))
                .findFirst().orElseThrow(() -> new AssertionError("no mapper row in\n" + served));
        assertThat(mapperLine).endsWith(", " + MAPPER_PATH + ":6)");
    }
}
