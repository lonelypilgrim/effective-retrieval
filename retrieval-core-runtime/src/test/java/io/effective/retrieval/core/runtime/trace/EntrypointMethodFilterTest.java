package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.fixtures.TraceFixtures;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T014, FR-009, research.md Q3) — the {@code method} disambiguator: verb-first precedence;
 * all-verbs (empty httpMethods) matched by a verb with the all_verbs_match diagnostic; explicit {GET}
 * excluded by POST; {GET,POST} matched; non-verb token → handler-method-name filter; a filter that
 * removes all candidates → method_filter_removed_all, empty set, NOT an error.
 */
class EntrypointMethodFilterTest {

    @TempDir
    Path projectRoot;

    private RetrievalService service() {
        return TraceServiceTestSupport.indexed(projectRoot, TraceFixtures.springMultiEndpoint());
    }

    private static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }

    @Test
    void postFilterMatchesOnlyThePostOrdersEndpointAndReportsVerbInterpretation() {
        EntrypointTraceResult result = service().traceFromEntrypoint("/orders", "POST",
                RetrievalControls.defaults(), null);
        assertThat(result.candidates()).extracting(EntrypointCandidate::artifactId)
                .containsExactly("spring.endpoint:ordersPost");
        assertThat(codes(result.envelope().diagnostics()))
                .contains("entrypoint.method_filter_interpretation");
    }

    @Test
    void postFilterExcludesExplicitGetOnlyEndpoint() {
        // /users/list is GET-only; POST removes it -> filter removed all.
        EntrypointTraceResult result = service().traceFromEntrypoint("/users/list", "POST",
                RetrievalControls.defaults(), null);
        assertThat(result.candidates()).isEmpty();
        assertThat(codes(result.envelope().diagnostics())).contains("entrypoint.method_filter_removed_all");
    }

    @Test
    void allVerbsEndpointIsMatchedByAPostFilterWithAllVerbsMatchDiagnostic() {
        EntrypointTraceResult result = service().traceFromEntrypoint("/orders/all", "POST",
                RetrievalControls.defaults(), null);
        assertThat(result.candidates()).extracting(EntrypointCandidate::artifactId)
                .containsExactly("spring.endpoint:ordersAll");
        assertThat(codes(result.envelope().diagnostics())).contains("entrypoint.all_verbs_match");
    }

    @Test
    void nonVerbTokenIsInterpretedAsHandlerMethodNameFilter() {
        // method="create" is not a verb token -> handler-method-name filter; only O.create matches.
        EntrypointTraceResult result = service().traceFromEntrypoint("/orders", "create",
                RetrievalControls.defaults(), null);
        assertThat(result.candidates()).extracting(EntrypointCandidate::artifactId)
                .containsExactly("spring.endpoint:ordersPost");
        assertThat(codes(result.envelope().diagnostics()))
                .contains("entrypoint.method_filter_interpretation");
    }

    @Test
    void getVerbFilterMatchesOnlyTheGetDeclaringEndpointAtTheSameUrl() {
        // /orders has a {GET} endpoint and a {POST} endpoint; method="GET" keeps only the {GET} one.
        EntrypointTraceResult result = service().traceFromEntrypoint("/orders", "GET",
                RetrievalControls.defaults(), null);
        assertThat(result.candidates()).extracting(EntrypointCandidate::artifactId)
                .containsExactly("spring.endpoint:ordersGet");
        assertThat(codes(result.envelope().diagnostics()))
                .contains("entrypoint.method_filter_interpretation");
    }

    @Test
    void filterRemovingAllCandidatesReturnsEmptySetNotAnError() {
        EntrypointTraceResult result = service().traceFromEntrypoint("/users/list", "DELETE",
                RetrievalControls.defaults(), null);
        assertThat(result.candidates()).isEmpty();
        assertThat(codes(result.envelope().diagnostics())).contains("entrypoint.method_filter_removed_all");
    }
}
