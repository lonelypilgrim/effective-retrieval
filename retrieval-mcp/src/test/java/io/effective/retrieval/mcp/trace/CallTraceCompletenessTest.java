package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370, User Story 1's Independent Test: N calls produce exactly N COMPLETE entries.
 *
 * <p>Without this, a hook that writes entries missing shape, digest, predicates, generation or
 * outcome passes every other US1 test -- byte identity only constrains the response, and the
 * captured-events test only constrains deferral and rejection. This is the test that says the
 * instrument actually records what it claims to record.
 */
class CallTraceCompletenessTest {

    @Test
    void nCallsProduceExactlyNEntriesInOrderWithEveryRequiredField(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "get_tool_docs", "{}"),
                TraceServerFixture.call(2, "search_source", "{\"query\":\"savePatient\"}"),
                TraceServerFixture.call(3, "get_tool_docs", "{}"));

        List<JsonNode> entries = run.entries();
        assertThat(entries).hasSize(3);

        for (int i = 0; i < entries.size(); i++) {
            JsonNode entry = entries.get(i);
            assertThat(entry.path("seq").asInt()).isEqualTo(i + 1);
            assertThat(entry.path("kind").asText()).isEqualTo("entry");
            assertThat(entry.path("tool").asText()).isNotBlank();
            assertThat(entry.path("outcome").asText())
                    .isIn("ok", "tool_error", "rejected_before_execute");
            assertThat(entry.path("digest").asText()).matches("[0-9a-f]{32}");
            assertThat(entry.has("shape")).isTrue();
            assertThat(entry.path("durationMs").asLong()).isGreaterThanOrEqualTo(0L);
            assertThat(entry.has("resultBytes")).isTrue();
            assertThat(entry.has("deferred")).isTrue();
            assertThat(entry.has("generationId"))
                    .as("an unbound generation is recorded as null, never omitted")
                    .isTrue();
        }
        assertThat(entries.get(0).path("tool").asText()).isEqualTo("get_tool_docs");
        assertThat(entries.get(1).path("tool").asText()).isEqualTo("search_source");
        assertThat(entries.get(2).path("tool").asText()).isEqualTo("get_tool_docs");
    }

    @Test
    void aPredicateBearingCallCarriesExactPredicateBits(@TempDir Path dir) throws Exception {
        // If DerivedPredicates were never wired into the hook, count (d) would read zero forever
        // while every other test still passed. Exact bits, not merely "predicates is present".
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_source", "{\"query\":\"savePatient\"}"));

        JsonNode predicates = run.entries().get(0).path("predicates").path("query");
        assertThat(predicates.isMissingNode()).isFalse();
        assertThat(predicates.path("matchesIdentifierGrammar").asBoolean()).isTrue();
        assertThat(predicates.path("containsPathSeparator").asBoolean()).isFalse();
        assertThat(predicates.path("containsGlobOrRegexMetacharacter").asBoolean()).isFalse();
        assertThat(predicates.path("isFullyQualifiedName").asBoolean()).isFalse();
    }

    @Test
    void aPathShapedQueryOnTheSamePairRecordsTheOppositeBits(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_source",
                        "{\"query\":\"src/main/java/Foo.java\"}"));

        JsonNode predicates = run.entries().get(0).path("predicates").path("query");
        assertThat(predicates.path("containsPathSeparator").asBoolean()).isTrue();
        assertThat(predicates.path("matchesIdentifierGrammar").asBoolean()).isFalse();
    }

    @Test
    void aToolWithNoMappedParameterCarriesNoPredicates(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "get_tool_docs", "{}"));

        JsonNode predicates = run.entries().get(0).path("predicates");
        assertThat(predicates.isMissingNode() || predicates.isNull()).isTrue();
    }

    @Test
    void theShapeNamesDeclaredParametersAndCountsTheRest(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_source",
                        "{\"query\":\"savePatient\",\"maxResults\":5}"));

        JsonNode shape = run.entries().get(0).path("shape");
        assertThat(shape.path("params").path("query").asText()).isEqualTo("string");
        assertThat(shape.path("params").path("maxResults").asText()).isEqualTo("number");
        assertThat(shape.path("unknownTopLevelKeys").asInt()).isZero();
    }

    @Test
    void manyMidSizeValuesTripTheDigestCeilingAndTheEntrySaysSo(@TempDir Path dir) throws Exception {
        // The bound the diff gate found silent: a SPREAD of mid-size values exceeds the canonical
        // ceiling while tripping no depth, breadth, node or per-value cap, so shape.truncated would
        // have stayed false while the digest was quietly bounded -- and FR-016a(b) would then count
        // two different argument sets as a repeat with nothing in the record to explain it.
        StringBuilder include = new StringBuilder("[");
        for (int i = 0; i < 100; i++) {
            include.append(i == 0 ? "" : ",").append('"').append("v".repeat(1000)).append(i).append('"');
        }
        include.append(']');

        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_source",
                        "{\"query\":\"x\",\"include\":" + include + "}"));

        JsonNode shape = run.entries().get(0).path("shape");
        assertThat(shape.path("truncated").asBoolean())
                .as("the digest hit its ceiling, so the entry must report a bound (FR-002d)")
                .isTrue();
    }

    @Test
    void oneSessionIdCoversEveryEntryInTheRun(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "get_tool_docs", "{}"),
                TraceServerFixture.call(2, "get_tool_docs", "{}"));

        assertThat(run.header().path("sessionId").asText()).matches("[0-9a-f]{32}");
        assertThat(run.recordFile().getFileName().toString())
                .isEqualTo(run.header().path("sessionId").asText() + ".jsonl");
        assertThat(run.entries()).hasSize(2);
    }
}
