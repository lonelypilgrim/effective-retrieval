package io.effective.retrieval.cli;

import io.effective.retrieval.cli.commands.FixContextCommand;
import io.effective.retrieval.core.runtime.fixcontext.ChangePacketTestView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import io.effective.retrieval.core.runtime.fixcontext.NextStep;
import io.effective.retrieval.core.runtime.fixcontext.OmittedSection;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.core.runtime.recommendtests.Tier;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 — the CLI renders the ChangePacket superset surfaces (testView, tierMembership, budget scalars,
 * omitted, nextSteps) with exact content, and NO legacy coverage block.
 */
class FixContextCommandChangePacketRenderTest {

    @Test
    void rendersTestViewTierMembershipOmittedAndNextStepsWithExactContent() {
        Subject subject = new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method", "java.class:a.S",
                "a/S.java", 10, 20, "EXACT");
        RecommendedTest test = new RecommendedTest("test.junit.method:a.STest#m", "a.STest", "m", "STest#m",
                Tier.CALL_EVIDENCE, "EXACT", List.of(), "t/STest.java", null, null, null);
        ChangePacketTestView view = new ChangePacketTestView(List.of(test), List.of(), List.of(), false,
                RecommendTestsResult.CAVEAT, Map.of("call-evidence", 1), Map.of(), "gen-a", "gen-g", "ok");
        OmittedSection omitted = new OmittedSection("callees", 4, "assemble_fix_context",
                Map.of("artifactId", "java.method:a.S#m()"));
        NextStep step = new NextStep("recommend_tests", Map.of("artifactIds", List.of("java.method:a.S#m()")),
                "no call-evidence test");

        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, null, FixContextPacket.CrossModule.EMPTY, null, null, null,
                view, List.of(omitted), List.of(step), List.of("subject", "callers", "callEvidenceTests"),
                false, 6000, 1234);

        String out = new FixContextCommand().render(packet);

        assertThat(out).doesNotContain("coverage (GAP");
        assertThat(out).contains("testView:");
        assertThat(out).contains("test.junit.method:a.STest#m  [call-evidence, EXACT] (direct)");
        assertThat(out).contains("caveat: " + RecommendTestsResult.CAVEAT);
        assertThat(out).contains("tierMembership: [subject, callers, callEvidenceTests]");
        assertThat(out).contains("effectiveTokenBudget: 6000");
        assertThat(out).contains("serializedByteSize: 1234");
        assertThat(out).contains("omitted:");
        assertThat(out).contains("callees (4 omitted) -> assemble_fix_context");
        assertThat(out).contains("nextSteps:");
        assertThat(out).contains("recommend_tests");
        assertThat(out).contains("(no call-evidence test)");
    }

    @Test
    void rendersEmbeddedOmittedCountsAndFollowupWhenATierIsTrimmed() {
        // Feature 172 (FR-002, Gate-2 CRITICAL-2): the CLI renders testView via renderTestView (NOT via
        // ChangePacketWire), so it must SEPARATELY print the per-tier embedded-omitted counts + the
        // recommend_tests follow-up when a tier is trimmed.
        Subject subject = new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method", "java.class:a.S",
                "a/S.java", 10, 20, "EXACT");
        // 5 RENDERED call-evidence + 5 class-naming, countsByTier disclosing 8 + 7 → 3 + 2 embedded-omitted.
        java.util.List<RecommendedTest> direct = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            direct.add(new RecommendedTest("test.junit.method:CE" + i, "Cls", "m", "CE" + i + "#m",
                    Tier.CALL_EVIDENCE, "INFERRED", List.of(), "t/CE" + i + ".java", null, null, null));
        }
        for (int i = 0; i < 5; i++) {
            direct.add(new RecommendedTest("test.junit.method:CN" + i, "Cls", "m", "CN" + i + "#m",
                    Tier.CLASS_NAMING, "INFERRED", List.of(), "t/CN" + i + ".java", null, null, null));
        }
        ChangePacketTestView view = new ChangePacketTestView(direct, List.of(), List.of(), false,
                RecommendTestsResult.CAVEAT, Map.of("call-evidence", 8, "class-naming", 7), Map.of(),
                "gen-a", "gen-g", "ok");
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, null, FixContextPacket.CrossModule.EMPTY, null, null, null,
                view, List.of(), List.of(), List.of("subject", "callEvidenceTests"), false, 6000, 1234);

        String out = new FixContextCommand().render(packet);

        // exact per-tier embedded-omitted counts + the one-call follow-up to the full list.
        assertThat(out).contains("embeddedOmittedByTier: {call-evidence=3, class-naming=2}");
        assertThat(out).contains("embeddedFollowup: recommend_tests");
        assertThat(out).contains("java.method:a.S#m()");
    }

    @Test
    void omitsEmbeddedOmittedCountsAndFollowupWhenNoTierIsTrimmed() {
        // a below-K packet: the CLI prints NEITHER the embedded-omitted counts NOR the follow-up line.
        Subject subject = new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method", "java.class:a.S",
                "a/S.java", 10, 20, "EXACT");
        RecommendedTest test = new RecommendedTest("test.junit.method:a.STest#m", "a.STest", "m", "STest#m",
                Tier.CALL_EVIDENCE, "EXACT", List.of(), "t/STest.java", null, null, null);
        ChangePacketTestView view = new ChangePacketTestView(List.of(test), List.of(), List.of(), false,
                RecommendTestsResult.CAVEAT, Map.of("call-evidence", 1), Map.of(), "gen-a", "gen-g", "ok");
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, null, FixContextPacket.CrossModule.EMPTY, null, null, null,
                view, List.of(), List.of(), List.of("subject", "callEvidenceTests"), false, 6000, 1234);

        String out = new FixContextCommand().render(packet);

        assertThat(out).doesNotContain("embeddedOmittedByTier");
        assertThat(out).doesNotContain("embeddedFollowup");
    }

    @Test
    void rendersBudgetExceededByMandatoryFlagWhenSet() {
        Subject subject = new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method", null,
                "a/S.java", 1, 2, "EXACT");
        ChangePacketTestView view = new ChangePacketTestView(List.of(), List.of(), List.of(), true,
                RecommendTestsResult.CAVEAT, Map.of(), Map.of(), null, null, "ok");
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, null, FixContextPacket.CrossModule.EMPTY, null, null, null,
                view, List.of(), List.of(), List.of("subject"), true, 1, 999);

        String out = new FixContextCommand().render(packet);

        assertThat(out).contains("budgetExceededByMandatory: true");
        assertThat(out).contains("testView (GAP - no call-evidence tests):");
    }
}
