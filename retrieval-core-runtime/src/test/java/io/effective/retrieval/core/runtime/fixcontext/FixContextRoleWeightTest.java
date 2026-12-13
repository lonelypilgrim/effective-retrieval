package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingWeights;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskWeights;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T020 / FR-005/US4/SC-007) — roleWeight honesty: a TUNED {@code roleWeights} override retains a
 * {@code role.service} caller over an equal-multiplicity/confidence {@code role.unknown} caller; an
 * all-{@code role.unknown} fixture shows NO role-attributable reorder (the C-1 inertness — DEFAULT weights are
 * neutral for EVERY role, so role contributes nothing); a malformed table falls back to DEFAULT + a CLOSED
 * warning (proven by {@code PackingWeightsTest}; here we assert the inert-on-DEFAULT behavior end-to-end).
 */
class FixContextRoleWeightTest {

    private final FixContextReadModel model = new FixContextReadModel();
    private static final String SUBJECT = "java.method:com.example.Hub#busy()";

    @Test
    void tunedRoleWeightRetainsServiceCallerOverUnknown() {
        // 49 INFERRED single-site filler callers + a role.service caller S + a role.unknown caller U, all
        // INFERRED single-site (equal multiplicity + confidence). cap 50 drops exactly one of {S, U}: with a
        // tuned roleWeights {role.service: 20000} S outscores U and is retained; U is dropped.
        FixContextFixtures.Builder b = roleFixtureWithServiceAndUnknown(49);
        PackingWeights tuned = PackingWeights.fromProfile(
                Map.of("packing", Map.of("roleWeights", Map.of("role.service", 20000))), s -> { });
        FixContextPacket packet = model.assemble(b.build(), SUBJECT, ChangeRiskWeights.DEFAULT, tuned, List.of());
        List<String> kept = packet.callers().neighbors().stream().map(Neighbor::targetId).toList();
        assertThat(kept).hasSize(50);
        assertThat(kept).contains("java.method:com.example.zS#x()");      // role.service retained
        assertThat(kept).doesNotContain("java.method:com.example.zzU#x()"); // role.unknown dropped
        // scoreBasis reflects the active role contribution.
        assertThat(packet.packingEvidence().get("callers").scoreBasis()).contains("role");
    }

    @Test
    void defaultWeightsAreInertOnRolePoorNoRoleAttributableReorder() {
        // Same fixture, DEFAULT weights: role.service and role.unknown are BOTH neutral (C-1), so S and U tie
        // on P and the existing lexicographic key decides — zS sorts before zzU, so S is kept and U (last id)
        // is the one dropped purely by the key, NOT by any role weight. Basis carries NO "+role".
        FixContextFixtures.Builder b = roleFixtureWithServiceAndUnknown(49);
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);
        List<String> kept = packet.callers().neighbors().stream().map(Neighbor::targetId).toList();
        assertThat(kept).hasSize(50);
        // The dropped caller is the highest-targetId one (zzU) — decided by the existing key, not role.
        assertThat(kept).doesNotContain("java.method:com.example.zzU#x()");
        assertThat(packet.packingEvidence().get("callers").scoreBasis()).doesNotContain("role");
    }

    @Test
    void allUnknownRolesContributeNeutralToEveryMember() {
        // 60 callers, ALL role.unknown, all INFERRED single-site → uniform P → kept set is the edge-prefix
        // (no role-attributable difference). DEFAULT weights.
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        for (int i = 0; i < 60; i++) {
            String c = String.format("java.method:com.example.C%03d#x()", i);
            b.addWithRole(c, "java.method", "x", "c/C" + i + ".java", Confidence.INFERRED, "role.unknown")
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);
        List<String> kept = packet.callers().neighbors().stream().map(Neighbor::targetId).toList();
        assertThat(kept.get(0)).isEqualTo("java.method:com.example.C000#x()");
        assertThat(kept.get(49)).isEqualTo("java.method:com.example.C049#x()");
        assertThat(packet.packingEvidence().get("callers").scoreBasis()).isEqualTo("multiplicity");
    }

    private static FixContextFixtures.Builder roleFixtureWithServiceAndUnknown(int filler) {
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        // S and U sort LAST (z-prefixed) so without a role bump they'd be the first dropped by the key.
        b.addWithRole("java.method:com.example.zS#x()", "java.method", "x", "s/S.java",
                Confidence.INFERRED, "role.service").calls("java.method:com.example.zS#x()", SUBJECT,
                Confidence.INFERRED, "exact-member", 1);
        b.addWithRole("java.method:com.example.zzU#x()", "java.method", "x", "u/U.java",
                Confidence.INFERRED, "role.unknown").calls("java.method:com.example.zzU#x()", SUBJECT,
                Confidence.INFERRED, "exact-member", 1);
        for (int i = 0; i < filler; i++) {
            String c = String.format("java.method:com.example.C%03d#x()", i);
            b.add(c, "java.method", "x", "c/C" + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        return b;
    }
}
