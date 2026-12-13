package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.ClusterRecoveryFixture.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Scope: the served architecture clusters schema and actual bounded cluster diagnostics. */
class ClusterRecoverySchemaTest {
    @TempDir Path root;

    @ParameterizedTest
    @ValueSource(strings = {"absent", "empty", "valid", "unavailable", "recovered"})
    void actualClusterSummaryMatchesTheServedSchemaForEveryAvailabilityShape(String state) throws Exception {
        try (var fixture = new ClusterRecoveryFixture(root, !state.equals("absent"), !state.equals("empty"))) {
            if (state.equals("unavailable")) fixture.damage("control");
            if (state.equals("recovered")) {
                fixture.nextGeneration();
                fixture.damage("current");
            }
            fixture.restartReader();
            JsonNode architecture = fixture.architecture();
            JsonNode clusters = architecture.path("clusters");
            JsonNode schema = clustersSchema();

            assertThat(architecture.path("status").asText()).isEqualTo("ok");
            assertThat(clusters.isObject()).isTrue();
            assertThat(FactResponseSchemaTest.matchesSchema(schema, clusters)).as(clusters.toString()).isTrue();
            String note = switch (state) {
                case "absent" -> "clustering.not_indexed";
                case "unavailable" -> "clustering.load_error";
                case "recovered" -> "clustering.recovered";
                default -> "";
            };
            assertThat(clusters.path("note").asText()).isEqualTo(note);
            if (state.equals("valid") || state.equals("empty")) {
                assertThat(clusters.has("recommendedAction")).isFalse();
            } else {
                assertThat(clusters.path("recommendedAction").isTextual()).isTrue();
            }
        }
    }

    @Test
    void declaredOptionalRecoveryActionAcceptsStringNullAndAbsenceButRejectsEveryOtherJsonType() throws Exception {
        try (var fixture = new ClusterRecoveryFixture(root, true, true)) {
            fixture.damage("control");
            ObjectNode actual = (ObjectNode) fixture.architecture().path("clusters");
            JsonNode schema = clustersSchema();
            assertThat(ServedSchemas.declaredTypes(schema.path("properties").path("recommendedAction")))
                    .containsExactlyInAnyOrder("string", "null");
            assertThat(FactResponseSchemaTest.matchesSchema(schema, actual)).isTrue();

            ObjectNode nullable = actual.deepCopy();
            nullable.putNull("recommendedAction");
            assertThat(FactResponseSchemaTest.matchesSchema(schema, nullable)).isTrue();
            nullable.remove("recommendedAction");
            assertThat(FactResponseSchemaTest.matchesSchema(schema, nullable)).isTrue();
            for (String invalid : List.of("123", "true", "{}", "[]")) {
                ObjectNode bad = actual.deepCopy();
                bad.set("recommendedAction", JSON.readTree(invalid));
                assertThat(FactResponseSchemaTest.matchesSchema(schema, bad)).as("reject action %s", invalid).isFalse();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"control", "missing-primary", "null-primary"})
    void unknownClusterGenerationUsesActualCoreContextAndNeverLeaksStorageContent(String damaged) throws Exception {
        try (var fixture = new ClusterRecoveryFixture(root, true, true)) {
            String generation = fixture.generation();
            fixture.damage(damaged);
            fixture.restartReader();
            for (JsonNode packet : List.of(fixture.cluster("list", "unused"), fixture.structure())) {
                JsonNode warning = diagnostic(packet, "clustering.load_error");
                assertThat(warning.path("generationId").asText()).isEqualTo(generation);
                assertThat(keys(warning)).containsExactlyInAnyOrder("code", "severity", "message",
                        "recommendedAction", "generationId", "producer", "details");
                assertThat(keys(warning.path("details"))).containsExactlyInAnyOrder(
                        "category", "committed", "intentVisible", "intentDurable");
                assertThat(warning.path("details").path("category").asText()).isEqualTo("corrupt");
                for (String flag : List.of("committed", "intentVisible", "intentDurable")) {
                    assertThat(warning.path("details").path(flag).isBoolean()).isTrue();
                    assertThat(warning.path("details").path(flag).booleanValue()).isFalse();
                }
                String json = warning.toString();
                assertThat(json.getBytes(StandardCharsets.UTF_8).length).isLessThan(4096);
                assertThat(json).doesNotContain("DO_NOT_ECHO", "JsonParseException", "stackTrace", root.toString());
            }
        }
    }

    private static JsonNode clustersSchema() {
        return ServedSchemas.served().outputSchema("get_architecture").path("properties").path("clusters");
    }

    private static Set<String> keys(JsonNode node) {
        var result = new LinkedHashSet<String>();
        node.fieldNames().forEachRemaining(result::add);
        return result;
    }
}
