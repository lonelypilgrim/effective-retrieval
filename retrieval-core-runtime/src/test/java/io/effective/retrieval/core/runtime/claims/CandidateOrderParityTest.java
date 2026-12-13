package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.artifact;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.graph;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.claims.ClaimCandidate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.index.lucene.NearMissCandidate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 496 (T015, FR-008): with no qualifier and no kind hint, {@code check_facts} candidates come out in exactly
 * the order {@code resolve_symbol}'s near misses do (feature 317's (distance, name, id)), with the same distances.
 */
class CandidateOrderParityTest {

    private static final List<Artifact> ARTIFACTS = List.of(
            artifact("java.class:a.OrderService", "java.class", "OrderService", "a.OrderService"),
            artifact("java.class:b.OrderService", "java.class", "OrderService", "b.OrderService"),
            artifact("java.class:a.OrderServices", "java.class", "OrderServices", "a.OrderServices"),
            artifact("java.class:a.OrdersService", "java.class", "OrdersService", "a.OrdersService"),
            artifact("db.table:orderservice", "db.table", "orderservice", "public.orderservice"),
            artifact("java.class:a.BorderService", "java.class", "BorderService", "a.BorderService"),
            artifact("java.class:a.OrderSvc", "java.class", "OrderSvc", "a.OrderSvc"),
            artifact("java.method:a.X#orderService()", "java.method", "orderService", "a.X#orderService()"));

    @Test
    void theSameNameGivesTheSameOrderedIdsAndDistancesAsResolveSymbol() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(ARTIFACTS, "gen-1");
        ClaimCandidates snapshot = new ClaimCandidates(graph(ARTIFACTS, List.of()));
        for (String name : List.of("OrderSevrice", "OrderService", "Orderservic", "OrdreService", "BorderServis",
                "orderSvc", "zzz")) {
            List<NearMissCandidate> lucent = lucene.resolveSymbolNearMisses(name, null, 3);
            List<ClaimCandidate> ours = snapshot.forRef(ClaimReference.of(name));
            assertThat(ours.stream().map(ClaimCandidate::id).toList()).as(name)
                    .isEqualTo(lucent.stream().map(NearMissCandidate::artifactId).toList());
            assertThat(ours.stream().map(ClaimCandidate::distance).toList()).as(name)
                    .isEqualTo(lucent.stream().map(NearMissCandidate::distance).toList());
        }
    }
}
