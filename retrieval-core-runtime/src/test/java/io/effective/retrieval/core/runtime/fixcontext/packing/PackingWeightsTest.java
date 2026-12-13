package io.effective.retrieval.core.runtime.fixcontext.packing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T007 / FR-005/FR-004) — MIRRORS {@link io.effective.retrieval.core.runtime.fixcontext.risk}'s
 * {@code ChangeRiskWeightsTest}: {@link PackingWeights#DEFAULT} (neutral role 10000 + the FR-004 confidence
 * mapping) loads with ZERO config; {@code pluginSettings.packing.roleWeights} + {@code packing.confidence}
 * overrides change the effective table; a malformed map / non-Number / negative / NaN / Infinite /
 * fractional-non-integral → DEFAULT-for-value + a CLOSED {@code packing.malformed_settings}; an unknown key →
 * {@code packing.unknown_key}; deterministic warning order (known keys then unknown sorted); the
 * {@code MAX_ROLE_BP} cap is honored; {@code asMap()} echoes the effective table.
 */
class PackingWeightsTest {

    private List<String> sink;

    private PackingWeights load(Map<String, Object> pluginSettings) {
        sink = new ArrayList<>();
        return PackingWeights.fromProfile(pluginSettings, sink::add);
    }

    private static Map<String, Object> packing(Map<String, Object> block) {
        return Map.of("packing", block);
    }

    @Test
    void defaultIsNeutralRoleAndPinnedConfidence() {
        assertThat(PackingWeights.DEFAULT.roleBp("role.service")).isEqualTo(10000);
        assertThat(PackingWeights.DEFAULT.roleBp("role.unknown")).isEqualTo(10000);
        assertThat(PackingWeights.DEFAULT.roleBp(null)).isEqualTo(10000);
        assertThat(PackingWeights.DEFAULT.confBp("EXACT")).isEqualTo(10000);
        assertThat(PackingWeights.DEFAULT.confBp("MANUAL")).isEqualTo(10000);
        assertThat(PackingWeights.DEFAULT.confBp("INFERRED")).isEqualTo(6000);
        assertThat(PackingWeights.DEFAULT.confBp("HEURISTIC")).isEqualTo(3000);
        assertThat(PackingWeights.DEFAULT.confBp("nonsense")).isEqualTo(3000);
    }

    @Test
    void absentProfileOrBlockYieldsDefaultAndEmptySink() {
        assertThat(load(null)).isEqualTo(PackingWeights.DEFAULT);
        assertThat(sink).isEmpty();
        assertThat(load(Map.of())).isEqualTo(PackingWeights.DEFAULT);
        assertThat(sink).isEmpty();
        assertThat(load(Map.of("other", Map.of()))).isEqualTo(PackingWeights.DEFAULT);
        assertThat(sink).isEmpty();
    }

    @Test
    void roleWeightsOverrideAppliedAndEchoed() {
        PackingWeights w = load(packing(Map.of("roleWeights", Map.of("role.service", 20000, "role.entry", 15000))));
        assertThat(w.roleBp("role.service")).isEqualTo(20000);
        assertThat(w.roleBp("role.entry")).isEqualTo(15000);
        assertThat(w.roleBp("role.unknown")).isEqualTo(10000); // unspecified → neutral default
        assertThat(sink).isEmpty();
        assertThat(w.asMap()).containsEntry("role.service", 20000).containsEntry("role.entry", 15000);
    }

    @Test
    void confidenceOverrideAppliedAndEchoed() {
        PackingWeights w = load(packing(Map.of("confidence", Map.of("INFERRED", 8000, "HEURISTIC", 1000))));
        assertThat(w.confBp("INFERRED")).isEqualTo(8000);
        assertThat(w.confBp("HEURISTIC")).isEqualTo(1000);
        assertThat(w.confBp("EXACT")).isEqualTo(10000); // unspecified → FR-004 default
        assertThat(sink).isEmpty();
        assertThat(w.asMap()).containsEntry("INFERRED", 8000).containsEntry("HEURISTIC", 1000);
    }

    @Test
    void negativeValueFallsBackWithMalformedWarning() {
        PackingWeights w = load(packing(Map.of("roleWeights", Map.of("role.service", -5))));
        assertThat(w.roleBp("role.service")).isEqualTo(10000);
        assertThat(sink).containsExactly(PackingCodes.MALFORMED_SETTINGS);
    }

    @Test
    void nanValueFallsBackWithMalformedWarning() {
        PackingWeights w = load(packing(Map.of("confidence", Map.of("INFERRED", Double.NaN))));
        assertThat(w.confBp("INFERRED")).isEqualTo(6000);
        assertThat(sink).containsExactly(PackingCodes.MALFORMED_SETTINGS);
    }

