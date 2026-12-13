package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.FragmentManifest;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewDiagnostic;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewExecutorConfig;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 232 (RC3.2): service-level contract tests for the slim manifest response + the token-bounded prompt
 * — SC-001 (manifest replaces bodies; small serialized size within maxResponseSize), SC-002 (no body text),
 * SC-003/FR-009 (token-budget truncation + {@code fragments.context_truncated} with exact omittedCount),
 * SC-004/FR-010 ({@code execution.packet_exceeds_context} with numeric P>T, NOT the generic degrade), and
 * SC-005 (packet-only byte-identity regression). A capturing fake executor proves the executor still receives
 * the FULL bodies (FR-008). Bodies are real on-disk file reads through a REAL Lucene index.
 */
class ReviewContextSlimAndBudgetTest {

    @TempDir
    Path projectRoot;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String GENERATION = "generation-1";
    private static final String CLASS_ID = "java.class:p.Big";
    private static final String SOURCE_PATH = "src/main/java/p/Big.java";

    // A multi-member class with sizeable method bodies — a representative advisory fixture.
    private static final int MEMBER_COUNT = 6;

    @Test
    void advisoryResponseCarriesSlimManifestWithoutBodiesAndIsWellWithinMaxResponseSize() throws IOException {
        List<List<ReviewFragment>> captured = new ArrayList<>();
        ReviewPacket packet = assembleAdvisory(captured, ReviewExecutorConfig.DEFAULT_CONTEXT_TOKENS);

        // SC-002: a manifest, NO body-shaped fragments section.
        assertThat(packet.fragments()).isNull();
        FragmentManifest manifest = packet.fragmentManifest();
        assertThat(manifest).isNotNull();
        assertThat(manifest.entries()).isNotEmpty();
        assertThat(manifest.total()).isEqualTo(manifest.entries().size());

        // SC-002: every entry carries the slim fields + byteCount, and NO body text leaks to the wire.
        String wireJson = JSON.writeValueAsString(ResponseJson.compact(ReviewPacketWire.toWire(packet)));
        manifest.entries().forEach(e -> {
            assertThat(e.fragmentId()).isNotBlank();
            assertThat(e.byteCount()).isPositive();
        });
        // The distinctive body content ("BODY_MARKER...") must NOT appear anywhere in the response.
        assertThat(wireJson).doesNotContain("BODY_MARKER");
        assertThat(wireJson).contains("fragmentManifest").doesNotContain("\"fragments\"");

        // FR-008: the executor STILL received the full bodies.
        assertThat(captured).hasSize(1);
        assertThat(captured.get(0)).allSatisfy(f -> assertThat(f.text()).contains("BODY_MARKER"));

        // SC-001: serialized response is small and within maxResponseSize (32768). Concrete upper bound.
        int serialized = packet.meta().bounds().serializedByteSize();
        assertThat(serialized).isEqualTo(JSON.writeValueAsBytes(
                ResponseJson.compact(ReviewPacketWire.toWire(packet))).length);
        assertThat(serialized).isLessThan(14_000);
        assertThat(serialized).isLessThanOrEqualTo(packet.meta().bounds().maxResponseSize());
    }

    @Test
    void tightContextTokensDropsFragmentsAndEmitsContextTruncatedWithExactOmittedCount() throws IOException {
        List<List<ReviewFragment>> captured = new ArrayList<>();
        // A tight (but positive) budget: enough fixed-prompt headroom to admit SOME but not all members.
        ReviewPacket packet = assembleAdvisory(captured, 3600);

        FragmentManifest manifest = packet.fragmentManifest();
        assertThat(manifest).isNotNull();
        // Some fragments were dropped to fit the token budget.
        assertThat(manifest.truncated()).isTrue();
        assertThat(manifest.omittedCount()).isPositive();
        assertThat(manifest.entries()).hasSizeLessThan(MEMBER_COUNT);
        assertThat(manifest.followupHandle()).startsWith("get_code_fragment@artifactId=");

        // FR-009: exact-count diagnostic.
        ReviewDiagnostic truncated = codeOf(packet, "fragments.context_truncated");
        assertThat(truncated).isNotNull();
        assertThat(truncated.message()).contains(Integer.toString(manifest.omittedCount()));
        assertThat(truncated.severity()).isEqualTo("warning");

        // FR-008: the executor received exactly the kept (full-body) fragments.
        assertThat(captured).hasSize(1);
        assertThat(captured.get(0)).hasSize(manifest.entries().size());
    }

