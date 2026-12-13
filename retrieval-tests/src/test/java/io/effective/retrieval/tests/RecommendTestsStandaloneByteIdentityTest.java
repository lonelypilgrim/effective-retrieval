package io.effective.retrieval.tests;

import io.effective.retrieval.core.runtime.recommendtests.CoversEntry;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.core.runtime.recommendtests.Tier;
import io.effective.retrieval.mcp.tools.RecommendTestsTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 172 (FR-006/FR-011) — the lean is EMBEDDED-ONLY. The standalone {@code recommend_tests} MCP payload
 * (which does NOT route through {@code ChangePacketWire}) keeps its FULL per-entry field set (testId/testClass/
 * method/selector/tier/confidence/coversArtifacts/sourcePath/module/command/itHint) and is byte-identical to a
 * pinned pre-172 capture — the embedded 4-key field-drop must NOT leak into the standalone surface.
 */
class RecommendTestsStandaloneByteIdentityTest {

    /** The pinned pre-172 standalone payload string for a single fully-populated test entry. */
    private static final String PINNED_ENTRY =
            "{\"testId\":\"test.junit.method:a.STest#m\",\"testClass\":\"a.STest\",\"method\":\"m\","
            + "\"selector\":\"STest#m\",\"tier\":\"call-evidence\",\"confidence\":\"INFERRED\","
            + "\"coversArtifacts\":[{\"artifactId\":\"java.method:a.S#m()\",\"tier\":\"call-evidence\"}],"
            + "\"sourcePath\":\"t/STest.java\",\"module\":\"api\","
            + "\"command\":\"./mvnw -pl api test -Dtest=STest#m\",\"itHint\":null}";

    @Test
    @SuppressWarnings("unchecked")
    void standaloneRecommendTestsKeepsTheFullPerEntryFieldSet() throws Exception {
        RecommendedTest test = new RecommendedTest("test.junit.method:a.STest#m", "a.STest", "m", "STest#m",
                Tier.CALL_EVIDENCE, "INFERRED",
                List.of(new CoversEntry("java.method:a.S#m()", Tier.CALL_EVIDENCE)),
                "t/STest.java", "api", "./mvnw -pl api test -Dtest=STest#m", null);
        RecommendTestsResult result = new RecommendTestsResult(RecommendTestsResult.STATUS_OK, null,
                List.of("java.method:a.S#m()"), List.of(test), List.of(), List.of(),
                Map.of("call-evidence", 1), 1, Map.of(), false, 0, false, 0, null,
                RecommendTestsResult.CAVEAT, "gen-a", "gen-g");

        Map<String, Object> payload = RecommendTestsTool.toPayload(result);
        List<Map<String, Object>> direct = (List<Map<String, Object>>) payload.get("directEvidenceTests");
        Map<String, Object> entry = direct.get(0);

        // the standalone entry keeps ALL 11 keys (NOT the embedded 4-key lean).
        assertThat(entry).containsOnlyKeys("testId", "testClass", "method", "selector", "tier", "confidence",
                "coversArtifacts", "sourcePath", "module", "command", "itHint");

        // byte-identity against the pinned pre-172 capture (no compaction — the raw tool entry shape).
        String entryJson = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(entry);
        assertThat(entryJson).isEqualTo(PINNED_ENTRY);
    }
}
