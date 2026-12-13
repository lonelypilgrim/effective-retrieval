package io.effective.retrieval.core.runtime.smells;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** Preservation tests established against the producer before its private codec is moved. */
class SmellCursorTest {
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "bad", "Offset:7", "offset:-7", "offset:99999999999", "offset:7x"})
    void malformedCursorRetainsTheExistingFirstPage(String cursor) {
        assertPage(cursor, 0);
    }

    @ParameterizedTest
    @CsvSource(value = {"offset:7|7", " offset:7 |7", "offset: 7|7", "offset:+7|7", "offset:0|0"}, delimiter = '|')
    void acceptedWhitespaceAndSignedFormsRetainTheirOffsets(String cursor, int offset) {
        assertPage(cursor, offset);
    }

    private static void assertPage(String cursor, int expectedOffset) {
        List<Artifact> nodes = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String id = "java.class:N" + i;
            nodes.add(new Artifact(id, "java.class", "p", "N" + i, id, "node", "node", "N.java:1",
                    Map.of(), "fixture", "g", List.of(new Evidence("fixture", "N.java", 1, 1,
                    "node", "fixture", Confidence.EXACT))));
        }
        var graph = new GraphSnapshotStore().build("g", "g", nodes, List.of());
        var result = new GraphSmellService().detectSmells(graph, "CURRENT",
                new DetectSmellsRequest(null, Set.of("artifact.orphan"), 2, null, cursor));
        assertThat(result.findings()).extracting(f -> f.smellId()).containsExactly(
                "artifact.orphan:java.class:N" + expectedOffset,
                "artifact.orphan:java.class:N" + (expectedOffset + 1));
        assertThat(result.nextCursor()).isEqualTo("offset:" + (expectedOffset + 2));
        assertThat(result.omittedCount()).isEqualTo(8 - expectedOffset);
        assertThat(result.findingsCount()).isEqualTo(2);
    }
}
