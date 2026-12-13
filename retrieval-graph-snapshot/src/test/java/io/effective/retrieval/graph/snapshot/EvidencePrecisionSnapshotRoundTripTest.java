package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Feature 338 (FR-008) — producer-declared precision survives the graph snapshot's JSON round trip.
 *
 * <p>This is the <strong>third</strong> on-disk representation of {@link Evidence} in this codebase,
 * after the Lucene stored document and the fact cache, and the plan's claim that the snapshot "stores
 * evidence lists by reference — no codec change" was true of the in-memory structure and false of the
 * store. {@code GraphSnapshotStore} serializes to JSON with a Jackson {@code ObjectMapper}, so a
 * component added to the record has to survive that mapper's creator resolution.
 *
 * <p>The failure this guards against is asymmetric and therefore quiet: serialization uses the record
 * accessors and writes every component, while deserialization uses whichever creator Jackson picked.
 * If those disagree the snapshot writes {@code precision} and then cannot read it back — or worse,
 * reads it back as absent. Configuring the mapper to ignore unknown fields would turn the loud
 * failure into exactly that silent loss, which is the defect FR-008 exists to prevent, one layer over.
 */
class EvidencePrecisionSnapshotRoundTripTest {

    @TempDir
    Path tempDir;

    private static Artifact artifactWith(EvidencePrecision precision) {
        Evidence evidence = new Evidence("graph-test", "src/Shuffle.java", 10, 20,
                "java.class:Shuffle", "fixture", Confidence.EXACT, precision);
        return new Artifact("java.class:Shuffle", "java.class", "root", "Shuffle", "Shuffle",
                "summary", "", "src/Shuffle.java", Map.of(), "graph-test", "gen-1",
                List.of(evidence));
    }

    private GraphSnapshot roundTrip(Artifact artifact) {
        GraphSnapshotStore store = new GraphSnapshotStore();
        GraphSnapshot built = store.build("artifact-gen", "graph-gen", List.of(artifact), List.of());
        Path file = tempDir.resolve("snapshot-" + System.identityHashCode(artifact) + ".json");
        store.save(file, built);
        return store.load(file);
    }

    @ParameterizedTest
    @EnumSource(EvidencePrecision.class)
    @DisplayName("every member survives save -> load through the snapshot JSON")
    void everyMemberSurvivesTheSnapshotRoundTrip(EvidencePrecision member) {
        GraphSnapshot loaded = roundTrip(artifactWith(member));

        Artifact served = loaded.artifact("java.class:Shuffle").orElseThrow();
        assertThat(served.evidence().getFirst().precision())
                .as("member %s must survive the snapshot's JSON codec", member)
                .isEqualTo(member);
    }

    @Test
    @DisplayName("an unstated precision round-trips as unstated, not as a default member")
    void unstatedSurvivesAsUnstated() {
        Evidence unstated = new Evidence("graph-test", "src/Shuffle.java", 10, 20,
                "java.class:Shuffle", "fixture", Confidence.EXACT);
        Artifact artifact = new Artifact("java.class:Shuffle", "java.class", "root", "Shuffle",
                "Shuffle", "summary", "", "src/Shuffle.java", Map.of(), "graph-test", "gen-1",
                List.of(unstated));

        GraphSnapshot loaded = roundTrip(artifact);

        assertThat(loaded.artifact("java.class:Shuffle").orElseThrow()
                .evidence().getFirst().precision())
                .as("absence must survive as absence; a default member here would be a claim no "
                        + "producer made")
                .isNull();
    }

    @Test
    @DisplayName("every other evidence component is unchanged by the round trip")
    void theRoundTripChangesNothingElse() {
        GraphSnapshot loaded = roundTrip(artifactWith(EvidencePrecision.FILE_LEVEL));

        Evidence served = loaded.artifact("java.class:Shuffle").orElseThrow().evidence().getFirst();
        assertThat(served.producer()).isEqualTo("graph-test");
        assertThat(served.sourcePath()).isEqualTo("src/Shuffle.java");
        assertThat(served.lineStart()).isEqualTo(10);
        assertThat(served.lineEnd()).isEqualTo(20);
        assertThat(served.reason()).isEqualTo("fixture");
        assertThat(served.confidence()).isEqualTo(Confidence.EXACT);
    }
}
