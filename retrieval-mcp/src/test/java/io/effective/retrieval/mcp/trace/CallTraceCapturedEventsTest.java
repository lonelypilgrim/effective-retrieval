package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-006, US1.6): WHICH events become entries, and how they are distinguished.
 *
 * <p>The outcome distinction is not cosmetic. "The tool ran and failed" and "the call was rejected
 * before any tool ran" are different facts about the agent, and collapsing them would make the
 * counts describe ER's parameter validation rather than agent behaviour.
 */
class CallTraceCapturedEventsTest {

    @Test
    void anUnknownParameterIsRecordedAsRejectedBeforeExecute(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_artifacts",
                        "{\"query\":\"Patient\",\"definitelyNotAParameter\":true}"));

        List<JsonNode> entries = run.entries();
        assertThat(entries).hasSize(1);
        assertThat(entries.get(0).path("outcome").asText())
                .isEqualTo(TraceEntry.OUTCOME_REJECTED);
        assertThat(entries.get(0).path("errorCode").asText()).isEqualTo("invalid_parameters");
    }

    @Test
    void aRejectionIsDistinctFromAToolThatRanAndFailed(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_artifacts",
                        "{\"query\":\"Patient\",\"definitelyNotAParameter\":true}"),
                TraceServerFixture.call(2, "get_code_fragment", "{\"artifactId\":\"nope\"}"));

        List<JsonNode> entries = run.entries();
        assertThat(entries).hasSize(2);
        assertThat(entries.get(0).path("outcome").asText()).isEqualTo(TraceEntry.OUTCOME_REJECTED);
        assertThat(entries.get(1).path("outcome").asText())
                .as("a tool that executed must not be reported as rejected-before-execute")
                .isNotEqualTo(TraceEntry.OUTCOME_REJECTED);
    }

    @Test
    void anUnknownToolIsRecordedAsRejectedBeforeExecute(@TempDir Path dir) throws Exception {
        // FR-006: the agent asked for something that does not exist. That is a different fact about
        // the agent than a tool that ran and failed, and the diff gate caught this landing in the
        // tool_error arm -- where a test pinning only count and name could not see it.
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "no_such_tool", "{}"));

        List<JsonNode> entries = run.entries();
        assertThat(entries).hasSize(1);
        assertThat(entries.get(0).path("tool").asText())
                .as("the caller's arbitrary name must not reach the record (FR-013)")
                .isEqualTo(TraceEntry.UNREGISTERED_TOOL);
        assertThat(entries.get(0).path("outcome").asText()).isEqualTo(TraceEntry.OUTCOME_REJECTED);
        assertThat(entries.get(0).path("errorCode").asText()).isEqualTo("unknown_tool");
    }

    @Test
    void anUnknownToolIsRecordedExactlyOnce(@TempDir Path dir) throws Exception {
        // The reject seam records BEFORE gateway.invoke, and the exception arms record after. A
        // missing hand-off between them would write the same call twice.
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "no_such_tool", "{}"),
                TraceServerFixture.call(2, "get_tool_docs", "{}"));

        List<JsonNode> entries = run.entries();
        assertThat(entries).hasSize(2);
        assertThat(entries.get(0).path("seq").asInt()).isEqualTo(1);
        assertThat(entries.get(1).path("seq").asInt()).isEqualTo(2);
        assertThat(entries.get(1).path("tool").asText()).isEqualTo("get_tool_docs");
    }

    @Test
    void nonToolCallMethodsProduceZeroEntries(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}",
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}",
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

        assertThat(run.entries())
                .as("only tool calls are agent behaviour; protocol traffic is not")
                .isEmpty();
        assertThat(run.header()).isNotNull();
    }

    @Test
    void aNotificationShapedToolCallIsStillRecorded(@TempDir Path dir) throws Exception {
        // No id, so no response is written -- but the tool still ran, so the agent still acted.
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                "{\"jsonrpc\":\"2.0\",\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"get_tool_docs\",\"arguments\":{}}}");

        assertThat(run.entries()).hasSize(1);
    }

    @Test
    void everyEntryCarriesTheDeferralFieldEvenWhenFalse(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "get_tool_docs", "{}"));

        JsonNode entry = run.entries().get(0);
        assertThat(entry.has("deferred")).isTrue();
        assertThat(entry.path("deferred").asBoolean()).isFalse();
    }

    @Test
    void aDeferredRetrievalIsItselfAnOrdinaryEntry(@TempDir Path dir) throws Exception {
        // US1.6: the later fetch of a deferred result is a tools/call like any other. No separate
        // mechanism exists, and none should -- a second capture path is a second thing to drift.
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "get_tool_docs", "{}"),
                TraceServerFixture.call(2, "read_cached_result", "{\"resultHandle\":\"absent\"}"));

        List<JsonNode> entries = run.entries();
        assertThat(entries).hasSize(2);
        assertThat(entries.get(1).path("tool").asText()).isEqualTo("read_cached_result");
        assertThat(entries.get(1).path("seq").asInt()).isEqualTo(2);
        assertThat(entries.get(1).path("kind").asText()).isEqualTo("entry");
    }

    @Test
    void resultBytesAreRecordedForASuccessfulCall(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "get_tool_docs", "{}"));

        assertThat(run.entries().get(0).path("resultBytes").asLong()).isPositive();
    }

    @Test
    void aMalformedParamsBlockDoesNotCorruptTheRecord(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{}}",
                TraceServerFixture.call(2, "get_tool_docs", "{}"));

        // The first call never names a tool, so it fails before the capture point; the second is
        // recorded normally with seq 1. The record stays well formed either way.
        List<JsonNode> entries = run.entries();
        assertThat(entries).hasSize(1);
        assertThat(entries.get(0).path("tool").asText()).isEqualTo("get_tool_docs");
        assertThat(entries.get(0).path("seq").asInt()).isEqualTo(1);
    }
}
