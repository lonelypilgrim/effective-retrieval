package io.effective.retrieval.mcp.render;

import io.effective.retrieval.mcp.TraceToolTestSupport;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T037) — markdown/plain render the segments, honest-empty sections render WITH their
 * diagnostic, every hop renders producer/source/confidence; advisory hops are clearly marked.
 */
class TraceFromEntrypointRendererTest {

    @Test
    void markdownRendersSegmentsHopEvidenceAndDiagnostics() {
        String out = new TraceFromEntrypointRenderer(ResponseFormat.MARKDOWN)
                .render(TraceToolTestSupport.entrypointResult());

        assertThat(out).contains("# trace_from_entrypoint");
        assertThat(out).contains("## Candidates (1)");
        assertThat(out).contains("spring.endpoint:UsersController.get");
        assertThat(out).contains("handler: java.method:UsersController.get via [spring.endpoint.handled_by]");
        assertThat(out).contains("producer=spring-mvc");
        assertThat(out).contains("src/main/java/UsersController.java:21");
        // Honest-empty tables section renders with its diagnostic.
        assertThat(out).contains("## Tables (0)");
        assertThat(out).contains("(honestly empty)");
        assertThat(out).contains("entrypoint.no_persistence_hop");
    }

    @Test
    void plainFormatRendersWithoutEmoji() {
        String out = new TraceFromEntrypointRenderer(ResponseFormat.PLAIN)
                .render(TraceToolTestSupport.entrypointResult());
        assertThat(out).doesNotContain("💡");
    }
}
