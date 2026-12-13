package io.effective.retrieval.tests.eval.agenttask;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.Severity;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.DoNotRenameExpectation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 170 (T016/US6) — unit coverage for {@link DoNotRenameScorer} over hand-built
 * {@link FixContextPacket} records (FR-015). The scorer has a {@code scoreBound} mode (expects a
 * DO_NOT_RENAME EXACT constraint citing the bound statement) and a {@code scoreUnbound} honest-no-
 * constraint mode. ≥5 distinct cases incl. the unbound-method negative control.
 */
class DoNotRenameScorerTest {

    private static final String BOUND = "java.method:com.example.chain.DocumentDao#getDocuments()";
    private static final String UNBOUND = "java.method:com.example.chain.DocumentDao#touch()";
    private static final String STMT_ID = "mybatis.statement:com.example.chain.DocumentDao.getDocuments";
    private static final DoNotRenameExpectation EXPECTATION = new DoNotRenameExpectation(
            BOUND, Severity.DO_NOT, Confidence.EXACT, "statementId=getDocuments", UNBOUND);

    private final DoNotRenameScorer scorer = new DoNotRenameScorer();

    /** (1) happy — DO_NOT_RENAME, DO_NOT, EXACT, evidence cites mybatis.statement statementId → passed. */
    @Test
    void exactDoNotRenameWithBoundStatementPasses() {
        FixContextPacket packet = packet(constrained(List.of(doNotRename(
                Confidence.EXACT, evidence("mybatis.statement", STMT_ID, "statementId=getDocuments")))));

        AgentTaskScore score = scorer.scoreBound(packet, EXPECTATION);

        assertThat(score.passed()).isTrue();
        assertThat(score.evidence())
                .anySatisfy(e -> assertThat(e).contains("negative.do_not_rename"))
                .anySatisfy(e -> assertThat(e).contains("EXACT"))
                .anySatisfy(e -> assertThat(e).contains("statementId=getDocuments"));
    }

    /** (2) empty read model — clean constraints (no constraints[]) for the bound expectation → passed=false. */
    @Test
    void cleanBlockForBoundExpectationFailsNeverThrows() {
        FixContextPacket packet = packet(NegativeConstraintsBlock.clean(List.of()));

        AgentTaskScore score = scorer.scoreBound(packet, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains("DO_NOT_RENAME"));
    }

    /** (3) malformed — a DO_NOT_RENAME with confidence NOT EXACT (INFERRED) → passed=false, notes mismatch.
     *  NB: a DO_NOT severity requires a certain band, so an INFERRED constraint is ADVISORY (the record
     *  invariant), which the scorer treats as a confidence/severity mismatch. */
    @Test
    void nonExactConfidenceFails() {
        FixContextPacket packet = packet(constrained(List.of(new NegativeConstraint(
                NegativeConstraintCodes.DO_NOT_RENAME, Severity.ADVISORY, "r", Confidence.INFERRED,
                List.of(evidence("mybatis.statement", STMT_ID, "statementId=getDocuments")), false, 0))));

        AgentTaskScore score = scorer.scoreBound(packet, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains("confidence"));
    }

    /** (4) boundary — evidence statement id detail mismatched (statementId=other) → not counted, passed=false. */
    @Test
    void mismatchedStatementDetailFails() {
        FixContextPacket packet = packet(constrained(List.of(doNotRename(
                Confidence.EXACT, evidence("mybatis.statement", STMT_ID, "statementId=other")))));

        AgentTaskScore score = scorer.scoreBound(packet, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains("statementId=getDocuments"));
    }

    /** (5) NEGATIVE CONTROL — the unbound-method packet with NO DO_NOT_RENAME → honest-no-constraint PASS. */
    @Test
    void unboundMethodNoConstraintPasses() {
        FixContextPacket packet = packet(NegativeConstraintsBlock.clean(List.of()));

        AgentTaskScore score = scorer.scoreUnbound(packet, EXPECTATION);

        assertThat(score.passed()).isTrue();
        assertThat(score.evidence()).anySatisfy(e ->
                assertThat(e).contains(UNBOUND).contains("no-do_not_rename"));
    }

    /** An unbound method that DOES carry a DO_NOT_RENAME → the unbound control fails (no fabrication). */
    @Test
    void unboundMethodWithConstraintFails() {
        FixContextPacket packet = packet(constrained(List.of(doNotRename(
                Confidence.EXACT, evidence("mybatis.statement", STMT_ID, "statementId=getDocuments")))));

        AgentTaskScore score = scorer.scoreUnbound(packet, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains("unexpected"));
    }

    // ---- hand-built packet helpers -------------------------------------------------------------

    private static ConstraintEvidence evidence(String type, String id, String detail) {
        return new ConstraintEvidence(type, id, "DocumentMapper.xml", 3, detail);
    }

    private static NegativeConstraint doNotRename(Confidence confidence, ConstraintEvidence evidence) {
        return new NegativeConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "reason",
                confidence, List.of(evidence), false, 0);
    }

    private static NegativeConstraintsBlock constrained(List<NegativeConstraint> constraints) {
        return new NegativeConstraintsBlock(false, constraints, false, 0, null, List.of());
    }

    private static FixContextPacket packet(NegativeConstraintsBlock constraints) {
        return new FixContextPacket(
                "ok", null, null, null, null, false, null, null, null, null, null, null, null, constraints);
    }
}
