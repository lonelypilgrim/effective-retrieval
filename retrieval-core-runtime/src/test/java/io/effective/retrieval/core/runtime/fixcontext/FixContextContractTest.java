package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 086 — pins the stable public contract surface: the bounded-cap magnitudes, the three status
 * constants + recovery-hint strings, and the honest-absence shape of BOTH diagnostic envelopes (null
 * subject/coverage, empty untruncated lists, zeroed uncertainty with an empty codes list). Drift in any of
 * these is a contract change the tool/CLI/schema guards rely on.
 */
class FixContextContractTest {

    private final FixContextReadModel model = new FixContextReadModel();

    @Test
    void boundedCapConstantsHoldTheDocumentedMagnitudes() {
        assertThat(FixContextReadModel.MAX_CALLERS).isEqualTo(50);
        assertThat(FixContextReadModel.MAX_CALLEES).isEqualTo(50);
        assertThat(FixContextReadModel.MAX_CHANGE_FILES).isEqualTo(50);
        assertThat(FixContextReadModel.MAX_DONOTTOUCH_FILES).isEqualTo(50);
        assertThat(FixContextReadModel.RESPONSE_SIZE_CEILING).isEqualTo(262144);
    }

    @Test
    void statusAndHintConstantsAreStable() {
        assertThat(FixContextPacket.STATUS_OK).isEqualTo("ok");
        assertThat(FixContextPacket.STATUS_UNSUPPORTED_KIND)
                .isEqualTo("fix_context.unsupported_subject_kind");
        assertThat(FixContextPacket.STATUS_NOT_INDEXED).isEqualTo("fix_context.not_indexed");
        assertThat(FixContextPacket.STRATEGY_UNKNOWN).isEqualTo("unknown");
        assertThat(FixContextPacket.UNSUPPORTED_KIND_HINT).contains("java.method");
        assertThat(FixContextPacket.NOT_INDEXED_HINT).contains("index");
    }

    @Test
    void bothDiagnosticEnvelopesAreHonestlyEmptyAndEquatableAcrossCalls() {
        // Feature 266: java.class now resolves; java.field is the still-unsupported probe.
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add("java.field:com.example.Foo#bar", "java.field", "bar", "a/Foo.java")
                .build();

        FixContextPacket unsupportedA = model.assemble(snapshot, "java.field:com.example.Foo#bar");
        FixContextPacket unsupportedB = model.assemble(snapshot, "java.field:com.example.Foo#bar");
        // Feature 235 (FR-003b): an unknown subject on a PRESENT index is subject_not_found (NOT not_indexed);
        // only a null snapshot is the true not_indexed.
        FixContextPacket subjectNotFound = model.assemble(snapshot, "java.method:com.example.Absent#x()");
        FixContextPacket notIndexed = model.assemble(null, "java.method:com.example.Svc#m()");

        // Deterministic: the same degenerate input produces equal envelopes.
        assertThat(unsupportedA).isEqualTo(unsupportedB);
        // The two non-ok envelopes are now DISTINCT honest statuses (the 235 split).
        assertThat(subjectNotFound.status()).isEqualTo(FixContextPacket.STATUS_SUBJECT_NOT_FOUND);
        assertThat(notIndexed.status()).isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);

        for (FixContextPacket envelope : new FixContextPacket[] {unsupportedA, subjectNotFound, notIndexed}) {
            assertThat(envelope.subject()).isNull();
            assertThat(envelope.coverage()).isNull();
            assertThat(envelope.coverageGap()).isFalse();
            assertThat(envelope.callers().neighbors()).isEmpty();
            assertThat(envelope.callers().truncated()).isFalse();
            assertThat(envelope.callees().neighbors()).isEmpty();
            assertThat(envelope.likelyChangeFiles().paths()).isEmpty();
            assertThat(envelope.doNotTouchFiles().paths()).isEmpty();
            // Feature 167 PROMOTE (re-baselined): the strict scalars are all zero on a non-ok envelope; the
            // legacy `codes` list is dropped (superseded by the shared block).
            assertThat(envelope.uncertainty().inferredLinkCount()).isZero();
            assertThat(envelope.uncertainty().heuristicLinkCount()).isZero();
            assertThat(envelope.uncertainty().unpinnedCallCount()).isZero();
            assertThat(envelope.uncertainty().interfaceDispatchCount()).isZero();
            assertThat(envelope.recoveryHint()).isNotBlank();
        }
    }
}
