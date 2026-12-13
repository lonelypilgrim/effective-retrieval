package io.effective.retrieval.core.runtime.stacktrace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 193 (US1/US3 — T023, T042) — the full shared-service pipeline over an on-disk pinned
 * snapshot: multi-cause resolution exactness, error envelopes (invalid input / not indexed),
 * zero-frame success, recursion independence, the FR-024 summary invariant, and determinism under
 * adversarial fixture insertion order.
 */
class StackTraceExplainServiceTest {

    @TempDir
    Path projectRoot;

    private final StackTraceExplainService service = new StackTraceExplainService();
    private final GraphSnapshotStore store = new GraphSnapshotStore();

    private void persist(GraphSnapshot snapshot) throws Exception {
        Path path = IndexingCoordinator.graphSnapshotPath(projectRoot);
        Files.createDirectories(path.getParent());
        store.save(path, snapshot);
    }

    private static GraphSnapshot fixture(long shuffleSeed) {
        return StackTraceFixtures.builder()
                .javaClass("com.x.PatientService", "com.x")
                .javaClass("com.x.Web", "com.x")
                .method("com.x.PatientService", "com.x", "save", "Patient",
                        StackTraceFixtures.exactEvidence(
                                "src/main/java/com/x/PatientService.java", 40, 62))
                .method("com.x.Web", "com.x", "handle", "",
                        StackTraceFixtures.exactEvidence("src/main/java/com/x/Web.java", 10, 30))
                .shuffle(shuffleSeed)
                .build();
    }

    private static final String MULTI_CAUSE_TRACE = """
            java.lang.RuntimeException: request failed
            \tat com.x.Web.handle(Web.java:12)
            \tat org.springframework.web.servlet.DispatcherServlet.doDispatch(DispatcherServlet.java:1)
            Caused by: java.lang.NullPointerException: name is null
            \tat java.base/java.util.Objects.requireNonNull(Objects.java:233)
            \tat app//com.x.PatientService.save(PatientService.java:45)
            \tat app//com.x.Web.handle(Web.java:13)
            \t... 7 more
            """;