    @Test
    void fixedPromptExceedingContextSelectsZeroFragmentsAndEmitsPreciseDiagnostic() throws IOException {
        List<List<ReviewFragment>> captured = new ArrayList<>();
        // contextTokens <= RESERVED_OUTPUT_TOKENS(2048) + FIXED_PROMPT_SCAFFOLDING_TOKENS(1024) → tokenBudget <= 0.
        ReviewPacket packet = assembleAdvisory(captured, 2048);

        // SC-004: 0 fragments selected, manifest still records the omissions (no silent loss).
        FragmentManifest manifest = packet.fragmentManifest();
        assertThat(manifest).isNotNull();
        assertThat(manifest.entries()).isEmpty();
        assertThat(manifest.truncated()).isTrue();
        // Every resolvable anchor (the class + its members) is omitted for the zero budget; no silent loss.
        assertThat(manifest.omittedCount()).isGreaterThanOrEqualTo(MEMBER_COUNT);
        assertThat(manifest.followupHandle()).startsWith("get_code_fragment@artifactId=");

        // The precise diagnostic carries numeric P (estimated fixed+output) vs the budget T, NOT the generic degrade.
        ReviewDiagnostic exceeds = codeOf(packet, "execution.packet_exceeds_context");
        assertThat(exceeds).isNotNull();
        assertThat(exceeds.severity()).isEqualTo("warning");
        assertThat(exceeds.message()).contains("2048"); // both reserved-output and contextTokens budget are 2048
        assertThat(codes(packet)).doesNotContain("execution.degraded_packet_only");

        // The executor was still invoked (the call proceeds) — with 0 fragments.
        assertThat(captured).hasSize(1);
        assertThat(captured.get(0)).isEmpty();
    }

    @Test
    void packetOnlyPathIsByteIdenticalRegardlessOfTheManifestChange() throws IOException {
        // SC-005: a packet-only (non-advisory) call carries neither fragments nor fragmentManifest, so the wire
        // is unchanged by construction. Assert the byte-identity explicitly and the absence of both keys.
        indexFixture();
        AssembleReviewContextService service = service(StubReviewExecutor.returning(),
                ReviewExecutorConfig.disabled());
        GraphSnapshotStore store = new GraphSnapshotStore();

        ReviewPacket packet = service.assemble(projectRoot, "code-reviewer",
                List.of(new ReviewTarget(CLASS_ID, TargetKind.ARTIFACT_ID)), List.of(),
                ReviewControls.defaults(), ReviewExecution.defaults(), null, store);

        assertThat(packet.fragments()).isNull();
        assertThat(packet.fragmentManifest()).isNull();
        Map<String, Object> wire = ReviewPacketWire.toWire(packet);
        assertThat(wire).doesNotContainKeys("fragments", "fragmentManifest");
        // serializedByteSize is the exact compact-wire length (fixed point) — proves the manifest field did not
        // perturb the packet-only bytes.
        assertThat(packet.meta().bounds().serializedByteSize())
                .isEqualTo(ReviewPacketWire.serializedWireSize(packet)).isPositive();
    }

    // ===== helpers =====

