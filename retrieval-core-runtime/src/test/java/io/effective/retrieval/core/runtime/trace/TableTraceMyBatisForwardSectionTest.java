package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.Access;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T025, FR-012(a), C2) — the MyBatis section is reached FORWARD via {@code linksFrom(table)}
 * ({@code table.read_by}/{@code table.written_by}, INFERRED/advisory), each statement resolves to its
 * mapper TYPE via REVERSE {@code class.implements_statement} (EXACT), NO statement→method hop is asserted,
 * and the JPA section is present-and-honestly-empty for a MyBatis-only table. {@code access} is derived
 * from the link type.
 */
class TableTraceMyBatisForwardSectionTest {

    @TempDir
    Path projectRoot;

    @Test
    void myBatisSectionReachedForwardWithMapperTypeAndAccessAndJpaEmpty() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.myBatisOnly());

        TableTraceResult result = service.traceFromTable("users", RetrievalControls.defaults(), null);

        assertThat(result.statementReadersWriters()).hasSize(1);
        StatementReaderWriter row = result.statementReadersWriters().get(0);

        // Reached FORWARD via table.read_by (INFERRED, advisory).
        assertThat(row.statement().artifactId()).isEqualTo("mybatis.statement:UserMapper.selectById");
        assertThat(row.statement().linkType()).isEqualTo("table.read_by");
        assertThat(row.statement().confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(row.statement().advisory()).isTrue();
        assertThat(row.access()).isEqualTo(Access.READ);

        // The mapper TYPE is reached via REVERSE class.implements_statement (EXACT) — a TYPE, not a method.
        assertThat(row.mapperType()).isNotNull();
        assertThat(row.mapperType().artifactId()).isEqualTo("java.interface:UserMapper");
        assertThat(row.mapperType().kind()).isEqualTo("java.interface");
        assertThat(row.mapperType().linkType()).isEqualTo("class.implements_statement");
        assertThat(row.mapperType().confidence()).isEqualTo(Confidence.EXACT);

        // The JPA section is present-and-honestly-empty for a MyBatis-only table.
        assertThat(result.entityRepositoryMappers()).isEmpty();
    }

    @Test
    void writeAccessIsDerivedFromTableWrittenBy() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.myBatisJpaCombined());
        TableTraceResult result = service.traceFromTable("orders", RetrievalControls.defaults(), null);

        // Ordered by (access, statement.id): READ before WRITE.
        assertThat(result.statementReadersWriters()).extracting(StatementReaderWriter::access)
                .containsExactly(Access.READ, Access.WRITE);
        StatementReaderWriter writer = result.statementReadersWriters().stream()
                .filter(r -> r.access() == Access.WRITE).findFirst().orElseThrow();
        assertThat(writer.statement().linkType()).isEqualTo("table.written_by");
        assertThat(writer.statement().artifactId()).isEqualTo("mybatis.statement:OrderMapper.insert");
    }
}
