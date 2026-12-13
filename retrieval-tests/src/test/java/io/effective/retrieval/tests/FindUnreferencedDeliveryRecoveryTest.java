package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.UnreferencedResponseServedTest;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Actual CLI dispatch against persisted facts verifies recovery advice and the unchanged200 cap. */
class FindUnreferencedDeliveryRecoveryTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path root;

    @Test
    void cliCanDeliverOversizedProducerPagesAndContinueWithOriginalFilters() throws Exception {
        try (var fixture = UnreferencedResponseServedTest.fixture(root, 60, 1500, false, true)) {
            RetrievalCliFacade cli = new RetrievalCliFacade(fixture.service());
            List<String> args = controls(false, "50");
            String first = execute(cli, args);
            assertThat(first.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(262144);
            JsonNode page = JSON.readTree(first);
            assertThat(rows(page)).containsExactlyElementsOf(fixture.expected().subList(0, 50));
            assertThat(page.path("omittedCount").asInt()).isEqualTo(10);
            assertThat(page.path("caveat").asText()).isEqualTo(io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedReadModel.CAVEAT);
            assertThat(page.path("generationId").asText()).isEqualTo(UnreferencedResponseServedTest.GENERATION);
            assertThat(page.has("delivery")).isFalse();
            args.add("--cursor"); args.add(page.path("nextCursor").asText());
            JsonNode last = JSON.readTree(execute(cli, args));
            assertThat(rows(last)).containsExactlyElementsOf(fixture.expected().subList(50, 60));
            assertThat(last.path("omittedCount").asInt()).isZero();
            assertThat(last.has("nextCursor")).isFalse();
            assertThat(last.path("totalMatched").asInt()).isEqualTo(60);
            assertThat(last.path("graphGenerationId")).isEqualTo(page.path("graphGenerationId"));
        }
    }

    @Test
    void includeTestsFlagPreservesExplicitProductionOnlyFalse() throws Exception {
        try (var fixture = UnreferencedResponseServedTest.fixture(root, 30, 1500, true, true)) {
            RetrievalCliFacade cli = new RetrievalCliFacade(fixture.service());
            List<String> include = controls(true, "50");
            JsonNode all = JSON.readTree(execute(cli, include));
            assertThat(rows(all)).containsExactlyElementsOf(fixture.expected());
            assertThat(all.path("totalMatched").asInt()).isEqualTo(30);
            include.remove("--include-tests");
            JsonNode production = JSON.readTree(execute(cli, include));
            List<JsonNode> expected = new ArrayList<>();
            for (int i = 0; i < 30; i += 2) expected.add(fixture.expected().get(i));
            assertThat(rows(production)).containsExactlyElementsOf(expected);
            assertThat(production.path("totalMatched").asInt()).isEqualTo(15);
            Map<String, Object> query = UnreferencedResponseServedTest.query(true);
            assertThat(all).isEqualTo(JSON.readTree(ResponseJson.toJson(fixture.tool().handle(query))));
        }
    }

    @Test
    void cliRecoveryStillHonorsTheSharedTwoHundredRowCap() throws Exception {
        try (var fixture = UnreferencedResponseServedTest.fixture(root, 201, 0, false, true)) {
            RetrievalCliFacade cli = new RetrievalCliFacade(fixture.service());
            JsonNode page = JSON.readTree(execute(cli, controls(false, "1000")));
            assertThat(rows(page)).containsExactlyElementsOf(fixture.expected().subList(0, 200));
            assertThat(page.path("scopeEcho").path("effectiveLimit").asInt()).isEqualTo(200);
            assertThat(page.path("totalMatched").asInt()).isEqualTo(201);
            assertThat(page.path("omittedCount").asInt()).isEqualTo(1);
            List<String> lastArgs = controls(false, "1000");
            lastArgs.add("--cursor"); lastArgs.add(page.path("nextCursor").asText());
            JsonNode last = JSON.readTree(execute(cli, lastArgs));
            assertThat(rows(last)).containsExactlyElementsOf(fixture.expected().subList(200, 201));
            assertThat(last.has("nextCursor")).isFalse();
        }
    }

    private static List<String> controls(boolean noTest, String limit) {
        List<String> args = new ArrayList<>(List.of("find-unreferenced", "--format", "json", "--mode", noTest ? "no_test" : "no_incoming",
                "--kind", "java.method", "--module", "app", "--path", "src/**", "--limit", limit));
        if (noTest) args.add("--include-tests");
        else { args.add("--link-type"); args.add("calls"); }
        return args;
    }
    private static String execute(RetrievalCliFacade cli, List<String> args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(); ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(args.toArray(String[]::new), cli,
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(exit).as(err.toString(StandardCharsets.UTF_8)).isZero();
        assertThat(err.toString(StandardCharsets.UTF_8)).isEmpty();
        return out.toString(StandardCharsets.UTF_8).stripTrailing();
    }
    private static List<JsonNode> rows(JsonNode page) {
        List<JsonNode> result = new ArrayList<>();
        for (JsonNode raw : page.path("results")) {
            ObjectNode whole = JSON.createObjectNode();
            page.path("resultsDefaults").fields().forEachRemaining(e -> whole.set(e.getKey(), e.getValue()));
            raw.fields().forEachRemaining(e -> whole.set(e.getKey(), e.getValue()));
            result.add(whole);
        }
        return result;
    }
}