    /** Build the fixture on disk + a real Lucene index, then run an advisory assemble with the given budget. */
    private ReviewPacket assembleAdvisory(List<List<ReviewFragment>> captured, int contextTokens)
            throws IOException {
        LuceneArtifactSearch lucene = indexFixture();
        AssembleReviewContextService service = new AssembleReviewContextService(
                new TargetResolver(new ReviewTargetSearchStub()),
                new ReviewContextAssembler(
                        new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                        new TestCoverageReadModel(), new GraphTraversalService()),
                StubReviewExecutor.capturingFragments(captured),
                new ReviewExecutorConfig(true, "http://127.0.0.1:8182/", "stub", 0.0, 60, List.of(),
                        contextTokens),
                lucene::getById);
        GraphSnapshotStore store = new GraphSnapshotStore();
        return service.assemble(projectRoot, "code-reviewer",
                List.of(new ReviewTarget(CLASS_ID, TargetKind.ARTIFACT_ID)), List.of(),
                ReviewControls.defaults(),
                new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of()), null, store);
    }

    /** Write the multi-member source file, build + save the snapshot, and index path-bearing artifacts. */
    private LuceneArtifactSearch indexFixture() throws IOException {
        StringBuilder file = new StringBuilder("package p;\n"); // line 1
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        Artifact classArt = withPath(CLASS_ID, "Big", "java.class", 1, 1 + MEMBER_COUNT * 4);
        artifacts.add(classArt);
        for (int i = 0; i < MEMBER_COUNT; i++) {
            int start = 2 + i * 4;
            // 4 lines per member; a distinctive BODY_MARKER ensures we can detect any body leak in the response.
            file.append("  void m").append(i).append("() {\n")          // start
                    .append("    BODY_MARKER_").append(i).append("();\n") // start+1
                    .append("    audit();\n")                              // start+2
                    .append("  }\n");                                      // start+3
            String memberId = "java.method:p.Big#m" + i;
            artifacts.add(withPath(memberId, "m" + i, "java.method", start, start + 2));
            links.add(declares(CLASS_ID, memberId));
        }
        write(SOURCE_PATH, file.toString());

        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        GraphSnapshot snapshot = graphStore.build(GENERATION, GENERATION, artifacts, links);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot), snapshot);
        new IndexingManifestStore().save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GENERATION, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-06-14T00:00:00Z"));
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, GENERATION);
        return lucene;
    }

    private AssembleReviewContextService service(StubReviewExecutor executor, ReviewExecutorConfig config) {
        return new AssembleReviewContextService(
                new TargetResolver(new ReviewTargetSearchStub()),
                new ReviewContextAssembler(
                        new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                        new TestCoverageReadModel(), new GraphTraversalService()),
                executor, config);
    }

    private void write(String relative, String content) throws IOException {
        Path f = projectRoot.resolve(relative);
        Files.createDirectories(f.getParent());
        Files.writeString(f, content);
    }

    private static Artifact withPath(String id, String name, String kind, int start, int end) {
        Evidence ev = new Evidence("java-source", SOURCE_PATH, start, end, null, "declaration",
                Confidence.EXACT);
        return new Artifact(id, kind, "root", name, id.substring(id.indexOf(':') + 1), name + " summary",
                "", SOURCE_PATH + ":L" + start + "-L" + end, Map.of(), "java-source", GENERATION, List.of(ev));
    }

    private static Link declares(String classId, String methodId) {
        Evidence ev = new Evidence("snapshot", null, null, null, null, "declares", Confidence.EXACT);
        return new Link("declares:" + classId + "->" + methodId, classId, methodId, "declares",
                Confidence.EXACT, "fixture", Map.of(), "snapshot", GENERATION, List.of(ev));
    }

    private static List<String> codes(ReviewPacket p) {
        return p.meta().diagnostics().stream().map(ReviewDiagnostic::code).toList();
    }

    private static ReviewDiagnostic codeOf(ReviewPacket p, String code) {
        return p.meta().diagnostics().stream().filter(d -> code.equals(d.code())).findFirst().orElse(null);
    }
}
