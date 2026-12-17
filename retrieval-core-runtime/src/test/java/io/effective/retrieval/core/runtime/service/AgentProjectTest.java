package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AgentProjectTest {
    @TempDir Path directory;
    Path root;
    Path workspace;
    String generation;
    AtomicInteger calls = new AtomicInteger();

    @BeforeEach void setUp() throws Exception {
        root = Files.createDirectory(directory.toRealPath().resolve("store"));
        workspace = root.resolve(".effective-retrieval");
    }

    private AgentProject session(Function<Path, RetrievalStatus> bind) {
        return new AgentProject(root, bind, generation == null ? Map.of("sample", "2") : Map.of(), List.of("er_project"),
                name -> name.endsWith(".java"), name -> name.endsWith(".xml"));
    }

    private void publish() throws Exception {
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("Model.java"), "class Model {}");
        var factory = RetrievalRuntimeFactory.withPlugins(List.of());
        var service = factory.create(root);
        try { service.indexProject(root); } finally { service.release(); }
        var state = GenerationPublication.inspect(root);
        assertThat(state.reusable()).isTrue();
        generation = state.generation();
    }

    private RetrievalStatus status(String freshness, Path path, String graph) {
        calls.incrementAndGet();
        return new RetrievalStatus(generation, graph, freshness, List.of(), "SUCCEEDED",
                path.toString(), null, null, null, null, null, null, null);
    }

    private AgentProject normal() {
        return session(p -> status("FRESH", p, generation));
    }

    @Test void missingDoesNotBindOrCreateWorkspace() {
        var session = normal();
        var result = session.project(Map.of());
        assertThat(result).containsEntry("freshness", "MISSING");
        assertThat(result).containsEntry("root", root.toString());
        assertThat(result).containsEntry("tools", List.of("er_project"));
        assertThat(result).containsEntry("plugins", Map.of("sample", "2"));
        assertThat(result).containsEntry("model", "unconfigured");
        assertThat(result).doesNotContainKeys("health", "generation");
        assertThat(calls.get()).isZero();
        assertThat(workspace).doesNotExist();
    }

    @Test void unavailableIsDistinctFromAnEmptyComparison() {
        var result = normal().project(Map.of("health", true));
        assertThat(result).containsEntry("freshness", "MISSING");
        assertThat(result).containsEntry("health", Map.of("status", "unavailable"));
        assertThat(workspace).doesNotExist();
    }

    @Test void validBindMustNameTheChosenProject() throws Exception {
        publish();
        var session = session(p -> {
            assertThat(p).isEqualTo(root);
            return status("FRESH", directory, generation);
        });
        var result = session.project(Map.of());
        assertThat(result).containsEntry("freshness", "UNKNOWN");
        assertThat(result).doesNotContainKey("generation");
        assertThat(calls.get()).isOne();
    }

    @Test void requestsDoNotInheritAnEarlierActiveProject() throws Exception {
        publish();
        var bound = new java.util.concurrent.atomic.AtomicReference<>(directory);
        var session = session(p -> {
            bound.set(p);
            return status("FRESH", p, generation);
        });
        var first = session.project(Map.of());
        assertThat(bound.get()).isEqualTo(root);
        bound.set(directory);
        var second = session.project(Map.of());
        assertThat(second).isEqualTo(first);
        assertThat(second).containsEntry("freshness", "FRESH");
        assertThat(second).containsEntry("generation", generation);
        assertThat(second).containsEntry("degradedExtraction", false);
        assertThat(bound.get()).isEqualTo(root);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test void graphOfAnotherGenerationCannotBeFresh() throws Exception {
        publish();
        var result = session(p -> status("FRESH", p, "prior")).project(Map.of());
        assertThat(result).containsEntry("freshness", "UNKNOWN");
        assertThat(result).doesNotContainKey("generation");
    }

    @Test void aStaleBindCannotIssueAnObservation() throws Exception {
        publish();
        var result = session(p -> status("STALE", p, generation)).project(Map.of("health", true));
        assertThat(result).containsEntry("freshness", "STALE");
        assertThat(result).containsEntry("health", Map.of("status", "unavailable"));
    }

    @Test void bindFailureIsNotAnInformationChannel() throws Exception {
        publish();
        var result = session(p -> { throw new IllegalStateException("secret"); }).project(Map.of());
        assertThat(result).containsEntry("freshness", "UNKNOWN");
        assertThat(result.toString()).doesNotContain("secret");
    }

    @Test void invalidationDuringBindDiscardsTheResult() throws Exception {
        publish();
        var session = session(p -> {
            try {
                Files.move(workspace, root.resolve("older"));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            return status("FRESH", p, generation);
        });
        assertThat(session.project(Map.of())).containsEntry("freshness", "UNKNOWN");
        assertThat(calls.get()).isOne();
        assertThat(session.project(Map.of())).containsEntry("freshness", "MISSING");
        assertThat(calls.get()).isOne();
    }

    @Test void observedReplacementIsTerminalEvenIfRestored() throws Exception {
        var session = normal();
        var old = Files.move(root, directory.resolve("old"));
        Files.createDirectory(root);
        assertThat(session.project(Map.of("bad", 1))).isEqualTo(Map.of("error", "project_unavailable"));
        Files.delete(root);
        Files.move(old, root);
        assertThat(session.project(Map.of())).isEqualTo(Map.of("error", "project_unavailable"));
        assertThat(normal().project(Map.of())).containsEntry("freshness", "MISSING");
    }

    @Test void identityCheckedAgainOnReturn() throws Exception {
        publish();
        var session = session(p -> {
            try {
                Files.move(root, directory.resolve("prior"));
                Files.createDirectory(root);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            return status("FRESH", p, generation);
        });
        assertThat(session.project(Map.of())).isEqualTo(Map.of("error", "project_unavailable"));
    }

    @Test void operatorSelectionRejectsAliasesAndMissingRoots() throws Exception {
        var link = Files.createSymbolicLink(directory.resolve("shortcut"), root);
        for (Path invalid : List.of(link, root.resolve("."), Path.of("store"), root.resolve("absent"))) {
            assertThrows(IllegalArgumentException.class, () -> new AgentProject(invalid, p -> null,
                    Map.of(), List.of("er_project"), n -> true, n -> false));
        }
    }

    @Test void malformedWorkspaceNeverLooksLikeAnAbsentIndex() throws Exception {
        Files.createDirectories(workspace);
        Files.writeString(workspace.resolve("index-publication.json"), "{");
        var result = normal().project(Map.of());
        assertThat(result).containsEntry("freshness", "UNKNOWN");
        assertThat(calls.get()).isZero();
    }

    @Test void neverFollowsWorkspaceAlias() throws Exception {
        Files.createSymbolicLink(workspace, directory);
        assertThat(normal().project(Map.of())).containsEntry("freshness", "UNKNOWN");
        assertThat(calls.get()).isZero();
    }

    @Test void oversizeReturnIsReplacedByAnError() {
        var session = new AgentProject(root, p -> null, Map.of("id", "界".repeat(23000)),
                List.of("er_project"), n -> true, n -> false);
        assertThat(session.project(Map.of())).isEqualTo(Map.of("error", "response_too_large"));
    }

    @ParameterizedTest
    @ValueSource(strings={"projectRoot", "mode", "maxBytes", "baseline", "health"})
    void rejectUnrecognizedOrIncorrectArguments(String key) {
        var result = normal().project(Map.of(key, "true"));
        assertThat(result).isEqualTo(Map.of("error", "invalid_request"));
        assertThat(calls.get()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings={"INVALID", "PARTIAL", "FAILED", "NOT_INDEXED", "INCOMPATIBLE"})
    void unverifiableStatesCannotIssueObservations(String state) throws Exception {
        publish();
        var client = session(p -> status(state, p, generation));
        var result = client.project(Map.of("health", true));
        assertThat(result).containsEntry("freshness", "UNKNOWN");
        assertThat(result).doesNotContainKey("generation");
        assertThat(result.get("health")).isEqualTo(Map.of("status","unavailable"));
        var baseline = Map.of("root","e".repeat(64),"config","a".repeat(64),"generation",generation);
        var comparison = client.project(Map.of("health", true, "baseline", baseline));
        assertThat(comparison).isEqualTo(Map.of("error","baseline_unavailable"));
        assertThat(calls.get()).isEqualTo(2);
    }
    @Test void repeatedProducerCannotHideMissingProducer() throws Exception {
        publish();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var path = workspace.resolve("index-manifest.json");
        var manifest = mapper.readTree(path.toFile());
        var producers = ((com.fasterxml.jackson.databind.node.ObjectNode)manifest).putArray("pluginStatuses");
        var row = producers.addObject().put("pluginId", "a").put("version", "1").put("runStatus", "COMPLETED");
        producers.add(row.deepCopy());
        mapper.writeValue(path.toFile(), manifest);
        var client = new AgentProject(root, p -> status("FRESH", p, generation),
                Map.of("a","1","b","1"),List.of("er_project"),name -> name.endsWith(".java"),name -> false);
        var duplicate = client.project(Map.of("health",true));
        assertThat(duplicate.get("freshness")).isEqualTo("STALE");
        assertThat(duplicate).doesNotContainKey("generation");
        assertThat(duplicate.get("health")).isEqualTo(Map.of("status","unavailable"));
        assertThat(calls.get()).isZero();
        row.put("pluginId", "b");
        mapper.writeValue(path.toFile(), manifest);
        var repaired = client.project(Map.of("health",true));
        assertThat(repaired.get("freshness")).isEqualTo("FRESH");
        assertThat(repaired.get("generation")).isEqualTo(generation);
        assertThat(calls.get()).isOne();
    }
}