    @Test
    void multiCauseTraceResolvesEveryFrameExactlyAndRecommendsTheDeepestProjectFrame()
            throws Exception {
        persist(fixture(11L));
        StackTraceExplainResult result =
                service.explain(projectRoot, MULTI_CAUSE_TRACE, store, "FRESH");

        assertThat(result.status()).isEqualTo(StackTraceExplainResult.STATUS_OK);
        assertThat(result.generationId()).isEqualTo(StackTraceFixtures.GEN);
        assertThat(result.graphGenerationId()).isEqualTo(StackTraceFixtures.GRAPH_GEN);
        assertThat(result.freshness()).isEqualTo("FRESH");

        // US1 acceptance 1+2: every frame's exact status/reason.
        List<FrameResolution> resolutions = result.resolutions();
        assertThat(resolutions).hasSize(5);
        assertThat(resolutions.get(0).status()).isEqualTo(FrameResolution.STATUS_EXACT);
        assertThat(resolutions.get(0).artifactId()).isEqualTo("java.method:com.x.Web#handle()");
        assertThat(resolutions.get(1).status()).isEqualTo(FrameResolution.STATUS_UNMAPPED);
        assertThat(resolutions.get(1).unmappedReason()).isEqualTo(FrameResolution.REASON_THIRD_PARTY);
        assertThat(resolutions.get(2).unmappedReason()).isEqualTo(FrameResolution.REASON_JDK);
        assertThat(resolutions.get(3).status()).isEqualTo(FrameResolution.STATUS_EXACT);
        assertThat(resolutions.get(3).artifactId())
                .isEqualTo("java.method:com.x.PatientService#save(Patient)");
        assertThat(resolutions.get(4).artifactId()).isEqualTo("java.method:com.x.Web#handle()");

        // FR-024: the summary equals the per-frame statuses exactly.
        assertThat(result.unmappedSummary())
                .isEqualTo(new StackTraceExplainResult.UnmappedSummary(1, 1, 0, 0, 2));

        // The recommendation names the deepest cause's topmost project frame (save, line 45).
        assertThat(result.recommendation().status()).isEqualTo(Recommendation.STATUS_RESOLVED);
        assertThat(result.recommendation().artifactId())
                .isEqualTo("java.method:com.x.PatientService#save(Patient)");
        assertThat(result.recommendation().frameIndex()).isEqualTo(3);
        assertThat(result.recommendation().sectionIndex()).isEqualTo(1);
        assertThat(result.recommendation().evidence().lineStart()).isEqualTo(40);
        assertThat(result.recommendation().evidence().lineEnd()).isEqualTo(62);
        assertThat(result.recommendation().suggestedCall().tool()).isEqualTo("assemble_fix_context");

        // The elision is recorded and resolves nothing.
        assertThat(result.trace().sections().get(1).elisions())
                .containsExactly(new ParsedTrace.ElisionMarker(7));
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void identicalCallsAndAdversarialInsertionOrdersProduceEqualResults() throws Exception {
        persist(fixture(11L));
        StackTraceExplainResult first =
                service.explain(projectRoot, MULTI_CAUSE_TRACE, store, "FRESH");
        StackTraceExplainResult second =
                service.explain(projectRoot, MULTI_CAUSE_TRACE, store, "FRESH");
        assertThat(second).isEqualTo(first); // identical input + generation ⇒ identical result.

        // Re-persist the SAME logical snapshot with a different insertion order (173 lesson):
        // the resolver's sorted lookups make the result insertion-order independent.
        persist(fixture(97L));
        StackTraceExplainResult reshuffled =
                service.explain(projectRoot, MULTI_CAUSE_TRACE, store, "FRESH");
        assertThat(reshuffled).isEqualTo(first);
    }

    @Test
    void emptyAndWhitespaceInputYieldTheStructuredInvalidInputEnvelope() throws Exception {
        persist(fixture(11L));
        for (String input : new String[] {null, "", "   \n\t"}) {
            StackTraceExplainResult result = service.explain(projectRoot, input, store, "FRESH");
            assertThat(result.status()).isEqualTo(StackTraceExplainResult.STATUS_INVALID_INPUT);
            assertThat(result.trace().frames()).isEmpty();
            assertThat(result.resolutions()).isEmpty();
            assertThat(result.recommendation().status())
                    .isEqualTo(Recommendation.STATUS_NO_PROJECT_FRAME);
            assertThat(result.unmappedSummary().total()).isEqualTo(0);
            assertThat(result.diagnostics()).hasSize(1);
            assertThat(result.diagnostics().get(0).code())
                    .isEqualTo("explain_stack_trace.invalid_input");
            assertThat(result.diagnostics().get(0).message()).contains("zero-frame success");
        }
    }

    @Test
    void missingSnapshotYieldsTheNotIndexedEnvelopeNotAParseError() {
        // No snapshot persisted under this root.
        StackTraceExplainResult result =
                service.explain(projectRoot, MULTI_CAUSE_TRACE, store, "NOT_INDEXED");
        assertThat(result.status()).isEqualTo(StackTraceExplainResult.STATUS_NOT_INDEXED);
        assertThat(result.generationId()).isNull();
        assertThat(result.trace().frames()).isEmpty();
        assertThat(result.diagnostics()).hasSize(1);
        assertThat(result.diagnostics().get(0).code()).isEqualTo("explain_stack_trace.not_indexed");
        assertThat(result.diagnostics().get(0).recommendedAction()).contains("switch_project");
    }

    @Test
    void corruptSnapshotFileAlsoYieldsNotIndexedNeverThrows() throws Exception {
        Path path = IndexingCoordinator.graphSnapshotPath(projectRoot);
        Files.createDirectories(path.getParent());
        Files.writeString(path, "{not json");
        StackTraceExplainResult result =
                service.explain(projectRoot, MULTI_CAUSE_TRACE, store, "STALE");
        assertThat(result.status()).isEqualTo(StackTraceExplainResult.STATUS_NOT_INDEXED);
    }

    @Test
    void headerOnlyInputIsAZeroFrameSuccessWithTheHonestEmptyRecommendation() throws Exception {
        persist(fixture(11L));
        StackTraceExplainResult result = service.explain(projectRoot,
                "java.lang.OutOfMemoryError: Java heap space\n", store, "FRESH");
        assertThat(result.status()).isEqualTo(StackTraceExplainResult.STATUS_OK);
        assertThat(result.trace().sections()).hasSize(1);
        assertThat(result.trace().frames()).isEmpty();
        assertThat(result.recommendation().status())
                .isEqualTo(Recommendation.STATUS_NO_PROJECT_FRAME);
        assertThat(result.diagnostics()).isEmpty(); // success, NOT an error (FR-018 distinction).
    }

    @Test
    void duplicateRecursionFramesResolveIndependentlyAndThePositionRulePicksTheTopmost()
            throws Exception {
        persist(fixture(11L));
        StackTraceExplainResult result = service.explain(projectRoot, """
                java.lang.StackOverflowError
                \tat com.x.Web.handle(Web.java:13)
                \tat com.x.Web.handle(Web.java:13)
                \tat com.x.Web.handle(Web.java:13)
                """, store, "FRESH");
        assertThat(result.resolutions()).hasSize(3);
        assertThat(result.resolutions())
                .allSatisfy(r -> assertThat(r.artifactId()).isEqualTo("java.method:com.x.Web#handle()"));
        assertThat(result.recommendation().frameIndex()).isEqualTo(0);
    }

    @Test
    void allFrameworkTraceYieldsEveryFrameUnmappedWithExactReasonsAndNoFakeEntryPoint()
            throws Exception {
        persist(fixture(11L));
        StackTraceExplainResult result = service.explain(projectRoot, """
                java.net.SocketTimeoutException: connect timed out
                \tat java.base/java.net.Socket.connect(Socket.java:633)
                \tat org.apache.hc.client5.http.io.LeaseRequest.get(LeaseRequest.java:1)
                \tat jakarta.servlet.http.HttpServlet.service(HttpServlet.java:1)
                \tat com.sun.proxy.$Proxy9.execute(Unknown Source)
                """, store, "FRESH");
        assertThat(result.resolutions()).extracting(FrameResolution::status)
                .containsOnly(FrameResolution.STATUS_UNMAPPED);
        assertThat(result.resolutions()).extracting(FrameResolution::unmappedReason)
                .containsExactly(
                        FrameResolution.REASON_JDK,
                        FrameResolution.REASON_THIRD_PARTY,
                        FrameResolution.REASON_THIRD_PARTY,
                        FrameResolution.REASON_SYNTHETIC);
        assertThat(result.unmappedSummary())
                .isEqualTo(new StackTraceExplainResult.UnmappedSummary(1, 2, 1, 0, 4));
        assertThat(result.recommendation().status())
                .isEqualTo(Recommendation.STATUS_NO_PROJECT_FRAME);
        assertThat(result.recommendation().artifactId()).isNull();
        assertThat(result.recommendation().suggestedCall()).isNull();
    }
}
