package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphQueryDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.Direction;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphNodeRef;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryResult;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 204 — diagnostic-role + node-filter coverage. Proves: (a) every payload/reject diagnostic is
 * stamped with the {@code core-runtime} producer and a valid {@code graph_query.*} code; (b) the reject
 * codes are ERROR-severity while truncated/clamped/no_results are INFO/WARN payload diagnostics (never the
 * reject envelope at the service layer); (c) conjunctive {@code where={kind,module}} filtering and
 * direction interplay narrow the node set exactly.
 */
class GraphQueryDiagnosticRoleAndFilterTest {

    private static final String ALPHA = "java.class:com.acme.Alpha";
    private static final String A1 = "java.method:com.acme.Alpha#a1()";
    private static final String A2 = "java.method:com.acme.Alpha#a2()";
    private static final String B1 = "java.method:com.acme.Beta#b1()";
    private static final String B2 = "java.method:com.acme.Beta#b2()";
    private static final String G1 = "java.method:com.acme.Gamma#g1()";

    @Test
    void everyServiceDiagnosticIsStampedWithCoreRuntimeProducerAndAValidCode(@TempDir Path root)
            throws IOException {
        RetrievalService service = index(root);
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 1000, Map.of(), null, 2, 10_000));
        assertThat(result.diagnostics()).isNotEmpty();
        assertThat(result.diagnostics()).allSatisfy(d -> {
            assertThat(d.producer()).isEqualTo(GraphQueryDiagnosticCodes.PRODUCER);
            assertThat(GraphQueryDiagnosticCodes.all()).contains(d.code());
            assertThat(d.generationId()).isNotBlank();
        });
    }

    @Test
    void payloadDiagnosticsAreInfoOrWarnAndRejectDiagnosticsAreError(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);

        // clamp (INFO) + truncated (WARN) on a successful response.
        GraphQueryResult success = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 1000, Map.of(), null, 2, 10_000));
        assertThat(severity(success, GraphQueryDiagnosticCodes.CLAMPED)).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(severity(success, GraphQueryDiagnosticCodes.TRUNCATED)).isEqualTo(DiagnosticSeverity.WARN);

        // no_results (INFO) honest zero.
        GraphQueryResult zero = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("declares"), Direction.OUTGOING, 8, Map.of(), null, 50, 10_000));
        assertThat(severity(zero, GraphQueryDiagnosticCodes.NO_RESULTS)).isEqualTo(DiagnosticSeverity.INFO);

        // reject (ERROR) — undeclared edge type.
        GraphQueryResult reject = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("nope_edge"), Direction.OUTGOING, 8, Map.of(), null, 50, 10_000));
        assertThat(severity(reject, GraphQueryDiagnosticCodes.UNDECLARED_EDGE_TYPE))
                .isEqualTo(DiagnosticSeverity.ERROR);
    }

    @Test
    void conjunctiveWhereKindAndModuleNarrowsToNodesMatchingBoth(@TempDir Path root) throws IOException {
        RetrievalService service = index(root);
        // From a1 via calls, where kind=java.method AND module=root → all 4 reachable methods (all root).
        GraphQueryResult both = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8,
                Map.of("kind", "java.method", "module", "root"), null, 50, 10_000));
        assertThat(ids(both)).containsExactly(A2, B1, B2, G1);

        // Same but module mismatches → conjunctive filter yields honest zero.
        GraphQueryResult none = service.queryGraph(new GraphQueryRequest(
                A1, Set.of("calls"), Direction.OUTGOING, 8,
                Map.of("kind", "java.method", "module", "other"), null, 50, 10_000));
        assertThat(none.nodes()).isEmpty();
        assertThat(none.diagnostics()).extracting(Diagnostic::code)
                .contains(GraphQueryDiagnosticCodes.NO_RESULTS);
    }

    @Test
    void incomingFromGammaClassViaCallsWalksTheClassCallChainBackwards(@TempDir Path root)
            throws IOException {
        RetrievalService service = index(root);
        // Class call chain (from the `new X()` field inits): Alpha class → Beta class → Gamma class.
        // Incoming from Gamma reaches Beta (d1) then Alpha (d2).
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                "java.class:com.acme.Gamma", Set.of("calls"), Direction.INCOMING, 8, Map.of(),
                null, 50, 10_000));
        assertThat(ids(result)).containsExactly("java.class:com.acme.Beta", ALPHA);
    }

    @Test
    void whereKindClassFromAlphaViaCallsOutgoingMatchesOnlyTheClassNode(@TempDir Path root)
            throws IOException {
        RetrievalService service = index(root);
        // Alpha class calls Beta class (field init). where kind=java.class narrows to {Beta}.
        GraphQueryResult result = service.queryGraph(new GraphQueryRequest(
                ALPHA, Set.of("calls"), Direction.OUTGOING, 8, Map.of("kind", "java.class"),
                null, 50, 10_000));
        assertThat(ids(result)).containsExactly("java.class:com.acme.Beta", "java.class:com.acme.Gamma");
    }

    // ===== helpers =====

    private static RetrievalService index(Path root) throws IOException {
        GraphQueryFixture.write(root);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(root);
        service.indexProject(root);
        return service;
    }

    private static List<String> ids(GraphQueryResult result) {
        return result.nodes().stream().map(GraphNodeRef::artifactId).toList();
    }

    private static DiagnosticSeverity severity(GraphQueryResult result, String code) {
        return result.diagnostics().stream().filter(d -> code.equals(d.code())).findFirst()
                .map(Diagnostic::severity)
                .orElseThrow(() -> new AssertionError("missing diagnostic " + code));
    }
}
