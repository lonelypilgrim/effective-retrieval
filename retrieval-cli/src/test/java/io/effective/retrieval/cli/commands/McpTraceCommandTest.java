package io.effective.retrieval.cli.commands;

import io.effective.retrieval.mcp.trace.TraceSummariser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 370 (contracts/mcp-trace-cli.md): the operator surface.
 *
 * <p>Two properties carry the contract. First, "I could not look" and "there was no activity" must
 * be different answers -- an empty summary for an unreadable directory would read as the second
 * while meaning the first. Second, the JSON and table renderings must be the same numbers: they are
 * built from one payload precisely so an operator quoting the table and a script reading the JSON
 * cannot disagree.
 */
class McpTraceCommandTest {

    private static void writeRecord(Path dir, String sessionId, String... entryLines) throws IOException {
        Files.createDirectories(dir);
        // DELIBERATELY version 1, and not the producer constant: with the reader now
        // accepting the declared set {1, 2} (FR-020), these fixtures double as the
        // legacy-version coverage that keeps feature 375's committed corpus readable.
        StringBuilder record = new StringBuilder("{\"schemaVersion\":1,\"captureLevel\":\"shape-only\","
                + "\"sessionId\":\"" + sessionId + "\",\"startedAtEpochMs\":1000,"
                + "\"generationIdAtStart\":\"g1\",\"enabledBy\":\"env\",\"diagnostics\":[]}\n");
        for (String line : entryLines) {
            record.append(line).append('\n');
        }
        Files.writeString(dir.resolve(sessionId + ".jsonl"), record.toString(), StandardCharsets.UTF_8);
    }

    private static String entry(int seq, String tool, String generation) {
        return "{\"kind\":\"entry\",\"seq\":" + seq + ",\"tool\":\"" + tool + "\",\"outcome\":\"ok\","
                + "\"shape\":{\"params\":{},\"nestedKeysElided\":0,\"unknownTopLevelKeys\":0,"
                + "\"truncated\":false},\"digest\":\"" + "0".repeat(32) + "\",\"durationMs\":1,"
                + "\"resultBytes\":10,\"deferred\":false,\"generationId\":\"" + generation + "\"}";
    }

    // ------------------------------------------------------------------ parsing

    @Test
    void aMissingDirOptionIsAUsageError() {
        McpTraceCommand.Options options = McpTraceCommand.parse(new String[] {"--json"});

        assertThat(options.error()).isEqualTo("Missing required option: --dir");
        assertThat(options.directory()).isNull();
    }

    @Test
    void anUnknownOptionIsRejectedRatherThanIgnored() {
        assertThat(McpTraceCommand.parse(new String[] {"--dir", "/tmp/x", "--nope"}).error())
                .contains("Unknown option: --nope");
    }

    @Test
    void bothSpellingsOfEveryOptionParse() {
        McpTraceCommand.Options spaced =
                McpTraceCommand.parse(new String[] {"--dir", "/tmp/x", "--generation", "g1", "--json"});
        McpTraceCommand.Options equals =
                McpTraceCommand.parse(new String[] {"--dir=/tmp/x", "--generation=g1", "--json"});

        assertThat(spaced.directory()).isEqualTo(Path.of("/tmp/x"));
        assertThat(spaced.generation()).isEqualTo("g1");
        assertThat(spaced.json()).isTrue();
        assertThat(equals.directory()).isEqualTo(spaced.directory());
        assertThat(equals.generation()).isEqualTo(spaced.generation());
        assertThat(equals.json()).isTrue();
    }

    // ---------------------------------------------------------------- behaviour

    @Test
    void anUnreadableDirectoryIsAnErrorNotAnEmptySummary(@TempDir Path dir) {
        assertThatThrownBy(() -> McpTraceCommand.summariser().summarise(dir.resolve("absent")))
                .isInstanceOf(IOException.class);
    }

