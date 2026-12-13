package io.effective.retrieval.tests.eval.agenttask;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.Access;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.TableReadersExpectation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 170 (T020/US5) — unit coverage for {@link TableReadersScorer} over hand-built
 * {@link TableTraceResult} records (FR-010). Recovers {reader via table.read_by/READ, writer via
 * table.written_by/WRITE}; recall = recovered ÷ 2. The scorer has a {@code scoreBound} mode and a
 * {@code scoreUnbound} honest-zero-reach mode. ≥5 distinct cases.
 */
class TableReadersScorerTest {

    private static final String READER = "mybatis.statement:com.example.chain.DocumentDao.getDocuments";
    private static final String WRITER = "mybatis.statement:com.example.chain.DocumentDao.markRead";
    private static final TableReadersExpectation EXPECTATION = new TableReadersExpectation(
            "DOCUMENT", READER, Access.READ, WRITER, Access.WRITE, "NO_SUCH_TABLE");

    private final TableReadersScorer scorer = new TableReadersScorer();

    /** (1) happy — both hops present, correct access + link type → recall 1.0, passed, cites each hop. */
    @Test
    void bothHopsPresentRecallOnePasses() {
        TableTraceResult result = result(List.of(
                row(READER, "table.read_by", Access.READ),
                row(WRITER, "table.written_by", Access.WRITE)));

        AgentTaskScore score = scorer.scoreBound(result, EXPECTATION);

        assertThat(score.passed()).isTrue();
        assertThat(score.score()).isEqualTo(1.0);
        assertThat(score.evidence())
                .anySatisfy(e -> assertThat(e).contains(READER).contains("READ").contains("table.read_by"))
                .anySatisfy(e -> assertThat(e).contains(WRITER).contains("WRITE").contains("table.written_by"));
    }

    /** (2) empty read model — no readers/writers for a bound expectation → recall 0, passed=false, no throw. */
    @Test
    void emptyResultForBoundExpectationFails() {
        AgentTaskScore score = scorer.scoreBound(result(List.of()), EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.score()).isEqualTo(0.0);
        assertThat(score.missing()).hasSize(2);
    }

    /** (3) malformed — a reader hop with WRONG access (WRITE instead of READ) → not counted, passed=false. */
    @Test
    void readerWithWrongAccessNotCounted() {
        TableTraceResult result = result(List.of(
                row(READER, "table.read_by", Access.WRITE), // wrong access
                row(WRITER, "table.written_by", Access.WRITE)));

        AgentTaskScore score = scorer.scoreBound(result, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.score()).isEqualTo(0.5);
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains(READER));
    }

    /** (4) boundary — only the reader present (writer missing) → recall 0.5, passed=false, names absent writer. */
    @Test
    void onlyReaderHalfRecall() {
        TableTraceResult result = result(List.of(row(READER, "table.read_by", Access.READ)));

        AgentTaskScore score = scorer.scoreBound(result, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.score()).isEqualTo(0.5);
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains(WRITER));
    }

    /** (5) NEGATIVE CONTROL — unbound table with EMPTY statementReadersWriters → honest zero-reach PASS. */
    @Test
    void unboundTableHonestZeroReachPasses() {
        AgentTaskScore score = scorer.scoreUnbound(result(List.of()), EXPECTATION);

        assertThat(score.passed()).isTrue();
        assertThat(score.evidence()).anySatisfy(e ->
                assertThat(e).contains("NO_SUCH_TABLE").contains("honest-zero-reach"));
    }

    /** Unbound table that DOES fabricate a hop → the unbound control fails (no fabricated hops). */
    @Test
    void unboundTableWithFabricatedHopFails() {
        TableTraceResult result = result(List.of(row(READER, "table.read_by", Access.READ)));

        AgentTaskScore score = scorer.scoreUnbound(result, EXPECTATION);

        assertThat(score.passed()).isFalse();
        assertThat(score.missing()).anySatisfy(m -> assertThat(m).contains("fabricated"));
    }

    // ---- hand-built result helpers -------------------------------------------------------------

    private static StatementReaderWriter row(String statementId, String linkType, Access access) {
        TraceHop statement = new TraceHop(statementId, "mybatis.statement", linkType, "mybatis",
                "src/main/resources/mappers/DocumentMapper.xml", 1, null, "bound", Confidence.INFERRED);
        TraceHop mapperType = new TraceHop("java.class:com.example.chain.DocumentDao", "java.class",
                "class.implements_statement", "mybatis", "DocumentDao.java", 1, null, "decl", Confidence.EXACT);
        return new StatementReaderWriter(statement, access, mapperType);
    }

    private static TableTraceResult result(List<StatementReaderWriter> rows) {
        return new TableTraceResult(null, rows, List.of(), List.of());
    }
}
