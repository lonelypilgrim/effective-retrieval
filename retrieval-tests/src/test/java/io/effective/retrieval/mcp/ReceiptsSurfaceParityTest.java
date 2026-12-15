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

    @Test
    void pendingPublicationMasksBothValidAndDamagedReceiptsUntilRecovery() throws Exception {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        ReceiptFixtures.index(root, true);
        var workspace = IndexingCoordinator.workspacePath(root);
        var publication = workspace.resolve("index-publication.json");
        var sidecar = SkipReceiptSidecar.path(workspace);
        byte[] complete = Files.readAllBytes(publication);
        byte[] receipts = Files.readAllBytes(sidecar);
        RetrievalService service = ReceiptFixtures.factory().create(root);
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(ReceiptFixtures.factory());
        try {
            service.loadStoredIndex(root);
            cli.switchProject(root);
            var gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
            var listing = Query.of("limit", 2);
            var lookup = Query.of("path", "src/both.alpha");
            var baseline = boundAnswer(gateway, cli, root, listing, 0);
            var details = boundAnswer(gateway, cli, root, lookup, 0);
            assertThat(baseline.path("status").asText()).isEqualTo("OK");
            assertThat(baseline.path("generationId").asText()).isEqualTo(service.status().artifactGenerationId());
            assertThat(details.path("path").asText()).isEqualTo("src/both.alpha");
            assertThat(details.path("status").asText()).isEqualTo("IN_SCOPE");

            var pending = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(complete);
            pending.put("phase", "PENDING");
            JSON.writeValue(publication.toFile(), pending);
            JsonNode unavailable = JSON.valueToTree(Map.of("status", "RECEIPTS_UNAVAILABLE",
                    "reason", "publication_unavailable"));
            assertThat(boundAnswer(gateway, cli, root, listing, 0)).isEqualTo(unavailable);
            assertThat(boundAnswer(gateway, cli, root, lookup, 0)).isEqualTo(unavailable);
            var invalid = boundAnswer(gateway, cli, root, Query.of("path", "../bad.alpha"), 2);
            assertThat(invalid.path("error").asText()).isEqualTo("index.receipt_path_outside_root");
            var conflict = boundAnswer(gateway, cli, root, Query.of("path", "x", "limit", 1), 2);
            assertThat(conflict.path("error").asText()).isEqualTo("index.receipt_arguments_conflict");

            Files.writeString(sidecar, "wrong digest");
            assertThat(boundAnswer(gateway, cli, root, lookup, 0)).isEqualTo(unavailable);
            Files.write(publication, complete);
            assertThat(boundAnswer(gateway, cli, root, lookup, 0)).isEqualTo(
                    JSON.valueToTree(Map.of("status", "RECEIPTS_UNAVAILABLE", "reason", "digest_mismatch")));
            Files.write(sidecar, receipts);
            assertThat(boundAnswer(gateway, cli, root, listing, 0)).isEqualTo(baseline);
            assertThat(boundAnswer(gateway, cli, root, lookup, 0)).isEqualTo(details);
        } finally {
            cli.close();
            service.release();
        }
    }

    private JsonNode boundAnswer(McpToolGateway gateway, RetrievalCliFacade cli, Path root, Query query,
            int expectedExit) throws Exception {
        Map<String, Object> arguments = new LinkedHashMap<>(query.mcp());
        arguments.put("action", "receipts");
        arguments.put("projectRoot", root.toString());
        var response = ServedReplyFixture.call(gateway, TOOL, arguments).restored();
        assertThat(SchemaValidator.validate(ServedSchemas.served().outputSchema(TOOL), response)).isEmpty();

        var out = new ByteArrayOutputStream();
        var args = new ArrayList<>(List.of("index", "receipts"));
        args.addAll(query.cli());
        int exit = JavaRetrievalCli.execute(args.toArray(String[]::new), cli,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertThat(exit).isEqualTo(expectedExit);
        assertThat(JSON.readTree(out.toByteArray())).isEqualTo(response);
        return response;
    }

    @Test
    void aCursorMustFollowItsOriginalFiltersOnBothInterfaces() throws Exception {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        ReceiptFixtures.index(root, true);
        RetrievalService service = ReceiptFixtures.factory().create(root);
        try {
            service.loadStoredIndex(root);
            String plugin = ReceiptFixtures.ALPHA;
            var first = ask(service, root, Query.of("reason", "parse_failed", "plugin", plugin, "limit", 1));
            String cursor = first.cli().path("nextCursor").asText();
            assertThat(first.mcp()).isEqualTo(first.cli());
            assertThat(cursor).isNotBlank();
            var rest = ask(service, root, Query.of("cursor", cursor, "limit", 4, "plugin", plugin,
                    "reason", "parse_failed"));
            assertThat(rest.exit()).isZero();
            assertThat(rest.mcp()).isEqualTo(rest.cli());
            assertThat(rest.mcp().path("totals")).isEqualTo(first.cli().path("totals"));
            assertThat(rest.mcp().path("receipts").size()).isEqualTo(3);
            assertThat(rest.mcp().path("receipts").get(0).path("path").asText()).isEqualTo("src/bad2.alpha");
            assertThat(rest.mcp().has("nextCursor")).isFalse();
            for (Query changed : List.of(Query.of("cursor", cursor), Query.of("plugin", plugin, "cursor", cursor),
                    Query.of("reason", "parse_failed", "cursor", cursor),
                    Query.of("plugin", plugin, "reason", "too_large", "cursor", cursor))) {
                var result = ask(service, root, changed);
                assertThat(result.exit()).as(changed.toString()).isEqualTo(2);
                assertThat(result.cli()).isEqualTo(result.mcp());
                assertThat(result.cli().path("error").asText()).isEqualTo("index.receipt_cursor_stale");
            }
        } finally {
            service.release();
        }
    }

    @Test
    void aFailedOptionalWriteIsExplicitUntilPublicationBecomesUncertain() throws Exception {
        Path root = ReceiptFixtures.tree(dir.resolve("project"));
        ReceiptFixtures.index(root, true);
        io.effective.retrieval.core.runtime.index.ReceiptWriteFault.publish(root);
        var service = ReceiptFixtures.factory().create(root);
        var cli = RetrievalCliFacade.withRuntimeFactory(ReceiptFixtures.factory());
        try {
            service.loadStoredIndex(root);
            cli.switchProject(root);
            var gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
            var listing = Query.of("limit", 1);
            var path = Query.of("path", "src/both.alpha");
            var expected = JSON.valueToTree(Map.of("status", "RECEIPTS_UNAVAILABLE", "reason", "sidecar_write_failed"));
            assertThat(boundAnswer(gateway, cli, root, listing, 0)).isEqualTo(expected);
            assertThat(boundAnswer(gateway, cli, root, path, 0)).isEqualTo(expected);
            var file = IndexingCoordinator.workspacePath(root).resolve("index-publication.json").toFile();
            var pending = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(file);
            pending.put("phase", "PENDING");
            JSON.writeValue(file, pending);
            var masked = JSON.valueToTree(Map.of("status", "RECEIPTS_UNAVAILABLE", "reason", "publication_unavailable"));
            assertThat(boundAnswer(gateway, cli, root, listing, 0)).isEqualTo(masked);
            assertThat(boundAnswer(gateway, cli, root, path, 0)).isEqualTo(masked);
        } finally {
            cli.close();
            service.release();
        }
    }

    private void assertCursorStale(Path root, String cursor, String generation, String digest) throws Exception {
        var service = ReceiptFixtures.factory().create(root);
        try {
            service.loadStoredIndex(root);
            assertThat(ReceiptFixtures.manifest(root).generationId()).isEqualTo(generation);
            assertThat(ReceiptFixtures.summary(root).sidecarSha256()).isEqualTo(digest);
            assertThat(ReceiptFixtures.receipts(root)).isPresent();
            var restart = ask(service, root, Query.of("limit", 1));
            assertThat(restart.exit()).isZero();
            assertThat(restart.cli()).isEqualTo(restart.mcp());
            assertThat(restart.cli().path("generationId").asText()).isEqualTo(generation);
            var answer = ask(service, root, Query.of("cursor", cursor));
            assertThat(answer.exit()).isEqualTo(2);
            assertThat(answer.cli()).isEqualTo(answer.mcp());
            assertThat(answer.cli().path("error").asText()).isEqualTo("index.receipt_cursor_stale");
        } finally {
            service.release();
        }
    }

    @Test
    void replayAgainstAnotherRootGenerationOrVerifiedDigestRequiresARestart() throws Exception {
        Path root = ReceiptFixtures.tree(dir.resolve("original"));
        String generation = ReceiptFixtures.index(root, true).artifactGenerationId();
        String digest = ReceiptFixtures.summary(root).sidecarSha256();
        var service = ReceiptFixtures.factory().create(root);
        Path bundle = dir.resolve("same.bundle");
        String cursor;
        try {
            service.loadStoredIndex(root);
            var first = ask(service, root, Query.of("limit", 1));
            cursor = first.mcp().path("nextCursor").asText();
            assertThat(cursor).isNotEmpty();
            assertThat(first.cli()).isEqualTo(first.mcp());
            assertThat(service.exportSnapshot(bundle).freshness()).isNotEqualTo("FAILED");
        } finally {
            service.release();
        }

        Path imported = ReceiptFixtures.tree(dir.resolve("imported"));
        var target = ReceiptFixtures.factory().create(imported);
        try {
            assertThat(target.importSnapshot(bundle, true).freshness()).isNotEqualTo("FAILED");
        } finally {
            target.release();
        }
        assertCursorStale(imported, cursor, generation, digest);

        // Re-encode only the gzip header's modification time. The JSON and receipt counts remain identical.
        Path file = SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(root));
        byte[] original = Files.readAllBytes(file);
        byte[] changed = original.clone();
        changed[4] ^= 1;
        Files.write(file, changed);
        String nextDigest = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(changed));
        var manifestPath = IndexingCoordinator.manifestPath(root);
        String manifest = Files.readString(manifestPath);
        assertThat(nextDigest).isNotEqualTo(digest);
        Files.writeString(manifestPath, manifest.replace(digest, nextDigest));
        assertCursorStale(root, cursor, generation, nextDigest);

        Files.write(file, original);
        Files.writeString(manifestPath, manifest);
        String rebuilt = ReceiptFixtures.index(root, true).artifactGenerationId();
        assertThat(rebuilt).isNotEqualTo(generation);
        assertCursorStale(root, cursor, rebuilt, digest);
    }
}
