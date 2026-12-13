package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.CALLEE;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.CALLER;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.P1;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.P2;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.P3;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.P4;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.Q1;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.Q2;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.stored;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkFieldProjection;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 530 (plan D1): every walked path carries the links it crossed, parallel to {@code linkTypes} and in walk
 * order, so {@code explain_related} can describe each hop's real link. A reverse step's link points from the next node
 * back to this one; antiparallel twins of one type stay distinct.
 */
class TraverseCrossedLinksTest {

    @TempDir
    Path root;

    private List<RetrievalService.TraversePath> traverse(String from, String to, int maxDepth, int maxPaths,
            RetrievalService.TraverseDirection direction) {
        RetrievalService service = ReverseHopWalkFixture.service(root, LinkFieldProjection.NONE);
        return service.traverse(new RetrievalService.TraverseQuery(from, to, maxDepth, maxPaths, Set.of(), direction))
                .paths();
    }

    @Test
    void forwardDiscoveryCarriesEachWalkedLinkInOrder() {
        List<RetrievalService.TraversePath> paths = traverse(P1, null, 3, 10,
                RetrievalService.TraverseDirection.FORWARD);

        Link p12 = stored(P1, "calls", P2);
        Link p23 = stored(P2, "calls", P3);
        Link p34 = stored(P3, "calls", P4);
        assertThat(paths).extracting(RetrievalService.TraversePath::crossedLinks)
                .containsExactly(List.of(p12), List.of(p12, p23), List.of(p12, p23, p34));
        assertThat(paths).allSatisfy(path -> assertThat(path.crossedLinks()).extracting(Link::type)
                .isEqualTo(path.linkTypes()));
    }

    @Test
    void aReverseStepCarriesTheStoredLinkThatPointsBackAlongTheWalk() {
        List<RetrievalService.TraversePath> paths = traverse(CALLEE, CALLER, 1, 3,
                RetrievalService.TraverseDirection.REVERSE);

        assertThat(paths).singleElement().satisfies(path -> {
            assertThat(path.artifactIds()).containsExactly(CALLEE, CALLER);
            assertThat(path.crossedLinks()).containsExactly(stored(CALLER, "calls", CALLEE));
            assertThat(path.crossedLinks().getFirst().sourceId()).isEqualTo(CALLER);
        });
    }

    @Test
    void antiparallelTwinsOfOneTypeAreTwoPathsEachCarryingItsOwnLink() {
        List<RetrievalService.TraversePath> paths = traverse(Q1, Q2, 1, 5,
                RetrievalService.TraverseDirection.BOTH);

        assertThat(paths).hasSize(2);
        assertThat(paths).extracting(RetrievalService.TraversePath::artifactIds)
                .containsOnly(List.of(Q1, Q2));
        assertThat(paths).extracting(path -> path.crossedLinks().getFirst())
                .containsExactlyInAnyOrder(stored(Q1, "calls", Q2), stored(Q2, "calls", Q1));
    }

    @Test
    void aZeroHopSelfPathCarriesNoLinks() {
        List<RetrievalService.TraversePath> paths = traverse(P1, P1, 2, 3,
                RetrievalService.TraverseDirection.FORWARD);

        assertThat(paths).singleElement().satisfies(path -> {
            assertThat(path.linkTypes()).isEmpty();
            assertThat(path.crossedLinks()).isEmpty();
        });
    }
}
