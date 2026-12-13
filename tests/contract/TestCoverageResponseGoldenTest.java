package contract;

import io.effective.retrieval.cli.commands.TestCoverageCommand;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.runtime.coverage.CoverageSummaryBuilder;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.Notes;
import io.effective.retrieval.mcp.tools.GetTestCoverageTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 113 — TQ-005: pin the MCP JSON payload shape and the CLI render of a representative
 * {@link TestCoverageView} (call-evidence ranked before naming-only; an interface-ambiguous entry; the
 * honesty notes). Guards against accidental field drift in either surface.
 */
class TestCoverageResponseGoldenTest {

    private static TestCoverageView representativeView() {
        // Subject test covers: an EXACT concrete method, an INFERRED interface method (ambiguous),
        // and a naming-only class — deterministically ordered (call EXACT, call INFERRED, naming).
        List<CoverageEntry> entries = List.of(
                new CoverageEntry("java.method:com.acme.GreeterServiceImpl#greet()", "java.method", "greet",
                        TestCoverageView.EVIDENCE_CALL, "EXACT", false),
                new CoverageEntry("java.method:com.acme.GreeterService#farewell()", "java.method", "farewell",
                        TestCoverageView.EVIDENCE_CALL, "INFERRED", true),
                new CoverageEntry("java.class:com.acme.OtherHelper", "java.class", "OtherHelper",
                        TestCoverageView.EVIDENCE_NAMING, "HEURISTIC", false));
        return new TestCoverageView(TestCoverageView.STATUS_OK,
                "test.junit.method:com.acme.GreeterServiceTest#shouldGreet", "test.junit.method",
                TestCoverageView.DIRECTION_COVERS, entries, new Notes(2, 1, 1, 1), false, 0, null);
    }

    @Test
    void mcpPayloadShapeIsStable() {
        Map<String, Object> payload = GetTestCoverageTool.toPayload(representativeView());

        ContractSnapshotSupport.assertSnapshot("get_test_coverage payload", """
                {
                  direction: "covers",
                  entries: [
                    {
                      confidence: "EXACT",
                      evidence: "call-evidence",
                      interfaceCoverage: false,
                      targetId: "java.method:com.acme.GreeterServiceImpl#greet()",
                      targetKind: "java.method",
                      targetName: "greet"
                    },
                    {
                      confidence: "INFERRED",
                      evidence: "call-evidence",
                      interfaceCoverage: true,
                      targetId: "java.method:com.acme.GreeterService#farewell()",
                      targetKind: "java.method",
                      targetName: "farewell"
                    },
                    {
                      confidence: "HEURISTIC",
                      evidence: "naming-only",
                      interfaceCoverage: false,
                      targetId: "java.class:com.acme.OtherHelper",
                      targetKind: "java.class",
                      targetName: "OtherHelper"
                    }
                  ],
                  followupHandle: null,
                  notes: {
                    callEvidenceCount: 2,
                    droppedRedundantNaming: 1,
                    interfaceAmbiguityCount: 1,
                    namingOnlyCount: 1
                  },
                  omittedCount: 0,
                  pageInfo: null,
                  status: "ok",
                  subjectId: "test.junit.method:com.acme.GreeterServiceTest#shouldGreet",
                  subjectKind: "test.junit.method",
                  truncated: false
                }
                """, payload);
    }

    @Test
    void mcpPayloadPopulatedPageInfoShapeIsStable() {
        // Feature 083 (Gate-2 Nit): production ALWAYS wraps the view via withPageInfo, so the prior
        // golden's pageInfo:null is unrepresentative of the live MCP payload. Pin the POPULATED pageInfo
        // block (all 7 keys, with a JSON-null cursor for the count-/follow-up coverage tool) so the
        // unified envelope shape on the coverage surface is guarded, not just the null fallback.
        PageInfo populated = new PageInfo(3, 3, false, 0, null,
                ResponseEstimatorByteEstimate(), tokenEstimateFor(ResponseEstimatorByteEstimate()));
        Map<String, Object> payload =
                GetTestCoverageTool.toPayload(representativeView().withPageInfo(populated));

        @SuppressWarnings("unchecked")
        Map<String, Object> pageInfo = (Map<String, Object>) payload.get("pageInfo");
        ContractSnapshotSupport.assertSnapshot("get_test_coverage pageInfo (populated)", """
                {
                  byteEstimate: 200,
                  cursor: null,
                  hasMore: false,
                  omittedCount: 0,
                  returned: 3,
                  tokenEstimate: 50,
                  total: 3
                }
                """, pageInfo);
    }

    // Fixed structural numbers for the populated-pageInfo golden (kept inline so the golden stays exact
    // and deterministic; not derived from the live estimator to avoid coupling the golden to its internals).
    private static int ResponseEstimatorByteEstimate() {
        return 200;
    }

    private static int tokenEstimateFor(int bytes) {
        return (bytes + 3) / 4; // ceil(bytes / 4), DIVISOR=4
    }

