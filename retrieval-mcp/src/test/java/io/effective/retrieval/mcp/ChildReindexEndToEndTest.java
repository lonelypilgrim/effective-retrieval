package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.ChildTestSupport.FACTORY;
import static io.effective.retrieval.mcp.ChildTestSupport.masked;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.index.AsyncIndexJobStore;
import io.effective.retrieval.core.runtime.index.AsyncIndexState;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.mcp.index.IndexChildMain;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 532 (T018, T019; FR-007, FR-008, FR-014, FR-017, SC-002): a successful child reindex, through the real
 * {@link IndexChildMain}, serves exactly what an in-process reindex serves. Both modes run on the same root from the
 * same starting state (the workspace is deleted between them), so no path needs masking: only FR-008's generation
 * ids, timestamps and elapsed times are.
 */
class ChildReindexEndToEndTest {
    private static final Duration WAIT = Duration.ofSeconds(120);

    @TempDir
    Path root;

    @TempDir
    Path other;

    @Test
    void aChildReindexServesWhatAnInProcessReindexServes() throws Exception {
        ChildTestSupport.writeMultiPluginProject(root);

        List<String> inProcess = session(McpRetrievalFacade.withRuntimeFactory(FACTORY), false);
        ChildTestSupport.deleteWorkspace(root);
        List<String> child = session(childFacade(), false);

        assertThat(child).containsExactlyElementsOf(inProcess);
        assertThat(inProcess.get(1)).contains("\"state\":\"SUCCEEDED\"");
        assertThat(child.get(3)).as("the bound service answers from the new generation").contains("java.class:a.Alpha");
        assertThat(child.get(4)).doesNotContain("\"error\"");
    }

    @Test
    void aForcedChildReindexServesWhatAForcedInProcessReindexServes() throws Exception {
        ChildTestSupport.writeMultiPluginProject(root);

        List<String> inProcess = session(McpRetrievalFacade.withRuntimeFactory(FACTORY), true);
        ChildTestSupport.deleteWorkspace(root);
        List<String> child = session(childFacade(), true);

        assertThat(child).containsExactlyElementsOf(inProcess);
    }

    @Test
    void guardWarningsAppearOnceAndInTheSameOrderInBothModes() throws Exception {
        // No build file, no source layout: the 194 guard proceeds with its run-premise warning.
        ChildTestSupport.write(root.resolve("README.md"), "# Notes\n\nSome documentation.\n");
        ChildTestSupport.write(root.resolve("docs/guide.md"), "# Guide\n\nMore documentation.\n");

        List<String> inProcess = session(McpRetrievalFacade.withRuntimeFactory(FACTORY), true);
        ChildTestSupport.deleteWorkspace(root);
        List<String> child = session(childFacade(), true);

        assertThat(child).containsExactlyElementsOf(inProcess);
        String terminal = child.get(1);
        assertThat(terminal.split("index.root_no_project_markers", -1)).as("the warning appears once").hasSize(2);
    }

    @Test
    void aSecondReindexWhileTheJobRunsOrIsQueuedAnswersAsInProcess() throws Exception {
        ChildTestSupport.writeMultiPluginProject(root);
        ChildTestSupport.writeMultiPluginProject(other);

        List<String> inProcess = concurrentSubmissions(McpRetrievalFacade.withRuntimeFactory(FACTORY), other);
        ChildTestSupport.deleteWorkspace(root);
        ChildTestSupport.deleteWorkspace(other);
        List<String> child = concurrentSubmissions(childFacade(), other);

        assertThat(child).containsExactlyElementsOf(inProcess);
        assertThat(inProcess.get(0)).contains("index.duplicate_writer");
        assertThat(inProcess.get(1)).contains("\"state\":\"ACCEPTED\"");
        assertThat(inProcess.get(2)).contains("index.duplicate_writer");
    }

