package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 455 (FR-005): the allocation pin for {@link InMemoryGraphSnapshot#materializeLink}. Every edge a
 * caller reads through {@code linksFrom}/{@code linksTo} builds a {@link Link}, whose canonical constructor
 * re-validates the link type. Before 455 that validation ran {@code Pattern.matcher(type).matches()}, about 384
 * bytes per call, so a materialized link cost about 450 bytes; after it, the scan allocates nothing.
 *
 * <p>The bar (200 bytes per link) is an upper bound well above the post-remedy figure: JIT inlining and escape
 * analysis can only lower the measured value, JaCoCo's probes are static arrays, and the counter is per thread,
 * so parallel tests cannot inflate it.
 */
class LinkMaterializationAllocationTest {

    private static final int ARTIFACTS = 1_000;
    private static final int LINKS = 2_000;
    private static final int WARMUP = 3;
    static final double MAX_BYTES_PER_LINK = 200.0;
    private static final List<String> TYPES = List.of("calls", "uses_type", "declares", "web.routes_to",
            "lexical.binds_class", "overrides");

    @Test
    void aMaterializedLinkAllocatesLessThanTheBar() {
        InMemoryGraphSnapshot snapshot = snapshot();
        String[] ids = new String[ARTIFACTS];
        for (int i = 0; i < ARTIFACTS; i++) {
            ids[i] = id(i);
        }
        var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        assertThat(threads.isThreadAllocatedMemorySupported()).as("per-thread allocation counting").isTrue();
        threads.setThreadAllocatedMemoryEnabled(true);
        assertThat(threads.isThreadAllocatedMemoryEnabled()).isTrue();
        long sink = 0;
        for (int i = 0; i < WARMUP; i++) {
            sink += iterate(snapshot, ids);
        }
        long before = threads.getCurrentThreadAllocatedBytes();
        long links = iterate(snapshot, ids);
        long bytes = threads.getCurrentThreadAllocatedBytes() - before;
        System.out.println("LINK455 bytes per materialized Link = " + (double) bytes / links + " (" + bytes
                + " bytes over " + links + " links)");
        assertThat(links).as("every link is materialized once per iteration").isEqualTo(LINKS);
        assertThat(sink).isEqualTo((long) WARMUP * LINKS);
        assertThat((double) bytes / links)
                .as("bytes per materialized Link (%d bytes over %d links)", bytes, links)
                .isLessThanOrEqualTo(MAX_BYTES_PER_LINK);
    }

    /** Only {@code linksFrom} and its iterator run here: the ids are built before the measured window. */
    private static long iterate(InMemoryGraphSnapshot snapshot, String[] ids) {
        long links = 0;
        for (String id : ids) {
            for (Link link : snapshot.linksFrom(id)) {
                links += link.type().isEmpty() ? 0 : 1;
            }
        }
        return links;
    }

    private static InMemoryGraphSnapshot snapshot() {
        InMemoryGraphSnapshot.Builder builder = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-455").graphGenerationId("gen-455");
        Evidence evidence = new Evidence("p", "src/A.java", 1, 2, "x", "r", Confidence.EXACT);
        for (int i = 0; i < ARTIFACTS; i++) {
            builder.addArtifact(new Artifact(id(i), "java.class", "m", "C" + i, "demo.C" + i, "s", "", "src/A.java",
                    Map.of(), "p", "gen-455", List.of(evidence)));
        }
        for (int i = 0; i < LINKS; i++) {
            String type = TYPES.get(i % TYPES.size());
            int source = i % ARTIFACTS;
            int target = (i * 7 + 1) % ARTIFACTS;
            builder.addLink(new Link(id(source) + "|" + type + "|" + id(target) + "|" + i, id(source), id(target), type,
                    Confidence.EXACT, "r", Map.of(), "p", "gen-455", List.of(evidence)));
        }
        return builder.build();
    }

    private static String id(int i) {
        return "java.class:demo.C" + i;
    }
}
