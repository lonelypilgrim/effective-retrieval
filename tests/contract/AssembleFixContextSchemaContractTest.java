package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 086 (FR-012/FR-015) — the {@code assemble_fix_context.schema.json} resource declares the EXPLICIT,
 * BOUNDED output contract: the three-value {@code status} enum (incl. both the unsupported-kind and
 * not-indexed diagnostics), the capped {@code callers}/{@code callees} neighbor lists with the DISTINCT
 * confidence + resolutionStrategy enums, the capped file lists, the Feature 167 shared uncertainty block
 * (clean flag + strict count fields + enumerated heuristicLinks/unpinnedCalls), and the 256KB
 * {@code maxResponseBytes} ceiling.
 * A registered tool with an under-specified or unbounded schema would break the bounded-response guarantee.
 */
class AssembleFixContextSchemaContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void schemaDeclaresBoundedNeighborsDistinctHonestyEnumsAndBothDiagnostics() throws Exception {
        JsonNode schema = JSON.readTree(Files.readString(schemaFile()));

        assertThat(schema.path("name").textValue()).isEqualTo("assemble_fix_context");
        assertThat(schema.path("maxResponseBytes").asInt()).isEqualTo(262_144);
        assertThat(schema.path("inputSchema").path("required").toString()).contains("artifactId");

        // 187: the direct payload schema is now outputSchema.oneOf[0] (oneOf[1] = deferred envelope).
        JsonNode directOutput = directOutput(schema);
        // status enum carries ok + BOTH distinct diagnostics.
        JsonNode statusEnum = directOutput.path("properties").path("status").path("enum");
        assertThat(statusEnum.toString()).contains("ok",
                "fix_context.unsupported_subject_kind", "fix_context.not_indexed");

        JsonNode required = directOutput.path("required");
        assertThat(required.toString()).contains("status", "callers", "callees");
        // C-1 (167 remediation): uncertainty is ABSENT on the error envelope (FR-008/FR-017), so it MUST NOT be
        // in the flat top-level required array — a served not-indexed/unsupported envelope must still validate.
        assertThat(required.toString()).doesNotContain("uncertainty");

        // neighbor list capped at 50; each neighbor carries DISTINCT confidence + resolutionStrategy enums.
        JsonNode neighborDef = schema.path("outputSchema").path("$defs").path("neighborList");
        JsonNode neighbors = neighborDef.path("properties").path("neighbors");
        assertThat(neighbors.path("maxItems").asInt()).isEqualTo(50);
        JsonNode neighborItem = neighbors.path("items").path("properties");
        assertThat(neighborItem.fieldNames()).toIterable()
                .contains("id", "kind", "name", "confidence", "resolutionStrategy",
                        "candidateCount", "interfaceCoverage")
                // Feature 440: the wire has used id/kind/name since feature 130 (FixContextNeighborHoistTest).
                .doesNotContain("targetId", "targetKind", "targetName");
        assertThat(neighborItem.path("confidence").path("enum").toString())
                .contains("EXACT", "INFERRED", "HEURISTIC");
        assertThat(neighborItem.path("resolutionStrategy").path("enum").toString())
                .contains("exact-member", "single-implementor-interface", "declaring-class-fallback", "unknown");
        // the neighbor list carries the truncation discipline incl. the section-disambiguated followupHandle.
        assertThat(neighborDef.path("properties").fieldNames()).toIterable()
                .contains("neighbors", "truncated", "omittedCount", "followupHandle");

        // file lists are capped at 50 with the same truncation discipline.
        JsonNode fileDef = schema.path("outputSchema").path("$defs").path("fileList");
        assertThat(fileDef.path("properties").path("paths").path("maxItems").asInt()).isEqualTo(50);
        assertThat(fileDef.path("properties").fieldNames()).toIterable()
                .contains("paths", "truncated", "omittedCount", "followupHandle");
        assertThat(directOutput.path("properties").path("likelyChangeFiles")
                .path("$ref").textValue()).isEqualTo("#/$defs/fileList");
        assertThat(directOutput.path("properties").path("doNotTouchFiles")
                .path("$ref").textValue()).isEqualTo("#/$defs/fileList");

