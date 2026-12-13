package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 US2 (C-DETERMINISM / C4/I3) — identical (snapshot, budget, intent) yields BYTE-IDENTICAL output
 * across two runs, for a TRUNCATING packet AND the mandatory-overflow packet. {@code omitted} is sorted by
 * section, {@code nextSteps} by (tool, args), {@code tierMembership} in the fixed ladder order, and the embedded
 * {@code countsByTier}/{@code omittedByTier} maps emit in sorted-key order.
 */
class ChangePacketDeterminismGoldenTest {

    @Test
    void truncatingPacketIsByteIdenticalAcrossTwoRuns() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(8, 6, 4);

        byte[] a = bytes(ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1400, Intent.NEUTRAL));
        byte[] b = bytes(ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1400, Intent.NEUTRAL));
        assertThat(a).isEqualTo(b);
    }

    @Test
    void mandatoryOverflowPacketIsByteIdenticalAcrossTwoRuns() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(8, 6, 4);

        byte[] a = bytes(ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL));
        byte[] b = bytes(ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL));
        assertThat(a).isEqualTo(b);
    }

    @Test
    void omittedNextStepsAndTierMembershipAreInStableOrder() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(6, 4, 3);
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL);

        // omitted sorted by section.
        List<String> sections = packet.omitted().stream().map(OmittedSection::section).toList();
        assertThat(sections).isSorted();

        // tierMembership in the fixed mandatory ladder order.
        assertThat(packet.tierMembership()).containsExactly(
                "subject", "callers", "callEvidenceTests", "negativeConstraints");

        // nextSteps sorted by (tool, args).
        List<String> tools = packet.nextSteps().stream().map(NextStep::tool).toList();
        List<String> sortedTools = new ArrayList<>(tools);
        java.util.Collections.sort(sortedTools);
        assertThat(tools).isEqualTo(sortedTools);
    }

    @Test
    void embeddedCountsByTierAndOmittedByTierEmitInSortedKeyOrder() throws Exception {
        // A subject with call-evidence + extended (impact-radius) tests → a multi-key countsByTier map.
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(6, 4, 3);
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 100_000, Intent.NEUTRAL);

        assertKeysSorted(packet.testView().countsByTier().keySet());
        assertKeysSorted(packet.testView().omittedByTier().keySet());
    }

    private static void assertKeysSorted(java.util.Set<String> keys) {
        List<String> actual = new ArrayList<>(keys);
        List<String> sorted = new ArrayList<>(keys);
        java.util.Collections.sort(sorted);
        assertThat(actual).isEqualTo(sorted);
    }

    private static byte[] bytes(FixContextPacket packet) {
        try {
            return ChangePacketTestSupport.JSON.writeValueAsBytes(packet);
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }
}
