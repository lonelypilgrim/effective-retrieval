package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.Access;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T-j, FR-018) — the MyBatis section orders rows by (access, statement.artifactId): with two
 * READ statements and two WRITE statements (intra-access id ties), the exact emitted order is the two
 * READ rows id-sorted, then the two WRITE rows id-sorted — deterministic and total.
 */
class MyBatisAccessTieOrderingTest {

    @TempDir
    Path projectRoot;

    @Test
    void twoReadersAndTwoWritersAreOrderedByAccessThenId() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.myBatisAccessTie());

        TableTraceResult result = service.traceFromTable("ledger", RetrievalControls.defaults(), null);

        List<StatementReaderWriter> rows = result.statementReadersWriters();
        assertThat(rows).hasSize(4);
        // READ rows precede WRITE rows; within each access, statements are id-sorted (selectA<selectB,
        // insertA<insertB).
        assertThat(rows).extracting(r -> r.access().name() + "|" + r.statement().artifactId())
                .containsExactly(
                        "READ|mybatis.statement:LedgerMapper.selectA",
                        "READ|mybatis.statement:LedgerMapper.selectB",
                        "WRITE|mybatis.statement:LedgerMapper.insertA",
                        "WRITE|mybatis.statement:LedgerMapper.insertB");
        assertThat(rows.get(0).access()).isEqualTo(Access.READ);
        assertThat(rows.get(3).access()).isEqualTo(Access.WRITE);
    }
}
