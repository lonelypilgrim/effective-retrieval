package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 111 (FR-003/FR-014, SC-002) — the {@code get_architecture.schema.json} resource declares the
 * EXPLICIT, BOUNDED output contract: the typed sections, the per-list caps ({@code maxItems}), the
 * {@code truncated}/{@code omittedCount} discipline, the required totals, the {@code status} enum (incl.
 * {@code architecture.not_indexed}), and the 256KB {@code maxResponseBytes} ceiling. A registered tool with
 * an under-specified or unbounded schema would break the bounded-response guarantee — this pins it.
 */
class GetArchitectureSchemaContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void schemaDeclaresBoundedTypedSectionsCapsAndTheNotIndexedStatus() throws Exception {
        JsonNode schema = JSON.readTree(Files.readString(schemaFile()));

        assertThat(schema.path("name").textValue()).isEqualTo("get_architecture");
        assertThat(schema.path("maxResponseBytes").asInt()).isEqualTo(262_144);

        // status enum carries both ok + architecture.not_indexed.
        JsonNode statusEnum = schema.path("outputSchema").path("properties").path("status").path("enum");
        assertThat(statusEnum).isNotEmpty();
        assertThat(statusEnum.toString()).contains("ok", "architecture.not_indexed");

        // totals is required and carries the FULL headline counts.
        JsonNode required = schema.path("outputSchema").path("required");
        assertThat(required.toString()).contains("status", "totals");
        JsonNode totals = schema.path("outputSchema").path("properties").path("totals").path("properties");
        assertThat(totals.fieldNames()).toIterable().contains(
                "artifactCount", "graphLinkCount", "distinctKinds", "distinctLinkTypes",
                "distinctRoles", "distinctRoots");

        JsonNode props = schema.path("outputSchema").path("properties");
        // every typed section is present.
        assertThat(props.fieldNames()).toIterable().contains(
                "kinds", "linkTypes", "roles", "roots", "entrypoints", "persistence", "security",
                "topDegree", "tests", "clusters", "uncertainty");

        // the count lists are capped at 40 and carry truncated/omittedCount.
        JsonNode countList = schema.path("outputSchema").path("$defs").path("countList");
        assertThat(countList.path("properties").path("entries").path("maxItems").asInt()).isEqualTo(40);
        assertThat(countList.path("properties").fieldNames()).toIterable()
                .contains("entries", "truncated", "omittedCount");

        // the anchor lists are capped at 25 and the anchor item carries id/kind/name/degree (+ optional
        // role/entityCount/changesetCount).
        JsonNode anchorList = schema.path("outputSchema").path("$defs").path("anchorList");
        assertThat(anchorList.path("properties").path("anchors").path("maxItems").asInt()).isEqualTo(25);
        JsonNode anchorItem = anchorList.path("properties").path("anchors").path("items").path("properties");
        assertThat(anchorItem.fieldNames()).toIterable()
                .contains("id", "kind", "name", "role", "degree", "entityCount", "changesetCount");

        // clusters + uncertainty arrays are capped at 16 / 25 respectively.
        assertThat(props.path("clusters").path("properties").path("top").path("maxItems").asInt())
                .isEqualTo(16);
        assertThat(props.path("uncertainty").path("properties").path("codes").path("maxItems").asInt())
                .isEqualTo(25);
    }

    private static Path schemaFile() {
        return ContractSnapshotSupport.projectRoot()
                .resolve("retrieval-mcp/src/main/resources/mcp/tools/get_architecture.schema.json");
    }
}
