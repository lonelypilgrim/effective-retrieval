package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import io.effective.retrieval.tests.fixtures.ReceiptFixtures;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 533 (T024, FR-014, contracts/receipts.md): {@code manage_project_index action=receipts} and
 * {@code index receipts} return the same body for the same query, the MCP reply validates against the published
 * schema, and the CLI exits 0 for every answer and 2 for every coded refusal.
 */
class ReceiptsSurfaceParityTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOOL = "manage_project_index";

    @TempDir
    Path dir;

    /** One query: the MCP arguments beyond action and projectRoot, and the same as CLI flags. */
    private record Query(Map<String, Object> mcp, List<String> cli) {
        static Query of(Object... pairs) {
            Map<String, Object> mcp = new LinkedHashMap<>();
            List<String> cli = new ArrayList<>();
            for (int i = 0; i < pairs.length; i += 2) {
                mcp.put((String) pairs[i], pairs[i + 1]);
                cli.add("--" + pairs[i]);
                cli.add(String.valueOf(pairs[i + 1]));
            }
            return new Query(mcp, cli);
        }
    }

    private record Answer(JsonNode mcp, JsonNode cli, int exit) {
    }

    private Answer ask(RetrievalService service, Path root, Query query) throws Exception {
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("action", "receipts");
        arguments.put("projectRoot", root.toString());
        arguments.putAll(query.mcp());
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
        ServedReplyFixture.Reply reply = ServedReplyFixture.call(gateway, TOOL, arguments);
        assertThat(SchemaValidator.validate(ServedSchemas.served().outputSchema(TOOL), reply.restored()))
                .as(query + " validates against the published schema").isEmpty();

        // The CLI resolves the project as `index status` does: the bound project (index bind).
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(ReceiptFixtures.factory());
        try {
            facade.switchProject(root);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            List<String> args = new ArrayList<>(List.of("index", "receipts"));
            args.addAll(query.cli());
            int exit = JavaRetrievalCli.execute(args.toArray(String[]::new), facade,
                    new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            // The MCP wire may hoist repeated row fields (feature 498); the restored reply is the body.
            return new Answer(reply.restored(), JSON.readTree(out.toString(StandardCharsets.UTF_8)), exit);
        } finally {
            facade.close();
        }
    }

    @Test
    void everyQueryAnswersTheSameOnBothSurfaces() throws Exception {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        ReceiptFixtures.index(root, true);
        RetrievalService service = ReceiptFixtures.factory().create(root);
        try {
            service.loadStoredIndex(root);
            List<Query> answers = List.of(
                    Query.of(),
                    Query.of("limit", 3),
                    Query.of("reason", "parse_failed"),
                    Query.of("plugin", ReceiptFixtures.BETA),
                    Query.of("reason", "too_large", "plugin", ReceiptFixtures.ALPHA),
                    Query.of("path", "src/ok1.alpha"),
                    Query.of("path", "./src/both.alpha"),
                    Query.of("path", "src/empty.alpha"),
                    Query.of("path", "notes.txt"),
                    Query.of("path", "skipme/hidden.alpha"),
                    Query.of("path", "src/never.alpha"));
            for (Query query : answers) {
                Answer answer = ask(service, root, query);
                assertThat(answer.cli()).as(query + " same body").isEqualTo(answer.mcp());
                assertThat(answer.exit()).as(query + " an answer exits 0").isZero();
                assertThat(answer.mcp().has("error")).isFalse();
            }

            Answer first = ask(service, root, Query.of("limit", 3));
            String cursor = first.mcp().path("nextCursor").asText();
            assertThat(cursor).isNotEmpty();
            Answer second = ask(service, root, Query.of("cursor", cursor, "limit", 3));
            assertThat(second.cli()).isEqualTo(second.mcp());
            assertThat(second.mcp().path("totals")).isEqualTo(first.mcp().path("totals"));

            for (Query refused : List.of(
                    Query.of("path", "../outside.alpha"),
                    Query.of("path", "src/ok1.alpha", "reason", "too_large"),
                    Query.of("limit", 501),
                    Query.of("reason", "huge"),
                    Query.of("cursor", "not-a-cursor"))) {
                Answer answer = ask(service, root, refused);
                assertThat(answer.cli()).as(refused + " same refusal").isEqualTo(answer.mcp());
                assertThat(answer.mcp().path("error").asText()).startsWith("index.receipt_");
                assertThat(answer.exit()).as(refused + " a refusal exits 2").isEqualTo(2);
            }

            Files.delete(SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(root)));
            Answer missing = ask(service, root, Query.of("path", "src/ok1.alpha"));
            assertThat(missing.cli()).isEqualTo(missing.mcp());
            assertThat(missing.mcp()).isEqualTo(JSON.valueToTree(
                    Map.of("status", "RECEIPTS_UNAVAILABLE", "reason", "sidecar_missing")));
            assertThat(missing.exit()).isZero();
        } finally {
            service.release();
        }
    }

    @Test
    void receiptsArgumentsBelongToTheReceiptsActionOnly() throws Exception {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        ReceiptFixtures.index(root, true);
        RetrievalService service = ReceiptFixtures.factory().create(root);
        try {
            service.loadStoredIndex(root);
            McpToolGateway gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
            JsonNode inspect = ServedReplyFixture.call(gateway, TOOL,
                    Map.of("action", "inspect", "path", "src/ok1.alpha")).wire();
            assertThat(inspect.path("error").asText()).isEqualTo("invalid_parameters");
            JsonNode noRoot = ServedReplyFixture.call(gateway, TOOL, Map.of("action", "receipts")).wire();
            assertThat(noRoot.path("error").asText()).isEqualTo("invalid_parameters");
            // A limit is an int as sent: never wrapped (2^32 + 1 would read as 1) nor truncated (2.5 as 2).
            for (Object limit : List.<Object>of(4_294_967_297L, 2.5, "7")) {
                JsonNode refused = ServedReplyFixture.call(gateway, TOOL,
                        Map.of("action", "receipts", "projectRoot", root.toString(), "limit", limit)).wire();
                assertThat(refused.path("error").asText()).as("limit %s", limit).isEqualTo("invalid_parameters");
            }
            JsonNode accepted = ServedReplyFixture.call(gateway, TOOL,
                    Map.of("action", "receipts", "projectRoot", root.toString(), "limit", 7L)).wire();
            assertThat(accepted.has("error")).as("a long within int range is an int: %s", accepted).isFalse();
        } finally {
            service.release();
        }
    }
}
