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
 * Feature 329 FR-010 — {@code declaredArtifactKinds} must be read on every {@code queryGraph} call.
 *
 * <h2>This one goes stale rather than tearing, and that is the point</h2>
 *
 * {@code withDeclaredArtifactKinds} assigns a fresh {@code Set.copyOf(...)}
 * ({@code RetrievalService.java:1263-1266}) rather than mutating the existing set. So a
 * construction-captured reference does not tear mid-read — it simply keeps answering with the
 * <b>old</b> vocabulary forever, silently, while every caller believes the new one is in force.
 * Feature 327 measured that a mutable-vocabulary capture of exactly this shape left 46 tests green.
 *
 * <p>Like its sibling, this guard is only able to detect a capture because the collaborator is held
 * in a lazy {@code volatile} field: the mutation happens <b>between</b> two {@code queryGraph} calls,
 * so the second call re-enters the same cached instance. Per-call construction would make capture and
 * per-call read indistinguishable and this guard would pass either way — delete it rather than leave
 * it green if that ever changes.
 *
 * <p>Both sets are non-null on purpose: a null set skips kind validation entirely
 * ({@code GraphQueryReadModel.java:139-141}), which would conflate "skipped" with "read per call".
 */
class QueryGraphDeclaredArtifactKindsMutabilityGuardTest {

    @TempDir
    Path parent;

    private static GraphQueryRequest javaClassQuery() {
        // where.kind must be PRESENT: an absent key skips the check at
        // GraphQueryReadModel.java:139-141.
        return new GraphQueryRequest(QueryGraphGolden329Fixture.START, Set.of(), Direction.OUTGOING,
                3, Map.of("kind", "java.class"), null, 50, 10_000);
    }

    private static boolean rejectsUnknownKind(GraphQueryResult result) {
        return result.diagnostics().stream()
                .map(Diagnostic::code)
                .anyMatch(GraphQueryDiagnosticCodes.UNKNOWN_KIND::equals);
    }

    @Test
    void aVocabularySwappedInBetweenCallsStartsRejectingOnTheVeryNextCall() throws IOException {
        RetrievalService service = QueryGraphGolden329Fixture.smallGraph(parent, "kinds-accept-reject")
                .withDeclaredArtifactKinds(Set.of("java.class"));

        GraphQueryResult before = service.queryGraph(javaClassQuery());
        assertThat(rejectsUnknownKind(before))
                .as("precondition: java.class is declared, so the first call must NOT reject — and "
                        + "this is the call that caches the collaborator")
                .isFalse();
        assertThat(before.nodes()).extracting(GraphNodeRef::artifactId)
                .as("precondition: the walk really ran")
                .contains(QueryGraphGolden329Fixture.CALLEE);

        service.withDeclaredArtifactKinds(Set.of("config.property"));
        GraphQueryResult after = service.queryGraph(javaClassQuery());

        assertThat(rejectsUnknownKind(after))
                .as("the seam reads declaredArtifactKinds per call. Under a construction capture the "
                        + "collaborator holds the OLD Set.copyOf and never learns java.class became "
                        + "undeclared — the stale-not-torn failure this guard exists for")
                .isTrue();
    }

    @Test
    void aVocabularySwappedInBetweenCallsStopsRejectingOnTheVeryNextCall() throws IOException {
        RetrievalService service = QueryGraphGolden329Fixture.smallGraph(parent, "kinds-reject-accept")
                .withDeclaredArtifactKinds(Set.of("config.property"));

        GraphQueryResult before = service.queryGraph(javaClassQuery());
        assertThat(rejectsUnknownKind(before))
                .as("precondition: java.class is not in the declared set, so the first call rejects")
                .isTrue();

        service.withDeclaredArtifactKinds(Set.of("java.class"));
        GraphQueryResult after = service.queryGraph(javaClassQuery());

        assertThat(rejectsUnknownKind(after))
                .as("the rejection is gone once java.class is declared")
                .isFalse();
        assertThat(after.nodes()).extracting(GraphNodeRef::artifactId)
                .as("and the walk proceeds")
                .contains(QueryGraphGolden329Fixture.CALLEE);
    }
}
