package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 — the EVOLVED {@link FixContextService} overload: an unbound/missing project resolves to the
 * not-indexed envelope (passed through unchanged by the packer, no testView/packing), never throwing.
 */
class FixContextServiceChangePacketTest {

    private final FixContextService service = new FixContextService();

    @Test
    void nullProjectRootReturnsNotIndexedEnvelopeWithoutPackingOrTestView() {
        FixContextPacket packet = service.assemble(null, "java.method:a.S#m()", 6000, Intent.NEUTRAL,
                new GraphSnapshotStore());
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
        assertThat(packet.testView()).isNull();
        assertThat(packet.tierMembership()).isEmpty();
        assertThat(packet.recoveryHint()).isEqualTo(FixContextPacket.NOT_INDEXED_HINT);
    }

    @Test
    void missingSnapshotPathReturnsNotIndexedEnvelopeForTheBudgetOverload(@org.junit.jupiter.api.io.TempDir
                                                                           Path emptyRoot) {
        FixContextPacket packet = service.assemble(emptyRoot, "java.method:a.S#m()", null, Intent.ADD_TEST,
                new GraphSnapshotStore());
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
        assertThat(packet.testView()).isNull();
        // Absent budget + not-indexed → still the envelope (no default-budget, no packing).
        assertThat(packet.effectiveTokenBudget()).isNull();
        assertThat(packet.budgetExceededByMandatory()).isFalse();
    }

    @Test
    void nullGraphStoreReturnsNotIndexedEnvelope() {
        FixContextPacket packet = service.assemble(Path.of("/nonexistent"), "java.method:a.S#m()", 100, Intent.RENAME,
                null);
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
    }
}
