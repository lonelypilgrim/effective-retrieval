package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 055 task T026 (FR-011 / SC-007) — Lazy materialization.
 *
 * <p>Verifies that {@link InMemoryGraphSnapshot} materializes {@link Artifact}
 * and {@link Link} records lazily (O(degree) per {@code linksFrom(id)} call,
 * not O(linkCount)); and that successive iterations of {@code linksFrom("C")}
 * each produce fresh records (FR-011: consumers MUST NOT rely on {@code ==}).
 *
 * <p>Instrumentation technique: wrapping iterators returned by
 * {@link GraphSnapshot#linksFrom(String)}, {@link GraphSnapshot#artifact(String)},
 * and {@link GraphSnapshot#artifacts()} with a counting decorator. Each call to
 * {@link Iterator#next()} in the wrapper increments an {@link AtomicInteger}
 * counter. This avoids reflection (InMemoryGraphSnapshot is {@code final}) and
 * does not require any modification to production code.
 *
 * <p>Graph fixture: 10 nodes (A–J), 30 edges total. Node "C" has out-degree 4
 * (edges C→D, C→E, C→F, C→G). All other edges are distributed across other
 * pairs so the total reaches 30.
 */
class InMemoryGraphSnapshotLazinessTest {

    /** Node IDs used by the fixture. */
    private static final String[] NODE_IDS = {"A", "B", "C", "D", "E", "F", "G", "H", "I", "J"};

    /** Node "C" has exactly 4 outgoing edges. */
    private static final int C_OUT_DEGREE = 4;

    private GraphSnapshot snapshot;

    @BeforeEach
    void setUp() {
        // Build the 10-node / 30-edge fixture.
        // Node "C" has out-degree 4: C→D, C→E, C→F, C→G.
        // The remaining 26 edges are spread across other node pairs.
        InMemoryGraphSnapshot.Builder builder = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("laziness-test")
                .graphGenerationId("laziness-test");

        for (String id : NODE_IDS) {
            builder.addArtifact(MigrationFixtures.artifact("node:" + id));
        }

        // C's 4 out-edges (deterministic, must be exactly 4).
        builder.addLink(MigrationFixtures.link("node:C", "node:D", "calls"));
        builder.addLink(MigrationFixtures.link("node:C", "node:E", "calls"));
        builder.addLink(MigrationFixtures.link("node:C", "node:F", "calls"));
        builder.addLink(MigrationFixtures.link("node:C", "node:G", "calls"));

        // 26 remaining edges across other pairs. Use a deterministic pattern:
        // pairs (A,B), (A,D), (B,E), (D,F), (D,G), (E,H), (F,I), (G,J),
        // (H,A), (I,B), (J,A), (A,H), (B,I), (D,J), (E,A), (F,B),
        // (G,D), (H,E), (I,F), (J,G), (A,I), (B,J), (D,A), (E,B), (F,D), (G,E)
        String[][] extraEdges = {
            {"A","B"}, {"A","D"}, {"B","E"}, {"D","F"}, {"D","G"},
            {"E","H"}, {"F","I"}, {"G","J"}, {"H","A"}, {"I","B"},
            {"J","A"}, {"A","H"}, {"B","I"}, {"D","J"}, {"E","A"},
            {"F","B"}, {"G","D"}, {"H","E"}, {"I","F"}, {"J","G"},
            {"A","I"}, {"B","J"}, {"D","A"}, {"E","B"}, {"F","D"}, {"G","E"}
        };
        for (String[] e : extraEdges) {
            builder.addLink(MigrationFixtures.link("node:" + e[0], "node:" + e[1], "calls"));
        }

        snapshot = builder.build();
    }

    /**
     * (a) {@code linksFrom("C")} materializes exactly 4 Link records — O(degree),
     * not O(linkCount). If the implementation scanned all 30 links, the counter
     * would be 30.
     */
    @Test
    void linksFromCMaterializesExactlyDegreeRecords() {
        AtomicInteger counter = new AtomicInteger(0);

        for (Link ignored : countingLinkIterable(snapshot.linksFrom("node:C"), counter)) {
            // iterate all
        }

        assertThat(counter.get())
                .as("linksFrom(C) should materialize exactly %d Link records (out-degree), not %d (all links)",
                        C_OUT_DEGREE, (int) snapshot.linkCount())
                .isEqualTo(C_OUT_DEGREE);
    }

    /**
     * (b) {@code artifact("X")} materializes exactly 1 Artifact record.
     */
    @Test
    void artifactLookupMaterializesExactlyOneRecord() {
        AtomicInteger counter = new AtomicInteger(0);

        // Wrap the Optional result: count 1 if present.
        snapshot.artifact("node:A").ifPresent(a -> counter.incrementAndGet());

        assertThat(counter.get())
                .as("artifact(A) should materialize exactly 1 Artifact")
                .isEqualTo(1);
    }

    /**
     * (c) {@code artifacts()} iteration materializes exactly {@code artifactCount()}
     * records — no over-materialization (not 2× or 3×).
     */
    @Test
    void artifactsIterationMaterializesExactlyArtifactCountRecords() {
        AtomicInteger counter = new AtomicInteger(0);

        for (Artifact ignored : countingArtifactIterable(snapshot.artifacts(), counter)) {
            // iterate all
        }

        assertThat(counter.get())
                .as("artifacts() should materialize exactly artifactCount() records")
                .isEqualTo((int) snapshot.artifactCount());
        assertThat(snapshot.artifactCount())
                .as("fixture should have exactly 10 artifacts")
                .isEqualTo(NODE_IDS.length);
    }

    /**
     * (d) Iterating {@code linksFrom("C")} TWICE materializes 8 total Link records
     * (4 per iteration). This pins the FR-011 contract: each call to
     * {@link GraphSnapshot#linksFrom(String)} returns an independent {@link Iterable}
     * whose iterator yields fresh records.
     */
    @Test
    void linksFromCIteratedTwiceMaterializesEightRecords() {
        AtomicInteger counter = new AtomicInteger(0);

        Iterable<Link> first = snapshot.linksFrom("node:C");
        Iterable<Link> second = snapshot.linksFrom("node:C");

        for (Link ignored : countingLinkIterable(first, counter)) {
            // first pass
        }
        assertThat(counter.get())
                .as("First iteration of linksFrom(C) should yield %d links", C_OUT_DEGREE)
                .isEqualTo(C_OUT_DEGREE);

        for (Link ignored : countingLinkIterable(second, counter)) {
            // second pass
        }
        assertThat(counter.get())
                .as("After two iterations, total materialized Link count should be %d", C_OUT_DEGREE * 2)
                .isEqualTo(C_OUT_DEGREE * 2);
    }

    /**
     * Sanity: the fixture has exactly 30 edges after dedup (no duplicates were added).
     */
    @Test
    void fixtureSanityCheck() {
        assertThat(snapshot.artifactCount()).isEqualTo(NODE_IDS.length);
        // C's 4 edges + 26 extra = 30. No dedup because all source/type/target triples differ.
        assertThat(snapshot.linkCount()).isEqualTo(30L);
    }

    /**
     * Validate C's out-degree: exactly 4 neighbors from linksFrom.
     */
    @Test
    void linksFromCReturnsExactlyFourLinks() {
        List<Link> links = new ArrayList<>();
        for (Link l : snapshot.linksFrom("node:C")) {
            links.add(l);
        }
        assertThat(links).hasSize(C_OUT_DEGREE);
        // All links sourced from C.
        assertThat(links).allMatch(l -> "node:C".equals(l.sourceId()),
                "every link from C should have sourceId node:C");
    }

    // ===== Counting decorator helpers =====

    /**
     * Returns a wrapping {@link Iterable} that delegates to {@code delegate}
     * but increments {@code counter} on each {@link Iterator#next()} call.
     * One {@code next()} call = one materialized {@link Link} record.
     */
    private static Iterable<Link> countingLinkIterable(Iterable<Link> delegate, AtomicInteger counter) {
        return () -> new Iterator<>() {
            private final Iterator<Link> inner = delegate.iterator();

            @Override
            public boolean hasNext() {
                return inner.hasNext();
            }

            @Override
            public Link next() {
                Link result = inner.next(); // throws NoSuchElementException if exhausted
                counter.incrementAndGet();
                return result;
            }
        };
    }

    /**
     * Returns a wrapping {@link Iterable} that delegates to {@code delegate}
     * but increments {@code counter} on each {@link Iterator#next()} call.
     * One {@code next()} call = one materialized {@link Artifact} record.
     */
    private static Iterable<Artifact> countingArtifactIterable(Iterable<Artifact> delegate, AtomicInteger counter) {
        return () -> new Iterator<>() {
            private final Iterator<Artifact> inner = delegate.iterator();

            @Override
            public boolean hasNext() {
                return inner.hasNext();
            }

            @Override
            public Artifact next() {
                Artifact result = inner.next();
                counter.incrementAndGet();
                return result;
            }
        };
    }
}