    @Test
    void anEmptyDirectoryIsAnExplicitZeroResult(@TempDir Path dir) throws Exception {
        TraceSummariser.Summary summary = McpTraceCommand.summariser().summarise(dir);
        Map<String, Object> payload = McpTraceCommand.payload(summary, null);

        assertThat(payload).containsEntry("sessionsRead", 0);
        assertThat(payload).containsEntry("entriesRead", 0);
        assertThat(payload.get("generations")).asInstanceOf(
                org.assertj.core.api.InstanceOfAssertFactories.LIST).isEmpty();
    }

    @Test
    void everyPublishedCountCarriesItsPopulation(@TempDir Path dir) throws Exception {
        writeRecord(dir, "s1", entry(1, "search_artifacts", "g1"), entry(2, "get_code_fragment", "g1"));

        Map<String, Object> payload =
                McpTraceCommand.payload(McpTraceCommand.summariser().summarise(dir), null);

        List<?> generations = (List<?>) payload.get("generations");
        assertThat(generations).hasSize(1);
        Map<?, ?> block = (Map<?, ?>) generations.get(0);
        List<?> counts = (List<?>) block.get("counts");
        assertThat(counts).hasSize(4);
        for (Object countObject : counts) {
            Map<?, ?> count = (Map<?, ?>) countObject;
            assertThat(count.get("name")).isNotNull();
            assertThat(count.get("blockedItem")).isNotNull();
            assertThat((Map<?, ?>) count.get("population"))
                    .as("a bare count is a contract violation (FR-017)")
                    .isNotEmpty();
        }
    }

    @Test
    void theGenerationFilterRestrictsTheBlocksShown(@TempDir Path dir) throws Exception {
        writeRecord(dir, "s1", entry(1, "search_artifacts", "g1"), entry(2, "search_source", "g2"));

        TraceSummariser.Summary summary = McpTraceCommand.summariser().summarise(dir);

        assertThat((List<?>) McpTraceCommand.payload(summary, null).get("generations")).hasSize(2);
        assertThat((List<?>) McpTraceCommand.payload(summary, "g2").get("generations")).hasSize(1);
    }

    @Test
    void aTruncatedFinalLineIsReportedInTheDiscardCount(@TempDir Path dir) throws Exception {
        writeRecord(dir, "s1", entry(1, "search_artifacts", "g1"));
        Path file = dir.resolve("s1.jsonl");
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        Files.writeString(file, raw.substring(0, raw.length() - 20), StandardCharsets.UTF_8);

        Map<String, Object> payload =
                McpTraceCommand.payload(McpTraceCommand.summariser().summarise(dir), null);

        assertThat(payload).containsEntry("entriesDiscarded", 1);
        assertThat(payload).containsKey("discardReasons");
    }

    // ---------------------------------------------------------------- rendering

    @Test
    void theTableAndTheJsonPayloadCarryTheSameNumbers(@TempDir Path dir) throws Exception {
        writeRecord(dir, "s1",
                entry(1, "search_artifacts", "g1"),
                entry(2, "get_code_fragment", "g1"),
                entry(3, "assemble_related_context", "g1"));

        Map<String, Object> payload =
                McpTraceCommand.payload(McpTraceCommand.summariser().summarise(dir), null);
        String table = McpTraceCommand.renderTable(payload);

        assertThat(table).contains("sessions read       : 1");
        assertThat(table).contains("entries read        : 3");
        assertThat(table).contains("entries discarded   : 0");
        assertThat(table).contains("generation g1");
        assertThat(table).contains("compositeVsPrimitiveTrajectories");
        assertThat(table).contains("hitListFollowThrough");
        // Both renderings read the SAME payload map, so the numbers cannot drift apart.
        assertThat(payload).containsEntry("entriesRead", 3);
    }

    @Test
    void theTableNamesEveryCountAndItsBlockedItem(@TempDir Path dir) throws Exception {
        writeRecord(dir, "s1", entry(1, "search_source", "g1"));

        String table = McpTraceCommand.renderTable(
                McpTraceCommand.payload(McpTraceCommand.summariser().summarise(dir), null));

        assertThat(table).contains("empryo-rank-4").contains("empryo-rank-7")
                .contains("roadmap-241").contains("roadmap-247");
        assertThat(table).contains("population :");
    }
}
