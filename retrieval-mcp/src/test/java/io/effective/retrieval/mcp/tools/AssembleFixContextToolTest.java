package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 086 — T017: {@code AssembleFixContextTool.toPayload} maps every field with exact keys/values for
 * happy, unsupported-kind, and not-indexed packets; the handler rejects an UNKNOWN projection value.
 */
class AssembleFixContextToolTest {

    @Test
    void happyPacketMapsEveryFieldWithExactKeysAndValues() {
        Subject subject = new Subject("java.method:com.example.Svc#m()", "m", "com.example.Svc#m()",
                "java.method", "java.class:com.example.Svc", "a/Svc.java", 10, 20, "EXACT");
        Neighbor caller = new Neighbor("java.method:com.example.A#a()", "java.method", "a", "EXACT",
                "exact-member", null, false);
        Neighbor callee = new Neighbor("java.method:com.example.B#b()", "java.method", "b", "INFERRED",
                "declaring-class-fallback", 3, true);
        NeighborList callers = new NeighborList(List.of(caller), false, 0, null);
        NeighborList callees = new NeighborList(List.of(callee), true, 5, "callees@after=java.method:com.example.B#b()");
        FileList likely = new FileList(List.of("a/Svc.java", "b/B.java"), false, 0, null);
        FileList dnt = new FileList(List.of("a/Svc.java"), false, 0, null);
        Uncertainty uncertainty = new Uncertainty(1, 0, 1, 1);
        // Feature 167: the SHARED full block backs the served `uncertainty` key (the legacy scalars are derived).
        io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock block =
                new io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock(false, 0, 1,
                        List.of(),
                        List.of(new io.effective.retrieval.core.runtime.uncertainty.UnpinnedCall(
                                "java.method:com.example.Svc#m()", "java.method:com.example.B#b()",
                                "member unpinned among 3 declaring-class candidates", 3)),
                        1, List.of(), false, 0, null,
                        "heuristic links present — consider validate_refactoring", 1);
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject, callers, callees,
                null, false, likely, dnt, uncertainty, null, null, FixContextPacket.CrossModule.EMPTY, null, null,
                block);

        Map<String, Object> payload = AssembleFixContextTool.toPayload(packet);

