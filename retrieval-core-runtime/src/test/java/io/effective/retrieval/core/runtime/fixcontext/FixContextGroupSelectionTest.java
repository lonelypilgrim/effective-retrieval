package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T012 / FR-002/SC-001/SC-004) — fix-context caller SELECTION by path-aggregated priority. The
 * persisted store dedups {@code calls} links per (source, target) and accumulates per-call-site Evidence, so
 * a caller's MULTIPLICITY is its merged link's evidence count and each caller occupies ONE cap slot weighted
 * by that multiplicity. A multi-call-site caller is selected ahead of single-site callers it would otherwise
 * sort behind; the kept set is EMITTED in the existing {@code (confidenceRank asc, targetId asc)} order; band
 * stays PRIMARY; ties fall back to the existing key; double-run identical.
 */
class FixContextGroupSelectionTest {

    private final FixContextReadModel model = new FixContextReadModel();
    private static final String SUBJECT = "java.method:com.example.Hub#busy()";

    /** Add a caller invoking the subject from {@code multiplicity} call sites (one merged link, N evidence). */
    private static void addCaller(FixContextFixtures.Builder b, String id, int multiplicity, Confidence conf) {
        b.add(id, "java.method", "c", "g/" + id + ".java", conf);
        for (int i = 0; i < multiplicity; i++) {
            b.callsAt(id, SUBJECT, conf, "s" + i);
        }
    }

    @Test
    void multiSiteCallerSelectedAheadOfLaterSortingSingleSiteCallers() {
        // A invokes from 3 sites; its id sorts LATE (zzzA). 60 single-site callers C000..C059 sort earlier.
        // cap 50: a naive edge-prefix keeps C000..C049 and DROPS A; priority selection KEEPS A (P=18000 >
        // single-site P=6000) and drops the highest-targetId single-site callers instead.
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        String a = "java.method:com.example.zzzA#callsThrice()";
        addCaller(b, a, 3, Confidence.INFERRED);
        for (int i = 0; i < 60; i++) {
            String c = String.format("java.method:com.example.C%03d#x()", i);
            b.add(c, "java.method", "x", "c/C" + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);
        List<String> kept = packet.callers().neighbors().stream().map(Neighbor::targetId).toList();
        assertThat(kept).hasSize(50);
        // A is kept despite sorting last (proves priority selection, not edge-prefix).
        assertThat(kept).contains(a);
        // 61 callers total → omitted 11; the dropped are the 11 highest-targetId single-site callers.
        assertThat(packet.callers().truncated()).isTrue();
        assertThat(packet.callers().omittedCount()).isEqualTo(11);
        assertThat(kept).doesNotContain("java.method:com.example.C059#x()");
        // Emitted in the existing order (INFERRED uniform → targetId asc).
        assertThat(kept).isSortedAccordingTo(String::compareTo);
    }

    @Test
    void higherMultiplicityWinsAmongOtherwiseEqualCallers() {
        // 51 callers, all INFERRED single-band; exactly one (mid) has multiplicity 5, the rest multiplicity 1.
        // cap 50 drops exactly one. The dropped one must NOT be the mult-5 caller even if it sorts last.
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        String heavy = "java.method:com.example.zzzHeavy#x()"; // sorts LAST by targetId
        addCaller(b, heavy, 5, Confidence.INFERRED);
        for (int i = 0; i < 50; i++) {
            String c = String.format("java.method:com.example.C%03d#x()", i);
            b.add(c, "java.method", "x", "c/C" + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);
        List<String> kept = packet.callers().neighbors().stream().map(Neighbor::targetId).toList();
        assertThat(kept).hasSize(50);
        assertThat(packet.callers().omittedCount()).isEqualTo(1);
        // The heavy (mult-5) caller is retained; the dropped one is the highest-targetId single-site caller.
        assertThat(kept).contains(heavy);
        assertThat(kept).doesNotContain("java.method:com.example.C049#x()");
    }

    @Test
    void bandStaysPrimaryHeuristicNeverRetainedOverExactByMultiplicity() {
        // One HEURISTIC caller with HUGE multiplicity + 50 single-site EXACT callers; cap 50.
        // FR-006: the HEURISTIC caller (band 2) must NOT displace any EXACT caller (band 0) despite its P.
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        addCaller(b, "java.method:com.example.aaaHeur#x()", 20, Confidence.HEURISTIC);
        for (int i = 0; i < 50; i++) {
            String c = String.format("java.method:com.example.E%03d#x()", i);
            b.add(c, "java.method", "x", "c/E" + i + ".java", Confidence.EXACT)
                    .calls(c, SUBJECT, Confidence.EXACT, "exact-member", 1);
        }
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);
        List<Neighbor> kept = packet.callers().neighbors();
        assertThat(kept).hasSize(50);
        // All 50 kept are EXACT; the high-multiplicity HEURISTIC caller is dropped (band primary).
        assertThat(kept).allMatch(n -> n.confidence().equals("EXACT"));
        assertThat(kept).noneMatch(n -> n.targetId().contains("aaaHeur"));
    }

    @Test
    void doubleRunByteIdentical() {
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        addCaller(b, "java.method:com.example.zzzA#x()", 3, Confidence.INFERRED);
        for (int i = 0; i < 60; i++) {
            String c = String.format("java.method:com.example.C%03d#x()", i);
            b.add(c, "java.method", "x", "c/C" + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        GraphSnapshot snapshot = b.build();
        assertThat(model.assemble(snapshot, SUBJECT)).isEqualTo(model.assemble(snapshot, SUBJECT));
    }
}
