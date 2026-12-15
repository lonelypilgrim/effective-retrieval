package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 113 (FR-009/FR-015) — the {@code get_test_coverage.schema.json} resource declares the EXPLICIT,
 * BOUNDED output contract: the {@code status} enum (incl. {@code test_coverage.not_indexed}), the capped
 * {@code entries} array ({@code maxItems}) with the evidence/confidence enums, the {@code notes} honesty
 * scalars, the {@code truncated}/{@code omittedCount}/{@code followupHandle} discipline, and the 256KB
 * {@code maxResponseBytes} ceiling. A registered tool with an under-specified or unbounded schema would break
 * the bounded-response guarantee — this pins it.
 */
class GetTestCoverageSchemaContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void schemaDeclaresBoundedEntriesEvidenceConfidenceAndNotIndexedStatus() throws Exception {
        JsonNode schema = JSON.readTree(Files.readString(schemaFile()));

        assertThat(schema.path("name").textValue()).isEqualTo("get_test_coverage");
        assertThat(schema.path("maxResponseBytes").asInt()).isEqualTo(262_144);

        // input requires an artifactId.
        assertThat(schema.path("inputSchema").path("required").toString()).contains("artifactId");

        // status enum carries both ok + test_coverage.not_indexed.
        JsonNode statusEnum = schema.path("outputSchema").path("oneOf").get(0).path("properties").path("status").path("enum");
        assertThat(statusEnum).isNotEmpty();
        assertThat(statusEnum.toString()).contains("ok", "test_coverage.not_indexed");

        // Feature 399: `entries` left `required` — an array Rule 1 drops when empty, and a
        // coverage page for an unindexed or untested subject carries none. It is still DECLARED,
        // which is what "declares bounded entries" means here, and the `maxItems` pin below is the
        // bound this test is really about.
        JsonNode required = schema.path("outputSchema").path("oneOf").get(0).path("required");
        assertThat(required.toString()).contains("status", "subjectId", "notes");
        assertThat(schema.path("outputSchema").path("oneOf").get(0).path("properties").fieldNames()).toIterable()
                .contains("entries");

        // entries capped at 100; each carries the evidence + confidence enums.
        JsonNode entries = schema.path("outputSchema").path("oneOf").get(0).path("properties").path("entries");
        assertThat(entries.path("maxItems").asInt()).isEqualTo(100);
        JsonNode item = entries.path("items").path("properties");
        assertThat(item.fieldNames()).toIterable()
                .contains("targetId", "targetKind", "evidence", "confidence", "interfaceCoverage");
        assertThat(item.path("evidence").path("enum").toString()).contains("call-evidence", "naming-only");
        assertThat(item.path("confidence").path("enum").toString())
                .contains("EXACT", "INFERRED", "HEURISTIC");

        // notes honesty scalars.
        JsonNode notes = schema.path("outputSchema").path("oneOf").get(0).path("properties").path("notes").path("properties");
        assertThat(notes.fieldNames()).toIterable().contains(
                "callEvidenceCount", "namingOnlyCount", "interfaceAmbiguityCount", "droppedRedundantNaming");

        // truncation discipline.
        JsonNode props = schema.path("outputSchema").path("oneOf").get(0).path("properties");
        assertThat(props.fieldNames()).toIterable().contains("truncated", "omittedCount", "followupHandle");
    }

    @Test
    void schemaDeclaresOptionalDiagnosticsPropertyNotInRequired() throws Exception {
        // Feature 200 — the explanatory diagnostics channel is ADDITIVE: declared on the output schema but
        // NEVER in `required` (present only on honest-empty results), preserving the bounded contract.
        JsonNode schema = JSON.readTree(Files.readString(schemaFile()));

        JsonNode diagnostics = schema.path("outputSchema").path("oneOf").get(0).path("properties").path("diagnostics");
        assertThat(diagnostics.isMissingNode()).isFalse();
        assertThat(diagnostics.path("type").textValue()).isEqualTo("array");

        // the item carries the structured Diagnostic fields with the two coverage codes enumerated.
        JsonNode item = diagnostics.path("items").path("properties");
        assertThat(item.fieldNames()).toIterable().contains("code", "severity", "message");
        assertThat(item.path("code").path("enum").toString())
                .contains("test_coverage.no_entries", "test_coverage.subject_not_coverable",
                        "test_coverage.generation_empty", "index.coverage_empty_extractor",
                        "index.coverage_violation", "index.census_missing", "index.honest_zero");

        // additive: NOT in the required set.
        JsonNode required = schema.path("outputSchema").path("oneOf").get(0).path("required");
        assertThat(required.toString()).doesNotContain("diagnostics");
    }

    private static Path schemaFile() {
        return ContractSnapshotSupport.projectRoot()
                .resolve("retrieval-mcp/src/main/resources/mcp/tools/get_test_coverage.schema.json");
    }
}
