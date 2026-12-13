package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 US2 (C-MANDATORY / FR-006/SC-003) — at {@code tokenBudget=1} (4 bytes) the mandatory tier alone
 * overflows, so subject + direct callers + call-evidence tests + negativeConstraints ALL stay present,
 * {@code budgetExceededByMandatory=true}, and {@code omitted} enumerates EVERY optional section.
 */
class ChangePacketMandatorySurvivalTest {

    @Test
    void tokenBudgetOneKeepsTheMandatoryTierAndOmitsEveryOptionalSection() {
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(4, 3, 2);

        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL);

        assertThat(packet.budgetExceededByMandatory()).isTrue();

        // Mandatory tier present: subject + callers + call-evidence tests + negativeConstraints.
        assertThat(packet.subject()).isNotNull();
        assertThat(packet.callers().neighbors()).isNotEmpty();
        assertThat(packet.testView().mandatoryTests()).isNotEmpty();
        assertThat(packet.negativeConstraints().constraints()).isNotEmpty();
        assertThat(packet.tierMembership()).containsExactly(
                "subject", "callers", "callEvidenceTests", "negativeConstraints");

        // Every optional section enumerated in omitted (exactly the 7 optional sections).
        assertThat(packet.omitted()).extracting(OmittedSection::section)
                .containsExactly("callees", "crossModule", "doNotTouchFiles", "extendedTests",
                        "likelyChangeFiles", "risk", "uncertainty");

        // The extendedTests omission routes to recommend_tests; the rest to assemble_fix_context.
        OmittedSection extended = packet.omitted().stream()
                .filter(o -> o.section().equals("extendedTests")).findFirst().orElseThrow();
        assertThat(extended.followupTool()).isEqualTo("recommend_tests");
        assertThat(extended.followupArgs()).containsEntry("artifactIds",
                List.of(ChangePacketFixtures.SPRING_SUBJECT));
    }
}
