package io.effective.retrieval.core.api.schema;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HardeningSchemaCompatibilityTest {
    @Test
    void exposesEvidenceRankingAndAgentNavigationFields() throws IOException {
        assertThat(schema("artifact-link-evidence-record.schema.json"))
                .contains("\"producer\"")
                .contains("\"sourcePath\"")
                .contains("\"startLine\"")
                .contains("\"endLine\"")
                .contains("\"precision\"");
        assertThat(schema("ranked-retrieval-result-record.schema.json"))
                .contains("\"score\"")
                .contains("\"minimum\": 0.0")
                .contains("\"maximum\": 1.0")
                .contains("\"rank\"")
                .contains("\"phase\"");
        assertThat(schema("agent-navigation-response.schema.json"))
                .contains("\"responseSizeBytes\"")
                .contains("\"continuation\"")
                .contains("\"followupHandles\"");
        assertThat(schema("continuation-metadata.schema.json"))
                .contains("\"cursor\"")
                .contains("\"followupQuery\"")
                .contains("\"narrowingHints\"");
    }

    @Test
    void allHardeningSchemasArePackagedAsResources() {
        List<String> schemas = List.of(
                "feature-quality-report.schema.json",
                "dependency-license-report.schema.json",
                "persisted-generation-manifest.schema.json",
                "artifact-link-evidence-record.schema.json",
                "ranked-retrieval-result-record.schema.json",
                "agent-navigation-response.schema.json",
                "continuation-metadata.schema.json",
                "plugin-lifecycle-record.schema.json",
                "enterprise-fixture-corpus.schema.json",
                "performance-baseline-report.schema.json");

        assertThat(schemas).allSatisfy(name -> assertThat(getClass().getClassLoader()
                .getResource("schemas/" + name)).as(name).isNotNull());
    }

    private String schema(String name) throws IOException {
        try (var stream = getClass().getClassLoader().getResourceAsStream("schemas/" + name)) {
            assertThat(stream).as(name).isNotNull();
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
