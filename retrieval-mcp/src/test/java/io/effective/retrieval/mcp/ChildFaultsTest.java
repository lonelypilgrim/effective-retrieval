package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobState;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobStore;
import io.effective.retrieval.core.runtime.index.AsyncIndexState;
import io.effective.retrieval.core.runtime.index.AsyncIndexingCoordinator;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.HaltAfterPublicationBeginMain;
import io.effective.retrieval.core.runtime.index.IndexWriterLock;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.index.ChildFixtureMains;
import io.effective.retrieval.mcp.index.ChildIndexLauncher;
import io.effective.retrieval.mcp.index.IndexExecution;
import io.effective.retrieval.mcp.index.IndexIsolationConfig;
import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 532 (T010, FR-004..FR-006, FR-013, FR-018, SC-005): every way a reindex child can die, through the real
 * facade in child mode. Each case: a terminal persisted job with exactly one cause code, the server still answering
 * from the generation it served before, the child reaped, and both locks free.
 */
class ChildFaultsTest {
    private static final RetrievalRuntimeFactory FACTORY = RetrievalRuntimeFactory.localDefault();
    private static final String CLASS_PATH =
            System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    private static final Duration TERMINAL_WAIT = Duration.ofSeconds(90);

    @TempDir
    Path root;

    private final List<ProcessHandle> children = new CopyOnWriteArrayList<>();

