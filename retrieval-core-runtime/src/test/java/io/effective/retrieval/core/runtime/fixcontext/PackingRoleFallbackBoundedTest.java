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
 * Feature 156 (T021 / FR-011/M-4) — the declaring-class role fallback is BOUNDED: O(neighbors) single-map
 * {@code snapshot.artifact(id)} + single {@code declares}-edge reads ONLY, NO transitive traversal, NO full
 * scan (proven by running the whole selection through the throwing {@code NoUnboundedScanSnapshot}); a
 * neighbor lacking its own non-unknown role inherits its DECLARING-CLASS role; a still-unknown neighbor gets
 * the NEUTRAL weight (never penalize honesty).
 */
class PackingRoleFallbackBoundedTest {

    private final FixContextReadModel model = new FixContextReadModel();
    private static final String SUBJECT = "java.method:com.example.Hub#busy()";

    @Test
    void declaringClassRoleFallbackUsedWhenNeighborOwnRoleUnknownAndBounded() {
        // Caller method M has NO own role; its declaring class T carries role.service. With a tuned weight,
        // M is retained over a role-poor caller of equal multiplicity/confidence via the DECLARING-CLASS role.
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        String m = "java.method:com.example.zSvc#call()";
        String t = "java.class:com.example.zSvc";
        b.add(m, "java.method", "call", "s/Svc.java", Confidence.INFERRED)
                .addWithRole(t, "java.class", "zSvc", "s/Svc.java", Confidence.INFERRED, "role.service")
                .declares(t, m)
                .calls(m, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        // 49 single-site role-poor fillers + a role-poor caller U that sorts last.
        b.add("java.method:com.example.zzU#x()", "java.method", "x", "u/U.java", Confidence.INFERRED)
                .calls("java.method:com.example.zzU#x()", SUBJECT, Confidence.INFERRED, "exact-member", 1);
        for (int i = 0; i < 49; i++) {
            String c = String.format("java.method:com.example.C%03d#x()", i);
            b.add(c, "java.method", "x", "c/C" + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        PackingWeights tuned = PackingWeights.fromProfile(
                Map.of("packing", Map.of("roleWeights", Map.of("role.service", 30000))), s -> { });
        // buildNoUnboundedScan throws if the role fallback (or anything) does an unbounded scan.
        GraphSnapshot snapshot = b.buildNoUnboundedScan();
        FixContextPacket packet = model.assemble(snapshot, SUBJECT, ChangeRiskWeights.DEFAULT, tuned, List.of());
        List<String> kept = packet.callers().neighbors().stream().map(Neighbor::targetId).toList();
        assertThat(kept).hasSize(50);
        assertThat(kept).contains(m);                                   // declaring-class role lifted M
        assertThat(kept).doesNotContain("java.method:com.example.zzU#x()");
    }

    @Test
    void stillUnknownNeighborGetsNeutralWeightNeverPenalized() {
        // A caller with no own role and no declaring class (no declares edge) → neutral weight. Even with a
        // tuned table it is treated as neutral (NOT penalized below neutral). cap forces a tie decided by key.
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        for (int i = 0; i < 60; i++) {
            String c = String.format("java.method:com.example.C%03d#x()", i);
            b.add(c, "java.method", "x", "c/C" + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        PackingWeights tuned = PackingWeights.fromProfile(
                Map.of("packing", Map.of("roleWeights", Map.of("role.service", 30000))), s -> { });
        FixContextPacket packet =
                model.assemble(b.buildNoUnboundedScan(), SUBJECT, ChangeRiskWeights.DEFAULT, tuned, List.of());
        List<String> kept = packet.callers().neighbors().stream().map(Neighbor::targetId).toList();
        // All role-poor → uniform neutral P → edge-prefix kept (no role-attributable difference).
        assertThat(kept.get(0)).isEqualTo("java.method:com.example.C000#x()");
        assertThat(kept).doesNotContain("java.method:com.example.C059#x()");
        assertThat(packet.packingEvidence().get("callers").scoreBasis()).isEqualTo("multiplicity");
    }
}