    /** Feature 230 (T009a) — a summary-bearing view (the late-attached coverageSummary). */
    private static TestCoverageView summaryBearingView() {
        return representativeView().withCoverageSummary(
                CoverageSummaryBuilder.build(representativeView().entries()));
    }

    @Test
    void mcpPayloadIncludesCoverageSummaryWithExactAdditiveShapeWhenPresent() {
        // Feature 230 (US1 AC1/AC2 / T009a): a non-empty result carries the additive coverageSummary with the
        // exact full shape — total, byContainer (count-DESC/container-ASC), distinct/omitted indicators, and
        // topEntries (the subList of the ENTRY_ORDER-sorted entries).
        Map<String, Object> payload = GetTestCoverageTool.toPayload(summaryBearingView());

        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) payload.get("coverageSummary");
        ContractSnapshotSupport.assertSnapshot("get_test_coverage coverageSummary", """
                {
                  byContainer: [
                    {
                      container: "com.acme.GreeterService",
                      count: 1
                    },
                    {
                      container: "com.acme.GreeterServiceImpl",
                      count: 1
                    },
                    {
                      container: "com.acme.OtherHelper",
                      count: 1
                    }
                  ],
                  byContainerOmittedCount: 0,
                  distinctContainerCount: 3,
                  topEntries: [
                    {
                      confidence: "EXACT",
                      evidence: "call-evidence",
                      targetId: "java.method:com.acme.GreeterServiceImpl#greet()",
                      targetKind: "java.method"
                    },
                    {
                      confidence: "INFERRED",
                      evidence: "call-evidence",
                      targetId: "java.method:com.acme.GreeterService#farewell()",
                      targetKind: "java.method"
                    },
                    {
                      confidence: "HEURISTIC",
                      evidence: "naming-only",
                      targetId: "java.class:com.acme.OtherHelper",
                      targetKind: "java.class"
                    }
                  ],
                  total: 3
                }
                """, summary);
    }

    @Test
    void emptyCoverageMcpPayloadHasNoCoverageSummaryKey() {
        // Feature 230 (US1 AC3 / T009b): an EMPTY coverage result carries NO coverageSummary key and is
        // canonical-equivalent to the pre-feature shape (the read model leaves the summary null on empty).
        TestCoverageView empty = new TestCoverageView(TestCoverageView.STATUS_OK,
                "java.class:com.acme.Lonely", "java.class", TestCoverageView.DIRECTION_COVERED_BY,
                List.of(), new Notes(0, 0, 0, 0), false, 0, null);

        Map<String, Object> payload = GetTestCoverageTool.toPayload(empty);

        assertThat(payload).doesNotContainKey("coverageSummary");
    }

    @Test
    void cliRenderIsStable() {
        String rendered = new TestCoverageCommand().render(representativeView());

        assertThat(rendered).isEqualTo(
                "test coverage for test.junit.method:com.acme.GreeterServiceTest#shouldGreet (covers):\n"
                + "  call-evidence:\n"
                + "      java.method:com.acme.GreeterServiceImpl#greet()  [EXACT]\n"
                + "      java.method:com.acme.GreeterService#farewell()  [INFERRED]"
                + "  (interface — ambiguous implementor)\n"
                + "  naming-only:\n"
                + "      java.class:com.acme.OtherHelper  [HEURISTIC]\n"
                + "  notes: callEvidence=2, namingOnly=1, interfaceAmbiguity=1, droppedRedundantNaming=1\n");
    }

    @Test
    void cliRenderIncludesCoverageSummaryBlockWhenPresent() {
        // Feature 230 (T015): the CLI renders the coverageSummary after the existing sections, with the
        // distinct/omitted indicator and topEntries; absent on empty (covered by cliRenderIsStable above).
        String rendered = new TestCoverageCommand().render(summaryBearingView());

        assertThat(rendered).contains(
                "  coverageSummary: total=3\n"
                + "    byContainer (top 3 of 3, omitted 0):\n"
                + "      com.acme.GreeterService  (1)\n"
                + "      com.acme.GreeterServiceImpl  (1)\n"
                + "      com.acme.OtherHelper  (1)\n"
                + "    topEntries:\n"
                + "      java.method:com.acme.GreeterServiceImpl#greet()  [call-evidence, EXACT]\n"
                + "      java.method:com.acme.GreeterService#farewell()  [call-evidence, INFERRED]\n"
                + "      java.class:com.acme.OtherHelper  [naming-only, HEURISTIC]\n");
    }

    @Test
    void cliRenderOfNotIndexedIsStable() {
        TestCoverageView notIndexed = new TestCoverageView(TestCoverageView.STATUS_NOT_INDEXED,
                "test.junit.method:x#y", "", "", List.of(), new Notes(0, 0, 0, 0), false, 0, null);

        assertThat(new TestCoverageCommand().render(notIndexed)).isEqualTo(
                "test-coverage: test_coverage.not_indexed (no project is bound/indexed, or the subject is "
                + "unknown; run `index` first)\n");
    }
}
