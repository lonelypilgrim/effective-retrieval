package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T027, SC-003 combined) — on the combined fixture BOTH sections are non-empty and clearly
 * distinguished, with confidence labelled per-producer; exact per-section id sets and counts.
 */
class TraceFromTableCombinedTest {

    @TempDir
    Path projectRoot;

    @Test
    void bothSectionsNonEmptyAndClearlyDistinguishedWithExactCounts() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.myBatisJpaCombined());

        TableTraceResult result = service.traceFromTable("orders", RetrievalControls.defaults(), null);

        // MyBatis section: exactly two statements (a reader + a writer), each with its mapper TYPE.
        assertThat(result.statementReadersWriters()).extracting(r -> r.statement().artifactId())
                .containsExactly("mybatis.statement:OrderMapper.selectById",
                        "mybatis.statement:OrderMapper.insert");
        assertThat(result.statementReadersWriters()).allSatisfy(row -> {
            assertThat(row.statement().confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(row.mapperType().artifactId()).isEqualTo("java.interface:OrderMapper");
            assertThat(row.mapperType().confidence()).isEqualTo(Confidence.EXACT);
        });

        // JPA section: exactly one entity + repository.
        assertThat(result.entityRepositoryMappers()).hasSize(1);
        EntityRepositoryMapper mapper = result.entityRepositoryMappers().get(0);
        assertThat(mapper.entity().artifactId()).isEqualTo("jpa.entity:Order");
        assertThat(mapper.entity().confidence()).isEqualTo(Confidence.EXACT);
        assertThat(mapper.repository().artifactId()).isEqualTo("springdata.repository:OrderRepository");
        assertThat(mapper.repository().confidence()).isEqualTo(Confidence.EXACT);
    }
}
