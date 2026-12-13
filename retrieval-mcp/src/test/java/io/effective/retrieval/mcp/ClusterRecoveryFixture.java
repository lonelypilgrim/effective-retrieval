package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.cluster.core.ClusterPersistence;
import io.effective.retrieval.cluster.core.ClusterStateStore;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Real factory/default indexing step, persisted transactions, and production MCP registration. */
final class ClusterRecoveryFixture implements AutoCloseable {
    static final ObjectMapper JSON = new ObjectMapper();
    static final String FIRST = "java.class:Billing";
    static final String EXTRA = "java.class:Dispatch";
    static final String SOURCE = "src/main/java/graph.node";
    static final String CORRUPTION = "{DO_NOT_ECHO_CLUSTER_STORAGE_CONTENT_OR_EXCEPTION";
    static final String ENABLE_ADVICE = "Enable clustering via pluginSettings.clustering.enabled=true and reindex.";
    static final List<String> FIRST_MEMBERS = List.of(FIRST, "java.class:Orders", "java.class:Stock");
    static final List<String> SPLIT_EXTRAS = List.of("java.class:Ledger", "java.class:Payroll", "java.class:Tax");
    final Path root;
    final RetrievalRuntimeFactory factory;
    RetrievalService service;
    McpToolGateway gateway;
    private McpRetrievalFacade asyncFacade;
    private String jobId;

    ClusterRecoveryFixture(Path root, boolean enabled, boolean connected) throws Exception {
        this(root, enabled, connected, false);
    }