    @BeforeEach
    void project() throws IOException {
        Path source = root.resolve("src/main/java/a/Alpha.java");
        Files.createDirectories(source.getParent());
        Files.writeString(root.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion></project>");
        Files.writeString(source, "package a;\n\npublic class Alpha {\n    void run() {\n    }\n}\n");
    }

    @AfterEach
    void reap() {
        children.forEach(ProcessHandle::destroyForcibly);
    }

    @Test
    void outOfMemoryChildIsCodedAndTheServerKeepsServing() throws Exception {
        String prior = indexInProcess();
        McpRetrievalFacade facade = childFacade(ChildFixtureMains.OomMain.class, 60, List.of("-Xmx32m"));
        List<RankedResult> before = search(facade);

        Diagnostic cause = failWith(facade, "index.child_out_of_memory");

        assertThat(cause.details()).containsEntry("cause", "out_of_memory").containsEntry("executionMode", "child")
                .containsEntry("timeoutSeconds", 60);
        assertThat(((Number) cause.details().get("exitStatus")).intValue()).isEqualTo(3);
        @SuppressWarnings("unchecked")
        Map<String, Object> heap = (Map<String, Object>) cause.details().get("childMaxHeap");
        assertThat(((Number) heap.get("bytes")).longValue()).isEqualTo(32L * 1024 * 1024);
        assertThat(heap.get("origin")).isEqualTo("operator");
        assertThat(cause.generationId()).isEqualTo(prior);
        assertThat(String.valueOf(cause.details().get("childLog")))
                .startsWith(".effective-retrieval/index-child/index-job-").endsWith(".log");
        assertThat(root.resolve(String.valueOf(cause.details().get("childLog")))).content()
                .contains("java.lang.OutOfMemoryError");
        assertServing(facade, before, prior);
    }

    @Test
    void nonZeroExitIsCoded() throws Exception {
        String prior = indexInProcess();
        McpRetrievalFacade facade = childFacade(ChildFixtureMains.ExitSevenMain.class, 60, List.of());
        List<RankedResult> before = search(facade);

        Diagnostic cause = failWith(facade, "index.child_exit_nonzero");

        assertThat(((Number) cause.details().get("exitStatus")).intValue()).isEqualTo(7);
        assertThat(((Number) cause.details().get("signal")).intValue()).isZero();
        assertServing(facade, before, prior);
    }

    @Test
    void aChildOverItsBudgetIsStoppedReapedAndCodedTimedOut() throws Exception {
        String prior = indexInProcess();
        McpRetrievalFacade facade = childFacade(ChildFixtureMains.SleepMain.class, 2, List.of());
        List<RankedResult> before = search(facade);

        Diagnostic cause = failWith(facade, "index.child_timed_out");

        long elapsed = ((Number) cause.details().get("elapsedMillis")).longValue();
        assertThat(elapsed).isBetween(2_000L, 15_000L);
        assertThat(((Number) cause.details().get("timeoutSeconds")).intValue()).isEqualTo(2);
        assertServing(facade, before, prior);
    }

    @Test
    void aChildKilledFromOutsideIsCodedKilledWithItsSignal() throws Exception {
        String prior = indexInProcess();
        McpRetrievalFacade facade = childFacade(ChildFixtureMains.SleepMain.class, 60, List.of(),
                handle -> Thread.startVirtualThread(() -> {
                    sleepQuietly(500);
                    handle.destroyForcibly();
                }));
        List<RankedResult> before = search(facade);

        Diagnostic cause = failWith(facade, "index.child_killed");

        assertThat(((Number) cause.details().get("signal")).intValue()).isEqualTo(9);
        assertThat(((Number) cause.details().get("exitStatus")).intValue()).isEqualTo(137);
        assertServing(facade, before, prior);
    }

    @Test
    void aResultWrittenBeforeTheBudgetExpiredIsHonouredAndTheChildIsStillReaped() throws Exception {
        String prior = indexInProcess();
        McpRetrievalFacade facade = childFacade(ChildFixtureMains.ResultThenHangMain.class, 2, List.of());

        AsyncIndexJobState job = runToTerminal(facade);

        assertThat(job.state()).isEqualTo(AsyncIndexState.SUCCEEDED);
        assertThat(job.artifactGenerationId()).isEqualTo(prior);
        assertThat(job.diagnostics()).isEmpty();
        assertChildrenReapedAndLocksFree();
    }

    @Test
    void anUnreadableResultWithExitZeroIsCoded() throws Exception {
        String prior = indexInProcess();
        McpRetrievalFacade facade = childFacade(ChildFixtureMains.GarbageResultMain.class, 60, List.of());
        List<RankedResult> before = search(facade);

        failWith(facade, "index.child_result_unreadable");

        assertServing(facade, before, prior);
    }

    @Test
    void anAttemptFailedResultEndsExactlyAsTheInProcessRunnerFailure() throws Exception {
        String prior = indexInProcess();
        McpRetrievalFacade facade = childFacade(ChildFixtureMains.AttemptFailedMain.class, 60, List.of());
        List<RankedResult> before = search(facade);

        AsyncIndexJobState job = runToTerminal(facade);

        assertThat(job.state()).isEqualTo(AsyncIndexState.FAILED);
        assertThat(job.diagnostics()).containsExactly(
                AsyncIndexingCoordinator.jobFailedDiagnostic(new IllegalStateException("x")));
        assertServing(facade, before, prior);
    }

    @Test
    void aMissingJavaBinaryIsLaunchFailedWithoutStartingAnything() throws Exception {
        String prior = indexInProcess();
        McpRetrievalFacade facade = McpRetrievalFacade.withChildLauncher(FACTORY, new ChildIndexLauncher(
                config(60, List.of()), ChildFixtureMains.ExitSevenMain.class.getName(), root.resolve("no-jdk"),
                CLASS_PATH, System.getenv(), List.of(), flag -> true, physicalMemory()).withStartObserver(
                        children::add));
        List<RankedResult> before = search(facade);

        Diagnostic cause = failWith(facade, "index.child_launch_failed");

        assertThat(((Number) cause.details().get("exitStatus")).intValue()).isEqualTo(-1);
        assertThat(children).as("no JVM may start").isEmpty();
        assertServing(facade, before, prior);
    }

    @Test
    void aMissingClassPathEntryIsLaunchFailedWithoutStartingAnything() throws Exception {
        String prior = indexInProcess();
        McpRetrievalFacade facade = McpRetrievalFacade.withChildLauncher(FACTORY, new ChildIndexLauncher(
                config(60, List.of()), ChildFixtureMains.ExitSevenMain.class.getName(),
                Path.of(System.getProperty("java.home")), CLASS_PATH + File.pathSeparator
                        + root.resolve("missing.jar"), System.getenv(), List.of(), flag -> true, physicalMemory())
                .withStartObserver(children::add));
        List<RankedResult> before = search(facade);

        failWith(facade, "index.child_launch_failed");

        assertThat(children).as("no JVM may start").isEmpty();
        assertServing(facade, before, prior);
    }

    @Test
    void aFirstIndexWhoseChildDiesFailsWithNoGeneration() throws Exception {
        McpRetrievalFacade facade = childFacade(ChildFixtureMains.ExitSevenMain.class, 60, List.of());

        Diagnostic cause = failWith(facade, "index.child_exit_nonzero");

        assertThat(cause.generationId()).isEqualTo("not-indexed");
        AsyncIndexJobState job = new AsyncIndexJobStore().load(root).orElseThrow();
        assertThat(job.artifactGenerationId()).isNull();
        assertThat(GenerationPublication.inspect(root).generation()).isNull();
        assertChildrenReapedAndLocksFree();
    }

    @Test
    void aChildDeadMidPublicationLeavesTheIncompletePublicationNotTheOldGenerationAsFresh() throws Exception {
        indexInProcess();
        McpRetrievalFacade facade = childFacade(HaltAfterPublicationBeginMain.class, 60, List.of());

        failWith(facade, "index.child_exit_nonzero");

        assertThat(GenerationPublication.inspect(root).incomplete()).isTrue();
        assertThat(facade.indexStatus(root).freshness()).isNotEqualTo("FRESH");
    }

    @Test
    void theServedEnvelopeOfAnOutOfMemoryChildCarriesOneCodedDiagnostic() throws Exception {
        // The prior generation comes from an MCP reindex, as on a real server, so the job record carries it and the
        // envelope's only diagnostic is the child's (a CLI-built generation would add the existing
        // index.generation_mismatch for a record without one, in either execution mode).
        McpRetrievalFacade inProcess = McpRetrievalFacade.withRuntimeFactory(FACTORY);
        RetrievalStatus first = inProcess.indexProject(root, false, 300);
        assertThat(AsyncIndexReleaseFixture.awaitTerminal(inProcess, root, TERMINAL_WAIT, first.jobId()).state())
                .isEqualTo("SUCCEEDED");
        McpRetrievalFacade facade = childFacade(ChildFixtureMains.OomMain.class, 60, List.of("-Xmx32m"));
        McpToolGateway gateway = McpServerMain.gatewayForTier(true, facade, FACTORY);

        Object submitted = gateway.invoke("manage_project_index",
                Map.of("action", "reindex", "projectRoot", root.toString(), "force", true));
        assertThat(submitted).isInstanceOf(Map.class);
        AsyncIndexReleaseFixture.awaitTerminal(gateway, root, TERMINAL_WAIT);
        @SuppressWarnings("unchecked")
        Map<String, Object> concise = (Map<String, Object>) gateway.invoke("manage_project_index",
                Map.of("action", "inspect", "projectRoot", root.toString()));
        @SuppressWarnings("unchecked")
        Map<String, Object> verbose = (Map<String, Object>) gateway.invoke("manage_project_index",
                Map.of("action", "inspect", "projectRoot", root.toString(), "verbose", true));

        assertThat(verbose.get("state")).isEqualTo("FAILED");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) verbose.get("diagnostics");
        assertThat(diagnostics).extracting(d -> d.get("code")).containsExactly("index.child_out_of_memory");
        assertThat(concise.get("state")).isEqualTo("FAILED");
        assertThat(((Number) concise.get("diagnosticCount")).intValue()).isEqualTo(1);
        assertThat(String.valueOf(diagnostics.get(0).get("severity"))).isEqualTo("ERROR");
        assertChildrenReapedAndLocksFree();
    }