    /** T019 (FR-017): the child succeeds, then the server cannot load what it published. */
    @Test
    void aLoadFailureAfterASuccessfulChildEndsAsTheSameLoadFailureDoesInProcess() throws Exception {
        ChildTestSupport.writeMultiPluginProject(root);
        McpRetrievalFacade facade = childFacade();
        facade.afterChildExitObserverForTest = () -> {
            try {
                Files.writeString(IndexingCoordinator.graphSnapshotPath(root), "{ not valid graph snapshot json ]]]");
            } catch (java.io.IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
        };
        McpToolGateway childGateway = McpServerMain.gatewayForTier(true, facade, FACTORY);
        Object submitted = reindex(childGateway, false);
        // Index status reads INCOMPATIBLE once the snapshot is broken, never terminal: wait on the job record.
        AsyncIndexState terminal = awaitTerminal(root, jobId(submitted));
        assertThat(terminal).as("the child's work is not undone by the load").isEqualTo(AsyncIndexState.SUCCEEDED);
        facade.afterChildExitObserverForTest = null;
        Path saved = Files.createTempDirectory("er532-workspace");
        copyTree(workspace(), saved);

        List<String> child = afterTheLoadFailure(childGateway);
        // Today's equivalent: the same published generation and the same broken snapshot, met by a server that
        // has to load it (a fresh in-process server; an in-process reindex keeps its generation in memory).
        ChildTestSupport.deleteWorkspace(root);
        copyTree(saved, workspace());
        List<String> inProcess = afterTheLoadFailure(
                McpServerMain.gatewayForTier(true, McpRetrievalFacade.withRuntimeFactory(FACTORY), FACTORY));

        assertThat(child).containsExactlyElementsOf(inProcess);
    }

    /** Inspect, the next reindex (run to its terminal state), and a search: masked JSON each. */
    private List<String> afterTheLoadFailure(McpToolGateway gateway) throws InterruptedException {
        List<String> out = new ArrayList<>();
        out.add(masked(inspect(gateway)));
        Object next = reindex(gateway, false);
        out.add(masked(next));
        if (next instanceof Map<?, ?> map && map.get("jobId") != null) {
            out.add(String.valueOf(awaitTerminal(root, String.valueOf(map.get("jobId")))));
        }
        try {
            out.add(masked(search(gateway)));
        } catch (RuntimeException ex) {
            out.add("threw " + ex.getClass().getName() + ": " + ex.getMessage());
        }
        return out;
    }

    private Path workspace() {
        return root.resolve(".effective-retrieval");
    }

    private static void copyTree(Path from, Path to) throws java.io.IOException {
        try (var walk = Files.walk(from)) {
            for (Path source : walk.toList()) {
                Path target = to.resolve(from.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    // ---- helpers ----

    /** The published graph snapshot, masked like the payloads (it carries the generation id). */
    private String snapshot() {
        try {
            try (var in = new java.util.zip.GZIPInputStream(
                    Files.newInputStream(IndexingCoordinator.graphSnapshotPath(root)))) {
                return masked(ChildTestSupport.JSON.readTree(in));
            }
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private McpRetrievalFacade childFacade() {
        return McpRetrievalFacade.withChildLauncher(FACTORY,
                ChildTestSupport.launcher(IndexChildMain.class, 600, List.of(), handle -> { }));
    }

    /** Submit-time reindex, terminal inspect, repeat reindex, search, architecture, graph snapshot: masked JSON. */
    private List<String> session(McpRetrievalFacade facade, boolean force) {
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, facade, FACTORY);
        List<String> out = new ArrayList<>();
        Object submitted = reindex(gateway, force);
        AsyncIndexReleaseFixture.awaitTerminal(facade, root, WAIT, jobId(submitted));
        out.add(masked(submitted));
        out.add(masked(inspect(gateway)));
        out.add(masked(reindex(gateway, false)));
        AsyncIndexReleaseFixture.awaitTerminal(gateway, root, WAIT); // the repeat may start a job of its own
        out.add(masked(search(gateway)));
        out.add(masked(gateway.invoke("get_architecture", Map.of())));
        out.add(snapshot());
        return out;
    }

    /** A duplicate submission while the job runs, and a queued submission of another root, plus its duplicate. */
    private List<String> concurrentSubmissions(McpRetrievalFacade facade, Path other) throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        facade.setIndexPinObserverForTest(() -> {
            entered.countDown();
            try {
                release.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, facade, FACTORY);
        List<String> out = new ArrayList<>();
        try {
            reindex(gateway, false);
            assertThat(entered.await(60, TimeUnit.SECONDS)).isTrue();
            out.add(masked(reindex(gateway, false)));
            out.add(masked(reindexOf(gateway, other)));
            out.add(masked(reindexOf(gateway, other)));
        } finally {
            release.countDown();
        }
        facade.setIndexPinObserverForTest(null);
        AsyncIndexReleaseFixture.awaitTerminal(gateway, root, WAIT);
        AsyncIndexReleaseFixture.awaitTerminal(gateway, other, WAIT);
        return out;
    }

    private Object reindex(McpToolGateway gateway, boolean force) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("action", "reindex");
        input.put("projectRoot", root.toString());
        if (force) {
            input.put("force", true);
        }
        return gateway.invoke("manage_project_index", input);
    }

    private static Object reindexOf(McpToolGateway gateway, Path project) {
        return gateway.invoke("manage_project_index", Map.of("action", "reindex", "projectRoot", project.toString()));
    }

    private Object inspect(McpToolGateway gateway) {
        return gateway.invoke("manage_project_index",
                Map.of("action", "inspect", "projectRoot", root.toString(), "verbose", true));
    }

    private static AsyncIndexState awaitTerminal(Path project, String jobId) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (true) {
            var job = new AsyncIndexJobStore().load(project);
            if (job.isPresent() && job.get().jobId().equals(jobId) && java.util.EnumSet.of(AsyncIndexState.SUCCEEDED, AsyncIndexState.REUSED,
                    AsyncIndexState.FAILED).contains(job.get().state())) {
                return job.get().state();
            }
            assertThat(System.nanoTime()).as("job %s terminal", jobId).isLessThan(deadline);
            Thread.sleep(100);
        }
    }

    @SuppressWarnings("unchecked")
    private static String jobId(Object payload) {
        Object id = ((Map<String, Object>) payload).get("jobId");
        assertThat(id).as("a job was submitted: %s", payload).isNotNull();
        return String.valueOf(id);
    }

    private static Object search(McpToolGateway gateway) {
        return gateway.invoke("search_artifacts", Map.of("query", "Alpha"));
    }
}
