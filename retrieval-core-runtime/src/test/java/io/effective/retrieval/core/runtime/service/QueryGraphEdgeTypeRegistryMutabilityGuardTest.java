package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphQueryDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.RetrievalService.Direction;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphNodeRef;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService.GraphQueryResult;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 329 FR-010 — {@code edgeTypeRegistry} must be read on every {@code queryGraph} call, never
 * captured when the collaborator is built.
 *
 * <h2>Why this guard is only meaningful because the collaborator is cached</h2>
 *
 * {@code RetrievalService} holds {@code GraphQueryReadModel} in a lazy {@code volatile} field, as it
 * does for the four collaborators before it. That is what makes a construction capture a real
 * hazard — and what makes this guard able to detect one. If the collaborator were constructed fresh
 * on every call instead, a construction capture and a per-call read would be
 * <b>indistinguishable</b>, this guard would pass under both implementations, and it would be
 * certifying its own null. That failure mode has occurred three times in this project (features 318,
 * 320, 327), which is why the mutation below happens <b>between</b> two {@code queryGraph} calls
 * rather than before the first.
 *
 * <p>If a future change makes the collaborator per-call, delete this guard rather than leave it
 * green.
 *
 * <h2>Both directions, deliberately</h2>
 *
 * A one-way test cannot distinguish "reads per call" from "refreshes once and sticks". Accept →
 * reject and reject → accept are both asserted, and each direction's delta is the presence or
 * absence of a named ERROR code rather than a count or a non-null check.
 *
 * <p>Both registries are non-null on purpose: a null registry skips validation entirely
 * ({@code GraphQueryReadModel.java:129}), which would conflate "skipped" with "read per call".
 */
class QueryGraphEdgeTypeRegistryMutabilityGuardTest {

    @TempDir
    Path parent;

    private static GraphQueryRequest callsQuery() {
        // edgeTypes must be NON-EMPTY: an empty set skips the registry check at
        // GraphQueryReadModel.java:129.
        return new GraphQueryRequest(QueryGraphGolden329Fixture.START, Set.of("calls"),
                Direction.OUTGOING, 3, Map.of(), null, 50, 10_000);
    }

    private static boolean rejectsUndeclaredEdge(GraphQueryResult result) {
        return result.diagnostics().stream()
                .map(Diagnostic::code)
                .anyMatch(GraphQueryDiagnosticCodes.UNDECLARED_EDGE_TYPE::equals);
    }

    @Test
    void aRegistrySwappedInBetweenCallsStartsRejectingOnTheVeryNextCall() throws IOException {
        RetrievalService service = QueryGraphGolden329Fixture.smallGraph(parent, "registry-accept-reject")
                .withEdgeTypeRegistry(QueryGraphGolden329Fixture.registryDeclaring("calls"));

        GraphQueryResult before = service.queryGraph(callsQuery());
        assertThat(rejectsUndeclaredEdge(before))
                .as("precondition: 'calls' is declared, so the first call must NOT reject — this is "
                        + "also the call that builds and caches the collaborator")
                .isFalse();
        assertThat(before.nodes()).extracting(GraphNodeRef::artifactId)
                .as("precondition: the walk really ran")
                .contains(QueryGraphGolden329Fixture.CALLEE);

        service.withEdgeTypeRegistry(QueryGraphGolden329Fixture.registryDeclaring("declares"));
        GraphQueryResult after = service.queryGraph(callsQuery());

        assertThat(rejectsUndeclaredEdge(after))
                .as("the seam reads edgeTypeRegistry per call: the swapped-in registry does not "
                        + "declare 'calls', so this call rejects. Under a construction capture the "
                        + "collaborator still holds the accepting registry and this stays false")
                .isTrue();
    }

    @Test
    void aRegistrySwappedInBetweenCallsStopsRejectingOnTheVeryNextCall() throws IOException {
        // The reverse direction. Without it, an implementation that refreshed once and then stuck
        // would satisfy the test above and this guard would be half-blind.
        RetrievalService service = QueryGraphGolden329Fixture.smallGraph(parent, "registry-reject-accept")
                .withEdgeTypeRegistry(QueryGraphGolden329Fixture.registryDeclaring("declares"));

        GraphQueryResult before = service.queryGraph(callsQuery());
        assertThat(rejectsUndeclaredEdge(before))
                .as("precondition: 'calls' is undeclared, so the first call rejects")
                .isTrue();

        service.withEdgeTypeRegistry(QueryGraphGolden329Fixture.registryDeclaring("calls"));
        GraphQueryResult after = service.queryGraph(callsQuery());

        assertThat(rejectsUndeclaredEdge(after))
                .as("the rejection is gone once the accepting registry is installed")
                .isFalse();
        assertThat(after.nodes()).extracting(GraphNodeRef::artifactId)
                .as("and the walk proceeds — a result that merely lost the diagnostic while "
                        + "returning nothing would not prove the vocabulary was re-read")
                .contains(QueryGraphGolden329Fixture.CALLEE);
    }
}
