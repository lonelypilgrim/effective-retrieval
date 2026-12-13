package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-002, FR-005): the on-disk field contract.
 *
 * <p>The load-bearing case is the unbound generation. An omitted key and a recorded absence are
 * different facts, and only one of them is honest: a reader that cannot distinguish "no generation
 * was bound" from "this writer did not record generations" cannot slice by generation at all
 * (FR-018).
 */
class TraceSerializationTest {

    @Test
    void headerCarriesItsExactLiteralsAndAnExplicitNullGeneration() throws Exception {
        TraceHeader header = new TraceHeader(TraceHeader.SCHEMA_VERSION, TraceHeader.CAPTURE_LEVEL,
                "0123456789abcdef0123456789abcdef", 1_000L, null,
                CallTraceConfig.ENABLED_BY_ENV, List.of());

        JsonNode node = ResponseJson.mapper().readTree(ResponseJson.toJsonRaw(header));

        // FR-019: a RELATION, not a literal. The version a producer writes must be the producer's
        // own constant AND a member of the reader's declared supported set. Re-pinning this to a
        // new literal after a bump is the same defect at a new value -- feature 378 measured 74
        // such sites propagating from ONE bump, and feature 380's fold wrote a fresh pin one line
        // below the one it was fixing.
        assertThat(node.path("schemaVersion").asInt()).isEqualTo(TraceHeader.SCHEMA_VERSION);
        assertThat(TraceSummariser.SUPPORTED_SCHEMA_VERSIONS).contains(TraceHeader.SCHEMA_VERSION);
        assertThat(node.path("captureLevel").asText()).isEqualTo("shape-only");
        assertThat(node.path("sessionId").asText()).hasSize(32);
        assertThat(node.path("startedAtEpochMs").asLong()).isEqualTo(1_000L);
        assertThat(node.path("enabledBy").asText()).isEqualTo("env");
        assertThat(node.has("generationIdAtStart"))
                .as("an unbound generation is recorded as null, never omitted")
                .isTrue();
        assertThat(node.path("generationIdAtStart").isNull()).isTrue();
    }

    @Test
    void entryCarriesEveryFieldWithAnExplicitNullGeneration() throws Exception {
        TraceEntry entry = new TraceEntry(TraceEntry.KIND, 1, "search_source", TraceEntry.OUTCOME_OK,
                null, new ArgumentShape(Map.of("query", "string"), 0, 0, false),
                "0".repeat(32), Map.of("query", new PredicateSet(true, false, false, false)),
                7L, 512L, false, null);

        JsonNode node = ResponseJson.mapper().readTree(ResponseJson.toJsonRaw(entry));

        assertThat(node.path("kind").asText()).isEqualTo("entry");
        assertThat(node.path("seq").asInt()).isEqualTo(1);
        assertThat(node.path("tool").asText()).isEqualTo("search_source");
        assertThat(node.path("outcome").asText()).isEqualTo("ok");
        assertThat(node.path("digest").asText()).hasSize(32);
        assertThat(node.path("durationMs").asLong()).isEqualTo(7L);
        assertThat(node.path("resultBytes").asLong()).isEqualTo(512L);
        assertThat(node.path("deferred").asBoolean()).isFalse();
        assertThat(node.path("shape").path("params").path("query").asText()).isEqualTo("string");
        assertThat(node.path("predicates").path("query").path("matchesIdentifierGrammar").asBoolean())
                .isTrue();
        assertThat(node.has("generationId")).isTrue();
        assertThat(node.path("generationId").isNull()).isTrue();
    }

    @Test
    void aBoundGenerationRoundTripsAsItsValue() throws Exception {
        TraceEntry entry = new TraceEntry(TraceEntry.KIND, 2, "get_tool_docs", TraceEntry.OUTCOME_OK,
                null, ArgumentShape.empty(), "0".repeat(32), null, 1L, 2L, false, "gen-7");

        JsonNode node = ResponseJson.mapper().readTree(ResponseJson.toJsonRaw(entry));

        assertThat(node.path("generationId").asText()).isEqualTo("gen-7");
    }

    @Test
    void anEntryWithNoMappedParameterOmitsPredicatesRatherThanEmittingAnEmptyObject() throws Exception {
        TraceEntry entry = new TraceEntry(TraceEntry.KIND, 3, "get_tool_docs", TraceEntry.OUTCOME_OK,
                null, ArgumentShape.empty(), "0".repeat(32), Map.of(), 1L, 2L, false, "gen-7");

        assertThat(entry.predicates()).isNull();
        JsonNode node = ResponseJson.mapper().readTree(ResponseJson.toJsonRaw(entry));
        assertThat(node.path("predicates").isNull() || node.path("predicates").isMissingNode()).isTrue();
    }

    @Test
    void anAppendedDiagnosticLineIsDistinguishableFromAnEntry() throws Exception {
        JsonNode node = ResponseJson.mapper().readTree(ResponseJson.toJsonRaw(
                TraceDiagnosticLine.of(TraceDiagnosticCodes.WRITE_FAILED, 5_000L, 4)));

        assertThat(node.path("kind").asText()).isEqualTo("diagnostic");
        assertThat(node.path("kind").asText()).isNotEqualTo(TraceEntry.KIND);
        assertThat(node.path("code").asText()).isEqualTo("trace.write_failed");
        assertThat(node.path("afterSeq").asInt()).isEqualTo(4);
    }

    @Test
    void anEntrySerializesToASingleLineSoOneEntryIsOneAppend() {
        TraceEntry entry = new TraceEntry(TraceEntry.KIND, 1, "search_source", TraceEntry.OUTCOME_OK,
                null, new ArgumentShape(Map.of("query", "string"), 2, 1, true),
                "0".repeat(32), null, 7L, 512L, true, "gen-1");

        assertThat(ResponseJson.toJsonRaw(entry)).doesNotContain("\n");
    }
}
