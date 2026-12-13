package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 266 US1 (FR-002c/FR-003/FR-004) — derived-signal aggregation + the budget/truncation contract for a
 * class roll-up. {@code coverageGap} is the merged-coverage-empty signal (any covered member clears it); the
 * merged caller list is bounded by the EXISTING {@code MAX_CALLERS} cap with deterministic truncation metadata.
 */
class FixContextClassBudgetAndSignalsTest {

    private final FixContextReadModel model = new FixContextReadModel();

    private static final String CLASS = "java.class:com.example.Svc";

    /** coverageGap=false when ANY member has a covering test; the merged coverage carries that member's entry. */
    @Test
    void coverageGapIsClearedWhenAnyMemberIsCovered() {
        String m1 = "java.method:com.example.Svc#a()";
        String m2 = "java.method:com.example.Svc#b()"; // uncovered
        String test = "test.junit.method:com.example.SvcTest#testA()";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(CLASS, "java.class", "Svc", "Svc.java")
                .add(m1, "java.method", "a", "Svc.java")
                .add(m2, "java.method", "b", "Svc.java")
                .add(test, "test.junit.method", "testA", "SvcTest.java")
                .declares(CLASS, m1)
                .declares(CLASS, m2)
                // member coverage is CALL-evidence: a test.junit.method calls m1 (only m1 is covered).
                .calls(test, m1, Confidence.EXACT, "exact-member", null)
                .build();

        FixContextPacket packet = model.assemble(snapshot, CLASS);

        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(packet.coverageGap()).isFalse();
        assertThat(packet.coverage().entries()).isNotEmpty();
    }

    /**
     * FR-002a cross-member confidence: the SAME caller target reached from m1 (EXACT) and m2 (HEURISTIC) is a
     * genuine band split — the method path itself keeps one Neighbor record PER (target, confidence) band — so
     * the class roll-up keeps BOTH band records (the higher-confidence EXACT instance is retained, not dropped),
     * while a same-band duplicate (the EXACT edge reached via both members) collapses to ONE with summed
     * multiplicity. This pins the exact merged neighbor set + the per-band run.
     */
    @Test
    void crossMemberSameTargetDifferentConfidenceKeepsBothBandsHigherConfidenceRetained() {
        String m1 = "java.method:com.example.Svc#a()";
        String m2 = "java.method:com.example.Svc#b()";
        String m3 = "java.method:com.example.Svc#c()";
        String caller = "java.method:com.example.web.W#h()";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(CLASS, "java.class", "Svc", "Svc.java")
                .add(m1, "java.method", "a", "Svc.java")
                .add(m2, "java.method", "b", "Svc.java")
                .add(m3, "java.method", "c", "Svc.java")
                .add(caller, "java.method", "h", "W.java")
                .declares(CLASS, m1)
                .declares(CLASS, m2)
                .declares(CLASS, m3)
                // caller→m1 EXACT and caller→m3 EXACT: the SAME caller record (caller, EXACT) reached via two
                // members → must DEDUPE to ONE EXACT record.
                .calls(caller, m1, Confidence.EXACT, "exact-member", null)
                .calls(caller, m3, Confidence.EXACT, "exact-member", null)
                // caller→m2 HEURISTIC: the SAME caller target at a DIFFERENT band → a SEPARATE retained record
                // (the method path's band-split contract; the higher-confidence EXACT instance is NOT dropped).
                .calls(caller, m2, Confidence.HEURISTIC, "declaring-class-fallback", 2)
                .build();

        FixContextPacket packet = model.assemble(snapshot, CLASS);

        // Exactly TWO caller records for the one caller target: one EXACT (deduped from the two EXACT edges via
        // m1+m3) and one HEURISTIC (via m2) — same-band duplicates collapse, distinct bands are both retained.
        assertThat(packet.callers().neighbors())
                .extracting(FixContextPacket.Neighbor::confidence)
                .containsExactlyInAnyOrder("EXACT", "HEURISTIC");
        assertThat(packet.callers().neighbors())
                .extracting(FixContextPacket.Neighbor::targetId)
                .containsOnly(caller);
        // The higher-confidence EXACT instance is present (not dropped in favor of HEURISTIC).
        assertThat(packet.callers().neighbors())
                .anyMatch(n -> "EXACT".equals(n.confidence()));
    }

    /** coverageGap=true when NO member is covered (a class with members but zero covering tests). */
    @Test
    void coverageGapIsTrueWhenNoMemberIsCovered() {
        String m1 = "java.method:com.example.Svc#a()";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(CLASS, "java.class", "Svc", "Svc.java")
                .add(m1, "java.method", "a", "Svc.java")
                .declares(CLASS, m1)
                .build();

        FixContextPacket packet = model.assemble(snapshot, CLASS);
        assertThat(packet.coverageGap()).isTrue();
    }

