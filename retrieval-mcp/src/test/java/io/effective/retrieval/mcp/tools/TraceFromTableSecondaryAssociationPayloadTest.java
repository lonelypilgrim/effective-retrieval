package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import io.effective.retrieval.mcp.TraceToolTestSupport;
import io.effective.retrieval.mcp.render.ResponseFormat;
import io.effective.retrieval.mcp.render.TraceFromTableRenderer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 447 (GPH-16, FR-002/FR-004): the omission counts reach the JSON payload (MCP and CLI share
 * {@link TraceFromTableTool#toPayload}) and both text renderings, and ONLY when non-zero -- a row without
 * omissions keeps exactly its pre-447 key set, so existing payload bytes do not move.
 */
class TraceFromTableSecondaryAssociationPayloadTest {

    /** The shared fixture result with counts set on its two rows. */
    private static TableTraceResult withCounts(int mapperTypes, int repositories) {
        TableTraceResult base = TraceToolTestSupport.tableResult();
        StatementReaderWriter reader = base.statementReadersWriters().get(0);
        EntityRepositoryMapper mapper = base.entityRepositoryMappers().get(0);
        return new TableTraceResult(base.envelope(),
                List.of(new StatementReaderWriter(reader.statement(), reader.access(), reader.mapperType(),
                        mapperTypes)),
                List.of(new EntityRepositoryMapper(mapper.entity(), mapper.repository(), repositories)),
                base.tests());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> row(Map<String, Object> payload, String section) {
        return ((List<Map<String, Object>>) payload.get(section)).get(0);
    }

    @Test
    void nonZeroCountsAreWrittenRightAfterTheSelectedAssociation() {
        Map<String, Object> payload = TraceFromTableTool.toPayload(withCounts(1, 2));

        assertThat(row(payload, "statementReadersWriters").keySet())
                .containsExactly("statement", "access", "mapperType", "omittedMapperTypes");
        assertThat(row(payload, "statementReadersWriters").get("omittedMapperTypes")).isEqualTo(1);
        assertThat(row(payload, "entityRepositoryMappers").keySet())
                .containsExactly("entity", "repository", "omittedRepositories");
        assertThat(row(payload, "entityRepositoryMappers").get("omittedRepositories")).isEqualTo(2);
    }

    @Test
    void zeroCountsLeaveThePre447KeySet() {
        Map<String, Object> payload = TraceFromTableTool.toPayload(TraceToolTestSupport.tableResult());

        assertThat(row(payload, "statementReadersWriters").keySet())
                .containsExactly("statement", "access", "mapperType");
        assertThat(row(payload, "entityRepositoryMappers").keySet()).containsExactly("entity", "repository");
    }

    @Test
    void bothTextRenderingsNameTheOmission() {
        for (ResponseFormat format : List.of(ResponseFormat.MARKDOWN, ResponseFormat.PLAIN)) {
            String rendered = new TraceFromTableRenderer(format).render(withCounts(1, 2));

            assertThat(rendered).contains("(+1 more mapper type(s) not listed)")
                    .contains("(+2 more repository(ies) not listed)");
        }
    }

    @Test
    void zeroCountsRenderAsBefore() {
        for (ResponseFormat format : List.of(ResponseFormat.MARKDOWN, ResponseFormat.PLAIN)) {
            TraceFromTableRenderer renderer = new TraceFromTableRenderer(format);
            String rendered = renderer.render(TraceToolTestSupport.tableResult());

            assertThat(rendered).doesNotContain("more mapper type").doesNotContain("more repositor");
            // Diff-gate fold (Opus): a result rebuilt with explicit zero counts renders byte-identically
            // to the delegating-constructor result, so N = 0 leaves the pre-447 text untouched.
            assertThat(renderer.render(withCounts(0, 0))).isEqualTo(rendered);
        }
    }
}
