package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 US2 (C-OMITTED / SC-002) — the set {@code {omitted[].section}} EXACTLY equals the set of
 * absent-or-partial sections (zero false positives, zero misses): an omitted section is NEVER in
 * tierMembership, and every optional section is EITHER in tierMembership OR in omitted (the partition is total).
 */
class ChangePacketOmittedAccuracyTest {

    @Test
    void omittedSetExactlyEqualsTheAbsentSectionSetWithAccurateCountsAndResumableFollowup() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(6, 4, 3);

        // Find a budget that keeps the mandatory tier + SOME optional sections but drops others.
        int mandatoryBytes = ChangePacketTestSupport.actualBytes(
                ChangePacketTestSupport.assemble(snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL));
        int fullBytes = ChangePacketTestSupport.actualBytes(
                ChangePacketTestSupport.assemble(snapshot, ChangePacketFixtures.SPRING_SUBJECT, 100_000, Intent.NEUTRAL));
        int midBudgetTokens = (mandatoryBytes + fullBytes) / 2 / 4; // a byte total between mandatory and full.

        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, midBudgetTokens, Intent.NEUTRAL);

        Set<String> omittedSections = packet.omitted().stream()
                .map(OmittedSection::section).collect(Collectors.toCollection(TreeSet::new));
        Set<String> keptOptional = packet.tierMembership().stream()
                .filter(ChangePacketReadModel.OPTIONAL::contains)
                .collect(Collectors.toCollection(TreeSet::new));

        // Partition invariant: kept-optional ∪ omitted == ALL optional sections; intersection empty.
        Set<String> union = new TreeSet<>(omittedSections);
        union.addAll(keptOptional);
        assertThat(union).isEqualTo(new TreeSet<>(ChangePacketReadModel.OPTIONAL));
        assertThat(omittedSections).doesNotContainAnyElementsOf(keptOptional);

        // There IS at least one dropped and at least one kept optional section (a true partial packet).
        assertThat(omittedSections).isNotEmpty();
        assertThat(keptOptional).isNotEmpty();

        // omitted sorted by section; each carries a non-empty resumable follow-up tool + args.
        assertThat(packet.omitted()).isSortedAccordingTo(
                java.util.Comparator.comparing(OmittedSection::section));
        for (OmittedSection o : packet.omitted()) {
            assertThat(o.followupTool()).isNotBlank();
            assertThat(o.followupArgs()).isNotEmpty();
        }

        // Accurate count: the callees omission (if dropped) records the full neighbor count.
        FixContextPacket base = ChangePacketTestSupport.basePacket(snapshot, ChangePacketFixtures.SPRING_SUBJECT);
        if (omittedSections.contains("callees")) {
            OmittedSection callees = packet.omitted().stream()
                    .filter(o -> o.section().equals("callees")).findFirst().orElseThrow();
            assertThat(callees.omittedCount()).isEqualTo(base.callees().neighbors().size());
        }

        // Within budget bytes.
        assertThat(packet.serializedByteSize()).isLessThanOrEqualTo(midBudgetTokens * 4);
        assertThat(packet.budgetExceededByMandatory()).isFalse();
    }
}
