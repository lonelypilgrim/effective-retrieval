package contract;

import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContractSnapshotSupportTest {
    @Test
    void canonicalRenderingSortsMapsAndIsIdempotent() {
        Map<String, Object> snapshot = ContractSnapshotSupport.orderedMap(
                "zeta", "last",
                "alpha", ContractSnapshotSupport.orderedMap("b", "two", "a", "one"));

        String first = ContractSnapshotSupport.render(snapshot);
        String second = ContractSnapshotSupport.render(snapshot);

        assertThat(first).isEqualTo(second);
        assertThat(first).containsSubsequence("alpha", "zeta");
        assertThat(first).containsSubsequence("a", "b");
    }

    @Test
    void canonicalRenderingNormalizesEnvironmentSensitiveValues() {
        Map<String, Object> snapshot = ContractSnapshotSupport.orderedMap(
                "source", ContractSnapshotSupport.projectRoot().resolve("src/main/java/OrderService.java"),
                "generatedAt", "2026-05-21T03:12:45.123Z",
                "generationId", "generation-contract-022");

        ContractSnapshotSupport.assertSnapshot("normalization", """
                {
                  generatedAt: "<TIMESTAMP>",
                  generationId: "generation-<ID>",
                  source: "<PROJECT_ROOT>/src/main/java/OrderService.java"
                }
                """, snapshot);
    }

    @Test
    void missingFieldFailureNamesFieldPath() {
        Map<String, Object> snapshot = Map.of("schema", Map.of("name", "search_artifacts"));

        assertThatThrownBy(() -> ContractSnapshotSupport.assertContainsPath("mcp schema", snapshot,
                "schema.responseConfidence.countsByBand"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("mcp schema")
                .hasMessageContaining("schema.responseConfidence.countsByBand");
    }

    @Test
    void renamedSchemaFailureIdentifiesContractArea() {
        Map<String, Object> actual = Map.of("schema", "search.schema.json");

        assertThatThrownBy(() -> ContractSnapshotSupport.assertSnapshot("mcp schema name",
                """
                {
                  schema: "search_artifacts.schema.json"
                }
                """,
                actual))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("mcp schema name")
                .hasMessageContaining("search.schema.json");
    }

    @Test
    void changedDiagnosticCodeFailureIdentifiesActualCode() {
        Map<String, Object> actual = Map.of("code", "profile.root_missing");

        assertThatThrownBy(() -> ContractSnapshotSupport.assertSnapshot("diagnostic code",
                """
                {
                  code: "profile.source_root_missing"
                }
                """,
                actual))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("diagnostic code")
                .hasMessageContaining("profile.root_missing");
    }

    @Test
    void changedArtifactIdFailureIdentifiesActualId() {
        Map<String, Object> actual = Map.of("artifactId", "java.class:OrderSvc");

        assertThatThrownBy(() -> ContractSnapshotSupport.assertSnapshot("artifact id",
                """
                {
                  artifactId: "java.class:OrderService"
                }
                """,
                actual))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("artifact id")
                .hasMessageContaining("java.class:OrderSvc");
    }
}