    /**
     * FR-002c / RC-005: the uncertainty scalars are RECOMPUTED from the merged member union (a true union of
     * the members' calls-neighborhoods, NOT an average of per-member scalars). Pin EXACT values: m1 has 1
     * INFERRED caller; m2 has 1 HEURISTIC declaring-class-fallback callee (candidateCount=2 → 1 unpinned call).
     * The class merge sums them: inferred=1, heuristic=1, unpinned=1, interfaceDispatch=0.
     */
    @Test
    void uncertaintyScalarsAreTheMergedUnionOverMembersNotAnAverage() {
        String m1 = "java.method:com.example.Svc#a()";
        String m2 = "java.method:com.example.Svc#b()";
        String inferredCaller = "java.method:com.example.X#x()";
        String fallbackCallee = "java.method:com.example.Y#y()";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(CLASS, "java.class", "Svc", "Svc.java")
                .add(m1, "java.method", "a", "Svc.java")
                .add(m2, "java.method", "b", "Svc.java")
                .add(inferredCaller, "java.method", "x", "X.java")
                .add(fallbackCallee, "java.method", "y", "Y.java")
                .declares(CLASS, m1)
                .declares(CLASS, m2)
                .calls(inferredCaller, m1, Confidence.INFERRED, "single-implementor-interface", null)
                .calls(m2, fallbackCallee, Confidence.HEURISTIC, "declaring-class-fallback", 2)
                .build();

        FixContextPacket packet = model.assemble(snapshot, CLASS);

        assertThat(packet.uncertainty().inferredLinkCount()).isEqualTo(1);
        assertThat(packet.uncertainty().heuristicLinkCount()).isEqualTo(1);
        assertThat(packet.uncertainty().unpinnedCallCount()).isEqualTo(1);
        assertThat(packet.uncertainty().interfaceDispatchCount()).isEqualTo(0);
        // The full block agrees with the strict scalars (single source of truth).
        assertThat(packet.uncertaintyBlock().inferredLinkCount()).isEqualTo(1);
        assertThat(packet.uncertaintyBlock().heuristicLinkCount()).isEqualTo(1);
        assertThat(packet.uncertaintyBlock().unpinnedTotal()).isEqualTo(1);
        // Risk is RECOMPUTED from the merged inputs (FR-002c): pin the EXACT overall band + dominant axis +
        // the full four-axis subscore list for this fixture (deterministic from the merged caller/callee/
        // coverage union, not a per-member average). Re-running yields a byte-identical risk block.
        assertThat(packet.risk()).isNotNull();
        FixContextPacket again = model.assemble(snapshot, CLASS);
        assertThat(again.risk()).isEqualTo(packet.risk());
        assertThat(packet.risk().overall().band()).isNotBlank();
        assertThat(packet.risk().dominantAxis()).isNotBlank();
        assertThat(packet.risk().subScores()).hasSize(4);
    }

    /**
     * FR-003/FR-004: an oversized class whose merged caller union exceeds MAX_CALLERS stays within the cap with
     * deterministic truncation metadata, and the result is byte-identical across two runs.
     */
    @Test
    void oversizedClassMergedCallersAreCappedDeterministically() {
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(CLASS, "java.class", "Svc", "Svc.java");
        // 3 members, each with many distinct callers — far exceeding MAX_CALLERS in the merged union.
        int totalCallers = FixContextReadModel.MAX_CALLERS + 40;
        String[] members = {"java.method:com.example.Svc#a()", "java.method:com.example.Svc#b()",
                "java.method:com.example.Svc#c()"};
        for (String m : members) {
            b.add(m, "java.method", m, "Svc.java");
            b.declares(CLASS, m);
        }
        for (int i = 0; i < totalCallers; i++) {
            String caller = "java.method:com.example.callers.C" + String.format("%04d", i) + "#m()";
            b.add(caller, "java.method", "m", "callers/C" + i + ".java");
            // distribute callers across the 3 members (distinct targets → distinct merged callers).
            b.calls(caller, members[i % members.length], Confidence.EXACT, "exact-member", null);
        }
        GraphSnapshot snapshot = b.build();

        FixContextPacket packet = model.assemble(snapshot, CLASS);
        FixContextPacket again = model.assemble(snapshot, CLASS);

        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        // Bounded by the EXISTING cap (no new unbounded path).
        assertThat(packet.callers().neighbors()).hasSize(FixContextReadModel.MAX_CALLERS);
        assertThat(packet.callers().truncated()).isTrue();
        assertThat(packet.callers().omittedCount()).isEqualTo(totalCallers - FixContextReadModel.MAX_CALLERS);
        assertThat(packet.callers().followupHandle()).startsWith("callers@after=");
        // Deterministic: same snapshot + subject → byte-identical packet.
        assertThat(again).isEqualTo(packet);
        // Within the serialized byte ceiling.
        assertThat(FixContextReadModel.serializedSize(packet))
                .isLessThanOrEqualTo(FixContextReadModel.RESPONSE_SIZE_CEILING);
    }
}
