package io.effective.retrieval.tests.output;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.runtime.output.ArrayDefaultsHoister;
import io.effective.retrieval.core.runtime.output.HoistPolicy;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 407 (T029): {@link BaselineFallout} passes a hoist-only delta and reds everything else.
 *
 * <p>The "frozen" side is produced by the PRE-407 rule — unanimity, no nested descent, nothing exempt
 * ({@link #PRE_407}) — over the same payload the served side compacts with {@link HoistPolicy#DEFAULT},
 * so the only difference between the two is the rule change the helper exists to see through.
 */
class BaselineFalloutSelfTest {

    /** The hoist rule at the merge-base: a key hoists only when every element agrees. */
    private static final HoistPolicy PRE_407 =
            new HoistPolicy(8, Integer.MAX_VALUE, java.util.Set.of(), Map.of(), java.util.Set.of());

    @Test
    void aHoistOnlyDeltaPasses() {
        Map<String, Object> payload = payload(List.of());
        String frozen = frozen(payload);
        String served = ResponseJson.toJson(payload);
        assertThat(served).as("non-vacuity: the two rules really serve different bytes").isNotEqualTo(frozen);
        assertThat(frozen).as("the last natural key, evidenceAvailable, is old-hoisted")
                .contains("\"dataDefaults\":{").contains("\"evidenceAvailable\":true}");
        assertThat(BaselineFallout.explain(frozen, served, false)).isNull();
    }

    @Test
    void aSwappedPairOfRowKeysReds() {
        Map<String, Object> payload = payload(List.of());
        String frozen = frozen(payload);
        Map<String, Object> row = rows(payload).get(3);
        Object rank = row.remove("rank");
        Object score = row.remove("score");
        Map<String, Object> swapped = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            swapped.put(e.getKey(), e.getValue());
            if (e.getKey().equals("matchPhase")) {
                swapped.put("score", score);
                swapped.put("rank", rank);
            }
        }
        rows(payload).set(3, swapped);
        assertThat(BaselineFallout.explain(frozen, ResponseJson.toJson(payload), false))
                .startsWith("not a hoist-only delta");
    }

    @Test
    void aDroppedKeyReds() {
        Map<String, Object> payload = payload(List.of());
        String frozen = frozen(payload);
        rows(payload).get(5).remove("score");
        assertThat(BaselineFallout.explain(frozen, ResponseJson.toJson(payload), false))
                .startsWith("not a hoist-only delta");
    }

    @Test
    void theAdvisoryWithheldAsExpectedPasses() {
        String frozen = frozen(payload(List.of(BaselineFallout.ADVISORY)));
        String served = ResponseJson.toJson(payload(List.of()));
        assertThat(BaselineFallout.explain(frozen, served, true)).isNull();
    }

    @Test
    void theAdvisoryWithheldButNotExpectedReds() {
        String frozen = frozen(payload(List.of(BaselineFallout.ADVISORY)));
        String served = ResponseJson.toJson(payload(List.of()));
        assertThat(BaselineFallout.explain(frozen, served, false)).contains("was withheld");
    }

    @Test
    void theAdvisoryExpectedWithheldButStillServedReds() {
        String frozen = frozen(payload(List.of(BaselineFallout.ADVISORY)));
        String served = ResponseJson.toJson(payload(List.of(BaselineFallout.ADVISORY)));
        assertThat(BaselineFallout.explain(frozen, served, true)).contains("still served");
    }

    @Test
    void anExpectationOnABaselineThatNeverCarriedTheAdvisoryReds() {
        String frozen = frozen(payload(List.of()));
        String served = ResponseJson.toJson(payload(List.of()));
        assertThat(BaselineFallout.explain(frozen, served, true)).contains("never carried");
    }

    @Test
    void aCoMovingCodeReds() {
        String frozen = frozen(payload(List.of(BaselineFallout.ADVISORY)));
        String served = ResponseJson.toJson(payload(List.of("retrieval.broad_query")));
        assertThat(BaselineFallout.explain(frozen, served, true)).startsWith("not a hoist-only delta");
    }

    // ---------------------------------------------------------------------------------------------

    /** The pre-407 capture: old rule applied, then the shipped serializer (which skips an already-hoisted key). */
    private static String frozen(Map<String, Object> payload) {
        return ResponseJson.toJson(ArrayDefaultsHoister.hoist(payload, PRE_407));
    }

    /**
     * Ten EXACT rows; confidence on one row dissents (hoisted under the 10% rule, not by unanimity), and
     * every location shares coordinateSource/rangePrecision (the nested descent).
     */
    private static Map<String, Object> payload(List<String> diagnostics) {
        List<RankedResult> rows = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            rows.add(new RankedResult("java.class:p.C" + i, "java.class:p.C" + i, "C" + i, "p.C" + i,
                    MatchPhase.EXACT, i, 1.0 - i / 100.0, List.of("name"), "src/p/C" + i + ".java", true,
                    "Exact match", i == 4 ? Confidence.INFERRED : Confidence.EXACT, List.of("c")));
        }
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("gen-407-fallout", rows,
                "10 result(s)", rows.stream().map(RankedResult::artifactId).toList(), false, 4096, null,
                diagnostics, ResponseConfidenceCalculator.fromRankedResults(rows));
        return new LinkedHashMap<>(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> payload) {
        if (!(payload.get("data") instanceof ArrayList<?>)) {
            List<Map<String, Object>> copy = new ArrayList<>();
            for (Map<String, Object> r : (List<Map<String, Object>>) payload.get("data")) {
                copy.add(new LinkedHashMap<>(r));
            }
            payload.put("data", copy);
        }
        return (List<Map<String, Object>>) payload.get("data");
    }
}
