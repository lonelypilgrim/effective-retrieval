package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import org.junit.jupiter.api.Test;

class TracePathRendererTest {

    @Test
    void markdownRendersHeaderArrowChainAndLinkTypes() {
        // hops is N node-indexed exactly as RetrievalService.traceHops produces it:
        // hops[0] is the ENTRY node (linkType ""), hops[j] is node[j] with its incoming-edge type.
        RetrievalService.TracePathResult result = new RetrievalService.TracePathResult(
                "FRESH",
                List.of(List.of("struts.action:save", "spring.bean:saveAction", "mybatis.statement:insert")),
                List.of(
                        new RetrievalService.TraceHop("struts.action:save", "src/struts.xml:L8", "", ""),
                        new RetrievalService.TraceHop("spring.bean:saveAction", "src/save.xml:L1",
                                "bean.backs_action", "from action mapping"),
                        new RetrievalService.TraceHop("mybatis.statement:insert", "src/Insert.xml:L5",
                                "calls", "DAO call")),
                List.of());

        String md = new TracePathRenderer(ResponseFormat.MARKDOWN).render(result);

        assertThat(md).contains("# trace_path — freshness=FRESH — 1 path(s)");
        assertThat(md).contains("## Path 1 (3 nodes)");
        assertThat(md).contains("- struts.action:save");
        // Each node renders its OWN incoming-edge label (no off-by-one shift).
        assertThat(md).contains("→ [bean.backs_action] spring.bean:saveAction");
        assertThat(md).contains("→ [calls] mybatis.statement:insert");
        // The entry node must NOT render an empty "[]" label for the first hop.
        assertThat(md).doesNotContain("→ [] spring.bean:saveAction");
    }

    @Test
    void plainSubstitutesAsciiArrows() {
        RetrievalService.TracePathResult result = new RetrievalService.TracePathResult(
                "FRESH",
                List.of(List.of("a:1", "a:2")),
                List.of(new RetrievalService.TraceHop("a:1", "src/Entry.java:L1", "", ""),
                        new RetrievalService.TraceHop("a:2", "src/A.java:L1", "calls", "reason")),
                List.of());

        String plain = new TracePathRenderer(ResponseFormat.PLAIN).render(result);

        assertThat(plain).contains("-> [calls] a:2");
        assertThat(plain).doesNotContain("→");
    }

    @Test
    void emptyResultEmitsNoPathBannerAndDiagnostics() {
        RetrievalService.TracePathResult result = new RetrievalService.TracePathResult(
                "FRESH", List.of(), List.of(), List.of("trace_path.no_route_found"));

        String md = new TracePathRenderer(ResponseFormat.MARKDOWN).render(result);

        assertThat(md).contains("🔴 No path found between the given artifacts");
        assertThat(md).contains("## Diagnostics").contains("trace_path.no_route_found");
    }
}
