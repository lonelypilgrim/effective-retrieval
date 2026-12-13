package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.api.model.structural.MatchedAttribute;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import io.effective.retrieval.mcp.OutputClosureReplyTest;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;

/**
 * Feature 505 (FR-005, plan D5, T010): the served {@code resolve_symbol} {@code outputSchema} admits the
 * new {@code location} on every row shape, including the &ge; 8-row hoisted page, and still rejects a
 * wrong-typed coordinate. Payloads are validated after {@code *Defaults} restoration, the repository's
 * convention ({@link OutputClosureReplyTest#restore}).
 */
class ResolveSymbolLocationSchemaTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PATH = "src/main/java/com/acme/OrderService.java";
    private static final SourceLocation UNKNOWN =
            new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE);

    private static JsonNode schema() {
        return ServedSchemas.served().outputSchema("resolve_symbol");
    }

    private static ResolvedRef ref(int i, SourceLocation location) {
        return new ResolvedRef("java.method:com.acme.OrderService#place" + i + "()", "java.method", "place" + i,
                "com.acme.OrderService#place" + i + "()", Confidence.EXACT,
                // As the service builds them: the matched name is always present, so the list is never
                // stripped as empty.
                List.of(new MatchedAttribute("name", List.of("place" + i), false)), PATH, location, i + 1);
    }

    private static SourceLocation range(int i) {
        return new SourceLocation(PATH, 10 * i + 1, 10 * i + 5, RangePrecision.ARTIFACT_RANGE,
                CoordinateSource.PRIMARY_EVIDENCE);
    }

    private static JsonNode wire(ResolveSymbolOutcome outcome) throws Exception {
        return JSON.readTree(ResponseJson.toJson(ResolveSymbolTool.toPayload(outcome)));
    }

    private static ResolveSymbolOutcome unique(SourceLocation location) {
        return ResolveSymbolOutcome.unique(ref(0, location), "gen-1", GenerationFreshnessState.CURRENT, List.of());
    }

    private static ResolveSymbolOutcome candidates(int n, IntFunction<SourceLocation> location) {
        List<ResolvedRef> rows = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            rows.add(ref(i, location.apply(i)));
        }
        return ResolveSymbolOutcome.candidates(rows, 0, "gen-1", GenerationFreshnessState.CURRENT, List.of());
    }

    private static List<String> violations(JsonNode wire) {
        return SchemaValidator.validate(schema(), OutputClosureReplyTest.restore(wire)).stream()
                .map(SchemaValidator.Violation::toString).toList();
    }

    @Test
    void everyRowShapeValidatesAgainstTheServedSchema() throws Exception {
        SourceLocation fileOnly = new SourceLocation(PATH, null, null, RangePrecision.FILE_ONLY,
                CoordinateSource.PRIMARY_EVIDENCE);

        assertThat(violations(wire(unique(range(1))))).isEmpty();
        assertThat(violations(wire(unique(fileOnly)))).isEmpty();
        assertThat(violations(wire(unique(UNKNOWN)))).isEmpty();
        assertThat(violations(wire(candidates(2, ResolveSymbolLocationSchemaTest::range)))).isEmpty();
    }

    @Test
    void aNineRowPageHoistsThePrecisionPairAndValidatesOnceRestored() throws Exception {
        JsonNode wire = wire(candidates(9, ResolveSymbolLocationSchemaTest::range));

        assertThat(JSON.convertValue(wire.path("candidatesDefaults").path("location"), java.util.Map.class))
                .isEqualTo(java.util.Map.of("rangePrecision", "ARTIFACT_RANGE", "coordinateSource", "PRIMARY_EVIDENCE"));
        for (JsonNode row : wire.path("candidates")) {
            assertThat(row.path("location").has("rangePrecision")).isFalse();
            assertThat(row.path("location").has("coordinateSource")).isFalse();
        }
        assertThat(violations(wire)).isEmpty();
    }

    @Test
    void nineUnknownRowsLoseTheirEmptiedLocationAndRestoreFromTheDefaults() throws Exception {
        JsonNode wire = wire(candidates(9, i -> UNKNOWN));

        for (JsonNode row : wire.path("candidates")) {
            assertThat(row.has("location")).as("an emptied location is stripped").isFalse();
        }
        JsonNode restored = OutputClosureReplyTest.restore(wire);
        for (JsonNode row : restored.path("candidates")) {
            assertThat(JSON.convertValue(row.path("location"), java.util.Map.class))
                    .isEqualTo(java.util.Map.of("rangePrecision", "UNKNOWN", "coordinateSource", "NONE"));
        }
        assertThat(violations(wire)).isEmpty();
    }

    @Test
    void aWrongTypedCoordinateIsRejected() throws Exception {
        ObjectNode wire = (ObjectNode) wire(unique(range(1)));
        ((ObjectNode) wire.path("unique").path("location")).put("startLine", "11");

        // The untouched payload validates (everyRowShapeValidatesAgainstTheServedSchema); only the type moved.
        // The validator reports the oneOf failure and the unique branch's nested cause, at its pointer.
        assertThat(violations(wire)).anySatisfy(v -> assertThat(v).startsWith("/unique/location/startLine [type]"));
    }

    /**
     * Pre-existing defect found by T010 (spec FR-010): the CANDIDATES branch required {@code diagnostics},
     * which the shared serializer strips when empty, so every plain ambiguous reply failed the served
     * schema, with or without {@code location}. Feature 399 had relaxed only the unique branch.
     */
    @Test
    void aCandidatesPageWithoutDiagnosticsValidatesWithOrWithoutLocation() throws Exception {
        JsonNode legacy = wire(candidates(2, i -> null));
        assertThat(legacy.has("diagnostics")).as("empty diagnostics are stripped").isFalse();
        assertThat(legacy.path("candidates").get(0).has("location")).isFalse();

        assertThat(violations(legacy)).isEmpty();
        assertThat(schema().path("oneOf").get(1).path("required")).extracting(JsonNode::asText)
                .containsExactly("candidates", "omittedCount", "truncated", "generationId", "freshness");
    }

    @Test
    void theRowRequiredListIsTheMergeBaseList() {
        assertThat(schema().path("definitions").path("resolvedRow").path("required"))
                .extracting(JsonNode::asText)
                .containsExactly("artifactId", "kind", "name", "qualifiedName", "confidence", "matchedAttributes",
                        "sourceLocation", "rank");
        assertThat(schema().path("definitions").path("resolvedRow").path("properties").path("location")
                .has("required")).isFalse();
    }
}
