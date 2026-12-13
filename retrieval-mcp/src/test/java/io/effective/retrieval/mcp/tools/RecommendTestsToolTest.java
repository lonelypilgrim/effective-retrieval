package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.recommendtests.CoverageGap;
import io.effective.retrieval.core.runtime.recommendtests.CoversEntry;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.core.runtime.recommendtests.Tier;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T037 — descriptor (id, maxResponseSize=262144, FAST, documentationRefs) + toPayload mapping +
 * the description that NAMES the tier-honesty caveat (no synthetic EXACT; same_method_as is the JOIN; absence
 * means no link).
 */
class RecommendTestsToolTest {

    private final RecommendTestsTool tool = new RecommendTestsTool();

    @Test
    void descriptorIsCanonicalAndBounded() {
        PluginToolDescriptor d = tool.descriptor();
        assertThat(d.name()).isEqualTo("recommend_tests");
        assertThat(d.maxResponseSize()).isEqualTo(262_144);
        assertThat(d.timeoutClass()).isEqualTo("FAST");
        assertThat(d.inputSchemaRef()).isEqualTo("mcp/tools/recommend_tests.schema.json");
        assertThat(d.outputSchemaRef()).isEqualTo("mcp/tools/recommend_tests.schema.json");
        assertThat(d.documentationRefs()).containsExactly("recommend-tests", "mcp-bounded-response");
        assertThat(d.cliEquivalentStatus()).isEqualTo("SUPPORTED");
    }

    @Test
    void descriptionStatesTheTierHonestyCaveat() {
        String desc = RecommendTestsTool.MANUAL; // Feature 177 (FIX 1): caveat prose in the lossless MANUAL.
        assertThat(desc).contains("EVIDENCE-KIND").contains("never a synthetic EXACT");
        assertThat(desc).contains("same_method_as is the JOIN");
        assertThat(desc).contains("absence of a test").contains("NEVER that no test exists");
        assertThat(desc).contains("recommend_tests.not_indexed", "validation.empty_artifact_ids",
                "validation.too_many_artifacts");
    }

    @Test
    void toPayloadMapsAllEnvelopeFields() {
        RecommendedTest test = new RecommendedTest("test.junit.method:org.x.T#t", "org.x.T", "t", "T#t",
                Tier.CALL_EVIDENCE, "INFERRED",
                List.of(new CoversEntry("java.method:org.x.Svc#m()", Tier.CALL_EVIDENCE)),
                "api/src/test/java/org/x/T.java", "api", "./mvnw -pl api test -Dtest=T#t", null);
        RecommendTestsResult result = new RecommendTestsResult(RecommendTestsResult.STATUS_OK, null,
                List.of("java.method:org.x.Svc#m()"), List.of(test), List.of(),
                List.of(CoverageGap.noTestLink("java.method:org.x.Bare#b()")),
                Map.of("call-evidence", 1), 1, Map.of(), false, 0, false, 0, null,
                RecommendTestsResult.CAVEAT, "gen-a", "gen-g");

        Map<String, Object> payload = RecommendTestsTool.toPayload(result);
        assertThat(payload.get("status")).isEqualTo("ok");
        assertThat(payload.get("totalDistinct")).isEqualTo(1);
        assertThat(payload.get("caveat")).isEqualTo(RecommendTestsResult.CAVEAT);
        assertThat(payload).containsKeys("directEvidenceTests", "extendedTests", "coverageGaps",
                "radiusTruncated", "radiusOmittedCount", "countsByTier", "artifactGenerationId");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tests = (List<Map<String, Object>>) payload.get("directEvidenceTests");
        assertThat(tests).hasSize(1);
        Map<String, Object> t = tests.get(0);
        assertThat(t.get("tier")).isEqualTo("call-evidence");
        assertThat(t.get("confidence")).isEqualTo("INFERRED");
        assertThat(t.get("command")).isEqualTo("./mvnw -pl api test -Dtest=T#t");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> covers = (List<Map<String, Object>>) t.get("coversArtifacts");
        assertThat(covers.get(0).get("artifactId")).isEqualTo("java.method:org.x.Svc#m()");
        assertThat(covers.get(0).get("tier")).isEqualTo("call-evidence");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> gaps = (List<Map<String, Object>>) payload.get("coverageGaps");
        assertThat(gaps.get(0).get("reason")).isEqualTo("no-test-link");
    }

    @Test
    void toPayloadMapsErrorEnvelopesWithRecoveryHintAndNoRecommendations() {
        // 4b-#4: a not_indexed AND a too_many_artifacts envelope map through toPayload — error status + the
        // pinned recovery hint surfaced, recommendations/gaps empty, the envelope shape intact (no caveat).
        RecommendTestsResult notIndexed = errorEnvelope(
                RecommendTestsResult.STATUS_NOT_INDEXED, RecommendTestsResult.NOT_INDEXED_HINT);
        Map<String, Object> niPayload = RecommendTestsTool.toPayload(notIndexed);
        assertThat(niPayload.get("status")).isEqualTo("recommend_tests.not_indexed");
        assertThat(niPayload.get("recoveryHint")).isEqualTo(RecommendTestsResult.NOT_INDEXED_HINT);
        assertThat(niPayload.get("directEvidenceTests")).isEqualTo(List.of());
        assertThat(niPayload.get("coverageGaps")).isEqualTo(List.of());
        assertThat(niPayload.get("totalDistinct")).isEqualTo(0);
        assertThat(niPayload.get("caveat")).isNull();

        RecommendTestsResult tooMany = errorEnvelope(
                RecommendTestsResult.STATUS_TOO_MANY_ARTIFACTS, RecommendTestsResult.TOO_MANY_ARTIFACTS_HINT);
        Map<String, Object> tmPayload = RecommendTestsTool.toPayload(tooMany);
        assertThat(tmPayload.get("status")).isEqualTo("validation.too_many_artifacts");
        assertThat(tmPayload.get("recoveryHint")).isEqualTo(RecommendTestsResult.TOO_MANY_ARTIFACTS_HINT);
        assertThat(tmPayload.get("extendedTests")).isEqualTo(List.of());
        assertThat(tmPayload.get("radiusTruncated")).isEqualTo(false);
    }

    private static RecommendTestsResult errorEnvelope(String status, String hint) {
        return new RecommendTestsResult(status, hint, List.of(), List.of(), List.of(), List.of(),
                Map.of(), 0, Map.of(), false, 0, false, 0, null, null, null, null);
    }
}
