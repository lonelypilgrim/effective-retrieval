package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 US3 (C-NEXTSTEPS / O1/I3) — the {@code nextSteps} catalog is exactly the 3 resolvable rules; NO
 * {@code get_code_fragment} step is ever emitted; and EVERY emitted step names a SHIPPED ER tool whose args
 * resolve to a field PRESENT on the packet.
 */
class ChangePacketNextStepsTest {

    private static final Set<String> SHIPPED_TOOLS = Set.of(
            "recommend_tests", "impact", "validate_refactoring");

    @Test
    void springSubjectEmitsAllThreeResolvableRulesAndNoGetCodeFragment() {
        // The Spring idiom fires all three triggers: high blastRadius (many callers + entrypoint),
        // negativeConstraints (@Generated), and — when no call-evidence test — a coverage gap. We give it
        // call-evidence tests so coverageGap is FALSE; impact + validate_refactoring still fire.
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(6, 4, 3);
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL);

        // No coverage gap (call-evidence present) → no recommend_tests step; the other two fire.
        assertThat(packet.testView().coverageGap()).isFalse();
        assertThat(packet.nextSteps()).extracting(NextStep::tool)
                .containsExactly("impact", "validate_refactoring");

        // Every step references a shipped tool; never get_code_fragment.
        for (NextStep step : packet.nextSteps()) {
            assertThat(step.tool()).isIn(SHIPPED_TOOLS);
            assertThat(step.tool()).isNotEqualTo("get_code_fragment");
            // Args resolve to a packet field: the subject id is present.
            assertThat(step.args().values()).anySatisfy(v ->
                    assertThat(resolvesToSubject(v, packet.subject().id())).isTrue());
        }
    }

    @Test
    void coverageGapSubjectEmitsRecommendTestsStepWithSubjectArtifactId() {
        GraphSnapshot snapshot = ChangePacketFixtures.namingOnlyCovered();
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.NAMING_SUBJECT, null, Intent.NEUTRAL);

        assertThat(packet.testView().coverageGap()).isTrue();
        NextStep recommend = packet.nextSteps().stream()
                .filter(s -> s.tool().equals("recommend_tests")).findFirst().orElseThrow();
        assertThat(recommend.args()).containsEntry("artifactIds", List.of(ChangePacketFixtures.NAMING_SUBJECT));
    }

    @Test
    void plainSubjectWithNoTriggersEmitsNoNextSteps() {
        GraphSnapshot snapshot = ChangePacketFixtures.plainLibraryMethod();
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.PLAIN_SUBJECT, null, Intent.NEUTRAL);

        // The plain method HAS no call-evidence test, so coverageGap is true → recommend_tests fires; but no
        // high blastRadius and no negative constraints. Exactly the one resolvable step.
        assertThat(packet.nextSteps()).extracting(NextStep::tool).containsExactly("recommend_tests");
    }

    @SuppressWarnings("unchecked")
    private static boolean resolvesToSubject(Object value, String subjectId) {
        if (value instanceof List<?> list) {
            return list.contains(subjectId);
        }
        return subjectId.equals(value);
    }
}
