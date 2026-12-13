package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.structural.MatchedAttribute;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.resolve.ResolveDiagnosticCodes;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import io.effective.retrieval.index.lucene.NearMissCandidate;
import io.effective.retrieval.index.lucene.TokenNearMissCandidate;
import io.effective.retrieval.mcp.OutputClosureReplyTest;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 515 (FR-001, FR-004, FR-009) — the {@code tokenNearMisses} wire shape through the shared
 * serializer, which MCP {@code resolve_symbol} and CLI {@code er resolve} both print, and its place in the
 * served output schema.
 */
class ResolveTokenNearMissPayloadTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Diagnostic NO_MATCH = new Diagnostic(ResolveDiagnosticCodes.NO_MATCH, DiagnosticSeverity.INFO,
            "No competing candidates matched the symbol name.", List.of(), null, List.of(), "retry", "gen-1",
            "core-runtime", Map.of());
    private static final TokenNearMissCandidate TABLE =
            new TokenNearMissCandidate("CUSTODY_TXN", "sql.table:CUSTODY_TXN", List.of("v", "2"));
    private static final NearMissCandidate DAO_NEAR =
            new NearMissCandidate("MybatisStorageDao", 2, "java.class:com.acme.storage.MybatisStorageDao");

    private static ResolveSymbolOutcome none(List<NearMissCandidate> near, List<TokenNearMissCandidate> tokens) {
        return ResolveSymbolOutcome.none("gen-1", GenerationFreshnessState.CURRENT, List.of(NO_MATCH), near, tokens);
    }

    private static JsonNode wire(ResolveSymbolOutcome outcome) throws Exception {
        return JSON.readTree(ResponseJson.toJson(ResolveSymbolTool.toPayload(outcome)));
    }

    private static List<String> keys(JsonNode node) {
        List<String> out = new ArrayList<>();
        for (Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
            out.add(it.next());
        }
        return out;
    }

    private static List<String> violations(JsonNode wire) {
        return SchemaValidator.validate(ServedSchemas.served().outputSchema("resolve_symbol"),
                OutputClosureReplyTest.restore(wire)).stream().map(SchemaValidator.Violation::toString).toList();
    }

    @Test
    void aTokenOnlyReplyIsExactlyTheContractPayload() throws Exception {
        JsonNode expected = JSON.readTree("""
                {"noExactMatch":true,
                 "tokenNearMisses":[{"name":"CUSTODY_TXN","artifactId":"sql.table:CUSTODY_TXN","extraTokens":["v","2"]}],
                 "generationId":"gen-1","freshness":"CURRENT",
                 "diagnostics":[{"code":"resolve.no_match","severity":"INFO",
                                 "message":"No competing candidates matched the symbol name."}]}
                """);

        JsonNode wire = wire(none(List.of(), List.of(TABLE)));

        assertThat(wire).isEqualTo(expected);
        assertThat(keys(wire)).containsExactly("noExactMatch", "tokenNearMisses", "generationId", "freshness",
                "diagnostics");
        assertThat(keys(wire.path("tokenNearMisses").get(0))).containsExactly("name", "artifactId", "extraTokens");
    }

    @Test
    void theKeyFollowsNearMissesWhenBothArePresent() throws Exception {
        JsonNode wire = wire(none(List.of(DAO_NEAR), List.of(TABLE)));

        assertThat(keys(wire)).containsExactly("noExactMatch", "nearMisses", "tokenNearMisses", "generationId",
                "freshness", "diagnostics");
    }

    @Test
    void aRowWithNoAddedPiecesHasNoExtraTokensKey() throws Exception {
        TokenNearMissCandidate same = new TokenNearMissCandidate("CUSTODY_TXN", "sql.table:CUSTODY_TXN", List.of());

        JsonNode row = wire(none(List.of(), List.of(same))).path("tokenNearMisses").get(0);

        assertThat(row).isEqualTo(JSON.readTree("{\"name\":\"CUSTODY_TXN\",\"artifactId\":\"sql.table:CUSTODY_TXN\"}"));
    }

    @Test
    void anEmptyListLeavesTheReplyByteEqualToThePre515Shape() {
        ResolveSymbolOutcome pre515 = ResolveSymbolOutcome.none("gen-1", GenerationFreshnessState.CURRENT,
                List.of(NO_MATCH), List.of(DAO_NEAR));

        String withEmpty = ResponseJson.toJson(ResolveSymbolTool.toPayload(none(List.of(DAO_NEAR), List.of())));

        assertThat(withEmpty).isEqualTo(ResponseJson.toJson(ResolveSymbolTool.toPayload(pre515)));
        assertThat(withEmpty).doesNotContain("tokenNearMisses");
    }

    @Test
    void uniqueAndCandidatesNeverCarryTheKeyEvenIfTheOutcomeHeldRows() {
        ResolvedRef ref = new ResolvedRef(TABLE.artifactId(), "sql.table", "CUSTODY_TXN", null, Confidence.EXACT,
                List.of(new MatchedAttribute("name", List.of("CUSTODY_TXN"), false)), "db/schema.sql",
                new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE), 1);
        ResolveSymbolOutcome unique = new ResolveSymbolOutcome(ResolveSymbolOutcome.Variant.UNIQUE, ref, List.of(),
                0, false, "gen-1", GenerationFreshnessState.CURRENT, List.of(), List.of(), List.of(TABLE));
        ResolveSymbolOutcome candidates = new ResolveSymbolOutcome(ResolveSymbolOutcome.Variant.CANDIDATES, null,
                List.of(ref, ref), 0, false, "gen-1", GenerationFreshnessState.CURRENT, List.of(), List.of(),
                List.of(TABLE));

        assertThat(ResponseJson.toJson(ResolveSymbolTool.toPayload(unique))).doesNotContain("tokenNearMisses");
        assertThat(ResponseJson.toJson(ResolveSymbolTool.toPayload(candidates))).doesNotContain("tokenNearMisses");
    }

    @Test
    void everyNoneShapeValidatesAgainstTheServedSchemaOnExactlyOneBranch() throws Exception {
        TokenNearMissCandidate same = new TokenNearMissCandidate("CUSTODY_TXN", "sql.table:CUSTODY_TXN", List.of());

        assertThat(violations(wire(none(List.of(), List.of(TABLE))))).isEmpty();
        assertThat(violations(wire(none(List.of(DAO_NEAR), List.of(TABLE, same))))).isEmpty();
        assertThat(violations(wire(none(List.of(), List.of())))).isEmpty();
    }

    @Test
    void theSchemaDeclaresTheRowShapeSoAWrongTypeIsRejected() throws Exception {
        ObjectNode wire = (ObjectNode) wire(none(List.of(), List.of(TABLE)));
        ObjectNode row = (ObjectNode) ((ArrayNode) wire.path("tokenNearMisses")).get(0);
        row.put("extraTokens", "v2");

        assertThat(violations(wire)).isNotEmpty();

        row.set("extraTokens", JSON.createArrayNode().add("v").add("2"));
        row.remove("artifactId");
        assertThat(violations(wire)).as("artifactId is required on a row").isNotEmpty();
    }

    @Test
    void theManualStatesTheNewList() {
        assertThat(ResolveSymbolTool.MANUAL).endsWith(
                "A no_match also lists tokenNearMisses: up to 5 indexed names whose identifier pieces all occur "
                        + "in the requested name (needing at least two pieces of two or more characters), with "
                        + "extraTokens naming the pieces the request adds; absent when none qualify.");
    }
}
