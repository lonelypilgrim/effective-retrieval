package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.mcp.OutputClosureReplyTest;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 498 T017: every served {@code assemble_related_context} reply of the observed-absent population (the 335
 * cases x 4 variants, including the method+modify packets that embed a {@code changeSurface}, and feature 433's
 * gateway fixture in all 36 state/detail/snippet/refused combinations) validates against the SERVED
 * {@code outputSchema}. The negative controls show the validator is not vacuous on this population: a packet missing
 * a still-required key, or a rank feature carrying the removed {@code value} in place of {@code contribution}, is
 * rejected. ({@code rankFeature} is an open object, so a stray {@code value} BESIDE {@code contribution} is not a
 * violation; the served packets never carry one, which {@code RelatedPacketSurfaceParityTest} asserts on bytes.)
 *
 * <p>Placed in retrieval-tests rather than retrieval-mcp (tasks.md): the scorecard corpus lives here.
 */
class ServedRelatedReplyConformanceTest {

    @Test
    void everyServedPacketConformsAndADoctoredOneDoesNot(@TempDir Path tmp) {
        JsonNode schema = ServedSchemas.served().outputSchema("assemble_related_context");
        List<JsonNode> population = RelatedPacketObservedAbsentTest.population(tmp);
        List<String> failures = new ArrayList<>();
        int changeSurfaces = 0;
        for (int i = 0; i < population.size(); i++) {
            JsonNode reply = OutputClosureReplyTest.restore(population.get(i));
            List<SchemaValidator.Violation> v = SchemaValidator.validate(schema, reply);
            if (!v.isEmpty()) {
                failures.add("packet " + i + ": " + v);
            }
            if (reply.path("rankedResources").path(0).has("changeSurface")) {
                changeSurfaces++;
            }
        }
        assertThat(failures).as("served packets failing the served outputSchema").isEmpty();
        assertThat(changeSurfaces).as("the population includes embedded change surfaces").isPositive();

        JsonNode sample = population.stream().filter(p -> p.has("rankedResources")).findFirst().orElseThrow();
        ObjectNode missing = OutputClosureReplyTest.restore(sample).deepCopy();
        missing.remove("snapshotId");
        assertThat(SchemaValidator.validate(schema, missing)).extracting(SchemaValidator.Violation::keyword)
                .contains("required");
        ObjectNode valued = OutputClosureReplyTest.restore(sample).deepCopy();
        ObjectNode row = (ObjectNode) valued.withArray("rankedResources").get(0);
        row.putArray("rankEvidence").addObject().put("feature", "lexical").put("value", 3);
        assertThat(SchemaValidator.validate(schema, valued)).as("the pre-498 value cannot stand in for contribution")
                .anySatisfy(x -> assertThat(x.keyword()).isEqualTo("required"));
    }
}
