package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.FixContextCommand;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 086 — T020: the {@code fix-context} CLI render of happy / unsupported-kind / not-indexed packets. */
class FixContextCommandTest {

    private static final String SUBJECT = "java.method:com.example.Svc#m()";

    @Test
    void usageLineMentionsTheCommandAndTheV1Scope() {
        String usage = FixContextCommand.usageLine();
        assertThat(usage).contains("fix-context <artifact-id>")
                .contains("java.method only");
    }

    @Test
    void rendersSubjectCallersCalleesCoverageFilesAndUncertainty() {
        Subject subject = new Subject(SUBJECT, "m", "com.example.Svc#m()", "java.method",
                "java.class:com.example.Svc", "a/Svc.java", 10, 20, "EXACT");
        Neighbor caller = new Neighbor("java.method:com.example.A#a()", "java.method", "a", "EXACT",
                "exact-member", null, false);
        Neighbor callee = new Neighbor("java.method:com.example.B#b()", "java.method", "b", "INFERRED",
                "declaring-class-fallback", 3, true);
        NeighborList callers = new NeighborList(List.of(caller), false, 0, null);
        NeighborList callees = new NeighborList(List.of(callee), true, 2,
                "callees@after=java.method:com.example.B#b()");
        TestCoverageView coverage = new TestCoverageView(TestCoverageView.STATUS_OK, SUBJECT, "java.method",
                TestCoverageView.DIRECTION_COVERED_BY,
                List.of(new TestCoverageView.CoverageEntry("test.junit.method:com.example.SvcTest#m",
                        "test.junit.method", "m", TestCoverageView.EVIDENCE_CALL, "EXACT", false)),
                new TestCoverageView.Notes(1, 0, 0, 0), false, 0, null);
        FileList likely = new FileList(List.of("a/Svc.java", "b/B.java"), false, 0, null);
        FileList dnt = new FileList(List.of("a/Svc.java"), false, 0, null);
        Uncertainty uncertainty = new Uncertainty(1, 0, 1, 1);
        // Feature 167: the shared full block backs the rendered uncertainty section.
        io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock block =
                new io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock(false, 0, 1, List.of(),
                        List.of(new io.effective.retrieval.core.runtime.uncertainty.UnpinnedCall(
                                SUBJECT, "java.method:com.example.B#b()",
                                "member unpinned among 3 declaring-class candidates", 3)),
                        1, List.of(), false, 0, null,
                        "heuristic links present — consider validate_refactoring", 1);
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject, callers, callees,
                coverage, false, likely, dnt, uncertainty, null, null, FixContextPacket.CrossModule.EMPTY, null,
                null, block);

        String out = new FixContextCommand().render(packet);

        assertThat(out).contains("fix-context for " + SUBJECT);
        assertThat(out).contains("subject: com.example.Svc#m() [EXACT] a/Svc.java:10");
        assertThat(out).contains("containingType: java.class:com.example.Svc");
        assertThat(out).contains("callers:");
        assertThat(out).contains("java.method:com.example.A#a()  [EXACT, exact-member]");
        assertThat(out).contains("callees [truncated, 2 omitted]:");
        assertThat(out).contains("java.method:com.example.B#b()  [INFERRED, declaring-class-fallback, "
                + "candidates=3]  (interface - ambiguous implementor)");
        assertThat(out).contains("followup: callees@after=java.method:com.example.B#b()");
        // Feature 168 (INTENDED re-baseline — test-view swap): the legacy coverage block is SUPERSEDED by the
        // reconciled testView. This packet uses the legacy ctor (testView null) → no coverage/testView block.
        assertThat(out).doesNotContain("coverage (GAP");
        assertThat(out).doesNotContain("[call-evidence, EXACT]");
        assertThat(out).contains("likelyChangeFiles:");
        assertThat(out).contains("      a/Svc.java");
        assertThat(out).contains("      b/B.java");
        assertThat(out).contains("doNotTouchFiles:");
        // Feature 167 (re-baselined): the shared full block render — counts + unpinned row + note.
        assertThat(out).contains("uncertainty:");
        assertThat(out).contains("counts: heuristic=0, inferred=1, interfaceDispatch=1");
        assertThat(out).contains("unpinned: " + SUBJECT + " -> java.method:com.example.B#b()");
        assertThat(out).contains("note: heuristic links present — consider validate_refactoring");
    }

    @Test
    void rendersReconciledTestViewGapMarkerWhenNoCallEvidenceTests() {
        // Feature 168 (INTENDED re-baseline — test-view swap + coverageGap redefinition): the CLI renders the
        // reconciled testView GAP marker (no call-evidence tests), NOT the legacy coverage block.
        Subject subject = new Subject(SUBJECT, "m", "com.example.Svc#m()", "java.method", null,
                "a/Svc.java", 1, 2, "EXACT");
        io.effective.retrieval.core.runtime.fixcontext.ChangePacketTestView view =
                new io.effective.retrieval.core.runtime.fixcontext.ChangePacketTestView(
                        List.of(), List.of(), List.of(), true,
                        io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult.CAVEAT,
                        java.util.Map.of(), java.util.Map.of(), "gen-a", "gen-g", "ok");
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of("a/Svc.java"), false, 0, null),
                new FileList(List.of(), false, 0, null), new Uncertainty(0, 0, 0, 0), null, null,
                FixContextPacket.CrossModule.EMPTY, null, null, null,
                view, List.of(), List.of(), List.of("subject"), false, null, 100);

        String out = new FixContextCommand().render(packet);

        assertThat(out).contains("testView (GAP - no call-evidence tests):");
        assertThat(out).doesNotContain("coverage (GAP");
        assertThat(out).contains("containingType: (none)");
    }

    @Test
    void rendersUnsupportedKindMessageWithRecoveryHint() {
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_UNSUPPORTED_KIND, null,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, FixContextPacket.UNSUPPORTED_KIND_HINT,
                FixContextPacket.CrossModule.EMPTY, null, null);

        String out = new FixContextCommand().render(packet);

        assertThat(out).contains("fix-context: fix_context.unsupported_subject_kind");
        assertThat(out).contains("java.method");
    }

    @Test
    void rendersNotIndexedMessage() {
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_NOT_INDEXED, null,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, FixContextPacket.NOT_INDEXED_HINT,
                FixContextPacket.CrossModule.EMPTY, null, null);

        String out = new FixContextCommand().render(packet);

        assertThat(out).contains("fix-context: fix_context.not_indexed");
        assertThat(out).contains("run `index` first");
    }

    @Test
    void rendersTheCrossModuleSignalWithExactLine() {
        // Gate-3 finding G (FR-015/FR-021) — pin the exact rendered crossModule line for a non-empty signal
        // (subject in "web", 2 cross-module callers, 1 cross-module callee, distinct sorted [api, core]).
        Subject subject = new Subject(SUBJECT, "m", "com.example.Svc#m()", "java.method",
                "java.class:com.example.Svc", "a/Svc.java", 10, 20, "EXACT");
        FixContextPacket.CrossModule cm = new FixContextPacket.CrossModule("web", 2, 1, List.of("api", "core"));
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                new NeighborList(List.of(), false, 0, null), new NeighborList(List.of(), false, 0, null),
                null, false, new FileList(List.of(), false, 0, null), new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, null, cm, null, null);

        String out = new FixContextCommand().render(packet);

        assertThat(out).contains(
                "  crossModule: subjectModule=web, callers=2, callees=1, modules=[api, core]\n");
    }
}
