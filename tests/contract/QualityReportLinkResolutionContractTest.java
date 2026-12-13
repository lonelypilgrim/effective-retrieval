package contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.mcp.tools.QualityReportTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 264 (T010): the agent-visible MCP contract for the additive {@code linkResolution} block on
 * {@code quality_report}, driven through the real {@link QualityReportTool#report(Path, String)} tool path
 * over real on-disk manifest fixtures. Covers: (a) schema additivity, (b) the happy block with EXACT dense
 * {@code reasonCounts} / sparse {@code byLinkType}, (c) the FR-006 not-indexed + manifest-corrupt boundary
 * states (LOC verdict still returned), (d) the reconciled-invalid manifest mapping to {@code manifest-corrupt},
 * and (e) the SC-003 absent-test-link-type signal on the agent surface. Exact assertions only.
 */
class QualityReportLinkResolutionContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> CURATED_TAXONOMY_SORTED = List.of(
            "java-parse.external_targets_unresolved",
            "java.call_receiver_unresolved",
            "java.external_dependency_target",
            "java.parse.call.missing-from-graph",
            "java.parse.call.unmapped-target",
            "java.recall.typed-miss");

    @TempDir
    Path tempDir;

    // ===== (a) schema additivity =====

    @Test
    void schemaDeclaresLinkResolutionInPropertiesButNotInRequired() throws Exception {
        JsonNode schema = JSON.readTree(ContractSnapshotSupport.readSchema("quality_report.schema.json"));
        JsonNode output = schema.path("outputSchema");

        // linkResolution is an additive optional property: present in properties, absent from the OUTPUT-ROOT
        // required (exactly like the Feature 211 modules array).
        assertThat(output.path("properties").has("linkResolution")).isTrue();
        assertThat(JSON.convertValue(output.path("required"), List.class)).doesNotContain("linkResolution");

        // Feature 518: the block is a oneOf of the two families it is served as, discriminated by `available`.
        // available = true carries the stable fully-shaped block (unavailableReason and droppedReason are omitted
        // when null); available = false carries only the reason and the rate placeholder.
        JsonNode families = output.path("properties").path("linkResolution").path("oneOf");
        assertThat(families.size()).isEqualTo(2);
        JsonNode block = families.get(0);
        assertThat(block.path("type").asText()).isEqualTo("object");
        assertThat(block.path("additionalProperties").asBoolean()).isFalse();
        assertThat(JSON.convertValue(block.path("required"), List.class)).containsExactly(
                "available", "generationId", "generatedLinkCount", "graphLinkCount",
                "droppedLinkCount", "resolutionRate", "reasonCounts", "byLinkType");
        JsonNode unavailable = families.get(1);
        assertThat(unavailable.path("additionalProperties").asBoolean()).isFalse();
        assertThat(JSON.convertValue(unavailable.path("required"), List.class))
                .containsExactly("available", "unavailableReason", "resolutionRate");
        assertThat(block.path("properties").path("available").path("const").asBoolean()).isTrue();
        assertThat(unavailable.path("properties").path("available").path("const").isBoolean()).isTrue();
        assertThat(unavailable.path("properties").path("available").path("const").asBoolean()).isFalse();
        JsonNode props = block.path("properties");
        assertThat(props.path("resolutionRate").path("type").asText()).isEqualTo("string");
        assertThat(props.path("reasonCounts").path("type").asText()).isEqualTo("object");
        assertThat(props.path("byLinkType").path("type").asText()).isEqualTo("object");
        // Nullable numerics declared as [integer, null] for the degraded/not-indexed shape.
        assertThat(JSON.convertValue(props.path("graphLinkCount").path("type"), List.class))
                .containsExactly("integer", "null");
    }

    // ===== (b) happy block over a real on-disk baseline manifest =====

    @Test
    void happyBlockReportsExactCountsRateDenseReasonsAndSparseLinkTypes() throws Exception {
        installManifest("baseline-index-manifest.json");

        Map<String, Object> block = linkResolution(new QualityReportTool().report(tempDir, null));

        assertThat(block.get("available")).isEqualTo(true);
        assertThat(block.get("unavailableReason")).isNull();
        assertThat(block.get("generationId")).isEqualTo("gen-264-baseline");
        assertThat(block.get("generatedLinkCount")).isEqualTo(100);
        assertThat(block.get("graphLinkCount")).isEqualTo(80);
        assertThat(block.get("droppedLinkCount")).isEqualTo(20);
        assertThat(block.get("resolutionRate")).isEqualTo("0.800");
        assertThat(block.get("droppedReason")).isEqualTo(
                "Dropped links were removed during graph-snapshot construction "
                        + "(link dedup + dangling-endpoint pruning).");

        @SuppressWarnings("unchecked")
        Map<String, Object> reasonCounts = (Map<String, Object>) block.get("reasonCounts");
        // DENSE: all six curated keys, sorted, the two populated ones exact, the rest explicit 0.
        assertThat(reasonCounts.keySet()).containsExactlyElementsOf(CURATED_TAXONOMY_SORTED);
        assertThat(reasonCounts).containsEntry("java.external_dependency_target", 2)
                .containsEntry("java.call_receiver_unresolved", 1)
                .containsEntry("java.recall.typed-miss", 1)
                .containsEntry("java-parse.external_targets_unresolved", 0) // reserved code reads 0.
                .containsEntry("java.parse.call.missing-from-graph", 0)
                .containsEntry("java.parse.call.unmapped-target", 0);

        @SuppressWarnings("unchecked")
        Map<String, Object> byLinkType = (Map<String, Object>) block.get("byLinkType");
        assertThat(byLinkType).containsExactlyEntriesOf(orderedLinkType("calls", 60, "injects", 10, "writes", 30));

        // The LOC verdict keys are still present (additive block does not disturb them).
        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);
        assertThat(payload).containsKey("passed").containsKey("testToProductionRatio");
    }

    // ===== (c) FR-006 not-indexed + manifest-corrupt boundary states =====

    @Test
    void notIndexedReturnsLocVerdictAndAvailableFalseNotIndexedBlock() {
        // No manifest written under tempDir → not-indexed; the LOC verdict is still returned.
        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);

        assertThat(payload).containsKey("passed"); // LOC verdict unchanged / present.
        assertFr006Shape(linkResolution(payload), "not-indexed");
    }

    @Test
    void corruptManifestReturnsLocVerdictAndManifestCorruptBlock() throws Exception {
        installManifest("corrupt-index-manifest.json");

        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);

        assertThat(payload).containsKey("passed");
        assertFr006Shape(linkResolution(payload), "manifest-corrupt");
    }

    // ===== (d) reconciled-invalid manifest → manifest-corrupt (mapper/constructor throw caught) =====

    @Test
    void reconciliationInvalidManifestSurfacesManifestCorruptNotTheDefensiveReason() throws Exception {
        // graphLinkCount (100) > linkCount (80): the constructor rejects it at load → caught at the tool
        // boundary → the AGENT-visible reason is manifest-corrupt (NOT invariant-violation, which is the
        // pure-aggregate defensive branch reserved for raw violating counts).
        installManifest("invariant-violation-index-manifest.json");

        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);

        assertThat(payload).containsKey("passed");
        Map<String, Object> block = linkResolution(payload);
        assertThat(block.get("unavailableReason")).isEqualTo("manifest-corrupt");
        assertFr006Shape(block, "manifest-corrupt");
    }

    // ===== (f) FR-005 degraded states through the AGENT-visible tool path (folded from diff-gate) =====
    // The read-model/parity tests cover these over the summary; these pin the SERIALIZED MCP shape so a
    // QualityReportTool.serialize() bug on null numerics / dense maps cannot slip through the tool wiring.

    @Test
    void legacyNullGraphThroughTheToolPathReportsFullFr005MatrixAndLocVerdict() throws Exception {
        installManifest("legacy-null-graph-index-manifest.json");

        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);

        assertThat(payload).containsKey("passed"); // LOC verdict still returned.
        Map<String, Object> block = linkResolution(payload);
        assertThat(block.get("available")).isEqualTo(false);
        assertThat(block.get("unavailableReason")).isEqualTo("legacy-manifest-no-graph-link-count");
        assertThat(block.get("generationId")).isEqualTo("gen-264-legacy-null");
        assertThat(block.get("generatedLinkCount")).isEqualTo(100); // reported, NOT nulled.
        assertThat(block.get("graphLinkCount")).isNull();
        assertThat(block.get("droppedLinkCount")).isNull();
        assertThat(block.get("resolutionRate")).isEqualTo("n/a");
        assertThat(block.get("droppedReason")).isNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> reasonCounts = (Map<String, Object>) block.get("reasonCounts");
        assertThat(reasonCounts.keySet()).containsExactlyElementsOf(CURATED_TAXONOMY_SORTED); // DENSE.
        assertThat(reasonCounts).containsEntry("java.call_receiver_unresolved", 1);
        @SuppressWarnings("unchecked")
        Map<String, Object> byLinkType = (Map<String, Object>) block.get("byLinkType");
        assertThat(byLinkType).containsExactlyEntriesOf(orderedLinkType("calls", 60, "injects", 40));
    }

    @Test
    void lacksSummaryThroughTheToolPathReportsManifestSummaryUnavailableMatrix() throws Exception {
        installManifest("lacks-summary-index-manifest.json");

        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);

        assertThat(payload).containsKey("passed");
        Map<String, Object> block = linkResolution(payload);
        assertThat(block.get("available")).isEqualTo(false);
        // BOTH lacksPersistedSummary AND graphLinkCount==null hold → the broader cause wins.
        assertThat(block.get("unavailableReason")).isEqualTo("manifest-summary-unavailable");
        assertThat(block.get("generationId")).isEqualTo("gen-264-lacks-summary");
        assertThat(block.get("generatedLinkCount")).isEqualTo(0);
        assertThat(block.get("graphLinkCount")).isNull();
        assertThat(block.get("droppedLinkCount")).isNull();
        assertThat(block.get("resolutionRate")).isEqualTo("n/a");
        assertThat(block.get("droppedReason")).isNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> reasonCounts = (Map<String, Object>) block.get("reasonCounts");
        assertThat(reasonCounts.keySet()).containsExactlyElementsOf(CURATED_TAXONOMY_SORTED); // DENSE even degraded.
        assertThat(reasonCounts).containsEntry("java.external_dependency_target", 1);
        assertThat((Map<?, ?>) block.get("byLinkType")).isEmpty();
    }

    @Test
    void zeroGeneratedValidThroughTheToolPathReportsAvailableWithNaSentinel() throws Exception {
        installManifest("zero-links-index-manifest.json");

        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);

        Map<String, Object> block = linkResolution(payload);
        assertThat(block.get("available")).isEqualTo(true); // a zero-link index is valid, not degraded.
        assertThat(block.get("unavailableReason")).isNull();
        assertThat(block.get("generationId")).isEqualTo("gen-264-zero-links");
        assertThat(block.get("generatedLinkCount")).isEqualTo(0);
        assertThat(block.get("graphLinkCount")).isEqualTo(0);
        assertThat(block.get("droppedLinkCount")).isEqualTo(0);
        assertThat(block.get("resolutionRate")).isEqualTo("n/a"); // zero-denominator sentinel, not NaN.
        assertThat(block.get("droppedReason")).isNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> reasonCounts = (Map<String, Object>) block.get("reasonCounts");
        assertThat(reasonCounts.keySet()).containsExactlyElementsOf(CURATED_TAXONOMY_SORTED); // DENSE zeros.
        assertThat((Map<?, ?>) block.get("byLinkType")).isEmpty();
    }

    // ===== (e) SC-003 absent test link-type on the agent surface =====

    @Test
    void sc003ZeroTestEdgesIsAbsenceOfTheTestLinkTypeKeyOnTheMcpSurface() throws Exception {
        installManifest("zero-tests-index-manifest.json");

        Map<String, Object> block = linkResolution(new QualityReportTool().report(tempDir, null));

        @SuppressWarnings("unchecked")
        Map<String, Object> byLinkType = (Map<String, Object>) block.get("byLinkType");
        assertThat(byLinkType).doesNotContainKey("tests"); // never a fabricated "tests": 0.
        assertThat(byLinkType.keySet()).containsExactly("calls", "injects", "writes");
        assertThat(block.get("available")).isEqualTo(true);
    }

    // ===== helpers =====

    private void installManifest(String fixtureName) throws Exception {
        Path source = ContractSnapshotSupport.projectRoot()
                .resolve("tests/contract/resources/fixtures/linkResolution").resolve(fixtureName);
        Path target = IndexingCoordinator.manifestPath(tempDir);
        Files.createDirectories(target.getParent());
        Files.copy(source, target);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> linkResolution(Map<String, Object> payload) {
        return (Map<String, Object>) payload.get("linkResolution");
    }

    private static void assertFr006Shape(Map<String, Object> block, String expectedReason) {
        assertThat(block.get("available")).isEqualTo(false);
        assertThat(block.get("unavailableReason")).isEqualTo(expectedReason);
        assertThat(block.get("generationId")).isNull();
        assertThat(block.get("generatedLinkCount")).isNull();
        assertThat(block.get("graphLinkCount")).isNull();
        assertThat(block.get("droppedLinkCount")).isNull();
        assertThat(block.get("resolutionRate")).isEqualTo("n/a");
        assertThat(block.get("droppedReason")).isNull();
        assertThat((Map<?, ?>) block.get("reasonCounts")).isEmpty();
        assertThat((Map<?, ?>) block.get("byLinkType")).isEmpty();
    }

    private static Map<String, Object> orderedLinkType(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
