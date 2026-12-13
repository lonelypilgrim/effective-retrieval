package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T019, US1, C-1/FR-016) — the promoted {@code FixContextPacket.Uncertainty} scalars are DERIVED
 * from the shared {@link UncertaintyBlock} (not recomputed in parallel): the packet scalars equal the block's
 * fields exactly. Asserts the STRICT {@code inferredLinkCount==INFERRED} (NOT the legacy {@code !EXACT &&
 * !MANUAL}), so HEURISTIC links are not also counted as inferred (SC-009).
 */
class FixContextPromoteSingleSourceTest {

    private final FixContextReadModel model = new FixContextReadModel();

    private static final String SUBJECT = "java.method:com.example.S#m()";

    @Test
    void packetUncertaintyIsDerivedFromTheSharedBlock() {
        String callerInferred = "java.method:com.example.A#a()";
        String callerHeuristic = "java.method:com.example.H#h()";
        String calleeFallback = "java.method:com.example.B#b()";
        String ifaceType = "java.interface:com.example.Repo";
        String calleeIface = "java.method:com.example.Repo#save()";

        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/S.java")
                .add(callerInferred, "java.method", "a", "a/A.java")
                .add(callerHeuristic, "java.method", "h", "a/H.java")
                .add(calleeFallback, "java.method", "b", "b/B.java")
                .add(ifaceType, "java.interface", "Repo", "r/Repo.java")
                .add(calleeIface, "java.method", "save", "r/Repo.java")
                .declares(ifaceType, calleeIface)
                .calls(callerInferred, SUBJECT, Confidence.INFERRED, "single-implementor-interface", null)
                .calls(callerHeuristic, SUBJECT, Confidence.HEURISTIC, "declaring-class-fallback", null)
                .calls(SUBJECT, calleeFallback, Confidence.HEURISTIC, "declaring-class-fallback", 2)
                .calls(SUBJECT, calleeIface, Confidence.EXACT, "exact-member", null)
                .build();

        FixContextPacket packet = model.assemble(snapshot, SUBJECT);
        UncertaintyBlock block = packet.uncertaintyBlock();
        FixContextPacket.Uncertainty u = packet.uncertainty();

        // The packet scalars EQUAL the shared block (single source of truth).
        assertThat(u.inferredLinkCount()).isEqualTo(block.inferredLinkCount());
        assertThat(u.heuristicLinkCount()).isEqualTo(block.heuristicLinkCount());
        // I-1 (167 remediation): the scalar reports the TRUE total (pre-cap), which == the list size when not
        // truncated (this fixture has 1 unpinned call).
        assertThat(u.unpinnedCallCount()).isEqualTo(block.unpinnedTotal());
        assertThat(block.unpinnedTotal()).isEqualTo(block.unpinnedCalls().size());
        assertThat(u.interfaceDispatchCount()).isEqualTo(block.interfaceDispatchCount());

        // STRICT inferred (SC-009): only the 1 INFERRED caller; the 2 HEURISTIC links are NOT also inferred.
        assertThat(u.inferredLinkCount()).isEqualTo(1);
        assertThat(u.heuristicLinkCount()).isEqualTo(2);
        // exactly the declaring-class-fallback CALLEE (candidateCount=2).
        assertThat(u.unpinnedCallCount()).isEqualTo(1);
        // exactly the interface-declared callee (structural; NO coverage-fold — I-3).
        assertThat(u.interfaceDispatchCount()).isEqualTo(1);
    }

    @Test
    void unpinnedScalarReportsTrueTotalWhileListIsCappedUnderTruncation() {
        // I-1 (167 remediation): 60 DISTINCT declaring-class-fallback callees (> MAX_UNPINNED_CALLS=50). The
        // enumerated list caps at 50 + marks truncated, but the legacy scalar reports the TRUE 60.
        int total = 60;
        FixContextFixtures.Builder builder = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/S.java");
        for (int i = 0; i < total; i++) {
            String callee = "java.method:com.example.C" + i + "#c()";
            builder.add(callee, "java.method", "c" + i, "c/C" + i + ".java")
                    .calls(SUBJECT, callee, Confidence.HEURISTIC, "declaring-class-fallback", 2);
        }
        FixContextPacket packet = model.assemble(builder.build(), SUBJECT);
        UncertaintyBlock block = packet.uncertaintyBlock();

        // the enumerated list is CAPPED at 50 and the block is truncation-marked.
        assertThat(block.unpinnedCalls()).hasSize(UncertaintyBlock.MAX_UNPINNED_CALLS);
        assertThat(block.truncated()).isTrue();
        // I-1: the TRUE total survives the cap, and the legacy scalar reports it (NOT the capped 50).
        assertThat(block.unpinnedTotal()).isEqualTo(total);
        assertThat(packet.uncertainty().unpinnedCallCount()).isEqualTo(total);
    }

    @Test
    void cleanSubjectYieldsZeroScalarsAndCleanBlock() {
        String calleePinned = "java.method:com.example.P#p()";
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/S.java")
                .add(calleePinned, "java.method", "p", "b/P.java")
                .calls(SUBJECT, calleePinned, Confidence.INFERRED, "exact-member", null)
                .build();
        FixContextPacket packet = model.assemble(snapshot, SUBJECT);
        assertThat(packet.uncertaintyBlock().clean()).isTrue();
        assertThat(packet.uncertainty().inferredLinkCount()).isEqualTo(1);
        assertThat(packet.uncertainty().heuristicLinkCount()).isZero();
        assertThat(packet.uncertainty().unpinnedCallCount()).isZero();
        assertThat(packet.uncertainty().interfaceDispatchCount()).isZero();
    }
}