        assertThat(payload.get("status")).isEqualTo("ok");
        assertThat(payload.get("recoveryHint")).isNull();
        // Feature 168 (INTENDED re-baseline — test-view swap): legacy coverage/coverageGap are SUPERSEDED by
        // testView. This packet was built via the legacy ctor (testView null), so neither key is emitted.
        assertThat(payload).doesNotContainKey("coverageGap");
        assertThat(payload).doesNotContainKey("coverage");
        assertThat(payload).doesNotContainKey("testView");
        // Feature 168 — the ChangePacket superset scalars are always present (absent/false when no budget).
        assertThat(payload.get("budgetExceededByMandatory")).isEqualTo(false);
        assertThat(payload.get("effectiveTokenBudget")).isNull();
        assertThat(payload.get("omitted")).isEqualTo(List.of());
        assertThat(payload.get("nextSteps")).isEqualTo(List.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> subjectPayload = (Map<String, Object>) payload.get("subject");
        assertThat(subjectPayload.get("id")).isEqualTo("java.method:com.example.Svc#m()");
        assertThat(subjectPayload.get("containingTypeId")).isEqualTo("java.class:com.example.Svc");
        // 130 US2: the subject is the compact ArtifactRef — flat sourcePath/lineStart/lineEnd are
        // replaced by the structured location object (here ARTIFACT_RANGE since lineEnd > lineStart).
        @SuppressWarnings("unchecked")
        Map<String, Object> subjectLoc = (Map<String, Object>) subjectPayload.get("location");
        assertThat(subjectLoc.get("path")).isEqualTo("a/Svc.java");
        assertThat(subjectLoc.get("startLine")).isEqualTo(10);
        assertThat(subjectLoc.get("endLine")).isEqualTo(20);
        assertThat(subjectLoc.get("rangePrecision")).isEqualTo("ARTIFACT_RANGE");
        assertThat(subjectPayload).doesNotContainKeys("sourcePath", "lineStart", "lineEnd");
        assertThat(subjectPayload.get("confidence")).isEqualTo("EXACT");

        @SuppressWarnings("unchecked")
        Map<String, Object> callersPayload = (Map<String, Object>) payload.get("callers");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> callerNeighbors = (List<Map<String, Object>>) callersPayload.get("neighbors");
        assertThat(callerNeighbors).hasSize(1);
        assertThat(callerNeighbors.get(0).get("confidence")).isEqualTo("EXACT");
        assertThat(callerNeighbors.get(0).get("resolutionStrategy")).isEqualTo("exact-member");
        assertThat(callerNeighbors.get(0).get("candidateCount")).isNull();

        @SuppressWarnings("unchecked")
        Map<String, Object> calleesPayload = (Map<String, Object>) payload.get("callees");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> calleeNeighbors = (List<Map<String, Object>>) calleesPayload.get("neighbors");
        assertThat(calleeNeighbors.get(0).get("confidence")).isEqualTo("INFERRED");
        assertThat(calleeNeighbors.get(0).get("resolutionStrategy")).isEqualTo("declaring-class-fallback");
        assertThat(calleeNeighbors.get(0).get("candidateCount")).isEqualTo(3);
        assertThat(calleeNeighbors.get(0).get("interfaceCoverage")).isEqualTo(true);
        assertThat(calleesPayload.get("truncated")).isEqualTo(true);
        assertThat(calleesPayload.get("omittedCount")).isEqualTo(5);
        assertThat(calleesPayload.get("followupHandle")).isEqualTo("callees@after=java.method:com.example.B#b()");

        @SuppressWarnings("unchecked")
        Map<String, Object> likelyPayload = (Map<String, Object>) payload.get("likelyChangeFiles");
        assertThat(likelyPayload.get("paths")).isEqualTo(List.of("a/Svc.java", "b/B.java"));
        @SuppressWarnings("unchecked")
        Map<String, Object> dntPayload = (Map<String, Object>) payload.get("doNotTouchFiles");
        assertThat(dntPayload.get("paths")).isEqualTo(List.of("a/Svc.java"));

        @SuppressWarnings("unchecked")
        // Feature 167 (re-baselined): the served `uncertainty` is the SHARED FULL block (full-surface keys).
        Map<String, Object> uncertaintyPayload = (Map<String, Object>) payload.get("uncertainty");
        assertThat(uncertaintyPayload.get("clean")).isEqualTo(false);
        assertThat(uncertaintyPayload.get("heuristicLinkCount")).isEqualTo(0);
        assertThat(uncertaintyPayload.get("inferredLinkCount")).isEqualTo(1);
        assertThat(uncertaintyPayload.get("interfaceDispatchCount")).isEqualTo(1);
        assertThat(uncertaintyPayload).containsKeys("heuristicLinks", "unpinnedCalls");
        assertThat(uncertaintyPayload).doesNotContainKey("reasonSummary");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> unpinned = (List<Map<String, Object>>) uncertaintyPayload.get("unpinnedCalls");
        assertThat(unpinned).hasSize(1);
        assertThat(unpinned.get(0).get("candidateCount")).isEqualTo(3);
        assertThat(uncertaintyPayload.get("note"))
                .isEqualTo("heuristic links present — consider validate_refactoring");
    }

    @Test
    void unsupportedKindPacketMapsStatusAndRecoveryHintWithNullSubject() {
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_UNSUPPORTED_KIND, null,
                new NeighborList(List.of(), false, 0, null),
                new NeighborList(List.of(), false, 0, null),
                null, false,
                new FileList(List.of(), false, 0, null),
                new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, FixContextPacket.UNSUPPORTED_KIND_HINT,
                FixContextPacket.CrossModule.EMPTY, null, null);

        Map<String, Object> payload = AssembleFixContextTool.toPayload(packet);

