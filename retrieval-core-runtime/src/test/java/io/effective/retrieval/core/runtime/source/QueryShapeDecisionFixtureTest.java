package io.effective.retrieval.core.runtime.source;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 397 contract C17 (SC-007) — the shipped classifier against the measured population.
 *
 * <p>{@code contracts/decision-fixture.json} holds every query from both measured corpora with the
 * decision the measurement harness took. Nobody chose these 1,193 queries: they are the populations
 * of `measurement/PRE-REGISTRATION.md`, deduplicated. The fixture was committed **before**
 * {@link QueryShapeFrontDoor} existed, so it cannot be a dump of the class it checks — a fixture
 * generated from the code under test would be a false green, and this is the control that the R3′
 * verdict rests on code that actually ships.
 */
class QueryShapeDecisionFixtureTest {

    @Test
    void theShippedClassifierReproducesEveryMeasuredDecision() throws Exception {
        JsonNode fixture = new ObjectMapper().readTree(Files.readString(fixturePath()));
        JsonNode cases = fixture.get("cases");

        assertThat(fixture.get("queries").asInt()).isEqualTo(1193);
        assertThat(cases).hasSize(1193);

        List<String> disagreements = new ArrayList<>();
        int fired = 0;
        for (JsonNode each : cases) {
            String query = each.get("query").asText();
            boolean expected = each.get("fires").asBoolean();
            boolean actual = QueryShapeFrontDoor.fires(new SourceSearchRequest(query));
            if (expected != actual) {
                disagreements.add(query + ": measured=" + expected + " shipped=" + actual);
            }
            fired += expected ? 1 : 0;
        }

        assertThat(fired).as("the fixture's own firing count").isEqualTo(633);
        assertThat(fixture.get("firesV1").asInt()).as("the registered v1 rule's count").isEqualTo(697);
        assertThat(disagreements)
                .as("every disagreement between the measurement harness and the shipped classifier")
                .isEmpty();
    }

    static Path fixturePath() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("index.sh"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("no .specify ancestor; cannot resolve the repo root");
        }
        return dir.resolve("retrieval-core-runtime/src/test/resources/public-inputs/decision-fixture.json");
    }
}
