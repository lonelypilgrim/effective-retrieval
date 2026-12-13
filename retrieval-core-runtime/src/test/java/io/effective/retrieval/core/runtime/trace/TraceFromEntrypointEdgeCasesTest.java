package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Confidence;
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
 * Feature 169 (T018, edge/boundary) — resolved-but-unhandled, no-match, class-only handler INFERRED,
 * no-downstream honest-empty, and a maxDepth below the mapper hop. Honest emptiness + structured
 * diagnostics, never an error or a fabricated target.
 */
class TraceFromEntrypointEdgeCasesTest {

    @TempDir
    Path projectRoot;

    private static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }

    @Test
    void resolvedButUnhandledEntrypointEmitsUnresolvedHandlerNoFabricatedTarget() {
        // An endpoint with NO handled_by link.
        TraceFixtures.Fixture fixture = new TraceFixtures.Fixture(List.of(
                TraceFixtures.art("spring.endpoint:orphan", "spring.endpoint", "GET /orphan",
                        "com.x.Orphan#g", "src/main/java/Orphan.java", 5,
                        java.util.Map.of("urlPatterns", List.of("/orphan"), "httpMethods", List.of("GET")))),
                List.of());
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, fixture);

        EntrypointTraceResult result = service.traceFromEntrypoint("/orphan", null,
                RetrievalControls.defaults(), null);

        assertThat(result.candidates()).hasSize(1);
        EntrypointCandidate candidate = result.candidates().get(0);
        assertThat(candidate.handler()).isNull();
        assertThat(candidate.unresolvedReason()).isNotBlank();
        assertThat(codes(result.envelope().diagnostics())).contains("entrypoint.unresolved_handler");
        assertThat(result.downstreamCalls()).isEmpty();
        assertThat(result.tables()).isEmpty();
    }

    @Test
    void entrypointMatchingNothingReturnsEmptyCandidatesAndNoMatchDiagnostic() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.springMyBatisUsers());

        EntrypointTraceResult result = service.traceFromEntrypoint("/does/not/exist", null,
                RetrievalControls.defaults(), null);

        assertThat(result.candidates()).isEmpty();
        assertThat(codes(result.envelope().diagnostics())).contains("entrypoint.no_match");
    }

    @Test
    void classOnlyHandledByYieldsInferredHandlerHopNotExact() {
        // A spring.endpoint whose handled_by resolves only to a java.class -> INFERRED class fallback.
        TraceFixtures.Fixture fixture = new TraceFixtures.Fixture(List.of(
                TraceFixtures.art("spring.endpoint:classOnly", "spring.endpoint", "GET /co",
                        "com.x.Co#h", "src/main/java/Co.java", 5,
                        java.util.Map.of("urlPatterns", List.of("/co"), "httpMethods", List.of("GET"))),
                TraceFixtures.art("java.class:Co", "java.class", "Co", "com.x.Co",
                        "src/main/java/Co.java", 1, java.util.Map.of())),
                List.of(TraceFixtures.link("spring.endpoint:classOnly", "java.class:Co",
                        "spring.endpoint.handled_by", Confidence.INFERRED, "spring-mvc")));
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, fixture);

        EntrypointTraceResult result = service.traceFromEntrypoint("/co", null,
                RetrievalControls.defaults(), null);

        EntrypointCandidate candidate = result.candidates().get(0);
        assertThat(candidate.handler()).isNotNull();
        assertThat(candidate.handler().artifactId()).isEqualTo("java.class:Co");
        assertThat(candidate.handler().confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(candidate.handler().advisory()).isTrue();
    }

    @Test
    void handlerWithNoDownstreamCallsYieldsHonestlyEmptyDownstreamAndTables() {
        TraceFixtures.Fixture fixture = new TraceFixtures.Fixture(List.of(
                TraceFixtures.art("spring.endpoint:leaf", "spring.endpoint", "GET /leaf",
                        "com.x.Leaf#h", "src/main/java/Leaf.java", 5,
                        java.util.Map.of("urlPatterns", List.of("/leaf"), "httpMethods", List.of("GET"))),
                TraceFixtures.art("java.method:Leaf.h", "java.method", "h", "com.x.Leaf#h",
                        "src/main/java/Leaf.java", 6, java.util.Map.of())),
                List.of(TraceFixtures.link("spring.endpoint:leaf", "java.method:Leaf.h",
                        "spring.endpoint.handled_by", Confidence.EXACT, "spring-mvc")));
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot, fixture);

        EntrypointTraceResult result = service.traceFromEntrypoint("/leaf", null,
                RetrievalControls.defaults(), null);

        assertThat(result.downstreamCalls()).isEmpty();
        assertThat(result.tables()).isEmpty();
        // The leaf handler has no linked tests -> the honest-empty tests tail is reported, symmetric with
        // the table side's table.section_empty contract (no covering tests fabricated).
        assertThat(result.tests()).isEmpty();
        assertThat(codes(result.envelope().diagnostics()))
                .contains("entrypoint.no_persistence_hop", "entrypoint.no_covering_tests");
    }

    @Test
    void maxDepthBelowMapperMethodTruncatesDownstreamAndKeepsTablesEmpty() {
        RetrievalService service = TraceServiceTestSupport.indexed(projectRoot,
                TraceFixtures.springMyBatisUsers());
        RetrievalControls shallow = RetrievalControls.defaults();
        // maxDepth=1 reaches only the first downstream hop (UserService.find), not the mapper method.
        RetrievalControls depthOne = new RetrievalControls(shallow.minScore(), shallow.maxResults(),
                shallow.maxResponseSize(), shallow.maxHops(), 1, shallow.bm25MaxCandidates(),
                shallow.includeLowConfidence(), java.util.Set.of(), java.util.Set.of());

        EntrypointTraceResult result = service.traceFromEntrypoint("/users/{id}", null, depthOne, null);

        assertThat(result.downstreamCalls()).extracting(TraceHop::artifactId)
                .containsExactly("java.method:UserService.find");
        assertThat(result.downstreamCalls()).extracting(TraceHop::artifactId)
                .doesNotContain("java.method:UserMapper.selectById");
        assertThat(result.tables()).isEmpty();
    }
}
