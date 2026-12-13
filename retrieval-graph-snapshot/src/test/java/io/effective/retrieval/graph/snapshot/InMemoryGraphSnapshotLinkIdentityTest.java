package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.util.Iterator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 055 task T010 (FR-011 / critique S6 / T3).
 *
 * <p>Verifies the Link identity contract for {@link InMemoryGraphSnapshot}:
 * successive calls to {@link GraphSnapshot#linksFrom(String)} on the same
 * snapshot must return iterables whose first elements are {@code equals()}
 * to each other — but are NOT necessarily reference-identical ({@code ==}).
 *
 * <p><strong>Contract documentation (for future maintainers):</strong>
 * Implementations MAY materialize fresh {@link Link} records per iteration;
 * consumers MUST NOT rely on {@code ==} of {@code Link} records across calls.
 * Backends MAY optionally cache and return the same instance — both behaviors
 * are conformant with the interface contract as documented in the
 * {@link GraphSnapshot} interface Javadoc (FR-011).
 *
 * <p>This test does NOT assert reference equality ({@code ==}) — that is an
 * implementation detail that backends may choose differently.
 */
class InMemoryGraphSnapshotLinkIdentityTest {

    /**
     * Build a 3-node/3-edge snapshot, call {@code linksFrom("A")} twice,
     * and assert the first {@link Link} from each iteration is
     * {@code equals()} to the other.
     */
    @Test
    void linksFromCalledTwiceYieldsEqualsLinksForSameNode() {
        // Setup: 3 nodes, 3 edges — A has out-degree 1
        GraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("identity-test")
                .graphGenerationId("identity-test")
                .addArtifact(MigrationFixtures.artifact("java.class:A"))
                .addArtifact(MigrationFixtures.artifact("java.class:B"))
                .addArtifact(MigrationFixtures.artifact("java.class:C"))
                .addLink(MigrationFixtures.link("java.class:A", "java.class:B", "calls"))
                .addLink(MigrationFixtures.link("java.class:B", "java.class:C", "calls"))
                .addLink(MigrationFixtures.link("java.class:C", "java.class:A", "calls"))
                .build();

        // Action: call linksFrom("A") twice
        Iterable<Link> iter1 = snap.linksFrom("java.class:A");
        Iterable<Link> iter2 = snap.linksFrom("java.class:A");

        // Verify the iterables are independent objects
        assertThat(iter1).isNotSameAs(iter2);

        // Retrieve the first Link from each iteration
        Iterator<Link> it1 = iter1.iterator();
        Iterator<Link> it2 = iter2.iterator();

        assertThat(it1.hasNext()).as("First iteration must have at least one link").isTrue();
        assertThat(it2.hasNext()).as("Second iteration must have at least one link").isTrue();

        Link l1 = it1.next();
        Link l2 = it2.next();

        // Verification: links are equals() — the behavioral contract
        assertThat(l1)
                .as("Link from first linksFrom call must equal Link from second linksFrom call (FR-011 equals contract)")
                .isEqualTo(l2);

        // Verification: both links have the expected content
        assertThat(l1.sourceId()).as("link sourceId must be A").isEqualTo("java.class:A");
        assertThat(l1.targetId()).as("link targetId must be B").isEqualTo("java.class:B");
        assertThat(l1.type()).as("link type must be calls").isEqualTo("calls");
    }

    /**
     * Verify that the two {@link Iterable} instances returned by successive
     * {@code linksFrom} calls are independent: exhausting one does not affect
     * the other.
     */
    @Test
    void linksFromReturnsTwoIndependentIterables() {
        GraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("independent-iter-test")
                .graphGenerationId("independent-iter-test")
                .addArtifact(MigrationFixtures.artifact("java.class:X"))
                .addArtifact(MigrationFixtures.artifact("java.class:Y"))
                .addArtifact(MigrationFixtures.artifact("java.class:Z"))
                .addLink(MigrationFixtures.link("java.class:X", "java.class:Y", "calls"))
                .addLink(MigrationFixtures.link("java.class:X", "java.class:Z", "calls"))
                .addLink(MigrationFixtures.link("java.class:Y", "java.class:Z", "calls"))
                .build();

        // Call linksFrom("X") twice
        Iterable<Link> first = snap.linksFrom("java.class:X");
        Iterable<Link> second = snap.linksFrom("java.class:X");

        // Fully exhaust the first iterable
        int firstCount = 0;
        for (Link ignored : first) {
            firstCount++;
        }

        // The second iterable must still be fully traversable
        int secondCount = 0;
        for (Link ignored : second) {
            secondCount++;
        }

        assertThat(firstCount)
                .as("First linksFrom('X') must yield 2 links (X has out-degree 2)").isEqualTo(2);
        assertThat(secondCount)
                .as("Second linksFrom('X') must also yield 2 links — iterables are independent")
                .isEqualTo(firstCount);
    }

    /**
     * Verify that successive iterations of the same {@link Iterable} start fresh.
     * (Calling {@link Iterable#iterator()} twice on the same iterable.)
     */
    @Test
    void sameLinksFromIterableCanBeTraversedTwice() {
        GraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("double-traverse-test")
                .graphGenerationId("double-traverse-test")
                .addArtifact(MigrationFixtures.artifact("java.class:P"))
                .addArtifact(MigrationFixtures.artifact("java.class:Q"))
                .addLink(MigrationFixtures.link("java.class:P", "java.class:Q", "uses"))
                .build();

        Iterable<Link> linksFromP = snap.linksFrom("java.class:P");

        // First traversal
        Link fromFirst = linksFromP.iterator().next();
        // Second traversal from the same Iterable — should start fresh
        Link fromSecond = linksFromP.iterator().next();

        assertThat(fromFirst)
                .as("Two traversals of the same linksFrom Iterable must yield equals links")
                .isEqualTo(fromSecond);
    }
}