    // ---- helpers ----

    private String indexInProcess() {
        RetrievalStatus status = FACTORY.create(root).indexProject(root);
        assertThat(status.freshness()).isEqualTo("FRESH");
        return status.artifactGenerationId();
    }

    private McpRetrievalFacade childFacade(Class<?> main, int timeoutSeconds, List<String> javaOptions) {
        return childFacade(main, timeoutSeconds, javaOptions, handle -> { });
    }

    private McpRetrievalFacade childFacade(Class<?> main, int timeoutSeconds, List<String> javaOptions,
            java.util.function.Consumer<ProcessHandle> onStart) {
        ChildIndexLauncher launcher = new ChildIndexLauncher(config(timeoutSeconds, javaOptions), main.getName(),
                Path.of(System.getProperty("java.home")), CLASS_PATH, System.getenv(),
                ManagementFactory.getRuntimeMXBean().getInputArguments(), flag -> true, physicalMemory())
                .withStartObserver(handle -> {
                    children.add(handle);
                    onStart.accept(handle);
                });
        return McpRetrievalFacade.withChildLauncher(FACTORY, launcher);
    }

    private static IndexIsolationConfig config(int timeoutSeconds, List<String> javaOptions) {
        return new IndexIsolationConfig(IndexExecution.CHILD, javaOptions, timeoutSeconds);
    }

