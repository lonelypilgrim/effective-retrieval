package io.effective.retrieval.tests.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.StructuralSearchTool;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 272 (T044, US3, FR-025, SC-006) — the {@code structural_search} SURFACE pagination contract,
 * driven through the MCP {@code StructuralSearchTool.handle(...)} rendered payload (distinct from the
 * engine-layer {@code StructuralSearchBoundsTest}, which asserts the service envelope). Asserts the
 * rendered {@code pageInfo} block (total / returned / hasMore / omittedCount / cursor) on the first page,
 * a deterministic cursor walk over the surface, and the INDEPENDENT {@code maxResponseSize} byte cap
 * trimming below {@code maxResults} with its own truncation flag.
 */
class StructuralSearchPaginationContractTest {

    @TempDir
    Path projectRoot;

    private StructuralSearchTool tool;

    /** Five classes in deterministic qualifiedName order. */
    private static final List<String> EXPECTED_IDS = List.of(
            "java.class:org.acme.AlphaService",
            "java.class:org.acme.BetaService",
            "java.class:org.acme.DeltaService",
            "java.class:org.acme.EpsilonService",
            "java.class:org.acme.GammaService");

    @BeforeEach
    void index() throws IOException {
        for (String name : List.of("Alpha", "Beta", "Gamma", "Delta", "Epsilon")) {
            StructuralSearchFixture.write(projectRoot,
                    "src/main/java/org/acme/" + name + "Service.java",
                    "package org.acme;\npublic class " + name + "Service {}\n");
        }
        // Single-service facade over the production-factory-indexed service (the sync fixture wiring).
        tool = new StructuralSearchTool(new McpRetrievalFacade(
                StructuralSearchFixture.indexAndServe(projectRoot)));
    }

    private Map<String, Object> page(int maxResults, String cursor) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("match", Map.of("AND", List.of(
                Map.of("kind", "java.class"), Map.of("name", "*Service"))));
        input.put("maxResults", maxResults);
        if (cursor != null) {
            input.put("cursor", cursor);
        }
        return tool.handle(input);
    }

    @Test
    void firstPagePayloadReportsExactPageInfoAndCursor() {
        Map<String, Object> payload = page(2, null);
        assertThat(ids(payload)).containsExactly(EXPECTED_IDS.get(0), EXPECTED_IDS.get(1));
        @SuppressWarnings("unchecked")
        Map<String, Object> pageInfo = (Map<String, Object>) payload.get("pageInfo");
        assertThat(pageInfo.get("total")).isEqualTo(5);
        assertThat(pageInfo.get("returned")).isEqualTo(2);
        assertThat(pageInfo.get("hasMore")).isEqualTo(true);
        assertThat(pageInfo.get("omittedCount")).isEqualTo(3);
        assertThat(String.valueOf(pageInfo.get("cursor"))).isNotBlank();
        // The response-level `truncated` flag signals a BYTE-cap trim; maxResults pagination is signalled by
        // hasMore + omittedCount (a generous byte cap was not hit here).
        assertThat(payload.get("truncated")).isEqualTo(false);
    }

    @Test
    void cursorWalkOverTheSurfaceReconstructsTheFullOrderedSetOnceEach() {
        List<String> collected = new ArrayList<>();
        String cursor = null;
        for (int guard = 0; guard < 10; guard++) {
            Map<String, Object> payload = page(2, cursor);
            collected.addAll(ids(payload));
            @SuppressWarnings("unchecked")
            Map<String, Object> pageInfo = (Map<String, Object>) payload.get("pageInfo");
            if (!Boolean.TRUE.equals(pageInfo.get("hasMore"))) {
                break;
            }
            cursor = String.valueOf(pageInfo.get("cursor"));
        }
        assertThat(collected).containsExactlyElementsOf(EXPECTED_IDS);
    }

    @Test
    void lastPageReportsHasMoreFalseAndNoCursor() {
        Map<String, Object> page1 = page(4, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> info1 = (Map<String, Object>) page1.get("pageInfo");
        Map<String, Object> page2 = page(4, String.valueOf(info1.get("cursor")));
        assertThat(ids(page2)).containsExactly(EXPECTED_IDS.get(4));
        @SuppressWarnings("unchecked")
        Map<String, Object> info2 = (Map<String, Object>) page2.get("pageInfo");
        assertThat(info2.get("hasMore")).isEqualTo(false);
        assertThat(info2.get("cursor")).isNull();
        assertThat(page2.get("truncated")).isEqualTo(false);
    }

    @Test
    void maxResponseSizeByteCapTrimsBelowMaxResultsIndependently() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("match", Map.of("AND", List.of(
                Map.of("kind", "java.class"), Map.of("name", "*Service"))));
        input.put("maxResults", 50); // does NOT bind (only 5 rows)
        input.put("maxResponseSize", 1024); // the binding constraint
        Map<String, Object> payload = tool.handle(input);
        assertThat(payload.get("truncated")).isEqualTo(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> pageInfo = (Map<String, Object>) payload.get("pageInfo");
        assertThat((int) pageInfo.get("returned")).isLessThan(5).isGreaterThanOrEqualTo(1);
        assertThat(pageInfo.get("total")).isEqualTo(5);
        assertThat(String.valueOf(pageInfo.get("cursor"))).isNotBlank();
        // The trimmed page is still the deterministic ordered prefix.
        assertThat(ids(payload)).isEqualTo(EXPECTED_IDS.subList(0, ids(payload).size()));
    }

    @SuppressWarnings("unchecked")
    private static List<String> ids(Map<String, Object> payload) {
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        return data.stream().map(r -> String.valueOf(r.get("id"))).toList();
    }
}
