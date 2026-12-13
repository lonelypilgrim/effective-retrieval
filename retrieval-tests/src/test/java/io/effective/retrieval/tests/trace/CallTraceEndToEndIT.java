package io.effective.retrieval.tests.trace;

import io.effective.retrieval.cli.commands.McpTraceCommand;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import io.effective.retrieval.mcp.trace.CallTraceConfig;
import io.effective.retrieval.mcp.trace.CallTraceRecorder;
import io.effective.retrieval.mcp.trace.TraceConfigResources;
import io.effective.retrieval.mcp.trace.TraceHeader;
import io.effective.retrieval.mcp.trace.TraceSummariser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370: the whole instrument, end to end -- real server, real record, real summariser, real
 * operator rendering.
 *
 * <p>Every layer below has its own tests, and each of them stubs its neighbours. This is the only
 * test where a mis-wiring BETWEEN layers shows up: a hook that records fields the summariser does
 * not read, or a summariser whose counts the command cannot render, passes everything else.
 */
class CallTraceEndToEndIT {

    private static final String[] SESSION = {
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}",
            call(2, "search_source", "{\"query\":\"savePatient\"}"),
            call(3, "search_source", "{\"query\":\"savePatient\"}"),
            call(4, "get_code_fragment", "{\"artifactId\":\"anything\"}"),
            call(5, "assemble_related_context", "{\"artifactId\":\"anything\"}"),
            call(6, "search_source", "{\"query\":\"src/main/java/Foo.java\"}"),
    };

    private static String call(int id, String tool, String argumentsJson) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\",\"params\":{"
                + "\"name\":\"" + tool + "\",\"arguments\":" + argumentsJson + "}}";
    }

    private static void runServer(Path traceDir) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        McpToolGateway gateway = McpServerMain.gatewayForTier(true);
        AtomicLong clock = new AtomicLong(1_000L);
        CallTraceRecorder recorder = CallTraceRecorder.open(
                new CallTraceConfig(traceDir, CallTraceConfig.ENABLED_BY_ENV),
                () -> clock.getAndAdd(3L), err, null);
        McpServerMain.serve(
                new ByteArrayInputStream((String.join("\n", SESSION) + "\n").getBytes(StandardCharsets.UTF_8)),
                out, err, gateway, recorder);
    }

    @Test
    void aRealServerSessionSummarisesIntoAllFourCounts(@TempDir Path dir) throws Exception {
        runServer(dir);

        TraceSummariser.Summary summary =
                new TraceSummariser(TraceConfigResources.load()).summarise(dir);

        assertThat(summary.sessionsRead()).isEqualTo(1);
        assertThat(summary.entriesRead())
                .as("five tool calls; initialize is not a tool call")
                .isEqualTo(5);
        assertThat(summary.entriesDiscarded()).isZero();
        assertThat(summary.generations()).hasSize(1);

        List<TraceSummariser.CountResult> counts = summary.generations().get(0).counts();
        assertThat(counts.stream().map(TraceSummariser.CountResult::name))
                .containsExactlyInAnyOrder(
                        "compositeVsPrimitiveTrajectories",
                        "repeatCallIncidence",
                        "hitListFollowThrough",
                        "identifierShapedArrivals");
    }

    @Test
    void theCountsFromARealSessionAreTheHandDerivedValues(@TempDir Path dir) throws Exception {
        runServer(dir);

        TraceSummariser.Summary summary =
                new TraceSummariser(TraceConfigResources.load()).summarise(dir);
        Map<String, TraceSummariser.CountResult> byName = summary.generations().get(0).counts()
                .stream().collect(java.util.stream.Collectors.toMap(
                        TraceSummariser.CountResult::name, c -> c));

        // Every tool call errors on this unbound server, which does not affect the three counts
        // below: trajectory reads tool CLASS, repeat reads tool + digest, and predicates are
        // computed from ARGUMENTS. Only follow-through filters on outcome -- see its note.
        // One session, and it reached a composite tool.
        assertThat(byName.get("compositeVsPrimitiveTrajectories").value())
                .isEqualTo(Map.of("composite", 1, "primitive", 0));
        // The two identical search_source calls are one repeat group, one event, over 5 calls.
        assertThat(byName.get("repeatCallIncidence").value())
                .isEqualTo(Map.of("events", 1, "groups", 1));
        assertThat(byName.get("repeatCallIncidence").population())
                .isEqualTo(Map.of("calls", 5));
        // Three predicate-bearing calls; two carried a bare identifier, one carried a path.
        assertThat(byName.get("identifierShapedArrivals").value())
                .isEqualTo(Map.of("identifierShaped", 2,
                        "byPair", Map.of("search_source.query", 2)));
        assertThat(byName.get("identifierShapedArrivals").population())
                .isEqualTo(Map.of("callsOnPredicateBearingPairs", 3,
                        "byPair", Map.of("search_source.query", 3)));
        // Follow-through is 0 over a population of 0 here, and that is the honest number rather
        // than a gap: this server has no bound index, so every tool call returns an error and the
        // count's population is "successful hit-list calls". Asserting it anyway is the point --
        // an implementation that counted FAILED hit-list calls would read 3 here and nobody would
        // notice, because the four-count set would still look populated. The behaviour with
        // successful calls is pinned on hand-authored records in TraceSummariserCountsTest, where
        // outcomes can be set independently of whether an index exists.
        assertThat(byName.get("hitListFollowThrough").population())
                .isEqualTo(Map.of("successfulHitListCalls", 0));
        assertThat(byName.get("hitListFollowThrough").value())
                .isEqualTo(Map.of("followed", 0));
    }

    @Test
    void theOperatorRenderingReportsTheSameNumbersAsTheSummary(@TempDir Path dir) throws Exception {
        runServer(dir);

        TraceSummariser.Summary summary = McpTraceCommand.summariser().summarise(dir);
        Map<String, Object> payload = McpTraceCommand.payload(summary, null);
        String table = McpTraceCommand.renderTable(payload);

        assertThat(payload).containsEntry("entriesRead", 5);
        assertThat(payload).containsEntry("sessionsRead", 1);
        assertThat(table).contains("entries read        : 5");
        assertThat(table).contains("identifierShapedArrivals");
        assertThat(table).contains("roadmap-247");
    }

    @Test
    void theRecordIsOneWellFormedFileThatOutlivesTheServer(@TempDir Path dir) throws Exception {
        runServer(dir);

        try (var stream = Files.list(dir)) {
            List<Path> files = stream.toList();
            assertThat(files).hasSize(1);
            List<String> lines = Files.readAllLines(files.get(0), StandardCharsets.UTF_8);
            // The property is "one header and exactly the five calls", never a LINE COUNT: feature
            // 381 added a per-session census line, which is not an entry. Pinning the total would
            // pin a fact this test never claimed. Every non-header line is still checked, and a
            // stray entry or an unknown kind still fails.
            long entries = lines.stream().filter(l -> l.contains("\"kind\":\"entry\"")).count();
            assertThat(entries).isEqualTo(5);
            assertThat(lines.get(0)).contains("\"schemaVersion\"");
            for (int i = 1; i < lines.size(); i++) {
                assertThat(lines.get(i))
                        .as("every line after the header declares an allowlisted kind")
                        .containsAnyOf("\"kind\":\"entry\"", "\"kind\":\"diagnostic\"",
                                "\"kind\":\"census\"");
            }
            // FR-019: the producer's own constant, never a literal a bump would have to chase.
            assertThat(lines.get(0))
                    .contains("\"schemaVersion\":" + TraceHeader.SCHEMA_VERSION);
        }
    }

    @Test
    void noArgumentValueFromARealSessionReachesTheRecord(@TempDir Path dir) throws Exception {
        runServer(dir);

        try (var stream = Files.list(dir)) {
            Path file = stream.findFirst().orElseThrow();
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            assertThat(raw).doesNotContain("savePatient");
            assertThat(raw).doesNotContain("src/main/java/Foo.java");
            // ...while still carrying the derived facts those values produced.
            assertThat(raw).contains("matchesIdentifierGrammar");
            assertThat(raw).contains("containsPathSeparator");
        }
    }
}
