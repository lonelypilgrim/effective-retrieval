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
 * Feature 169 (T-k, FR-009 / Edge: verb-vs-method-name collision) — a handler literally named {@code get}
 * traced with {@code method="get"}: the VERB interpretation wins (verb-token-first precedence), so the
 * filter matches on the endpoint's {GET} httpMethods set, and the applied-interpretation diagnostic
 * reports the verb reading explicitly.
 */
class MethodFilterVerbCollisionDiagnosticTest {

    @TempDir
    Path projectRoot;

    @Test
    void getNamedHandlerWithMethodGetIsInterpretedAsTheHttpVerbAndReported() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.handlerNamedGet());

        EntrypointTraceResult result = service.traceFromEntrypoint("/items", "get",
                RetrievalControls.defaults(), null);

        // The endpoint declares {GET}; the verb reading matches it (a method-NAME reading on the handler
        // "get" would ALSO match here, but precedence picks the verb — proven by the diagnostic text).
        assertThat(result.candidates()).extracting(EntrypointCandidate::artifactId)
                .containsExactly("spring.endpoint:ItemController.get");
        Diagnostic interpretation = result.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.method_filter_interpretation"))
                .findFirst().orElseThrow();
        // Verb interpretation reported (NOT the handler-method-name reading).
        assertThat(interpretation.message()).contains("HTTP verb filter");
        assertThat(interpretation.message()).doesNotContain("handler-method-name");
    }
}