        // Feature 167 (re-baselined): the uncertainty block is the shared full-surface block — clean flag +
        // strict count fields + enumerated heuristicLinks/unpinnedCalls + interfaceDispatchCount (the legacy
        // four scalar counts + the empty `codes` list are gone, superseded by the shared block).
        JsonNode uncertainty = directOutput.path("properties").path("uncertainty")
                .path("properties");
        assertThat(uncertainty.fieldNames()).toIterable().contains(
                "clean", "heuristicLinkCount", "inferredLinkCount", "heuristicLinks", "unpinnedCalls",
                "interfaceDispatchCount", "truncated", "omittedCount", "followupHandle", "note");
        assertThat(uncertainty.fieldNames()).toIterable().doesNotContain(
                "inferredNeighborCount", "interfaceAmbiguityCount", "codes");
    }

    /**
     * Feature 153 (T027, gate-3 I2) — the {@code risk} {@code $def} enumerates the CLOSED reason-code(9) /
     * missingEvidence(3) / configWarnings(2) sets, declares the {@code dominantAxis} enum, and REQUIRES
     * {@code basis}. The flat top-level {@code required} array stays {@code [status,callers,callees,uncertainty]}
     * — {@code risk} is NOT in it (error packets carry {@code risk == null}; presence-on-ok is pinned by
     * behavior + the runtime gate).
     */
    @Test
    void riskDefEnumeratesClosedSetsAndRequiresBasisButIsNotInFlatRequired() throws Exception {
        JsonNode schema = JSON.readTree(Files.readString(schemaFile()));

        // 187: direct payload schema is outputSchema.oneOf[0].
        JsonNode directOutput = directOutput(schema);
        // gate-3 I2: risk is NOT in the flat top-level required array.
        assertThat(directOutput.path("required").toString()).doesNotContain("risk");
        // risk property refs the $def.
        assertThat(directOutput.path("properties").path("risk").path("$ref").textValue())
                .isEqualTo("#/$defs/risk");

        JsonNode riskDef = schema.path("outputSchema").path("$defs").path("risk");
        assertThat(riskDef.path("type").toString()).contains("object", "null");
        assertThat(riskDef.path("required").toString())
                .contains("overall", "dominantAxis", "subScores", "weights", "basis");
        // Feature 440 (FR-009): configWarnings is observed absent on the wire (Rule 1 strips an empty list), so it
        // is declared but not required.
        assertThat(riskDef.path("required").toString()).doesNotContain("configWarnings");
        assertThat(riskDef.path("properties").has("configWarnings")).isTrue();

        // dominantAxis enum = the four axis names.
        assertThat(riskDef.path("properties").path("dominantAxis").path("enum").toString())
                .contains("testGap", "blastRadius", "dataRisk", "uncertainty");

        JsonNode subItem = riskDef.path("properties").path("subScores").path("items").path("properties");
        // reason-code CLOSED enum (9).
        String reasons = subItem.path("reasons").path("items").path("enum").toString();
        assertThat(reasons).contains("NO_COVERING_TESTS", "NAMING_ONLY_COVERAGE", "MANY_CALLERS",
                "PUBLIC_ENTRYPOINT", "PERSISTED_ENTITY_MEMBER", "DEPRECATED_DECLARATION",
                "HEURISTIC_LINKS_ONLY", "UNRESOLVED_CANDIDATES", "INTERFACE_AMBIGUITY");
        assertThat(reasons).doesNotContain("WRITES_TABLES");
        // missingEvidence CLOSED enum (3).
        assertThat(subItem.path("missingEvidence").path("items").path("enum").toString())
                .contains("no-persistence-link", "no-churn-data", "no-exact-call-edges");
        // configWarnings CLOSED enum (2).
        assertThat(riskDef.path("properties").path("configWarnings").path("items").path("enum").toString())
                .contains("changeRisk.malformed_settings", "changeRisk.unknown_key");
        // basis REQUIRED + non-empty.
        assertThat(riskDef.path("properties").path("basis").path("minLength").asInt()).isGreaterThanOrEqualTo(1);
    }

    /** 187: the DIRECT payload branch of the oneOf(direct, deferred-envelope) outputSchema. */
    private static JsonNode directOutput(JsonNode schema) {
        return schema.path("outputSchema").path("oneOf").path(0);
    }

    private static Path schemaFile() {
        return ContractSnapshotSupport.projectRoot()
                .resolve("retrieval-mcp/src/main/resources/mcp/tools/assemble_fix_context.schema.json");
    }
}
