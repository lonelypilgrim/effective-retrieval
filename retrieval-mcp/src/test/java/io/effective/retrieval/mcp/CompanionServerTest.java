package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.McpEntrypointFixture.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompanionServerTest {
    private static final String TOOL = "incoming_evidence";
    private static final String MANAGE = "manage_project_index";
    private static final String SOURCE = "src/main/java/p/Store.java";
    private static final String TARGET = "java.method:p.Store#save()";
    private static final String CALLER = "java.method:p.Store#flush()";
    private static final int LIMIT = 8 * 1024 * 1024;

    @Test
    void onlyTheDedicatedChildExtendsTheAdvancedGateway() {
        var core = McpServerMain.gatewayForTier(false);
        var advanced = McpServerMain.gatewayForTier(true);
        var child = CompanionServer.gateway();
        assertThat(core.descriptorFor(TOOL)).isEmpty();
        assertThat(advanced.descriptorFor(TOOL)).isEmpty();
        var privateRead = child.descriptorFor(TOOL).orElseThrow();
        assertThat(privateRead.inputSchemaRef()).isEqualTo("mcp/companion/incoming.schema.json");
        assertThat(privateRead.maxResponseSize()).isEqualTo(LIMIT);
        assertThat(child.descriptors()).filteredOn(descriptor -> !TOOL.equals(descriptor.name()))
                .containsExactlyInAnyOrderElementsOf(advanced.descriptors());
    }

    @Test
    void servedSchemaDeclaresClosedInputsAndBoundedDistinctSelections() {
        var definition = McpServerMain.servedToolDefinitions(CompanionServer.gateway()).stream()
                .filter(tool -> TOOL.equals(tool.get("name"))).findFirst().orElseThrow();
        JsonNode schema = JSON.valueToTree(definition.get("inputSchema"));
        assertThat(schema.path("type").asText()).isEqualTo("object");
        assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(schema.path("required")).extracting(JsonNode::asText)
                .containsExactlyInAnyOrder("rootHash", "generation", "ids");
        var properties = schema.path("properties");
        assertThat(properties.fieldNames()).toIterable()
                .containsExactlyInAnyOrder("rootHash", "generation", "ids", "relation");
        assertThat(properties.at("/rootHash/type").asText()).isEqualTo("string");
        assertThat(properties.at("/generation/type").asText()).isEqualTo("string");
        assertThat(properties.at("/ids/type").asText()).isEqualTo("array");
        assertThat(properties.at("/ids/items/type").asText()).isEqualTo("string");
        assertThat(properties.at("/ids/minItems").asInt()).isZero();
        assertThat(properties.at("/relation/enum")).extracting(JsonNode::asText)
                .containsExactlyInAnyOrder("calls", "inventory");
        assertThat(properties.at("/ids/maxItems").asInt()).isEqualTo(800);
        assertThat(properties.at("/ids/uniqueItems").asBoolean()).isTrue();
    }

    @Test
    void oneBoundSessionProjectsDeclarationsThenOnlyIncomingCallEvidence(@TempDir Path dir) throws Exception {
        Project project = index(dir.resolve("dépôt"));
        String frames = request(1, MANAGE, project.bind())
                + request(2, TOOL, project.declarations(TARGET, CALLER))
                + request(3, TOOL, project.calls(TARGET))
                + request(4, TOOL, project.calls(CALLER))
                + request(5, TOOL, project.calls(TARGET));
        var replies = serve(CompanionServer.gateway(), frames, 5);
        var bound = McpEntrypointFixture.toolCallContent(replies.getFirst());
        assertThat(bound.path("artifactGenerationId").asText()).isEqualTo(project.generation());
        assertThat(bound.path("graphGenerationId").asText()).isEqualTo(project.generation());
        var declarations = decode(replies.get(1), project, TARGET, CALLER);
        assertThat(declarations.path("links")).isEqualTo(JSON.createArrayNode());
        assertThat(declarations.path("artifacts")).extracting(row -> row.path("id").asText())
                .containsExactlyInAnyOrder(TARGET, CALLER);
        var incoming = decode(replies.get(2), project, TARGET);
        assertThat(incoming.path("artifacts")).extracting(row -> row.path("id").asText())
                .containsExactlyInAnyOrder(TARGET, CALLER);
        var call = incoming.at("/links/0");
        assertThat(incoming.path("links")).hasSize(1);
        assertThat(call.path("sourceId").asText()).isEqualTo(CALLER);
        assertThat(call.path("targetId").asText()).isEqualTo(TARGET);
        assertThat(call.path("type").asText()).isEqualTo("calls");
        assertThat(call.path("producer").asText()).isEqualTo("java-source");
        assertThat(call.at("/fields/sourcePath").asText()).isEqualTo(SOURCE);
        assertThat(call.at("/fields/candidateIds")).isEqualTo(JSON.createArrayNode().add(TARGET));
        assertThat(call.at("/evidence/0/lineStart").asInt()).isEqualTo(5);
        assertThat(call.at("/evidence/0/lineEnd").asInt()).isEqualTo(5);
        try (var stream = new GZIPInputStream(Files.newInputStream(IndexingCoordinator.graphSnapshotPath(project.root())))) {
            var links = JSON.readTree(stream).path("links");
            assertThat(links).filteredOn(link -> TARGET.equals(link.path("targetId").textValue())
                    && "calls".equals(link.path("type").textValue())).singleElement().satisfies(original -> {
                        assertThat(call.required("id")).isEqualTo(original.required("id"));
                        assertThat(call.required("confidence")).isEqualTo(original.required("confidence"));
                        assertThat(call.required("generationId")).isEqualTo(original.required("generationId"));
                    });
        }
        var empty = decode(replies.get(3), project, CALLER);
        assertThat(empty.path("links")).isEqualTo(JSON.createArrayNode());
        assertThat(empty.path("artifacts")).extracting(row -> row.path("id").asText()).containsExactly(CALLER);
        assertThat(decode(replies.get(4), project, TARGET)).isEqualTo(incoming);
    }

    @Test
    void inspectDoesNotBindAndSwitchingDropsThePreviousProject(@TempDir Path dir) throws Exception {
        var first = index(dir.resolve("one"));
        var second = index(dir.resolve("two"));
        var inspect = Map.<String, Object>of("action", "inspect", "projectRoot", first.root().toString());
        String frames = request(1, MANAGE, inspect)
                + request(2, TOOL, first.calls(TARGET))
                + request(3, MANAGE, first.bind())
                + request(4, TOOL, first.calls(TARGET))
                + request(5, MANAGE, second.bind())
                + request(6, TOOL, first.calls(TARGET))
                + request(7, TOOL, second.calls(TARGET));
        var replies = serve(CompanionServer.gateway(), frames, 7);
        assertThat(McpEntrypointFixture.toolCallContent(replies.getFirst()).path("artifactGenerationId").asText())
                .isEqualTo(first.generation());
        assertRefused(replies.get(1));
        decode(replies.get(3), first, TARGET);
        assertRefused(replies.get(5));
        decode(replies.get(6), second, TARGET);
    }

    @Test
    void invalidSelectionsNeverYieldPartialEvidenceOrChangeTheBinding(@TempDir Path dir) throws Exception {
        var project = index(dir);
        var gateway = CompanionServer.gateway();
        var valid = project.calls(TARGET);
        var before = serve(gateway, request(1, MANAGE, project.bind()) + request(2, TOOL, valid), 2);
        var expected = decode(before.getLast(), project, TARGET);
        for (String key : List.of("rootHash", "generation", "ids")) {
            var missing = new HashMap<>(valid);
            missing.remove(key);
            assertRefused(serve(gateway, request(1, TOOL, missing), 1).getFirst());
        }
        reject(gateway, valid, "rootHash", sha256(dir.resolve("different").toString().getBytes(UTF_8)));
        reject(gateway, valid, "rootHash", project.rootHash().toUpperCase(java.util.Locale.ROOT));
        reject(gateway, valid, "rootHash", 123);
        reject(gateway, valid, "generation", project.generation() + "-old");
        reject(gateway, valid, "generation", " ");
        reject(gateway, valid, "generation", true);
        reject(gateway, valid, "ids", TARGET);
        reject(gateway, valid, "ids", List.of());
        reject(gateway, valid, "ids", List.of("  "));
        reject(gateway, valid, "ids", List.of(42));
        reject(gateway, valid, "ids", List.of(TARGET, CALLER));
        reject(gateway, valid, "relation", "declares");
        reject(gateway, valid, "relation", null);
        reject(gateway, valid, "relation", List.of("calls"));
        reject(gateway, valid, "projectRoot", project.root().toString());
        var declarations = project.declarations(TARGET);
        reject(gateway, declarations, "ids", List.of(TARGET, TARGET));
        reject(gateway, declarations, "ids", List.of(TARGET, "java.method:p.Store#missing()"));
        reject(gateway, declarations, "ids", Arrays.asList(TARGET, null));
        var after = serve(gateway, request(1, TOOL, valid), 1);
        assertThat(decode(after.getFirst(), project, TARGET)).isEqualTo(expected);
    }

    @Test
    void selectionCapAppliesEvenWhenEveryIdExists(@TempDir Path dir) throws Exception {
        Path folder = Files.createDirectories(dir.resolve(SOURCE).getParent());
        var source = new StringBuilder("package p; public class Store {\n");
        String[] ids = new String[801];
        for (int i = 0; i < ids.length; i++) {
            source.append("void save").append(i).append("() {}\n");
            ids[i] = "java.method:p.Store#save" + i + "()";
        }
        Files.writeString(folder.resolve("Store.java"), source.append("}\n"));
        var project = publish(dir.toRealPath());
        String[] allowed = Arrays.copyOf(ids, 800);
        String frames = request(1, MANAGE, project.bind())
                + request(2, TOOL, project.declarations(allowed))
                + request(3, TOOL, project.declarations(ids))
                + request(4, TOOL, project.declarations(ids[800]));
        var replies = serve(CompanionServer.gateway(), frames, 4);
        var result = decode(replies.get(1), project, allowed);
        assertThat(result.path("artifacts")).extracting(row -> row.path("id").asText())
                .containsExactlyInAnyOrder(allowed);
        assertRefused(replies.get(2));
        var last = decode(replies.getLast(), project, ids[800]);
        assertThat(last.at("/artifacts/0/id").asText()).isEqualTo(ids[800]);
    }

    @Test
    void incompleteWarmPublicationCannotLeakThePreviousResult(@TempDir Path dir) throws Exception {
        var project = index(dir);
        var gateway = CompanionServer.gateway();
        var read = project.calls(TARGET);
        var first = serve(gateway, request(1, MANAGE, project.bind()) + request(2, TOOL, read), 2);
        var expected = decode(first.getLast(), project, TARGET);
        Path snapshot = IndexingCoordinator.graphSnapshotPath(project.root());
        byte[] saved = Files.readAllBytes(snapshot);
        Files.writeString(snapshot, "broken snapshot");
        assertRefused(serve(gateway, request(1, TOOL, read), 1).getFirst());
        Files.write(snapshot, saved);
        var recovered = serve(gateway, request(1, TOOL, read), 1);
        assertThat(decode(recovered.getFirst(), project, TARGET)).isEqualTo(expected);
    }

    @Test
    void base64ExpansionLeavesRoomForTheEnvelopeAndNeverReturnsAPrefix() {
        int maximumRawBytes = 6 * 1024 * 1024 - 128;
        byte[] raw = new byte[maximumRawBytes];
        Arrays.fill(raw, (byte) 'a');
        raw[0] = raw[raw.length - 1] = '"';
        var accepted = CompanionServer.envelope(raw);
        assertThat(accepted).containsOnlyKeys("payload");
        String payload = (String) accepted.get("payload");
        assertThat(payload.length()).isEqualTo(4 * ((raw.length + 2) / 3));
        assertThat(Base64.getDecoder().decode(payload)).isEqualTo(raw);
        assertThat(payload.length() + "{\"payload\":\"\"}".length()).isLessThanOrEqualTo(LIMIT);
        assertThat(CompanionServer.envelope(Arrays.copyOf(raw, raw.length + 1)))
                .isEqualTo(Map.of("status", "unavailable"));
    }


    @Test
    void inventoryIsAnIndependentBoundOperation(@TempDir Path dir) throws Exception {
        Project project = index(dir);
        var gateway = CompanionServer.gateway();
        var inventory = new HashMap<>(project.declarations());
        inventory.put("relation", "inventory");
        String frames = request(1, TOOL, inventory)
                + request(2, MANAGE, project.bind())
                + request(3, TOOL, inventory)
                + request(4, TOOL, project.calls(TARGET));
        var replies = serve(gateway, frames, 4);
        assertRefused(replies.getFirst());
        var content = McpEntrypointFixture.toolCallContent(replies.get(2));
        var data = JSON.readTree(Base64.getDecoder().decode(content.required("payload").textValue()));
        assertThat(data.required("generation").asText()).isEqualTo(project.generation());
        assertThat(data.required("rootHash").asText()).isEqualTo(project.rootHash());
        assertThat(data.required("files")).hasSize(2);
        for (String name : List.of(SOURCE, SOURCE.replace("Store", "Other"))) {
            var digest = sha256(Files.readAllBytes(project.root().resolve(name)));
            assertThat(data.required("files").required(name).asText()).isEqualTo("sha256:" + digest);
        }
        assertThat(data.required("ids")).isEmpty();
        assertThat(data.required("artifacts")).isEmpty();
        assertThat(data.required("links")).isEmpty();
        decode(replies.getLast(), project, TARGET);
        reject(gateway, inventory, "ids", List.of(TARGET));
        reject(gateway, inventory, "generation", "earlier");
        reject(gateway, inventory, "rootHash", "0".repeat(64));
        reject(gateway, inventory, "extra", "private");
        reject(gateway, inventory, "relation", "calls");
        assertRefused(serve(gateway, request(1, TOOL, project.declarations()), 1).getFirst());
    }

    private static void reject(McpToolGateway gateway, Map<String, Object> valid, String key, Object value)
            throws Exception {
        var invalid = new HashMap<>(valid);
        invalid.put(key, value);
        assertRefused(serve(gateway, request(1, TOOL, invalid), 1).getFirst());
    }

    private static void assertRefused(JsonNode reply) throws Exception {
        assertThat(McpEntrypointFixture.toolCallContent(reply))
                .isEqualTo(JSON.createObjectNode().put("status", "unavailable"));
    }

    private static JsonNode decode(JsonNode reply, Project project, String... ids) throws Exception {
        assertThat(JSON.writeValueAsBytes(reply).length).isLessThanOrEqualTo(LIMIT);
        var content = McpEntrypointFixture.toolCallContent(reply);
        assertThat(content.fieldNames()).toIterable().containsExactly("payload");
        var projection = JSON.readTree(Base64.getDecoder().decode(content.required("payload").textValue()));
        assertThat(projection.fieldNames()).toIterable()
                .containsExactlyInAnyOrder("rootHash", "generation", "ids", "artifacts", "links", "files", "digests");
        Path graph = IndexingCoordinator.graphSnapshotPath(project.root());
        assertThat(projection.path("digests")).extracting(JsonNode::asText)
                .containsExactly(sha256(Files.readAllBytes(graph)),
                        sha256(Files.readAllBytes(graph.resolveSibling("fact-cache.json.gz"))));
        assertThat(projection.path("rootHash").asText()).isEqualTo(project.rootHash());
        assertThat(projection.path("generation").asText()).isEqualTo(project.generation());
        assertThat(projection.path("ids")).extracting(JsonNode::asText).containsExactly(ids);
        var fileHash = "sha256:" + sha256(Files.readAllBytes(project.root().resolve(SOURCE)));
        assertThat(projection.path("files")).isEqualTo(JSON.createObjectNode().put(SOURCE, fileHash));
        assertThat(projection.findValues("snippet")).isEmpty();
        assertThat(projection.findValues("reason")).isEmpty();
        assertThat(projection.toString()).doesNotContain("source-only marker", "unrelated()");
        return projection;
    }

    private static String request(int id, String tool, Map<String, Object> args) throws Exception {
        return McpEntrypointFixture.line(JSON.writeValueAsString(Map.of(
                "jsonrpc", "2.0", "id", id, "method", "tools/call",
                "params", Map.of("name", tool, "arguments", args))));
    }

    private static List<JsonNode> serve(McpToolGateway gateway, String frames, int count) throws Exception {
        var session = McpEntrypointFixture.invoke(gateway, frames);
        assertThat(session.exitCode()).as(session.stderr()).isZero();
        var replies = McpEntrypointFixture.lineResponses(session.stdout());
        assertThat(replies).hasSize(count);
        for (int i = 0; i < count; i++) {
            var reply = replies.get(i);
            assertThat(reply.path("id").asInt()).isEqualTo(i + 1);
            assertThat(reply.has("error")).as("reply %s", i + 1).isFalse();
            assertThat(reply.at("/result/content")).hasSize(1);
            assertThat(reply.at("/result/content/0/type").asText()).isEqualTo("text");
        }
        return replies;
    }

    private record Project(Path root, String rootHash, String generation) {
        Map<String, Object> bind() {
            return Map.of("action", "bind", "projectRoot", root.toString());
        }

        Map<String, Object> declarations(String... ids) {
            return Map.of("rootHash", rootHash, "generation", generation, "ids", List.of(ids));
        }

        Map<String, Object> calls(String target) {
            return Map.of("rootHash", rootHash, "generation", generation, "ids", List.of(target), "relation", "calls");
        }
    }

    private static Project index(Path directory) throws Exception {
        Path root = Files.createDirectories(directory).toRealPath();
        Path folder = Files.createDirectories(root.resolve(SOURCE).getParent());
        Files.writeString(folder.resolve("Store.java"), """
                package p;
                public class Store {
                    private void save() {}
                    public void flush() {
                        save(); // source-only marker
                    }
                }
                """);
        Files.writeString(folder.resolve("Other.java"), "package p; public class Other { void unrelated() {} }");
        return publish(root);
    }

    private static Project publish(Path root) throws Exception {
        var service = RetrievalRuntimeFactory.localDefault().create(root);
        try {
            var status = service.indexProject(root);
            assertThat(status.freshness()).isEqualTo("FRESH");
            return new Project(root, sha256(root.toString().getBytes(UTF_8)), status.artifactGenerationId());
        } finally {
            service.release();
        }
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