    private static long physicalMemory() {
        return ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean())
                .getTotalMemorySize();
    }

    private AsyncIndexJobState runToTerminal(McpRetrievalFacade facade) {
        RetrievalStatus submitted = facade.indexProject(root, false, 300);
        assertThat(submitted.jobId()).isNotNull();
        AsyncIndexReleaseFixture.awaitTerminal(facade, root, TERMINAL_WAIT, submitted.jobId());
        AsyncIndexJobState job = new AsyncIndexJobStore().load(root).orElseThrow();
        assertThat(job.jobId()).isEqualTo(submitted.jobId());
        return job;
    }

    /** Runs a reindex to its terminal state and returns its one diagnostic, after checking it is {@code code}. */
    private Diagnostic failWith(McpRetrievalFacade facade, String code) {
        AsyncIndexJobState job = runToTerminal(facade);
        assertThat(job.state()).isEqualTo(AsyncIndexState.FAILED);
        assertThat(job.diagnostics()).extracting(Diagnostic::code).containsExactly(code);
        Diagnostic cause = job.diagnostics().get(0);
        assertThat(cause.severity()).isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(cause.details().keySet()).containsExactlyInAnyOrder("cause", "exitStatus", "signal",
                "elapsedMillis", "timeoutSeconds", "childMaxHeap", "childLog", "executionMode");
        assertChildrenReapedAndLocksFree();
        return cause;
    }

    private List<RankedResult> search(McpRetrievalFacade facade) {
        facade.switchProject(root);
        return facade.searchArtifacts("Alpha", null, null, RetrievalControls.defaults());
    }

    private void assertServing(McpRetrievalFacade facade, List<RankedResult> before, String prior) {
        assertThat(before).isNotEmpty();
        assertThat(search(facade)).isEqualTo(before);
        assertThat(GenerationPublication.inspect(root).generation()).isEqualTo(prior);
    }

    private void assertChildrenReapedAndLocksFree() {
        for (ProcessHandle child : children) {
            assertThat(child.isAlive()).as("child %d reaped", child.pid()).isFalse();
        }
        var writer = new IndexWriterLock().tryAcquire(root);
        assertThat(writer).as("both locks free once the job is terminal").isPresent();
        writer.get().close();
    }

    private static void sleepQuietly(long millis) {
        try {
            TimeUnit.MILLISECONDS.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
