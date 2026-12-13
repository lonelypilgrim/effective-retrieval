package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 — the exact follow-up routing of each omitted section + the all-three-rules nextSteps ordering.
 * Distinct from the accuracy/determinism tests: this pins the CONTENT of the resumable follow-ups + the sorted
 * (tool,args) next-step order.
 */
class ChangePacketOmittedRoutingTest {

    private static final GraphSnapshot SPRING =
            ChangePacketFixtures.springReachablePersistedEntityMethod(6, 4, 3);

    @Test
    void extendedTestsOmissionRoutesToRecommendTestsWithSubjectChangeSet() {
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                SPRING, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL);

        OmittedSection extended = section(packet, "extendedTests");
        assertThat(extended.followupTool()).isEqualTo("recommend_tests");
        assertThat(extended.followupArgs())
                .containsEntry("artifactIds", List.of(ChangePacketFixtures.SPRING_SUBJECT))
                .containsEntry("includeExtended", true);
        assertThat(extended.underlyingStatus()).isNull();
    }

    @Test
    void nonTestSectionsRouteToAssembleFixContextWithSubjectArtifactId() {
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                SPRING, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL);

        for (String name : List.of("callees", "risk", "uncertainty", "crossModule",
                "likelyChangeFiles", "doNotTouchFiles")) {
            OmittedSection s = section(packet, name);
            assertThat(s.followupTool()).as("%s routes to assemble_fix_context", name)
                    .isEqualTo("assemble_fix_context");
            assertThat(s.followupArgs())
                    .isEqualTo(Map.of("artifactId", ChangePacketFixtures.SPRING_SUBJECT));
        }
    }

    @Test
    void calleesOmittedCountEqualsTheFullCalleeNeighborCount() {
        FixContextPacket base = ChangePacketTestSupport.basePacket(SPRING, ChangePacketFixtures.SPRING_SUBJECT);
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                SPRING, ChangePacketFixtures.SPRING_SUBJECT, 1, Intent.NEUTRAL);
        assertThat(section(packet, "callees").omittedCount())
                .isEqualTo(base.callees().neighbors().size())
                .isEqualTo(4);
    }

    @Test
    void allThreeNextStepRulesFireForACoverageGapSubjectAndAreSortedByTool() {
        // The naming-only subject has: coverageGap (no call-evidence) AND negativeConstraints? It has none, so
        // build a subject that fires all 3: high blastRadius + negativeConstraints + a coverage gap. Use the
        // spring fixture with ZERO call-evidence tests so coverageGap fires alongside impact + validate.
        GraphSnapshot snapshot = ChangePacketFixtures.springReachablePersistedEntityMethod(8, 2, 0);
        FixContextPacket packet = ChangePacketTestSupport.assemble(
                snapshot, ChangePacketFixtures.SPRING_SUBJECT, null, Intent.NEUTRAL);

        // coverageGap true (no call-evidence), blastRadius high (8 callers + entrypoint), negativeConstraints.
        assertThat(packet.testView().coverageGap()).isTrue();
        // Sorted by (tool, args): impact < recommend_tests < validate_refactoring.
        assertThat(packet.nextSteps()).extracting(NextStep::tool)
                .containsExactly("impact", "recommend_tests", "validate_refactoring");
        // Each step's args resolve to the subject id.
        assertThat(section(packet.nextSteps(), "impact").args())
                .containsEntry("artifactId", ChangePacketFixtures.SPRING_SUBJECT);
        assertThat(section(packet.nextSteps(), "recommend_tests").args())
                .containsEntry("artifactIds", List.of(ChangePacketFixtures.SPRING_SUBJECT));
        // C2: validate_refactoring REQUIRES [artifactId, changeType] (NOT subjectId); emit both real keys.
        assertThat(section(packet.nextSteps(), "validate_refactoring").args())
                .containsEntry("artifactId", ChangePacketFixtures.SPRING_SUBJECT)
                .containsEntry("changeType", "rename")
                .doesNotContainKey("subjectId");
    }

    private static OmittedSection section(FixContextPacket packet, String name) {
        return packet.omitted().stream().filter(o -> o.section().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("missing omitted section " + name));
    }

    private static NextStep section(List<NextStep> steps, String tool) {
        return steps.stream().filter(s -> s.tool().equals(tool)).findFirst()
                .orElseThrow(() -> new AssertionError("missing nextStep " + tool));
    }
}