    @Test
    void infiniteValueFallsBackWithMalformedWarning() {
        PackingWeights w = load(packing(Map.of("roleWeights", Map.of("role.service", Double.POSITIVE_INFINITY))));
        assertThat(w.roleBp("role.service")).isEqualTo(10000);
        assertThat(sink).containsExactly(PackingCodes.MALFORMED_SETTINGS);
    }

    @Test
    void nonNumberValueFallsBackWithMalformedWarning() {
        PackingWeights w = load(packing(Map.of("roleWeights", Map.of("role.service", "lots"))));
        assertThat(w.roleBp("role.service")).isEqualTo(10000);
        assertThat(sink).containsExactly(PackingCodes.MALFORMED_SETTINGS);
    }

    @Test
    void fractionalValueFallsBackWithMalformedWarning() {
        PackingWeights w = load(packing(Map.of("confidence", Map.of("INFERRED", 0.5))));
        assertThat(w.confBp("INFERRED")).isEqualTo(6000);
        assertThat(sink).containsExactly(PackingCodes.MALFORMED_SETTINGS);
    }

    @Test
    void integralValuedDoubleIsAcceptedAsBasisPoints() {
        PackingWeights w = load(packing(Map.of("roleWeights", Map.of("role.service", 20000.0))));
        assertThat(w.roleBp("role.service")).isEqualTo(20000);
        assertThat(sink).isEmpty();
    }

    @Test
    void roleWeightAboveMaxIsCappedAtMaxRoleBp() {
        PackingWeights w = load(packing(Map.of("roleWeights", Map.of("role.service", PackingWeights.MAX_ROLE_BP + 50000))));
        assertThat(w.roleBp("role.service")).isEqualTo(PackingWeights.MAX_ROLE_BP);
        assertThat(sink).isEmpty(); // capping is a silent clamp (within the documented overflow bound), not malformed
    }

    @Test
    void confidenceBpAboveMaxIsCappedAtMaxRoleBpSymmetricWithRoleWeights() {
        // Gate-3 INFO: the confidence sub-table is clamped to the SAME per-factor MAX_ROLE_BP cap as
        // roleWeights (symmetry; the FR-003 overflow bound assumes both factors ≤ MAX_ROLE_BP). Silent clamp,
        // not malformed.
        PackingWeights w = load(packing(Map.of("confidence",
                Map.of("EXACT", PackingWeights.MAX_ROLE_BP + 250000))));
        assertThat(w.confBp("EXACT")).isEqualTo(PackingWeights.MAX_ROLE_BP);
        assertThat(sink).isEmpty();
    }

    @Test
    void unknownTopLevelKeyEmitsUnknownKeyWarning() {
        PackingWeights w = load(packing(Map.of("speed", 5000)));
        assertThat(w).isEqualTo(PackingWeights.DEFAULT);
        assertThat(sink).containsExactly(PackingCodes.UNKNOWN_KEY);
    }

    @Test
    void malformedPackingShapeFallsBack() {
        assertThat(load(Map.of("packing", "nope"))).isEqualTo(PackingWeights.DEFAULT);
        assertThat(sink).containsExactly(PackingCodes.MALFORMED_SETTINGS);
        assertThat(load(packing(Map.of("roleWeights", "nope")))).isEqualTo(PackingWeights.DEFAULT);
        assertThat(sink).containsExactly(PackingCodes.MALFORMED_SETTINGS);
        assertThat(load(packing(Map.of("confidence", "nope")))).isEqualTo(PackingWeights.DEFAULT);
        assertThat(sink).containsExactly(PackingCodes.MALFORMED_SETTINGS);
    }

    @Test
    void warningOrderIsDeterministicKnownKeysThenUnknownSorted() {
        // a malformed roleWeights value + a malformed confidence value + an unknown top-level key.
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("zzzUnknown", 5);
        block.put("confidence", Map.of("INFERRED", -1));
        block.put("roleWeights", Map.of("role.service", "bad"));
        PackingWeights w = load(Map.of("packing", block));
        // roleWeights validated before confidence (the known-key order), then the unknown key.
        assertThat(sink).containsExactly(PackingCodes.MALFORMED_SETTINGS,
                PackingCodes.MALFORMED_SETTINGS, PackingCodes.UNKNOWN_KEY);
        assertThat(w.roleBp("role.service")).isEqualTo(10000);
        assertThat(w.confBp("INFERRED")).isEqualTo(6000);
    }
}
