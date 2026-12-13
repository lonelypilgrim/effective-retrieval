package contract;

import io.effective.retrieval.mcp.RegisteredToolRoster;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class McpToolSchemaContractTest {
    @Test
    void canonicalToolSchemasAreExplicitAndBounded() {
        Set<String> tools = RegisteredToolRoster.full();

        // Feature 176: consolidated surface — manage_project_index (action-routed) + traverse (absorbs
        // trace_path).
        assertThat(tools).contains("manage_project_index", "search_artifacts", "get_artifact",
                "traverse", "impact", "explain_related");
    }

    @Test
    void traceBoundaryFlowSchemaIsRegisteredAndWellFormed() throws Exception {
        // Feature 176: trace_from_entrypoint + trace_from_table merged into trace_boundary_flow.
        Set<String> tools = RegisteredToolRoster.full();
        assertThat(tools).contains("trace_boundary_flow");

        Path schemaRoot = root().resolve("retrieval-mcp/src/main/resources/mcp/tools");
        String schema = Files.readString(schemaRoot.resolve("trace_boundary_flow.schema.json"));

        assertThat(schema).contains("\"trace_boundary_flow\"", "\"entrypoint\"", "\"tableName\"", "\"maxDepth\"");
    }

    @Test
    void retrievalSchemasExposeConcreteResponseConfidenceContracts() throws Exception {
        Path schemaRoot = root().resolve("retrieval-mcp/src/main/resources/mcp/tools");

        String search = Files.readString(schemaRoot.resolve("search_artifacts.schema.json"));
        String get = Files.readString(schemaRoot.resolve("get_artifact.schema.json"));
        String impact = Files.readString(schemaRoot.resolve("impact.schema.json"));
        // Feature 182: explain_flow.schema.json was replaced by explain_related.schema.json (proof-trace
        // shape: paths/hops/aggregateBand + honest whyNot — no responseConfidence/steps).
        String explain = Files.readString(schemaRoot.resolve("explain_related.schema.json"));

        assertThat(search).contains("\"responseConfidence\"", "\"countsByBand\"", "\"data\"");
        assertThat(get).contains("\"responseConfidence\"", "\"countsByBand\"", "\"result\"", "\"generation\"");
        assertThat(impact).contains("\"responseConfidence\"", "\"countsByBand\"", "\"originArtifactId\"",
                "\"impacted\"");
        assertThat(explain).contains("\"explain_related\"", "\"paths\"", "\"aggregateBand\"", "\"whyNot\"",
                "\"from\"");
    }

    private Path root() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-core-api/pom.xml"))) {
            current = current.getParent();
        }
        return current;
    }
}
