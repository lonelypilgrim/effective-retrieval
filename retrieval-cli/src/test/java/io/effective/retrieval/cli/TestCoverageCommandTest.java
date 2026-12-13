package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.TestCoverageCommand;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.Notes;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 113 — TQ-005: the {@code test-coverage} CLI render of call-evidence / naming-only / empty / not-indexed. */
class TestCoverageCommandTest {

    @Test
    void usageLineMentionsTheCommandAndTheConfidenceContract() {
        String usage = TestCoverageCommand.usageLine();
        assertThat(usage).contains("test-coverage <artifact-id>")
                .contains("naming never")
                .contains("Call-evidence");
    }

    @Test
    void rendersCallEvidenceBeforeNamingWithConfidenceAndNotes() {
        TestCoverageView view = new TestCoverageView(TestCoverageView.STATUS_OK,
                "test.junit.method:a.BTest#t", "test.junit.method", TestCoverageView.DIRECTION_COVERS,
                List.of(
                        new CoverageEntry("java.method:a.B#m()", "java.method", "m",
                                TestCoverageView.EVIDENCE_CALL, "EXACT", false),
                        new CoverageEntry("java.class:a.C", "java.class", "C",
                                TestCoverageView.EVIDENCE_NAMING, "HEURISTIC", false)),
                new Notes(1, 1, 0, 0), false, 0, null);

        String out = new TestCoverageCommand().render(view);

        assertThat(out).contains("test coverage for test.junit.method:a.BTest#t (covers):")
                .contains("  call-evidence:\n      java.method:a.B#m()  [EXACT]")
                .contains("  naming-only:\n      java.class:a.C  [HEURISTIC]")
                .contains("notes: callEvidence=1, namingOnly=1, interfaceAmbiguity=0, droppedRedundantNaming=0");
        // call-evidence section appears before naming-only section
        assertThat(out.indexOf("call-evidence")).isLessThan(out.indexOf("naming-only"));
    }

    @Test
    void rendersInterfaceAmbiguityMarkerAndFollowupHandle() {
        TestCoverageView view = new TestCoverageView(TestCoverageView.STATUS_OK,
                "java.method:a.B#m()", "java.method", TestCoverageView.DIRECTION_COVERED_BY,
                List.of(new CoverageEntry("java.method:a.I#n()", "java.method", "n",
                        TestCoverageView.EVIDENCE_CALL, "INFERRED", true)),
                new Notes(1, 0, 1, 0), true, 3, "java.method:a.B#m()@after=java.method:a.I#n()");

        String out = new TestCoverageCommand().render(view);

        assertThat(out).contains("(covered_by) [truncated, 3 omitted]")
                .contains("(interface — ambiguous implementor)")
                .contains("followup: java.method:a.B#m()@after=java.method:a.I#n()");
    }

    @Test
    void rendersNoneForEmptySectionsWhenOkButNoCoverage() {
        TestCoverageView view = new TestCoverageView(TestCoverageView.STATUS_OK,
                "java.method:a.B#m()", "java.method", TestCoverageView.DIRECTION_COVERED_BY,
                List.of(), new Notes(0, 0, 0, 0), false, 0, null);

        String out = new TestCoverageCommand().render(view);

        assertThat(out).contains("  call-evidence:\n      (none)")
                .contains("  naming-only:\n      (none)");
    }

    @Test
    void rendersNotIndexedMessage() {
        TestCoverageView view = new TestCoverageView(TestCoverageView.STATUS_NOT_INDEXED, "x", "", "",
                List.of(), new Notes(0, 0, 0, 0), false, 0, null);

        assertThat(new TestCoverageCommand().render(view))
                .startsWith("test-coverage: test_coverage.not_indexed");
    }
}
