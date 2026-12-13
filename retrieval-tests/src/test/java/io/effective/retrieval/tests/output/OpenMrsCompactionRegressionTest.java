package io.effective.retrieval.tests.output;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 (T037, SC-001/SC-003) — the OpenMRS compaction regression assertion. It runs ONLY when a
 * real OpenMRS index is present (pointed to by the {@code er.openmrs.root} system property, default
 * {@code /home/maks/projects/openmrs-core}); otherwise it is SKIPPED (the large index is not committed
 * and cannot be built in CI). Over the real persisted snapshot it asserts SC-003 — no emitted search
 * payload contains {@code artifactId}, a {@code sourceLocation} STRING, a {@code null}, or an empty
 * {@code []}/{@code {}} — across a representative set of search rows.
 *
 * <p><b>SC-001 (byte-reduction ≥22% total, ≥16% per family) is NOT asserted here</b>: it requires the
 * PRE-130 baseline encoding (~623,415 B for the 99-row suite), which no longer exists in this build
 * (the pre-public waiver removed it outright). The byte measurement is a MANUAL benchmark step — the
 * 99-row MCP suite must be re-run by a human against a fresh index and compared to the documented
 * baseline in {@code docs/tests/er-post-126-129-output-analysis-2026-06-04.md}. This test guards the
 * still-machine-checkable invariant (SC-003) so a future regression is build-failing once an index
 * exists, and documents the manual gap so it is not silently skipped.
 *
 * <p>Measured manually during 130 (this session) over a fresh OpenMRS index: search/structure/
 * impact/fix-context payloads all reported ZERO SC-003 violations, {@code dataDefaults} +
 * {@code neighborsDefaults} hoist were active — consistent with the design's 22.6% lossless reduction.
 */
class OpenMrsCompactionRegressionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String[] QUERIES = {
            "patient", "encounter service", "order", "concept name", "visit", "user account"
    };

    @Test
    void searchPayloadsOverRealOpenMrsIndexCarryNoDroppableField() throws Exception {
        Path root = Path.of(System.getProperty("er.openmrs.root", "/home/maks/projects/openmrs-core"));
        assumeTrue(Files.isDirectory(root), "OpenMRS source not present — skipping (manual benchmark)");
        assumeTrue(Files.exists(IndexingCoordinator.graphSnapshotPath(root)),
                "OpenMRS not indexed — run `index` first (manual benchmark); skipping");

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(root);
        service.loadStoredIndex(root);

        for (String query : QUERIES) {
            AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                    query, null, null, RetrievalControls.defaults());
            String json = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
            JsonNode tree = MAPPER.readTree(json);
            assertNoDroppableField(tree, query);
            // Each record carries the compact identity (id + structured location), never the removed fields.
            JsonNode data = tree.get("data");
            if (data != null && data.isArray() && data.size() > 0) {
                JsonNode first = data.get(0);
                assertThat(first.has("id")).as("%s record has id", query).isTrue();
                assertThat(first.has("artifactId")).as("%s record drops artifactId", query).isFalse();
                assertThat(first.has("sourceLocation")).as("%s record drops sourceLocation string", query).isFalse();
            }
        }
    }

    /** Recursively assert no node is null, an empty array/object, or a forbidden duplicated key. */
    private static void assertNoDroppableField(JsonNode node, String context) {
        if (node.isObject()) {
            assertThat(node.has("artifactId")).as("%s: no artifactId anywhere", context).isFalse();
            node.fields().forEachRemaining(e -> {
                JsonNode v = e.getValue();
                assertThat(v.isNull()).as("%s field %s not null", context, e.getKey()).isFalse();
                if (v.isArray() || v.isObject()) {
                    assertThat(v.size()).as("%s field %s not empty", context, e.getKey()).isGreaterThan(0);
                }
                // A bare "sourceLocation" string field is the removed duplicate; a diagnostic's is allowed
                // only as an object/nested field — search payloads carry neither, so forbid the key here.
                if ("sourceLocation".equals(e.getKey())) {
                    assertThat(v.isTextual()).as("%s: no sourceLocation STRING field", context).isFalse();
                }
                assertNoDroppableField(v, context);
            });
        } else if (node.isArray()) {
            node.forEach(child -> assertNoDroppableField(child, context));
        }
    }
}
