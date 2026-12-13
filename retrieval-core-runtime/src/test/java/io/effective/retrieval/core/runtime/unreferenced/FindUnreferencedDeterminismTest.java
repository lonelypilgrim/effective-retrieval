package io.effective.retrieval.core.runtime.unreferenced;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 191 (FR-010/SC-002, 173 lesson) — REAL serialized-byte comparison, never record-equality:
 * identical calls against rebuilt snapshots AND adversarially shuffled artifact/link insertion orders
 * produce byte-identical responses, including the provenance lists and the scopeEcho map (post-188 any
 * key-order nondeterminism is a defect).
 */
class FindUnreferencedDeterminismTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final FindUnreferencedReadModel model = new FindUnreferencedReadModel();

    private GraphSnapshot fixture(long shuffleSeed) {
        UnreferencedFixtures.Builder builder = UnreferencedFixtures.builder();
        for (int i = 0; i < 17; i++) {
            builder.add(String.format("java.method:com.example.M%02d#m()", i), "java.method", "m" + i,
                    i % 2 == 0 ? "root" : "org.example.api", "src/M" + i + ".java");
        }
        builder.link("java.method:com.example.M01#m()", "java.method:com.example.M02#m()", "calls");
        builder.link("java.method:com.example.M03#m()", "java.method:com.example.M04#m()", "injects");
        return builder.shuffle(shuffleSeed).buildNoUnboundedScan();
    }

    private byte[] bytes(GraphSnapshot snapshot, String mode, String limit, String cursor) throws Exception {
        FindUnreferencedResult result = model.find(snapshot,
                new FindUnreferencedRequest(mode, null, null, null, null, limit, cursor, null),
                UnreferencedFixtures.registry(), UnreferencedFixtures.allActive(), "FRESH",
                EntrypointKindRegistry.empty());
        return JSON.writeValueAsBytes(result);
    }

    @Test
    void rebuildsAndShuffledInsertionOrdersProduceByteIdenticalResponses() throws Exception {
        for (String mode : List.of("no_incoming", "orphan", "no_test")) {
            byte[] baseline = bytes(fixture(1L), mode, "10", null);
            byte[] rebuilt = bytes(fixture(1L), mode, "10", null);
            byte[] shuffled = bytes(fixture(99L), mode, "10", null);
            byte[] shuffledAgain = bytes(fixture(7_777L), mode, "10", null);

            assertThat(rebuilt).as("%s rebuild", mode).isEqualTo(baseline);
            assertThat(shuffled).as("%s shuffled insertion", mode).isEqualTo(baseline);
            assertThat(shuffledAgain).as("%s shuffled insertion 2", mode).isEqualTo(baseline);
        }
    }

    @Test
    void everyPageOfTheWalkIsByteStableAcrossShuffledRebuilds() throws Exception {
        // Walk page 2 via the cursor minted on page 1 — both pages byte-identical across insertion
        // orders (the cursor itself is part of the bytes, so this also pins codec determinism).
        FindUnreferencedResult first = model.find(fixture(1L),
                new FindUnreferencedRequest("no_incoming", null, null, null, null, "6", null, null),
                UnreferencedFixtures.registry(), UnreferencedFixtures.allActive(), "FRESH",
                EntrypointKindRegistry.empty());
        assertThat(first.nextCursor()).isNotBlank();

        byte[] secondPage = bytes(fixture(1L), "no_incoming", "6", first.nextCursor());
        byte[] secondPageShuffled = bytes(fixture(99L), "no_incoming", "6", first.nextCursor());

        assertThat(secondPageShuffled).isEqualTo(secondPage);
    }

    @Test
    void provenanceListsAreSortedDeterministically() throws Exception {
        // The provenance lists must be order-stable independent of registry/manifest iteration order.
        FindUnreferencedResult result = model.find(fixture(1L),
                new FindUnreferencedRequest("orphan", null, null, null, null, null, null, null),
                UnreferencedFixtures.registry(),
                List.of("tests-junit", "spring-beans", "java-source"), // adversarial order
                "FRESH", EntrypointKindRegistry.empty());

        assertThat(result.provenance().activePlugins())
                .containsExactly("core", "java-source", "spring-beans", "tests-junit");
    }
}
