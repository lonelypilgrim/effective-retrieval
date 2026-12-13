package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T013b / FR-002 step 1/FR-006/G2.5-C1) — the cross-band-leak guard. The selection groups by the
 * COMPOUND key {@code (otherId, confidenceBand)} and selection is band-PRIMARY, so NO lower-confidence-band
 * caller can be pulled across a tier by its multiplicity score: a HEURISTIC caller (even with high
 * multiplicity) must rank below every INFERRED caller, which must rank below every EXACT caller.
 *
 * <p><b>Persisted-store note (the source-of-truth correction in ANALYSIS):</b> the store dedups {@code calls}
 * links per {@code (source, target)} and {@code Link.merge} keeps ONE band per merged link, so a single caller
 * CANNOT contribute edges in two different bands — the literal G2.5-C1 "one caller, EXACT + HEURISTIC edges"
 * shape is structurally impossible in the served graph. The compound key is therefore tier-safe by
 * construction for any band distribution ACROSS callers; this test exercises that realizable invariant.
 */
class FixContextMixedBandGroupTest {

    private final FixContextReadModel model = new FixContextReadModel();
    private static final String SUBJECT = "java.method:com.example.Hub#busy()";

    @Test
    void bandPrimaryAcrossCallersNoMultiplicityLeakAcrossTiers() {
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        // 1 EXACT single-site caller (band 0).
        String exact = "java.method:com.example.X000#x()";
        b.add(exact, "java.method", "x", "x/X.java", Confidence.EXACT)
                .calls(exact, SUBJECT, Confidence.EXACT, "exact-member", 1);
        // 60 INFERRED single-site callers (band 1).
        for (int i = 0; i < 60; i++) {
            String c = String.format("java.method:com.example.I%03d#x()", i);
            b.add(c, "java.method", "x", "c/I" + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        // 1 HEURISTIC caller with HIGH multiplicity (band 2) — must NOT leak above INFERRED via its P.
        String heur = "java.method:com.example.A000#heavy()";
        b.add(heur, "java.method", "heavy", "h/A.java", Confidence.HEURISTIC);
        for (int i = 0; i < 30; i++) {
            b.callsAt(heur, SUBJECT, Confidence.HEURISTIC, "s" + i);
        }
        FixContextPacket packet = model.assemble(b.build(), SUBJECT);
        List<Neighbor> kept = packet.callers().neighbors();
        assertThat(kept).hasSize(50);
        // The EXACT caller is kept; the kept set is EXACT(1) + INFERRED(49) — the HEURISTIC caller is dropped
        // despite multiplicity 30 (band primary). No HEURISTIC edge crosses the tier into selection.
        long exactKept = kept.stream().filter(n -> n.confidence().equals("EXACT")).count();
        long inferredKept = kept.stream().filter(n -> n.confidence().equals("INFERRED")).count();
        long heurKept = kept.stream().filter(n -> n.confidence().equals("HEURISTIC")).count();
        assertThat(exactKept).isEqualTo(1);
        assertThat(inferredKept).isEqualTo(49);
        assertThat(heurKept).isZero();
        assertThat(kept).noneMatch(n -> n.targetId().equals(heur));
    }
}
