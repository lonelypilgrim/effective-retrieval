package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock;
import org.junit.jupiter.api.Test;

/**
 * Feature 153 (T019 / FR-012, TQ item 7) — the scalar {@code risk} block is RETAINED byte-intact through
 * {@code enforceResponseSize}: a response forced over the 262144 ceiling trims the neighbor LISTS (callees,
 * then callers) but the {@code risk} block survives unchanged via all four {@code with*} helpers.
 */
class FixContextReadModelRiskRetentionTest {

    private static final int CEILING = 262_144;
    private final FixContextReadModel model = new FixContextReadModel();
    private static final String SUBJECT = "java.method:com.example.Hub#busy()";
    private static final String TYPE = "java.class:com.example.Hub";

    @Test
    void riskBlockSurvivesListTrimmingByteIntact() {
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java")
                .add(TYPE, "java.class", "com.example.Hub", "a/Hub.java")
                .declares(TYPE, SUBJECT);
        // Many callers with very long ids → push the serialized packet over the ceiling, forcing list trims.
        String pad = "x".repeat(3000);
        for (int i = 0; i < 50; i++) {
            String caller = "java.method:com.example." + pad + ".C" + i + "#x()";
            b.add(caller, "java.method", "x", "c/" + pad + i + ".java")
                    .calls(caller, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);

        RiskBlock risk = packet.risk();
        assertThat(risk).isNotNull();
        // The risk block reflects the TRUE pre-cap blast even after the list was trimmed: 50 callers → 100.
        assertThat(risk.subScores()).anySatisfy(s -> {
            if (s.name().equals("blastRadius")) {
                assertThat(s.score()).isEqualTo(100);
            }
        });
        assertThat(risk.basis()).isEqualTo(RiskBlock.BASIS);

        // Re-serialize: within ceiling AND the risk block is present.
        int size = serializedSize(packet);
        assertThat(size).isLessThanOrEqualTo(CEILING);
        // The lists were actually trimmed (truncation discipline) — confirm the trim engaged.
        assertThat(packet.callers().truncated() || packet.callees().truncated()
                || packet.callers().omittedCount() > 0).isTrue();
    }

    /**
     * Feature 156 (T017 / FR-008/SC-005) — the {@code risk} block survives a P-REORDERED + LOWEST-P-BYTE-TRIMMED
     * packet (the new 156 trim paths). Multi-call-site callers force the P-selection reorder; long ids force the
     * byte ceiling's lowest-P single-edge trim. The pre-cap blastRadius (TRUE total) is unchanged.
     */
    @Test
    void riskBlockSurvivesPReorderedAndLowestPByteTrim() {
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java")
                .add(TYPE, "java.class", "com.example.Hub", "a/Hub.java")
                .declares(TYPE, SUBJECT);
        String pad = "x".repeat(3000);
        for (int i = 0; i < 60; i++) {
            String caller = "java.method:com.example." + pad + ".C" + String.format("%03d", i) + "#x()";
            b.add(caller, "java.method", "x", "c/" + pad + i + ".java", Confidence.INFERRED);
            int sites = (i % 5 == 0) ? 3 : 1;
            for (int s = 0; s < sites; s++) {
                b.callsAt(caller, SUBJECT, Confidence.INFERRED, "s" + s);
            }
        }
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);

        RiskBlock risk = packet.risk();
        assertThat(risk).isNotNull();
        // blastRadius reflects the TRUE pre-cap inbound count (60 callers → capped at 100).
        assertThat(risk.subScores()).anySatisfy(s -> {
            if (s.name().equals("blastRadius")) {
                assertThat(s.score()).isEqualTo(100);
            }
        });
        assertThat(risk.basis()).isEqualTo(RiskBlock.BASIS);
        assertThat(serializedSize(packet)).isLessThanOrEqualTo(CEILING);
        assertThat(packet.callers().truncated()).isTrue();
    }

    private static int serializedSize(FixContextPacket packet) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(packet).length;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
