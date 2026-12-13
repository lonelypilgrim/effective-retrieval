package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T-f, FR-008) — a {@code web.mapping} that matches the URL but has NO {@code routes_to}
 * (hence no reachable {@code web.handled_by} handler) resolves the candidate but reaches no handler: the
 * candidate is listed resolved-but-unhandled (null handler, an unresolved reason) and the
 * {@code entrypoint.unresolved_handler} diagnostic is emitted — never a fabricated handler.
 */
class WebMappingUnhandledTest {

    @TempDir
    Path projectRoot;

    @Test
    void webMappingMissingRoutesToIsResolvedButUnhandledWithNoFabricatedHandler() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.webXmlUnhandled());

        EntrypointTraceResult result = service.traceFromEntrypoint("/orphan/report", null,
                RetrievalControls.defaults(), null);

        assertThat(result.candidates()).extracting(EntrypointCandidate::artifactId)
                .containsExactly("web.mapping:orphan");
        EntrypointCandidate candidate = result.candidates().get(0);
        assertThat(candidate.handler()).isNull();
        assertThat(candidate.unresolvedReason()).isEqualTo("Entrypoint resolved but no handler link found.");
        assertThat(result.envelope().diagnostics()).extracting(Diagnostic::code)
                .contains("entrypoint.unresolved_handler");
        // No downstream/tables/tests can be expanded from an unhandled candidate.
        assertThat(result.downstreamCalls()).isEmpty();
        assertThat(result.tables()).isEmpty();
        assertThat(result.tests()).isEmpty();
    }
}
