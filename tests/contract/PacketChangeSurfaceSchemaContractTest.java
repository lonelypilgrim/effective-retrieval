package contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Feature396's diagnostic and rank-one contracts, with feature433's published definition closure.
 * Tool docs serve the complete output schema; tools/list still serves only the independent input.
 * The raw resource is a tool document wrapper: local output refs resolve within outputSchema.
 */
class PacketChangeSurfaceSchemaContractTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SCHEMA =
            "retrieval-mcp/src/main/resources/mcp/tools/assemble_related_context.schema.json";

    private static JsonNode schema() throws Exception {
        Path file = Path.of("..").toRealPath().resolve(SCHEMA);
        assertThat(Files.exists(file)).as("the schema is at %s", file).isTrue();
        return MAPPER.readTree(Files.readString(file));
    }

    @Test
    void theDiagnosticsItemsAreUntypedSoTheNoteNeedsNoSchemaChange() throws Exception {
        JsonNode diagnostics = schema().path("outputSchema").path("$defs").path("directPacket").path("properties")
                .path("diagnostics");
        assertThat(diagnostics.isMissingNode()).as("the direct packet declares `diagnostics`").isFalse();
        assertThat(diagnostics.path("type").asText()).isEqualTo("array");

        JsonNode items = diagnostics.path("items");
        assertThat(items.isMissingNode()).isFalse();
        assertThat(items.path("type").asText()).isEqualTo("object");
        assertThat(items.has("properties"))
                .as("items are untyped, so `omittedSurfaces` conforms without an edit")
                .isFalse();
        assertThat(items.has("additionalProperties"))
                .as("and nothing forbids an extra key")
                .isFalse();
    }

    @Test
    void theOutputDefinitionsArePublishedWithoutChangingTheInputCatalog() throws Exception {
        JsonNode root = schema();

        // The existing rank-one rule now belongs to the self-contained published output schema.
        JsonNode changeSurface = root.path("outputSchema").path("$defs").path("rankedResource").path("properties")
                .path("changeSurface");
        assertThat(changeSurface.isMissingNode()).isFalse();
        assertThat(changeSurface.has("description")).isTrue();
        assertThat(changeSurface.path("description").asText())
                .as("and it states the rank-1 rule this feature shipped")
                .contains("top-ranked");

        JsonNode served = MAPPER.valueToTree(io.effective.retrieval.mcp.tools.ToolDocsService.docs(
                "assemble_related_context", "output"));
        assertThat(served.path("$defs")).isEqualTo(root.path("outputSchema").path("$defs"));
        String outputSchema = MAPPER.writeValueAsString(served);
        assertThat(outputSchema)
                .as("get_tool_docs publishes the definition closure and its rank-one rule")
                .contains("directPacket", "top-ranked");

        // tools/list serves inputSchema only, and this schema's inputSchema has no $ref at all.
        String inputSchema = MAPPER.writeValueAsString(root.path("inputSchema"));
        assertThat(inputSchema)
                .as("the inputSchema does not reach into $defs, so nothing served by tools/list can")
                .doesNotContain("$ref");
    }
}
