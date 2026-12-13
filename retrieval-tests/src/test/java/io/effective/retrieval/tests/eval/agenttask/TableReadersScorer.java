package io.effective.retrieval.tests.eval.agenttask;

import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.Access;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.TableReadersExpectation;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 170 — row {@code trace.tableToReaders} (US5/FR-010). Pure, side-effect-free scorer that
 * measures table-first navigation reach over a SERVED {@link TableTraceResult} (the forward
 * {@code statementReadersWriters()} MyBatis section ONLY; the JPA {@code entityRepositoryMappers}
 * reverse section is a noted deferred gap):
 *
 * <ul>
 *   <li>{@link #scoreBound} — recovers the reader (expected statement id, {@code Access.READ}, reached
 *       via {@code table.read_by}) and the writer (expected statement id, {@code Access.WRITE}, reached
 *       via {@code table.written_by}); recall = recovered ÷ known 2. A hop with the wrong access or
 *       link type is NOT counted.</li>
 *   <li>{@link #scoreUnbound} — for an unbound table, asserts {@code statementReadersWriters()} is empty
 *       (honest zero-reach; no fabricated hops).</li>
 * </ul>
 *
 * <p>Evidence cites each recovered hop's statement id + access + link type.
 */
public final class TableReadersScorer {

    public AgentTaskScore scoreBound(TableTraceResult result, TableReadersExpectation expectation) {
        List<StatementReaderWriter> rows = result == null ? List.of() : result.statementReadersWriters();
        List<String> evidence = new ArrayList<>();
        List<String> missing = new ArrayList<>();

        boolean readerFound = matches(rows, expectation.readerStatementId(), expectation.readerAccess(),
                "table.read_by");
        boolean writerFound = matches(rows, expectation.writerStatementId(), expectation.writerAccess(),
                "table.written_by");

        if (readerFound) {
            evidence.add("reader=" + expectation.readerStatementId() + "|access=" + expectation.readerAccess()
                    + "|linkType=table.read_by");
        } else {
            missing.add("reader=" + expectation.readerStatementId() + "(access=" + expectation.readerAccess()
                    + ", linkType=table.read_by)");
        }
        if (writerFound) {
            evidence.add("writer=" + expectation.writerStatementId() + "|access=" + expectation.writerAccess()
                    + "|linkType=table.written_by");
        } else {
            missing.add("writer=" + expectation.writerStatementId() + "(access=" + expectation.writerAccess()
                    + ", linkType=table.written_by)");
        }

        int recovered = (readerFound ? 1 : 0) + (writerFound ? 1 : 0);
        double recall = recovered / 2.0;
        boolean passed = recovered == 2 && missing.isEmpty();
        return new AgentTaskScore("trace.tableToReaders", passed, recall, evidence, missing);
    }

    public AgentTaskScore scoreUnbound(TableTraceResult result, TableReadersExpectation expectation) {
        List<StatementReaderWriter> rows = result == null ? List.of() : result.statementReadersWriters();
        if (rows.isEmpty()) {
            return new AgentTaskScore("trace.tableToReaders.unbound", true, 1.0,
                    List.of("unboundTable=" + expectation.unboundTableControl() + "|honest-zero-reach"),
                    List.of());
        }
        List<String> fabricated = rows.stream().map(r -> r.statement().artifactId()).toList();
        return new AgentTaskScore("trace.tableToReaders.unbound", false, 0.0,
                List.of("unboundTable=" + expectation.unboundTableControl()),
                List.of("fabricated-hops=" + fabricated));
    }

    private static boolean matches(List<StatementReaderWriter> rows, String statementId, Access access,
                                   String linkType) {
        return rows.stream().anyMatch(r ->
                statementId.equals(r.statement().artifactId())
                        && r.access() == access
                        && linkType.equals(r.statement().linkType()));
    }
}