        assertThat(payload.get("status")).isEqualTo("fix_context.unsupported_subject_kind");
        assertThat(payload.get("subject")).isNull();
        assertThat(payload.get("recoveryHint")).isEqualTo(FixContextPacket.UNSUPPORTED_KIND_HINT);
        assertThat(payload.get("coverage")).isNull();
    }

    @Test
    void notIndexedPacketMapsStatusAndRecoveryHint() {
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_NOT_INDEXED, null,
                new NeighborList(List.of(), false, 0, null),
                new NeighborList(List.of(), false, 0, null),
                null, false,
                new FileList(List.of(), false, 0, null),
                new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, FixContextPacket.NOT_INDEXED_HINT,
                FixContextPacket.CrossModule.EMPTY, null, null);

        Map<String, Object> payload = AssembleFixContextTool.toPayload(packet);

        assertThat(payload.get("status")).isEqualTo("fix_context.not_indexed");
        assertThat(payload.get("recoveryHint")).isEqualTo(FixContextPacket.NOT_INDEXED_HINT);
    }

    @Test
    void descriptorReferencesTheExplicitBoundedSchema() {
        var descriptor = new AssembleFixContextTool().descriptor();
        assertThat(descriptor.name()).isEqualTo("assemble_fix_context");
        assertThat(descriptor.inputSchemaRef()).isEqualTo("mcp/tools/assemble_fix_context.schema.json");
        assertThat(descriptor.outputSchemaRef()).isEqualTo("mcp/tools/assemble_fix_context.schema.json");
        assertThat(descriptor.maxResponseSize()).isEqualTo(262_144);
        assertThat(descriptor.documentationRefs()).containsExactly("fix-context", "mcp-bounded-response");
    }

    @Test
    void schemaResourceIsPresentAndDeclaresBoundedShape() throws Exception {
        Path schema = root().resolve(
                "retrieval-mcp/src/main/resources/mcp/tools/assemble_fix_context.schema.json");
        String text = Files.readString(schema);
        assertThat(text).contains(
                "\"assemble_fix_context\"",
                "fix_context.unsupported_subject_kind",
                "fix_context.not_indexed",
                "\"callers\"",
                "\"callees\"",
                "\"resolutionStrategy\"",
                "\"interfaceCoverage\"",
                "\"likelyChangeFiles\"",
                "\"doNotTouchFiles\"",
                "\"inferredLinkCount\"",
                "\"maxResponseBytes\": 262144");
    }

    @Test
    void reconciledTestViewPayloadReplacesLegacyCoverageAndCarriesTiersPlusCaveat() {
        // Feature 168 (INTENDED re-baseline — test-view swap): the legacy coverage mapping is REPLACED by the
        // reconciled testView payload (recommend_tests tiers + verbatim caveat). This pins the new mapping.
        Subject subject = new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method", "java.class:a.S",
                "a/S.java", 1, 2, "EXACT");
        io.effective.retrieval.core.runtime.recommendtests.RecommendedTest test =
                new io.effective.retrieval.core.runtime.recommendtests.RecommendedTest(
                        "test.junit.method:a.STest#m", "a.STest", "m", "STest#m",
                        io.effective.retrieval.core.runtime.recommendtests.Tier.CALL_EVIDENCE, "EXACT",
                        List.of(), "t/STest.java", null, null, null);
        io.effective.retrieval.core.runtime.fixcontext.ChangePacketTestView view =
                new io.effective.retrieval.core.runtime.fixcontext.ChangePacketTestView(
                        List.of(test), List.of(), List.of(), false,
                        io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult.CAVEAT,
                        java.util.Map.of("call-evidence", 1), java.util.Map.of(), "gen-a", "gen-g", "ok");
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null),
                new FileList(List.of(), false, 0, null), new Uncertainty(0, 0, 0, 0), null, null,
                FixContextPacket.CrossModule.EMPTY, null, null, null,
                view, List.of(), List.of(), List.of("subject"), false, null, 100);

        Map<String, Object> payload = AssembleFixContextTool.toPayload(packet);

        assertThat(payload).doesNotContainKey("coverage");
        @SuppressWarnings("unchecked")
        Map<String, Object> testViewPayload = (Map<String, Object>) payload.get("testView");
        assertThat(testViewPayload.get("coverageGap")).isEqualTo(false);
        assertThat(testViewPayload.get("caveat")).isEqualTo(
                io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult.CAVEAT);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> direct = (List<Map<String, Object>>) testViewPayload.get("directEvidenceTests");
        assertThat(direct).hasSize(1);
        assertThat(direct.get(0).get("testId")).isEqualTo("test.junit.method:a.STest#m");
        assertThat(direct.get(0).get("tier")).isEqualTo("call-evidence");
    }

    @Test
    void handlerOverAnUnboundServiceReturnsTheNotIndexedPayloadWithoutThrowing() {
        AssembleFixContextTool tool = new AssembleFixContextTool(
                new io.effective.retrieval.mcp.McpRetrievalFacade(
                        new io.effective.retrieval.core.runtime.service.RetrievalService()));

        // Honors the artifact_id snake_case alias; an unbound service yields the not-indexed envelope.
        Map<String, Object> payload = tool.handle(Map.of("artifact_id", "java.method:a.S#m()"));

        assertThat(payload.get("status")).isEqualTo("fix_context.not_indexed");
        assertThat(payload.get("recoveryHint")).isEqualTo(FixContextPacket.NOT_INDEXED_HINT);
    }

    @Test
    void handlerWithoutAFacadeFailsLoudly() {
        assertThatThrownBy(() -> new AssembleFixContextTool().handle(Map.of("artifactId", "java.method:a.S#m()")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("facade");
    }

    @Test
    void handlerRejectsUnknownProjectionValue() {
        AssembleFixContextTool tool = new AssembleFixContextTool(
                new io.effective.retrieval.mcp.McpRetrievalFacade(
                        new io.effective.retrieval.core.runtime.service.RetrievalService()));

        assertThatThrownBy(() -> tool.handle(Map.of(
                "artifactId", "java.method:com.example.Svc#m()",
                "detailLevel", "bogus")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Path root() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-mcp/pom.xml"))) {
            current = current.getParent();
        }
        if (current == null) {
            throw new IllegalStateException("Unable to locate repo root");
        }
        return current;
    }
}
