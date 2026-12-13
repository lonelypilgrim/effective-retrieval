package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 153 (T015 / gate-2 C-4) — {@link ChangeRiskWeights#DEFAULT} (10000 per axis) + the query-time
 * {@code fromProfile} validation: a valid override applied + echoed; a negative/NaN/non-number weight →
 * DEFAULT for that axis + a {@code changeRisk.malformed_settings} code; an unknown key →
 * {@code changeRisk.unknown_key}; absent profile/block → DEFAULT + empty sink; deterministic warning order;
 * NO sum-to-1 constraint.
 */
class ChangeRiskWeightsTest {

    private List<String> sink;

    private ChangeRiskWeights load(Map<String, Object> pluginSettings) {
        sink = new ArrayList<>();
        return ChangeRiskWeights.fromProfile(pluginSettings, sink::add);
    }

    private static Map<String, Object> weights(Map<String, Object> weightMap) {
        return Map.of("changeRisk", Map.of("weights", weightMap));
    }

    @Test
    void defaultIsTenThousandPerAxis() {
        assertThat(ChangeRiskWeights.DEFAULT.testGap()).isEqualTo(10000);
        assertThat(ChangeRiskWeights.DEFAULT.blastRadius()).isEqualTo(10000);
        assertThat(ChangeRiskWeights.DEFAULT.dataRisk()).isEqualTo(10000);
        assertThat(ChangeRiskWeights.DEFAULT.uncertainty()).isEqualTo(10000);
    }

    @Test
    void absentProfileOrBlockYieldsDefaultAndEmptySink() {
        assertThat(load(null)).isEqualTo(ChangeRiskWeights.DEFAULT);
        assertThat(sink).isEmpty();
        assertThat(load(Map.of())).isEqualTo(ChangeRiskWeights.DEFAULT);
        assertThat(sink).isEmpty();
        assertThat(load(Map.of("other", Map.of()))).isEqualTo(ChangeRiskWeights.DEFAULT);
        assertThat(sink).isEmpty();
    }

    @Test
    void validOverrideAppliedAndNoSumToOneRequired() {
        ChangeRiskWeights w = load(weights(Map.of("testGap", 20000, "blastRadius", 3000)));
        assertThat(w.testGap()).isEqualTo(20000);
        assertThat(w.blastRadius()).isEqualTo(3000);
        assertThat(w.dataRisk()).isEqualTo(10000); // unspecified → default
        assertThat(sink).isEmpty();
        assertThat(w.asMap()).containsEntry("testGap", 20000).containsEntry("blastRadius", 3000);
    }

    @Test
    void negativeWeightFallsBackWithMalformedWarning() {
        ChangeRiskWeights w = load(weights(Map.of("blastRadius", -5)));
        assertThat(w.blastRadius()).isEqualTo(10000);
        assertThat(sink).containsExactly(ChangeRiskCodes.MALFORMED_SETTINGS);
    }

    @Test
    void nanWeightFallsBackWithMalformedWarning() {
        ChangeRiskWeights w = load(weights(Map.of("dataRisk", Double.NaN)));
        assertThat(w.dataRisk()).isEqualTo(10000);
        assertThat(sink).containsExactly(ChangeRiskCodes.MALFORMED_SETTINGS);
    }

    @Test
    void nonNumberWeightFallsBackWithMalformedWarning() {
        ChangeRiskWeights w = load(weights(Map.of("uncertainty", "lots")));
        assertThat(w.uncertainty()).isEqualTo(10000);
        assertThat(sink).containsExactly(ChangeRiskCodes.MALFORMED_SETTINGS);
    }

    @Test
    void fractionalWeightFallsBackWithMalformedWarning() {
        // A non-integral Number (e.g. 0.5) cannot be a bp value without silent truncation to 0 — gate-4 4a-#1:
        // treat as malformed → DEFAULT for that axis + the malformed_settings code, never a silent 0.
        ChangeRiskWeights w = load(weights(Map.of("testGap", 0.5)));
        assertThat(w.testGap()).isEqualTo(10000);
        assertThat(sink).containsExactly(ChangeRiskCodes.MALFORMED_SETTINGS);
    }

    @Test
    void integralValuedDoubleIsAcceptedAsBasisPoints() {
        // An integral-valued Number (e.g. 3000.0) is a legitimate bp value — accepted, no warning.
        ChangeRiskWeights w = load(weights(Map.of("blastRadius", 3000.0)));
        assertThat(w.blastRadius()).isEqualTo(3000);
        assertThat(sink).isEmpty();
    }

    @Test
    void unknownKeyEmitsUnknownKeyWarning() {
        ChangeRiskWeights w = load(weights(Map.of("speed", 5000)));
        assertThat(w).isEqualTo(ChangeRiskWeights.DEFAULT);
        assertThat(sink).containsExactly(ChangeRiskCodes.UNKNOWN_KEY);
    }

    @Test
    void malformedChangeRiskShapeFallsBack() {
        assertThat(load(Map.of("changeRisk", "nope"))).isEqualTo(ChangeRiskWeights.DEFAULT);
        assertThat(sink).containsExactly(ChangeRiskCodes.MALFORMED_SETTINGS);
        assertThat(load(Map.of("changeRisk", Map.of("weights", "nope"))))
                .isEqualTo(ChangeRiskWeights.DEFAULT);
        assertThat(sink).containsExactly(ChangeRiskCodes.MALFORMED_SETTINGS);
    }

    @Test
    void warningOrderIsDeterministicAcrossAxesThenUnknownKeys() {
        // two malformed axes (validated in axis order) + one unknown key (appended after).
        Map<String, Object> weightMap = new java.util.LinkedHashMap<>();
        weightMap.put("uncertainty", -1);
        weightMap.put("testGap", "bad");
        weightMap.put("zzz", 5);
        ChangeRiskWeights w = load(Map.of("changeRisk", Map.of("weights", weightMap)));
        assertThat(w).isEqualTo(ChangeRiskWeights.DEFAULT);
        // testGap validated before uncertainty (axis order), then the unknown key.
        assertThat(sink).containsExactly(ChangeRiskCodes.MALFORMED_SETTINGS,
                ChangeRiskCodes.MALFORMED_SETTINGS, ChangeRiskCodes.UNKNOWN_KEY);
    }
}
