package io.effective.retrieval.mcp.render;

import io.effective.retrieval.mcp.TraceToolTestSupport;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T037) — both table sections always render (each may be honestly empty WITH a diagnostic);
 * every hop renders producer/source/confidence; INFERRED/advisory hops clearly marked.
 */
class TraceFromTableRendererTest {

    @Test
    void markdownRendersBothSectionsHopEvidenceAndAdvisoryMarker() {
        String out = new TraceFromTableRenderer(ResponseFormat.MARKDOWN)
                .render(TraceToolTestSupport.tableResult());

        assertThat(out).contains("# trace_from_table");
        assertThat(out).contains("## Statement readers/writers (1)");
        assertThat(out).contains("[READ] mybatis.statement:OrderMapper.selectById via [table.read_by]");
        // INFERRED reader hop is marked advisory.
        assertThat(out).contains("INFERRED, advisory");
        assertThat(out).contains("mapper: java.interface:OrderMapper via [class.implements_statement]");
        assertThat(out).contains("## Entity/repository mappers (1)");
        assertThat(out).contains("jpa.entity:Order via [maps_to]");
        assertThat(out).contains("repository: springdata.repository:OrderRepository via [repository_for_entity]");
        // Best-effort tests honestly empty with the diagnostic.
        assertThat(out).contains("## Tests (0)");
        assertThat(out).contains("table.no_covering_tests");
    }
}