    /**
     * Feature 518: {@code split} adds {@link #SPLIT_EXTRAS} and links the six artifacts as two chains of three
     * (the default minimum cluster size), so clustering yields TWO clusters and a {@code get_cluster_info} list
     * can be paged.
     */
    ClusterRecoveryFixture(Path root, boolean enabled, boolean connected, boolean split) throws Exception {
        this.root = root;
        Files.createDirectories(root.resolve("src/main/java"));
        Files.writeString(root.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>fixture</groupId>"
                        + "<artifactId>cluster-recovery</artifactId><version>1</version></project>");
        Files.writeString(root.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: " + enabled + "\n    algorithm: wcc\n");
        edit(3);
        factory = RetrievalRuntimeFactory.withPlugins(List.of(plugin(connected, split)));
        service = factory.create(root);
        try {
            assertThat(service.indexProjectForced(root).freshness()).isEqualTo("FRESH");
            installReaderGateway();
            if (enabled) {
                assertThat(stateDirectory().resolve("control.json")).exists();
                assertThat(state().available()).isTrue();
                assertThat(state().snapshot().clusterCount()).isEqualTo(connected ? (split ? 2 : 1) : 0);
            } else {
                assertThat(stateDirectory()).doesNotExist();
            }
        } catch (Exception | Error failure) {
            service.release();
            throw failure;
        }
    }

    void edit(int artifacts) throws IOException {
        Files.writeString(root.resolve(SOURCE), Integer.toString(artifacts));
    }

    RetrievalStatus nextGeneration() throws IOException {
        edit(4);
        RetrievalStatus result = service.indexProjectForced(root);
        assertThat(result.freshness()).isEqualTo("FRESH");
        return result;
    }

    void restartReader() {
        service.release();
        service = factory.create(root);
        assertThat(service.loadStoredIndex(root).freshness()).isEqualTo("FRESH");
        installReaderGateway();
    }

    private void installReaderGateway() {
        gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), factory);
    }

    Path workspace() { return IndexingCoordinator.workspacePath(root); }
    Path stateDirectory() { return workspace().resolve("cluster-state"); }
    ClusterStateStore.LoadOutcome state() { return new ClusterPersistence().loadDetailed(workspace()); }
    String generation() { return service.status().artifactGenerationId(); }
    String clusterId() { return state().snapshot().clusters().getFirst().id(); }

    Path referencedSlot(String reference) throws IOException {
        JsonNode control = JSON.readTree(stateDirectory().resolve("control.json").toFile());
        assertThat(control.path(reference).path("slot").isIntegralNumber()).isTrue();
        return stateDirectory().resolve("slot-" + control.path(reference).path("slot").intValue() + ".json");
    }

    void damage(String target) throws IOException {
        switch (target) {
            case "control" -> Files.writeString(stateDirectory().resolve("control.json"), CORRUPTION.repeat(100));
            case "current" -> Files.writeString(referencedSlot("current"), CORRUPTION);
            case "missing-primary", "null-primary" -> {
                Path slot = referencedSlot("current");
                JsonNode state = JSON.readTree(slot.toFile());
                JsonNode member = state.path("snapshot").path("memberships").path(FIRST);
                assertThat(member.isObject()).as("real producer membership for %s", FIRST).isTrue();
                assertThat(member.path("primaryClusterId").asText()).isNotBlank();
                if (target.equals("missing-primary")) ((ObjectNode) member).remove("primaryClusterId");
                else ((ObjectNode) member).putNull("primaryClusterId");
                Files.write(slot, JSON.writeValueAsBytes(state));
            }
            case "slots" -> {
                Path current = referencedSlot("current");
                Path previous = referencedSlot("previous");
                Files.writeString(current, CORRUPTION);
                Files.writeString(previous, CORRUPTION);
            }
            default -> throw new IllegalArgumentException(target);
        }
    }

    void obstructCandidate() throws IOException {
        Path candidate = Files.createDirectory(stateDirectory().resolve("slot.tmp"));
        Files.writeString(candidate.resolve("blocker"), "deterministic nonempty directory");
    }

    JsonNode call(String tool, Map<String, Object> arguments) throws Exception {
        return call(gateway, tool, arguments);
    }

    static JsonNode call(McpToolGateway gateway, String tool, Map<String, Object> arguments) throws Exception {
        String body = JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", "cluster-recovery", "method",
                "tools/call", "params", Map.of("name", tool, "arguments", arguments)));
        var invocation = McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(body));
        assertThat(invocation.exitCode()).isZero();
        JsonNode response = McpEntrypointFixture.responses(invocation.stdout()).getFirst();
        assertThat(response.has("error")).as(response.toString()).isFalse();
        return McpEntrypointFixture.toolCallContent(response);
    }

    JsonNode architecture() throws Exception { return call("get_architecture", Map.of()); }
    JsonNode structure() throws Exception { return call("describe_artifact_structure", Map.of("artifactId", FIRST)); }

    JsonNode cluster(String mode, String id) throws Exception {
        return call("get_cluster_info", switch (mode) {
            case "list" -> Map.of();
            case "describe" -> Map.of("clusterId", id);
            case "for-artifact" -> Map.of("artifactId", FIRST);
            default -> throw new IllegalArgumentException(mode);
        });
    }

    JsonNode startAsyncForced() throws Exception {
        asyncFacade = McpRetrievalFacade.withRuntimeFactory(factory);
        gateway = McpServerMain.gatewayForTier(true, asyncFacade, factory);
        JsonNode accepted = call("manage_project_index", Map.of("action", "reindex", "projectRoot",
                root.toString(), "force", true, "freshnessTtlSeconds", 0));
        jobId = accepted.path("jobId").asText(null);
        assertThat(jobId).isNotBlank();
        return accepted;
    }

    RetrievalStatus awaitAsync() { return AsyncIndexReleaseFixture.awaitTerminal(asyncFacade, root, jobId); }

    Map<String, String> ownedBytes() throws IOException {
        var result = new TreeMap<String, String>();
        for (String name : List.of("cluster-state", "cluster-snapshot.json", "cluster-lineage.json")) {
            Path owned = workspace().resolve(name);
            if (!Files.exists(owned)) continue;
            try (var paths = Files.walk(owned)) {
                for (Path path : paths.toList()) {
                    result.put(workspace().relativize(path).toString(), Files.isDirectory(path) ? "<directory>"
                            : Base64.getEncoder().encodeToString(Files.readAllBytes(path)));
                }
            }
        }
        return result;
    }

    static JsonNode diagnostic(JsonNode payload, String code) {
        List<JsonNode> matches = new ArrayList<>();
        payload.path("diagnostics").forEach(d -> { if (code.equals(d.path("code").asText())) matches.add(d); });
        assertThat(matches).as("exactly one %s in %s", code, payload).hasSize(1);
        return matches.getFirst();
    }

    static List<String> codes(JsonNode payload) {
        List<String> codes = new ArrayList<>();
        payload.path("diagnostics").forEach(d -> codes.add(d.path("code").asText()));
        return codes;
    }

    static ObjectNode without(JsonNode payload, String... fields) {
        ObjectNode copy = payload.deepCopy();
        copy.remove(List.of(fields));
        return copy;
    }

    private static RetrievalPlugin plugin(boolean connected, boolean split) {
        return new RetrievalPlugin() {
            @Override public PluginDescriptor descriptor() {
                return new PluginDescriptor("cluster-mcp-fixture", "1", List.of(), List.of(), List.of("java.class"),
                        List.of("calls"), List.of(), List.of(), List.of(), List.of());
            }
            @Override public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> {
                    try {
                        List<String> ids = new ArrayList<>(FIRST_MEMBERS);
                        if (split) ids.addAll(SPLIT_EXTRAS);
                        if (Files.readString(root.resolve(SOURCE)).equals("4")) ids.add(EXTRA);
                        return ids.stream().map(id -> {
                            String name = id.substring(id.indexOf(':') + 1);
                            return new Artifact(id, "java.class", "shop", name, "shop." + name, "Service " + name,
                                    name, SOURCE + ":1", Map.of(), "cluster-mcp-fixture", "fixture", List.of(evidence()));
                        }).toList();
                    } catch (IOException failure) { throw new UncheckedIOException(failure); }
                });
            }
            @Override public List<LinkExtractor> linkExtractors() {
                return List.of(context -> {
                    List<Link> links = new ArrayList<>();
                    List<String> ids = context.artifacts().stream().map(Artifact::id).sorted().toList();
                    for (int i = 1; connected && i < ids.size(); i++) {
                        if (split && i == 3) {
                            continue; // two chains of three: Billing-Ledger-Orders and Payroll-Stock-Tax
                        }
                        String source = ids.get(i - 1), target = ids.get(i);
                        links.add(new Link("call:" + source + ":" + target, source, target, "calls", Confidence.EXACT,
                                "fixture call", Map.of(), "cluster-mcp-fixture", "fixture", List.of(evidence())));
                    }
                    return links;
                });
            }
        };
    }

    private static Evidence evidence() {
        return new Evidence("cluster-mcp-fixture", SOURCE, 1, 1, "fixture", "fixture graph", Confidence.EXACT);
    }

    @Override public void close() throws Exception {
        if (asyncFacade != null) {
            // Await before releasing anything: coordinator cancellation alone is not a safe TempDir release.
            if (jobId != null) awaitAsync();
            Set<RetrievalService> owned = Collections.newSetFromMap(new IdentityHashMap<>());
            owned.add(service);
            owned.add((RetrievalService) field(asyncFacade, "service"));
            owned.add((RetrievalService) field(asyncFacade, "activeService"));
            Object cache = field(asyncFacade, "boundServices");
            if (cache != null) {
                Map<?, ?> entries = (Map<?, ?>) field(cache, "entries");
                entries.values().forEach(value -> owned.add((RetrievalService) value));
            }
            owned.remove(null);
            owned.forEach(RetrievalService::release);
            ((AutoCloseable) field(asyncFacade, "asyncCoordinator")).close();
        } else {
            service.release();
        }
    }

    /** Cleanup only; behavior assertions always use the public producer and transport paths. */
    private static Object field(Object target, String name) throws ReflectiveOperationException {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
