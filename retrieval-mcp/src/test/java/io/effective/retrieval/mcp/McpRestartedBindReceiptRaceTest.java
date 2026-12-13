package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.PacedNoOpReceiptWriter;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 438 through the real MCP surface. The 427/429 flake was a restarted server's cold stored load
 * racing the forced reindex's no-op CHECKING receipt write: the load's publication inspection saw the
 * receipt change between its reads and reported the unchanged generation unavailable. Here every
 * {@code manage_project_index action=bind} is a cold stored load — three roots bound cyclically through
 * a facade whose bound-project cache holds two (its clamped minimum), so the incoming root is never
 * cached and each bind evicts and releases the oldest — while a paced writer performs real no-op
 * transitions on every root. Before the fix some binds were refused ({@code NOT_INDEXED} +
 * {@code index.switch_failed}); after it none may be.
 */
class McpRestartedBindReceiptRaceTest {
    private static final int CALLS = 500;
    private static final int BATCH = 50;
    private static final Duration CATCH_UP = Duration.ofSeconds(30);

    @TempDir
    Path workspace;

    @Test
    void coldBindsKeepLoadingTheUnchangedGenerationWhileANoOpCheckRuns() throws Exception {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new SingleClassPlugin()));
        Map<Path, String> generations = new LinkedHashMap<>();
        for (String name : List.of("a", "b", "c")) {
            Path root = writeProject(workspace.resolve(name));
            var indexer = factory.create(root);
            try {
                var indexed = indexer.indexProject(root);
                assertThat(indexed.freshness()).isEqualTo("FRESH");
                generations.put(root, indexed.artifactGenerationId());
            } finally {
                indexer.release();
            }
        }
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(factory);
        facade.setBoundProjectCapacityForTest(2);
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, facade, factory);
        List<Path> roots = new ArrayList<>(generations.keySet());
        List<PacedNoOpReceiptWriter> writers = new ArrayList<>();
        List<String> refusals = new ArrayList<>();
        try {
            for (Path root : roots) {
                writers.add(new PacedNoOpReceiptWriter(root));
            }
            for (int call = 1; call <= CALLS; call++) {
                // A refused bind leaves the cache as it was, so rotate to the next root that is NOT cached:
                // with capacity two and three roots one always exists, and every bind stays a cold load.
                List<Path> cached = facade.boundProjectKeysForTest();
                Path root = null;
                for (int offset = 0; offset < roots.size() && root == null; offset++) {
                    Path candidate = roots.get((call + offset) % roots.size());
                    root = cached.contains(candidate) ? null : candidate;
                }
                assertThat(root).as("bind %d must be a cold load; cached %s", call, cached).isNotNull();

                @SuppressWarnings("unchecked")
                Map<String, Object> bound = (Map<String, Object>) gateway.invoke("manage_project_index",
                        Map.of("action", "bind", "projectRoot", root.toString()));
                facade.releaseCallScopedBinding();

                if (!generations.get(root).equals(bound.get("artifactGenerationId"))
                        || codes(bound).contains("index.switch_failed")) {
                    refusals.add("call " + call + ": " + bound.get("state") + " " + codes(bound));
                }
                assertThat(facade.boundServiceCountForTest()).isLessThanOrEqualTo(2);
                writers.forEach(PacedNoOpReceiptWriter::callCompleted);
                if (call % BATCH == 0) {
                    writers.forEach(writer -> writer.awaitCaughtUp(CATCH_UP));
                }
            }
            writers.forEach(writer -> writer.awaitCaughtUp(CATCH_UP));
            for (PacedNoOpReceiptWriter writer : writers) {
                assertThat(writer.transitions()).as("writer progress").isGreaterThanOrEqualTo(CALLS / BATCH);
            }
        } finally {
            closeAll(writers);
        }

        assertThat(refusals).as("cold binds refused for an unchanged generation").isEmpty();
    }

    /**
     * Stops every writer even when one close throws, so no writer thread outlives the test into TempDir
     * cleanup; the first failure is rethrown with the rest suppressed. The facade's two still-cached
     * services are not released here: the facade has no release-all path, and they are evicted-and-released
     * peers of every earlier bind (see diff-folds.md).
     */
    static void closeAll(List<? extends AutoCloseable> writers) {
        AssertionError failed = null;
        for (AutoCloseable writer : writers) {
            try {
                writer.close();
            } catch (Throwable failure) {
                if (failed == null) {
                    failed = new AssertionError("paced writer close failed", failure);
                } else {
                    failed.addSuppressed(failure);
                }
            }
        }
        if (failed != null) {
            throw failed;
        }
    }

    @Test
    void closeAllClosesEveryWriterEvenWhenAnEarlierOneFails() {
        List<String> closed = new ArrayList<>();
        AutoCloseable failsWithError = () -> {
            closed.add("first");
            throw new AssertionError("did not stop");
        };
        AutoCloseable failsWithException = () -> {
            closed.add("second");
            throw new IllegalStateException("no longer reusable");
        };
        AutoCloseable succeeds = () -> closed.add("third");

        assertThatThrownBy(() -> closeAll(List.of(failsWithError, failsWithException, succeeds)))
                .isInstanceOf(AssertionError.class).hasRootCauseMessage("did not stop")
                .satisfies(thrown -> assertThat(thrown.getSuppressed()).singleElement()
                        .isInstanceOf(IllegalStateException.class));
        assertThat(closed).containsExactly("first", "second", "third");
    }

    @SuppressWarnings("unchecked")
    private static List<Object> codes(Map<String, Object> payload) {
        Object diagnostics = payload.get("diagnostics");
        if (!(diagnostics instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().map(d -> d instanceof Map<?, ?> map ? map.get("code") : d).map(Object.class::cast)
                .toList();
    }

    private static Path writeProject(Path root) throws Exception {
        write(root.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion><packaging>jar</packaging></project>");
        write(root.resolve("src/main/java/SyntheticService.java"), "class SyntheticService {}");
        return root;
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    /** One java.class artifact for the single source file, with exact evidence. */
    private static final class SingleClassPlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("receipt-race-fixture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:SyntheticService", "java.class", "app",
                    "SyntheticService", "app.SyntheticService", "SyntheticService", "SyntheticService",
                    "src/main/java/SyntheticService.java:L1-L1", Map.of(), "receipt-race-fixture", "fixture",
                    List.of(new Evidence("receipt-race-fixture", "src/main/java/SyntheticService.java", 1, 1,
                            "class SyntheticService", "fixture", Confidence.EXACT)))));
        }
    }
}
