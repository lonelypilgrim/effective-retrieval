package io.effective.retrieval.cluster.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cluster.api.ClusterSnapshot;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 444 (FR-003, US2): the lineage vocabulary change needs no wire change.
 *
 * <p>The codec validates an entry's shape, not its event value. A state carrying all five events
 * therefore round-trips losslessly, and a lineage file written before 444, with the inverted
 * {@code MERGE}-for-a-split label and no {@code DRIFT}, still decodes.
 */
class ClusterLineageVocabularyCodecTest {
    private final ClusterStateCodec codec = new ClusterStateCodec();

    @Test
    void allFiveEventsRoundTripThroughThePublishedState() {
        ClusterSnapshot snapshot = ClusterStateFixtures.snapshot("a");
        List<ClusterLineageEntry> entries = List.of(
                new ClusterLineageEntry("P1", List.of("a"), "STABLE", 1.0),
                new ClusterLineageEntry("P2", List.of("a"), "DRIFT", 0.25),
                new ClusterLineageEntry("P3", List.of("a", "b"), "SPLIT", 0.5),
                new ClusterLineageEntry("P4", List.of("a"), "MERGE", 0.4),
                new ClusterLineageEntry(null, List.of("c"), "NEW", 0.0));

        byte[] bytes = codec.encodeState(ClusterStateFixtures.ID_A, snapshot, entries, null);

        assertThat(codec.state(bytes, ClusterStateFixtures.ID_A).lineage()).containsExactlyElementsOf(entries);
    }

    @Test
    void aPre444LineageFileStillDecodes() {
        ClusterSnapshot snapshot = ClusterStateFixtures.snapshot("a");
        byte[] snapshotBytes = codec.encodeState(ClusterStateFixtures.ID_A, snapshot, List.of(), null);
        String preFeature = "{\"generationId\":\"" + snapshot.generationId() + "\",\"entries\":["
                + "{\"priorId\":\"P\",\"newIds\":[\"a\",\"b\"],\"event\":\"MERGE\",\"jaccardScore\":0.33},"
                + "{\"priorId\":\"Q\",\"newIds\":[\"c\"],\"event\":\"SPLIT\",\"jaccardScore\":0.2}]}";

        ClusterStateCodec.State decoded = codec.legacy(snapshotView(snapshotBytes),
                preFeature.getBytes(StandardCharsets.UTF_8));

        assertThat(decoded.lineage()).containsExactly(
                new ClusterLineageEntry("P", List.of("a", "b"), "MERGE", 0.33),
                new ClusterLineageEntry("Q", List.of("c"), "SPLIT", 0.2));
    }

    /** The snapshot object inside a published state: the shape {@code cluster-snapshot.json} holds. */
    private static byte[] snapshotView(byte[] stateBytes) {
        try {
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            return mapper.writeValueAsBytes(mapper.readTree(stateBytes).get("snapshot"));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
