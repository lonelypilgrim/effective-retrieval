package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.Notes;
import io.effective.retrieval.mcp.tools.GetTestCoverageTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 113 — the {@code get_test_coverage} MCP tool maps the bounded {@link TestCoverageView} to the JSON
 * payload declared by {@code get_test_coverage.schema.json}, exposes the explicit bounded descriptor, and
 * fails loudly without a facade.
 */
class GetTestCoverageToolTest {

    @Test
    void descriptorReferencesTheExplicitBoundedSchema() {
        var descriptor = new GetTestCoverageTool().descriptor();
        assertThat(descriptor.name()).isEqualTo("get_test_coverage");
        assertThat(descriptor.inputSchemaRef()).isEqualTo("mcp/tools/get_test_coverage.schema.json");
        assertThat(descriptor.outputSchemaRef()).isEqualTo("mcp/tools/get_test_coverage.schema.json");
        assertThat(descriptor.maxResponseSize()).isEqualTo(262_144);
    }

    @Test
    void schemaResourceIsPresentAndDeclaresBoundedShape() throws Exception {
        Path schema = root().resolve(
                "retrieval-mcp/src/main/resources/mcp/tools/get_test_coverage.schema.json");
        String text = Files.readString(schema);
        assertThat(text).contains(
                "\"get_test_coverage\"",
                "\"status\"",
                "\"entries\"",
                "\"evidence\"",
                "\"confidence\"",
                "\"interfaceCoverage\"",
                "\"notes\"",
                "\"truncated\"",
                "\"omittedCount\"",
                "\"followupHandle\"",
                "test_coverage.not_indexed",
                "\"maxResponseBytes\": 262144");
    }

    @Test
    void payloadMapsEntriesEvidenceConfidenceAndNotesExactly() {
        List<CoverageEntry> entries = List.of(
                new CoverageEntry("java.method:a.B#m()", "java.method", "m",
                        TestCoverageView.EVIDENCE_CALL, "EXACT", false),
                new CoverageEntry("java.method:a.I#n()", "java.method", "n",
                        TestCoverageView.EVIDENCE_CALL, "INFERRED", true),
                new CoverageEntry("java.class:a.C", "java.class", "C",
                        TestCoverageView.EVIDENCE_NAMING, "HEURISTIC", false));
        TestCoverageView view = new TestCoverageView(TestCoverageView.STATUS_OK,
                "test.junit.method:a.BTest#t", "test.junit.method", TestCoverageView.DIRECTION_COVERS,
                entries, new Notes(2, 1, 1, 3), true, 4, "test.junit.method:a.BTest#t@after=java.class:a.C");

        Map<String, Object> payload = GetTestCoverageTool.toPayload(view);

        assertThat(payload).containsEntry("status", "ok")
                .containsEntry("subjectId", "test.junit.method:a.BTest#t")
                .containsEntry("subjectKind", "test.junit.method")
                .containsEntry("direction", "covers")
                .containsEntry("truncated", true)
                .containsEntry("omittedCount", 4)
                .containsEntry("followupHandle", "test.junit.method:a.BTest#t@after=java.class:a.C");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mapped = (List<Map<String, Object>>) payload.get("entries");
        assertThat(mapped).hasSize(3);
        assertThat(mapped.get(0)).containsEntry("targetId", "java.method:a.B#m()")
                .containsEntry("evidence", "call-evidence").containsEntry("confidence", "EXACT")
                .containsEntry("interfaceCoverage", false);
        assertThat(mapped.get(1)).containsEntry("interfaceCoverage", true)
                .containsEntry("confidence", "INFERRED");
        assertThat(mapped.get(2)).containsEntry("evidence", "naming-only")
                .containsEntry("confidence", "HEURISTIC");

        @SuppressWarnings("unchecked")
        Map<String, Object> notes = (Map<String, Object>) payload.get("notes");
        assertThat(notes).containsEntry("callEvidenceCount", 2).containsEntry("namingOnlyCount", 1)
                .containsEntry("interfaceAmbiguityCount", 1).containsEntry("droppedRedundantNaming", 3);
    }

    @Test
    void payloadIsJacksonSerializableAndPreservesNullFollowupHandle() throws Exception {
        TestCoverageView view = new TestCoverageView(TestCoverageView.STATUS_OK, "java.method:a.B#m()",
                "java.method", TestCoverageView.DIRECTION_COVERED_BY, List.of(), new Notes(0, 0, 0, 0),
                false, 0, null);

        Map<String, Object> payload = GetTestCoverageTool.toPayload(view);
        byte[] bytes = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(payload);

        assertThat(bytes.length).isLessThanOrEqualTo(262_144);
        assertThat(payload.get("followupHandle")).isNull();
        assertThat(payload.get("entries")).isEqualTo(List.of());
    }

    @Test
    void notIndexedEnvelopeRendersTheNotIndexedStatus() {
        TestCoverageView notIndexed = new TestCoverageReadModel().coverage(null, "test.junit.method:x#y");
        Map<String, Object> payload = GetTestCoverageTool.toPayload(notIndexed);
        assertThat(payload.get("status")).isEqualTo("test_coverage.not_indexed");
        assertThat(payload.get("entries")).isEqualTo(List.of());
        // Feature 200 — not-indexed stays diagnostic-free (no key emitted).
        assertThat(payload).doesNotContainKey("diagnostics");
    }

    @Test
    void honestEmptyViewSerializesNoEntriesDiagnostic() {
        // Feature 200 — a resolved coverable subject with zero entries carries the no_entries diagnostic,
        // serialized via the shared DiagnosticCompactor path into a `diagnostics` array.
        TestCoverageView view = new TestCoverageView(TestCoverageView.STATUS_OK, "java.method:a.B#m()",
                "java.method", TestCoverageView.DIRECTION_COVERED_BY, List.of(), new Notes(0, 0, 0, 0),
                false, 0, null,
                List.of(new io.effective.retrieval.core.api.model.Diagnostic(
                        io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes.NO_ENTRIES,
                        io.effective.retrieval.core.api.model.DiagnosticSeverity.INFO,
                        "No covering entries were found for java.method:a.B#m().",
                        List.of("java.method:a.B#m()"), null, List.of(), null, "generation-1",
                        io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes.PRODUCER)));

        Map<String, Object> payload = GetTestCoverageTool.toPayload(view);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0)).containsEntry("code", "test_coverage.no_entries")
                .containsEntry("severity", "INFO")
                .containsEntry("affectedArtifactIds", List.of("java.method:a.B#m()"));
    }

    @Test
    void coveredViewOmitsDiagnosticsKey() {
        // Feature 200 — a subject WITH entries (empty default diagnostics) omits the diagnostics key.
        TestCoverageView view = new TestCoverageView(TestCoverageView.STATUS_OK, "java.method:a.B#m()",
                "java.method", TestCoverageView.DIRECTION_COVERED_BY,
                List.of(new CoverageEntry("test.junit.method:a.BTest#t", "test.junit.method", "t",
                        TestCoverageView.EVIDENCE_CALL, "EXACT", false)),
                new Notes(1, 0, 0, 0), false, 0, null);

        Map<String, Object> payload = GetTestCoverageTool.toPayload(view);

        assertThat(payload).doesNotContainKey("diagnostics");
    }

    @Test
    void handleWithoutAFacadeFailsLoudly() {
        assertThat(new GetTestCoverageTool().name()).isEqualTo("get_test_coverage");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new GetTestCoverageTool().handle(Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("facade");
    }

    private static Path root() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-core-api/pom.xml"))) {
            current = current.getParent();
        }
        return current;
    }
}
