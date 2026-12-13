package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.MapOrderCanonicalizer;
import io.effective.retrieval.mcp.McpBoundedToolResponse;
import io.effective.retrieval.mcp.McpResponseTruncator;
import io.effective.retrieval.mcp.tools.QualityReportTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 264 (T015 / FR-012): the {@code linkResolution} maps flow through the SAME
 * {@code quality_report} response path that enforces {@code maxResponseSize} — {@link MapOrderCanonicalizer}
 * then {@link McpResponseTruncator#enforce}. The block invents NO new truncation surface: it inherits the
 * established whole-payload bound path. This drives an oversized {@code byLinkType} (hundreds of synthetic
 * link-type keys) through the real tool and asserts (i) the map is deterministically key-sorted before any
 * cut and (ii) when the payload exceeds the bound the existing truncation metadata is emitted (no silent
 * drop).
 */
class QualityReportLinkResolutionTruncationTest {

    @TempDir
    Path tempDir;

    @Test
    void byLinkTypeIsDeterministicallyKeySortedBeforeAnyTruncation() throws Exception {
        installOversizedManifest(600);

        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);

        // Canonicalize the WHOLE payload exactly as McpServerMain does before the bound is enforced.
        @SuppressWarnings("unchecked")
        Map<String, Object> canonical = (Map<String, Object>) MapOrderCanonicalizer.canonicalize(payload);
        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) canonical.get("linkResolution");
        @SuppressWarnings("unchecked")
        Map<String, Object> byLinkType = (Map<String, Object>) block.get("byLinkType");

        // (i) deterministic order: the emitted key order is exactly the sorted key order, before any cut.
        List<String> keys = new ArrayList<>(byLinkType.keySet());
        List<String> sorted = new ArrayList<>(keys);
        sorted.sort(String::compareTo);
        assertThat(keys).containsExactlyElementsOf(sorted);
        assertThat(byLinkType).hasSize(600);
    }

    @Test
    void oversizedPayloadIsBoundedWithTruncationMetadataNotSilentlyDropped() throws Exception {
        installOversizedManifest(600);

        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);
        Object canonical = MapOrderCanonicalizer.canonicalize(payload);

        // A small bound forces truncation through the SAME enforce(...) path McpServerMain uses for
        // quality_report (a non-MADD tool); the block inherits this bound, it does not define its own.
        PluginToolDescriptor descriptor = descriptorWithBound(2048);
        Object delivered = new McpResponseTruncator().enforce(descriptor, canonical);

        // (ii) the established truncation surface is used: a bounded response carrying truncation metadata,
        // NOT a silently-pruned map.
        assertThat(delivered).isInstanceOf(McpBoundedToolResponse.class);
        McpBoundedToolResponse bounded = (McpBoundedToolResponse) delivered;
        assertThat(bounded.truncation()).isNotNull();
        assertThat(bounded.truncation().maxResponseSize()).isEqualTo(2048);
        assertThat(bounded.truncation().measuredOriginalSize()).isGreaterThan(2048);
        assertThat(bounded.truncation().droppedResults()).isGreaterThanOrEqualTo(0);
        assertThat(bounded.truncation().reason()).isNotBlank();

        // Deterministic PARTIAL retention (not a silent drop): the established whole-payload truncator keeps
        // a prefix of the canonical top-level keys. The retained keys are exactly the first N of the full
        // canonical key order — so what survives (and, via droppedResults, what was omitted) is deterministic
        // and signalled, never silently dropped.
        @SuppressWarnings("unchecked")
        Map<String, Object> fullCanonical = (Map<String, Object>) canonical;
        List<String> fullKeys = new ArrayList<>(fullCanonical.keySet());
        assertThat(bounded.result()).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> retained = (Map<String, Object>) bounded.result();
        List<String> retainedKeys = new ArrayList<>(retained.keySet());
        assertThat(retainedKeys).isEqualTo(fullKeys.subList(0, retainedKeys.size())); // deterministic prefix.

        // Per FR-012, linkResolution reuses the EXISTING whole-payload truncation surface (it invents NO new
        // block-level signal). It is appended LAST in the payload, so it is the FIRST top-level key dropped
        // under pressure — and that omission is EXPLICITLY attributed via droppedResults (>= 1), never silent.
        // This pins the inherited contract: the block is dropped as one attributed unit, not a partial/silent map.
        assertThat(retained).doesNotContainKey("linkResolution");
        assertThat(retained).containsKeys("passed", "modules"); // the LOC verdict survives ahead of the block.
        assertThat(bounded.truncation().droppedResults()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void normalSizedPayloadPassesThroughTheBoundUntouched() throws Exception {
        installOversizedManifest(3); // tiny byLinkType — well under any sane bound.

        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);
        Object canonical = MapOrderCanonicalizer.canonicalize(payload);

        PluginToolDescriptor descriptor = descriptorWithBound(32768);
        Object delivered = new McpResponseTruncator().enforce(descriptor, canonical);

        // Under the bound → returned as-is (not wrapped), so the additive block does not regress the path.
        assertThat(delivered).isNotInstanceOf(McpBoundedToolResponse.class);
        assertThat(delivered).isSameAs(canonical);
    }

    @Test
    void linkResolutionBlockSurvivesIntactWhenTheWholePayloadFitsTheBound() throws Exception {
        // The common observability case: a non-trivial byLinkType (200 keys) that, with the rest of the
        // payload, still fits the standard bound. The whole block — including its full byLinkType — survives.
        installOversizedManifest(200);

        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);
        Object canonical = MapOrderCanonicalizer.canonicalize(payload);
        PluginToolDescriptor descriptor = descriptorWithBound(32768);

        Object delivered = new McpResponseTruncator().enforce(descriptor, canonical);

        assertThat(delivered).isNotInstanceOf(McpBoundedToolResponse.class); // under bound → not wrapped.
        @SuppressWarnings("unchecked")
        Map<String, Object> deliveredMap = (Map<String, Object>) delivered;
        assertThat(deliveredMap).containsKey("linkResolution");
        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) deliveredMap.get("linkResolution");
        @SuppressWarnings("unchecked")
        Map<String, Object> byLinkType = (Map<String, Object>) block.get("byLinkType");
        assertThat(byLinkType).hasSize(200); // the full map survives — nothing dropped from the block.
        assertThat(block.get("available")).isEqualTo(true);
    }

    private void installOversizedManifest(int linkTypeKeyCount) throws Exception {
        Map<String, Integer> linkTypeCounts = new LinkedHashMap<>();
        for (int i = 0; i < linkTypeKeyCount; i++) {
            // Deliberately reverse-ordered insertion so the sorted-before-cut assertion is non-trivial.
            linkTypeCounts.put(String.format("synthetic.link.type.%04d", linkTypeKeyCount - 1 - i), i + 1);
        }
        IndexingManifest manifest = new IndexingManifest("gen-264-oversized", 5, Map.of("java.class", 5),
                List.of(), List.of(), List.of(), "2026-06-20T00:00:00Z", Map.of(), Map.of(),
                linkTypeKeyCount, linkTypeCounts, List.of("java-extractor"), 1234L, linkTypeKeyCount);
        Path target = IndexingCoordinator.manifestPath(tempDir);
        java.nio.file.Files.createDirectories(target.getParent());
        new IndexingManifestStore().save(target, manifest);
    }

    private static PluginToolDescriptor descriptorWithBound(int maxResponseSize) {
        return new PluginToolDescriptor("quality_report", "Quality report", "", "",
                maxResponseSize, "STANDARD", List.of(), List.of(), "MCP_ONLY", "mcp-only");
    }
}
