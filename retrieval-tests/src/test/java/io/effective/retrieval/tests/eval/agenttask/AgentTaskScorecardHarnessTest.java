package io.effective.retrieval.tests.eval.agenttask;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.Intent;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.negative.Severity;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.Access;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.tests.chain.ChainFixtureLoader;
import io.effective.retrieval.tests.eval.ScorecardFixtureLoader;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.CompletenessExpectation;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.CoverageGapExpectation;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.DoNotRenameExpectation;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.TableReadersExpectation;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.Tier1PrecisionExpectation;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.TokenBudgetExpectation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeMap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Feature 170 — the agent-task scorecard RELEASE GATE. A DISTINCT gate (parallel to but separate from
 * the 121 {@code ScorecardEvaluationHarnessTest}) that MEASURES the agent-differentiating capabilities
 * shipped in 166/168/152/169 END-TO-END through the shipped {@link RetrievalService} read paths the
 * MCP/CLI surfaces share. {@code @TestInstance(PER_CLASS)}: indexes the {@code scorecard} (plain-Java)
 * and {@code chain} (MyBatis) fixtures ONCE EACH into SEPARATE temp dirs via the EXISTING loaders (no
 * index-wiring duplication), materializes each subject's read model, runs the pure scorers, and asserts
 * each {@link AgentTaskScore} against a known-truth-ANCHORED pinned baseline (FR-016).
 *
 * <p><b>Pinned baselines are anchored to fixture CONSTRUCTION</b> (FR-016, the 149 lesson), captured at
 * impl from the REAL indexed snapshot then verified against the independently-known truth:
 * <ul>
 *   <li>{@code FooServiceTest#shouldLoadFoo} genuinely CALLS {@code FooService#loadFoo} → call-evidence
 *       Tier-1, P@k 1.0, completeness Tier-1 facet present.</li>
 *   <li>{@code WidgetServiceTest} is naming-only (class-naming tier) → absent from Tier-1.</li>
 *   <li>{@code FooService#unusedThing} is indexed-but-uncovered → {@code no-test-link} gap.</li>
 *   <li>{@code DocumentMapper.xml} declares exactly {@code getDocuments} (SELECT→reads DOCUMENT) +
 *       {@code markRead} (UPDATE→writes DOCUMENT) → table recall {reader READ, writer WRITE} = 1.0.</li>
 *   <li>{@code DocumentDao#getDocuments} IS by-name bound (the 170 fixture augmentation added the
 *       declaration; the {@code class.implements_statement} binding the rule walks already existed,
 *       EXACT) → DO_NOT_RENAME EXACT citing {@code statementId=getDocuments}; {@code touch} unbound.</li>
 * </ul>
 *
 * <p>0 production Java; everything lives in the {@code retrieval-tests} test source set (SC-006).
 * Wall-time is LOGGED only, never asserted (FR-014).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentTaskScorecardHarnessTest {

    // ===== Pinned subject ids (CAPTURED 2026-06-09 from the real indexed snapshots; ANCHORED to fixture
    // construction per FR-016) =====
    private static final String SC_LOAD_FOO = "java.method:com.example.scorecard.FooService#loadFoo()";
    // CORRECTED anchor (FR-016, the 149 lesson): FooService#unusedThing is class-naming covered by
    // FooServiceTest (NOT a gap); PaymentService#settleUnobserved() is genuinely uncovered — nothing calls
    // it AND there is no PaymentServiceTest — so it is a `no-test-link` gap BY CONSTRUCTION. The fixture was
    // augmented at impl (US4 ground-truth INPUT) because no pre-existing production method is a true gap here.
    private static final String SC_UNUSED = "java.method:com.example.scorecard.PaymentService#settleUnobserved()";
    private static final String SC_FOO_TEST = "test.junit.method:com.example.scorecard.FooServiceTest#shouldLoadFoo";
    private static final String SC_WIDGET_TEST =
            "test.junit.method:com.example.scorecard.WidgetServiceTest#shouldRenderWidget";

    private static final String CHAIN_GET_DOCS = "java.method:com.example.chain.DocumentDao#getDocuments()";
    private static final String CHAIN_TOUCH = "java.method:com.example.chain.DocumentDao#touch()";
    private static final String CHAIN_READER = "mybatis.statement:com.example.chain.DocumentDao.getDocuments";
    private static final String CHAIN_WRITER = "mybatis.statement:com.example.chain.DocumentDao.markRead";

    // ===== Pinned baselines (anchored above) =====
    private static final double COMPLETENESS = 1.0;          // 3/3 facets present
    private static final double TIER1_PAK = 1.0;             // FooServiceTest call-evidence covers loadFoo
    private static final double TABLE_RECALL = 1.0;          // reader + writer recovered / known 2
    // Budget: fit-all sub-case (US2 AC2) — a comfortable budget where omitted is empty and within ceiling.
    private static final int BUDGET_FIT_ALL = 2000;         // ceiling = min(8000, 262144) = 8000; bytes ~3084
    // Budget: below-mandatory sub-case — the mandatory subject alone exceeds the ceiling; the packer reports
    // budgetExceededByMandatory=true AND a NON-EMPTY omitted list (the 7 optional sections). The scorecard
    // fixture's optional sections are empty, so there is NO budget that omits a section while the mandatory
    // fits (CAPTURED reality differs from the plan's "(a) omits ≥1 section within ceiling" expectation); this
    // below-mandatory case is the spec Edge-Case "a budget below the mandatory subject → budgetExceededByMandatory
    // true is itself a defined, asserted outcome" and grounds the non-vacuous omission accounting + the
    // end-to-end negative control (a REAL served packet the budget scorer FAILS).
    private static final int BUDGET_BELOW_MANDATORY = 600;

    private final PacketCompletenessScorer completenessScorer = new PacketCompletenessScorer();
    private final TokenBudgetScorer tokenBudgetScorer = new TokenBudgetScorer();
    private final Tier1PrecisionScorer tier1Scorer = new Tier1PrecisionScorer();
    private final CoverageGapScorer coverageGapScorer = new CoverageGapScorer();
    private final TableReadersScorer tableReadersScorer = new TableReadersScorer();
    private final DoNotRenameScorer doNotRenameScorer = new DoNotRenameScorer();

    private RetrievalService scorecardService;
    private RetrievalService chainService;
    private GraphSnapshot chainSnapshot;
    private long indexWallMillis;

    @BeforeAll
    void loadFixtures() throws IOException {
        long start = System.nanoTime();
        Path scorecardRoot = Files.createTempDirectory("170-agenttask-scorecard-");
        this.scorecardService = ScorecardFixtureLoader.loadInto(scorecardRoot).service();

        Path chainRoot = Files.createTempDirectory("170-agenttask-chain-");
        this.chainService = ChainFixtureLoader.loadInto(chainRoot).service();
        this.chainSnapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(chainRoot));
        this.indexWallMillis = (System.nanoTime() - start) / 1_000_000L;
    }

    // ===========================================================================================
    // US6 prerequisite — the augmented `declares` edges MUST be present (a java-source plugin
    // regression on the chain augmentation fails loudly here, T015c).
    // ===========================================================================================

    /** T015c — DocumentDao --declares--> getDocuments/markRead/touch present in the chain snapshot. */
    @Test
    void chainAugmentationEmitsDeclaresEdges() {
        String classId = "java.class:com.example.chain.DocumentDao";
        List<String> declared = declaresTargets(classId);
        assertThat(declared).contains(CHAIN_GET_DOCS, CHAIN_TOUCH,
                "java.method:com.example.chain.DocumentDao#markRead(long)");
        // the binding link the rule walks is anchored on the java.class and is EXACT (ground-truth anchor).
        assertThat(chainSnapshot.linksFrom(classId))
                .filteredOn(l -> "declares".equals(l.type()))
                .allSatisfy(l -> assertThat(l.confidence()).isEqualTo(Confidence.EXACT));
    }

    // ===========================================================================================
    // Row packet.completeness (US1/FR-006) — score 3/3, each facet cited.
    // ===========================================================================================

    @Test
    void rowPacketCompleteness() {
        AgentTaskScore score = scoreCompleteness();
        assertThat(score.score()).isEqualTo(COMPLETENESS); // 3/3 facets (tables N/A)
        assertThat(score.passed()).isTrue();
        assertThat(score.evidence())
                .anySatisfy(e -> assertThat(e).contains("tier1=" + SC_FOO_TEST))
                .anySatisfy(e -> assertThat(e).contains("tierMembership=callers"))
                .anySatisfy(e -> assertThat(e).contains("negativeConstraints=present"))
                .anySatisfy(e -> assertThat(e).contains("tables=N/A"));
    }

    private AgentTaskScore scoreCompleteness() {
        FixContextPacket packet = scorecardService.assembleFixContext(SC_LOAD_FOO);
        return completenessScorer.score(packet,
                new CompletenessExpectation(SC_FOO_TEST, "callers", 3));
    }

    // ===========================================================================================
    // Row packet.tokenBudget (US2/FR-007) — fit-all PASS (omitted empty, within derived ceiling).
    // ===========================================================================================

    @Test
    void rowPacketTokenBudgetFitsAll() {
        AgentTaskScore score = scoreTokenBudget();
        assertThat(score.passed()).isTrue();
        assertThat(score.score()).isEqualTo(1.0);
        // derived ceiling = min(2000*4, 262144) = 8000; omitted empty (non-vacuous PASS, US2 AC2).
        assertThat(score.evidence())
                .anySatisfy(e -> assertThat(e).contains("ceiling=8000"))
                .anySatisfy(e -> assertThat(e).contains("omitted=<none>"));
    }

    /**
     * US2 below-mandatory edge case + the end-to-end NEGATIVE CONTROL (SC-004): a budget below the
     * mandatory subject floor → the served packet reports {@code budgetExceededByMandatory=true} AND a
     * NON-EMPTY omitted list (the 7 optional sections), and the budget scorer FAILS the row (a REAL
     * non-compliant served packet, not a hand-built one).
     */
    @Test
    void rowPacketTokenBudgetBelowMandatoryIsAnHonestFail() {
        FixContextPacket packet = scorecardService.assembleFixContext(SC_LOAD_FOO, BUDGET_BELOW_MANDATORY,
                Intent.NEUTRAL);
        // Anchored to the packer behavior (CAPTURED): the mandatory subject alone exceeds 600*4=2400 bytes.
        assertThat(packet.budgetExceededByMandatory()).isTrue();
        // Non-vacuous omission accounting: the 7 optional sections are enumerated, never silently dropped.
        assertThat(packet.omitted()).extracting(o -> o.section())
                .containsExactly("callees", "crossModule", "doNotTouchFiles", "extendedTests",
                        "likelyChangeFiles", "risk", "uncertainty");
        AgentTaskScore score = tokenBudgetScorer.score(packet,
                new TokenBudgetExpectation(SC_LOAD_FOO, BUDGET_BELOW_MANDATORY));
        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains("budgetExceededByMandatory"));
    }

    private AgentTaskScore scoreTokenBudget() {
        FixContextPacket packet = scorecardService.assembleFixContext(SC_LOAD_FOO, BUDGET_FIT_ALL, Intent.NEUTRAL);
        return tokenBudgetScorer.score(packet, new TokenBudgetExpectation(SC_LOAD_FOO, BUDGET_FIT_ALL));
    }

    // ===========================================================================================
    // Row tests.tier1Precision (US3/FR-008) — P@k 1.0; WidgetServiceTest (class-naming) absent.
    // ===========================================================================================

    @Test
    void rowTestsTier1Precision() {
        AgentTaskScore score = scoreTier1();
        assertThat(score.score()).isEqualTo(TIER1_PAK);
        assertThat(score.passed()).isTrue();
        assertThat(score.evidence()).anySatisfy(e ->
                assertThat(e).contains(SC_FOO_TEST).contains("call-evidence"));
        // negative control: the naming-only WidgetServiceTest is never cited as a Tier-1 test.
        assertThat(score.evidence()).noneSatisfy(e ->
                assertThat(e).contains("tier1Test=" + SC_WIDGET_TEST));
    }

    private AgentTaskScore scoreTier1() {
        RecommendTestsResult result = scorecardService.recommendTests(List.of(SC_LOAD_FOO), true, 50);
        return tier1Scorer.score(result,
                new Tier1PrecisionExpectation(SC_LOAD_FOO, SC_FOO_TEST, SC_WIDGET_TEST, TIER1_PAK));
    }

    // ===========================================================================================
    // Row tests.coverageGap (US4/FR-009) — uncovered gap + covered-control no false gap.
    // ===========================================================================================

    @Test
    void rowTestsCoverageGap() {
        AgentTaskScore uncovered = scoreCoverageGap();
        assertThat(uncovered.passed()).isTrue();
        assertThat(uncovered.evidence()).anySatisfy(e ->
                assertThat(e).contains(SC_UNUSED).contains("no-test-link"));

        // negative control: the covered loadFoo reports NO false gap.
        RecommendTestsResult covered = scorecardService.recommendTests(List.of(SC_LOAD_FOO), true, 50);
        AgentTaskScore control = coverageGapScorer.scoreCovered(covered,
                new CoverageGapExpectation(SC_UNUSED, SC_LOAD_FOO));
        assertThat(control.passed()).isTrue();
    }

    private AgentTaskScore scoreCoverageGap() {
        RecommendTestsResult result = scorecardService.recommendTests(List.of(SC_UNUSED), true, 50);
        return coverageGapScorer.scoreUncovered(result, new CoverageGapExpectation(SC_UNUSED, SC_LOAD_FOO));
    }

    // ===========================================================================================
    // Row trace.tableToReaders (US5/FR-010) — recall 1.0; unbound table honest-empty.
    // ===========================================================================================

    @Test
    void rowTraceTableToReaders() {
        AgentTaskScore score = scoreTableReaders();
        assertThat(score.score()).isEqualTo(TABLE_RECALL);
        assertThat(score.passed()).isTrue();
        assertThat(score.evidence())
                .anySatisfy(e -> assertThat(e).contains(CHAIN_READER).contains("READ").contains("table.read_by"))
                .anySatisfy(e -> assertThat(e).contains(CHAIN_WRITER).contains("WRITE").contains("table.written_by"));

        // negative control: an unbound table → honest zero-reach (no fabricated hops).
        TableTraceResult unbound = chainService.traceFromTable("NO_SUCH_TABLE", RetrievalControls.defaults(), null);
        AgentTaskScore control = tableReadersScorer.scoreUnbound(unbound, tableExpectation());
        assertThat(control.passed()).isTrue();
    }

    private AgentTaskScore scoreTableReaders() {
        TableTraceResult result = chainService.traceFromTable("DOCUMENT", RetrievalControls.defaults(), null);
        return tableReadersScorer.scoreBound(result, tableExpectation());
    }

    private static TableReadersExpectation tableExpectation() {
        return new TableReadersExpectation("DOCUMENT", CHAIN_READER, Access.READ, CHAIN_WRITER, Access.WRITE,
                "NO_SUCH_TABLE");
    }

    // ===========================================================================================
    // Row constraint.doNotRename (US6/FR-015) — DO_NOT_RENAME EXACT; unbound touch() emits none.
    // ===========================================================================================

    @Test
    void rowConstraintDoNotRename() {
        AgentTaskScore score = scoreDoNotRename();
        assertThat(score.passed()).isTrue();
        assertThat(score.evidence())
                .anySatisfy(e -> assertThat(e).contains("negative.do_not_rename"))
                .anySatisfy(e -> assertThat(e).contains("EXACT"))
                .anySatisfy(e -> assertThat(e).contains("statementId=getDocuments"));

        // negative control: the unbound touch() method emits NO DO_NOT_RENAME.
        FixContextPacket touchPacket = chainService.assembleFixContext(CHAIN_TOUCH);
        AgentTaskScore control = doNotRenameScorer.scoreUnbound(touchPacket, doNotRenameExpectation());
        assertThat(control.passed()).isTrue();
    }

    private AgentTaskScore scoreDoNotRename() {
        FixContextPacket packet = chainService.assembleFixContext(CHAIN_GET_DOCS);
        return doNotRenameScorer.scoreBound(packet, doNotRenameExpectation());
    }

    private static DoNotRenameExpectation doNotRenameExpectation() {
        return new DoNotRenameExpectation(CHAIN_GET_DOCS, Severity.DO_NOT, Confidence.EXACT,
                "statementId=getDocuments", CHAIN_TOUCH);
    }

    // ===========================================================================================
    // T023/T024 — aggregate render + byte-stable signature + EXPLICIT canonical key-ORDER (FR-011).
    // ===========================================================================================

    /** T023(a) — the aggregate signature is BYTE-IDENTICAL across two consecutive calls (SC-003). */
    @Test
    void aggregateSignatureIsByteIdenticalAcrossReRuns() {
        String first = scorecard().signature();
        String second = scorecard().signature();
        assertThat(second).isEqualTo(first);
    }

    /**
     * T023(b) — the EXPLICIT canonical key-ORDER assertion (the 169 {@code Map.copyOf} hash-seed lesson:
     * the regression risk is iteration ORDER, not membership). The aggregate is a TreeMap, so the rendered
     * row keys MUST appear in exactly this ascending order.
     */
    @Test
    void aggregateRowKeysAreInCanonicalOrder() {
        assertThat(scorecard().rowKeys()).containsExactly(
                "constraint.doNotRename", "packet.completeness", "packet.tokenBudget",
                "tests.coverageGap", "tests.tier1Precision", "trace.tableToReaders");
    }

    /** Build the aggregate over all six rows (each scored end-to-end against its anchored baseline). */
    private AgentTaskScorecard scorecard() {
        AgentTaskScorecard card = new AgentTaskScorecard();
        card.put(scoreCompleteness());
        card.put(scoreTokenBudget());
        card.put(scoreTier1());
        card.put(scoreCoverageGap());
        card.put(scoreTableReaders());
        card.put(scoreDoNotRename());
        return card;
    }

    @AfterAll
    void renderScorecard() {
        AgentTaskScorecard card = scorecard();
        System.out.println(card.render());
        // FR-014: wall-time is LOGGED only, never asserted.
        System.out.printf("-- index wall-time: %d ms (LOGGED only, never asserted)%n", indexWallMillis);
    }

    // ---- helpers -------------------------------------------------------------------------------

    private List<String> declaresTargets(String classId) {
        java.util.List<String> targets = new java.util.ArrayList<>();
        for (Link l : chainSnapshot.linksFrom(classId)) {
            if ("declares".equals(l.type())) {
                targets.add(l.targetId());
            }
        }
        return targets;
    }

    /**
     * The aggregate of all rows for a run (spec Key Entities "Agent-Task Scorecard"; FR-011/FR-014). A
     * {@code TreeMap} keyed by row name (sorted-canonical) so render + signature are byte-stable; the
     * signature iterates the TreeMap + sorted {@code AgentTaskScore} lists, with NO HashSet/HashMap leak.
     */
    static final class AgentTaskScorecard {
        private final TreeMap<String, AgentTaskScore> rows = new TreeMap<>();

        void put(AgentTaskScore score) {
            rows.put(score.row(), score);
        }

        List<String> rowKeys() {
            return List.copyOf(rows.keySet());
        }

        String signature() {
            StringBuilder sb = new StringBuilder("agenttask{");
            for (var entry : rows.entrySet()) {
                AgentTaskScore s = entry.getValue();
                sb.append(entry.getKey()).append('=')
                        .append("passed=").append(s.passed())
                        .append("|score=").append(s.score())
                        .append("|evidence=").append(s.evidence())
                        .append("|missing=").append(s.missing())
                        .append(';');
            }
            return sb.append('}').toString();
        }

        String render() {
            StringBuilder sb = new StringBuilder("\n=== 170 Agent-Task Scorecard ===\n");
            rows.forEach((row, s) -> sb.append(String.format(
                    "  %-26s passed=%-5s score=%.3f evidence=%d missing=%d%n",
                    row, s.passed(), s.score(), s.evidence().size(), s.missing().size())));
            return sb.toString();
        }
    }
}
