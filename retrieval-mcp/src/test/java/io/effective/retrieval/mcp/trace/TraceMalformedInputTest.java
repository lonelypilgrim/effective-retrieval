package io.effective.retrieval.mcp.trace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 370 (FR-019): damaged input is discarded, counted, explained, and the run completes.
 *
 * <p>The distinction that matters to an operator: "I discarded 1 line" and "I found nothing" are
 * different answers, and a summariser that silently swallowed damage would report the second while
 * meaning the first.
 */
class TraceMalformedInputTest {

    private final TraceSummariser summariser = new TraceSummariser(TraceConfigResources.load());

    @Test
    void aTruncatedFinalLineIsDiscardedWithAReasonAndTheRunCompletes(@TempDir Path dir) throws Exception {
        Path file = TraceRecordFixture.session("s1", "g1")
                .call("search_artifacts", "g1")
                .call("get_code_fragment", "g1")
                .writeTo(dir);
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        Files.writeString(file, raw.substring(0, raw.length() - 25), StandardCharsets.UTF_8);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.entriesRead()).isEqualTo(1);
        assertThat(summary.entriesDiscarded()).isEqualTo(1);
        assertThat(summary.discardReasons()).anyMatch(reason -> reason.contains("malformed line"));
        assertThat(summary.sessionsRead()).isEqualTo(1);
    }

    @Test
    void aRecordWithAnUnreadableHeaderIsSkippedWhileOthersStillSummarise(@TempDir Path dir)
            throws Exception {
        TraceRecordFixture.session("good", "g1").call("search_artifacts", "g1").writeTo(dir);
        Files.writeString(dir.resolve("broken.jsonl"), "{not json at all\n", StandardCharsets.UTF_8);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.sessionsRead()).isEqualTo(1);
        assertThat(summary.entriesRead()).isEqualTo(1);
        assertThat(summary.discardReasons()).anyMatch(reason -> reason.contains("unreadable header"));
    }

    @Test
    void aRecordDeclaringAnUnknownSchemaVersionIsSkippedRatherThanPartiallyParsed(@TempDir Path dir)
            throws Exception {
        TraceRecordFixture.session("good", "g1").call("search_artifacts", "g1").writeTo(dir);
        Files.writeString(dir.resolve("future.jsonl"),
                "{\"schemaVersion\":99,\"captureLevel\":\"shape-only\",\"sessionId\":\"f\"}\n"
                        + "{\"kind\":\"entry\",\"seq\":1,\"tool\":\"search_artifacts\"}\n",
                StandardCharsets.UTF_8);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.entriesRead())
                .as("a future schema must not be half-read into today's counts")
                .isEqualTo(1);
        assertThat(summary.discardReasons()).anyMatch(reason -> reason.contains("unknown schemaVersion"));
    }

    @Test
    void anEmptyFileIsReportedAsAMissingHeader(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("empty.jsonl"), "", StandardCharsets.UTF_8);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.discardReasons()).anyMatch(reason -> reason.contains("missing header"));
        assertThat(summary.sessionsRead()).isZero();
    }

    @Test
    void appendedDiagnosticLinesAreNotCountedAsEntries(@TempDir Path dir) throws Exception {
        Path file = TraceRecordFixture.session("s1", "g1").call("search_artifacts", "g1").writeTo(dir);
        Files.writeString(file,
                Files.readString(file, StandardCharsets.UTF_8)
                        + "{\"kind\":\"diagnostic\",\"code\":\"trace.write_failed\","
                        + "\"atEpochMs\":5,\"afterSeq\":1}\n",
                StandardCharsets.UTF_8);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.entriesRead()).isEqualTo(1);
        assertThat(summary.entriesDiscarded())
                .as("a diagnostic line is expected content, not damage")
                .isZero();
    }

    @Test
    void aNonExistentDirectoryIsAnErrorNotAnEmptySummary(@TempDir Path dir) {
        // An empty summary would read as "no agent activity", which is a different fact from
        // "I could not look".
        assertThatThrownBy(() -> summariser.summarise(dir.resolve("nope")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("not readable");
        assertThatThrownBy(() -> summariser.summarise(null)).isInstanceOf(IOException.class);
    }

    @Test
    void filesWithoutTheRecordSuffixAreIgnored(@TempDir Path dir) throws Exception {
        TraceRecordFixture.session("s1", "g1").call("search_artifacts", "g1").writeTo(dir);
        Files.writeString(dir.resolve("notes.txt"), "operator notes\n", StandardCharsets.UTF_8);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.sessionsRead()).isEqualTo(1);
        assertThat(summary.entriesDiscarded()).isZero();
    }

    @Test
    void blankLinesAreToleratedWithoutBeingCountedAsDamage(@TempDir Path dir) throws Exception {
        Path file = TraceRecordFixture.session("s1", "g1").call("search_artifacts", "g1").writeTo(dir);
        Files.writeString(file, Files.readString(file, StandardCharsets.UTF_8) + "\n\n",
                StandardCharsets.UTF_8);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.entriesRead()).isEqualTo(1);
        assertThat(summary.entriesDiscarded()).isZero();
    }
}
