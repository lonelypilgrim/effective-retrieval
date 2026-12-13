package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 US3 (C-INTENT / O3) — under the SAME tight budget, {@code intent=add-test} vs neutral keeps the
 * MANDATORY tier byte-identical but produces a genuinely DIFFERENT optional-inclusion outcome (a different
 * {@code omitted} SET, not merely a re-order). Unknown/blank intent → neutral (no error).
 */
class ChangePacketIntentDifferentialTest {

    @Test
    void addTestIntentDiffersFromNeutralInOptionalInclusionUnderTheSameBudget() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(6, 4, 3);

        // A budget that admits the mandatory tier + roughly ONE optional section, so the lifted section choice
        // changes which optional survives.
        int mandatoryBytes = ChangePacketTestSupport.actualBytes(
                ChangePacketTestSupport.assemble(snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL));
        int budgetTokens = (mandatoryBytes + 600) / 4;

        FixContextPacket neutral = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, budgetTokens, Intent.NEUTRAL);
        FixContextPacket addTest = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, budgetTokens, Intent.ADD_TEST);

        // Mandatory tier byte-identical: same mandatory membership, same subject/callers/tests/negative.
        assertThat(neutral.tierMembership().subList(0, 4))
                .isEqualTo(addTest.tierMembership().subList(0, 4));
        assertThat(neutral.callers().neighbors()).isEqualTo(addTest.callers().neighbors());
        assertThat(neutral.testView().mandatoryTests()).isEqualTo(addTest.testView().mandatoryTests());
        assertThat(neutral.negativeConstraints()).isEqualTo(addTest.negativeConstraints());

        // The omitted SET differs (a different optional-inclusion outcome, not a re-order):
        // add-test keeps extendedTests (lifted), neutral keeps risk (the fixed-order head).
        Set<String> neutralOmitted = neutral.omitted().stream().map(OmittedSection::section)
                .collect(Collectors.toSet());
        Set<String> addTestOmitted = addTest.omitted().stream().map(OmittedSection::section)
                .collect(Collectors.toSet());
        assertThat(addTestOmitted).isNotEqualTo(neutralOmitted);
        assertThat(addTest.tierMembership()).contains("extendedTests");
        assertThat(neutral.tierMembership()).doesNotContain("extendedTests");
    }

    @Test
    void unknownAndBlankIntentAreTreatedAsNeutralWithoutError() {
        GraphSnapshot snapshot = ChangePacketFixtures.plainLibraryMethod();

        FixContextPacket neutral = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.PLAIN_SUBJECT, 50_000, Intent.NEUTRAL);
        FixContextPacket unknown = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.PLAIN_SUBJECT, 50_000, Intent.parse("totally-made-up"));
        FixContextPacket blank = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.PLAIN_SUBJECT, 50_000, Intent.parse("   "));

        assertThat(unknown.tierMembership()).isEqualTo(neutral.tierMembership());
        assertThat(blank.tierMembership()).isEqualTo(neutral.tierMembership());
    }
}
