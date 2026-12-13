package io.effective.retrieval.mcp.trace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T014a — the census PARSE lives here, on {@link TraceSummariser}, and nowhere downstream.
 *
 * <p><strong>Why the parse must not be re-implemented by the CLI.</strong> T012 added only the
 * version set and the skip-unknown-kind rule. Without this parse the renderer would grow a SECOND
 * reader while the summariser still reported every allowlisted census line as <em>not taken</em>,
 * and FR-005a and User Story 4 would diverge with both passing their own tests.
 *
 * <p>Covers the happy path, the <em>no census line</em> result, and every named refusal reason of
 * FR-005a. Guard <strong>C12</strong>'s CLI half is {@code McpTraceCommandCensusTest}.
 */
class TraceSummariserCensusTest {

    @TempDir
    Path directory;

    private static final String ENTRY = "{\"kind\":\"entry\",\"seq\":1,\"tool\":\"search_artifacts\","
            + "\"outcome\":\"ok\",\"errorCode\":null,\"shape\":{\"params\":{},\"nestedKeysElided\":0,"
            + "\"unknownTopLevelKeys\":0,\"truncated\":false},\"digest\":\"d\",\"predicates\":null,"
            + "\"durationMs\":1,\"resultBytes\":333,\"deferred\":false,\"generationId\":\"g1\"}";

    private void write(String sessionId, int schemaVersion, String... lines) throws IOException {
        StringBuilder record = new StringBuilder("{\"schemaVersion\":" + schemaVersion
                + ",\"captureLevel\":\"shape-only\",\"sessionId\":\"" + sessionId
                + "\",\"startedAtEpochMs\":1000,\"generationIdAtStart\":null,"
                + "\"enabledBy\":\"env\",\"diagnostics\":[]}\n");
        for (String line : lines) {
            record.append(line).append('\n');
        }
        Files.writeString(directory.resolve(sessionId + ".jsonl"), record.toString(),
                StandardCharsets.UTF_8);
    }

    private TraceSummariser.Summary read() throws IOException {
        return new TraceSummariser(TraceConfigResources.load()).summarise(directory);
    }

    private static String census(String body) {
        return "{\"kind\":\"census\"," + body + "}";
    }

    private static final String BOUND_BODY =
            "\"atEpochMs\":1000,\"afterSeq\":0,\"state\":\"bound\","
                    + "\"generationId\":\"g1\",\"artifactCount\":41032,\"linkCount\":128773";

    // --- the happy path --------------------------------------------------------------------------

    @Test
    void aWellFormedCensusIsParsedWithItsCountsAndItsSession() throws Exception {
        write("s1", TraceHeader.SCHEMA_VERSION, ENTRY, census(BOUND_BODY));
        TraceSummariser.Summary summary = read();

        assertThat(summary.censuses()).hasSize(1);
        TraceSummariser.SessionCensus read = summary.censuses().get(0);
        assertThat(read.sessionId()).isEqualTo("s1");
        assertThat(read.refusalReason()).isNull();
        assertThat(read.line().state()).isEqualTo(TraceCensusLine.STATE_BOUND);
        assertThat(read.line().generationId()).isEqualTo("g1");
        assertThat(read.line().artifactCount()).isEqualTo(41032);
        assertThat(read.line().linkCount()).isEqualTo(128773);
        assertThat(read.line().afterSeq()).isZero();
        // The census must not be counted as a call.
        assertThat(summary.entriesRead()).isEqualTo(1);
    }

    @Test
    void explicitNullsSurviveTheRoundTripAsNullsAndNotAsZeroes() throws Exception {
        write("s1", TraceHeader.SCHEMA_VERSION, census("\"atEpochMs\":1000,\"afterSeq\":0,"
                + "\"state\":\"unavailable\",\"generationId\":null,\"artifactCount\":null,"
                + "\"linkCount\":null"));
        TraceCensusLine line = read().censuses().get(0).line();
        assertThat(line.state()).isEqualTo(TraceCensusLine.STATE_UNAVAILABLE);
        assertThat(line.generationId()).isNull();
        assertThat(line.artifactCount()).isNull();
        assertThat(line.linkCount()).isNull();
    }

    @Test
    void aBoundCensusWithAnUnmeasurableCountKeepsTheNullBesideTheMeasurement() throws Exception {
        write("s1", TraceHeader.SCHEMA_VERSION, census("\"atEpochMs\":1000,\"afterSeq\":0,"
                + "\"state\":\"bound\",\"generationId\":\"g1\",\"artifactCount\":41032,"
                + "\"linkCount\":null"));
        TraceCensusLine line = read().censuses().get(0).line();
        assertThat(line.artifactCount()).isEqualTo(41032);
        assertThat(line.linkCount()).isNull();
    }

    // --- the fourth fact: absence ---------------------------------------------------------------

    @Test
    void aRecordWithNoCensusLineReportsNeitherALineNorARefusal() throws Exception {
        write("s1", TraceHeader.SCHEMA_VERSION, ENTRY);
        TraceSummariser.SessionCensus read = read().censuses().get(0);
        assertThat(read.line()).isNull();
        assertThat(read.refusalReason()).isNull();
        assertThat(read.present()).isFalse();
    }

    @Test
    void aVersionOneRecordReportsTheCensusAsNotTakenWhileEveryEntryStillReads() throws Exception {
        // FR-020's bottom-left cell. A version-1 producer emitted no census; that is an ABSENCE,
        // not an `unavailable`, and the entries must be unaffected.
        write("s1", 1, ENTRY);
        TraceSummariser.Summary summary = read();
        assertThat(summary.entriesRead()).isEqualTo(1);
        assertThat(summary.censuses()).singleElement()
                .satisfies(c -> assertThat(c.present()).isFalse());
    }

    @Test
    void aVersionOutsideTheSupportedSetDiscardsTheWholeRecordWithItsNamedReason() throws Exception {
        write("s1", 99, ENTRY, census(BOUND_BODY));
        TraceSummariser.Summary summary = read();
        assertThat(summary.entriesRead()).isZero();
        assertThat(summary.censuses()).isEmpty();
        assertThat(summary.discardReasons()).anyMatch(r -> r.contains("unknown schemaVersion"));
    }

    @Test
    void aLineWhoseKindIsOutsideTheAllowlistIsSkippedAndNeverPartiallyParsed() throws Exception {
        write("s1", TraceHeader.SCHEMA_VERSION, ENTRY,
                "{\"kind\":\"telemetry\",\"state\":\"bound\",\"artifactCount\":7}");
        TraceSummariser.Summary summary = read();
        assertThat(summary.entriesRead()).isEqualTo(1);
        assertThat(summary.censuses()).singleElement()
                .satisfies(c -> assertThat(c.present()).isFalse());
        assertThat(TraceSummariser.LINE_KINDS)
                .containsExactlyInAnyOrder(TraceEntry.KIND, TraceDiagnosticLine.KIND,
                        TraceCensusLine.KIND);
    }

    @Test
    void aDiagnosticLineIsNeitherAnEntryNorACensus() throws Exception {
        write("s1", TraceHeader.SCHEMA_VERSION, ENTRY,
                "{\"kind\":\"diagnostic\",\"code\":\"trace.write_failed\",\"atEpochMs\":2,\"afterSeq\":1}");
        TraceSummariser.Summary summary = read();
        assertThat(summary.entriesRead()).isEqualTo(1);
        assertThat(summary.censuses()).singleElement()
                .satisfies(c -> assertThat(c.present()).isFalse());
    }

    // --- FR-005a: every refusal is NAMED, and none maps onto a state, onto 0, or onto absence ----

    private void assertRefused(String line, String reason) throws IOException {
        write("s1", TraceHeader.SCHEMA_VERSION, ENTRY, line);
        TraceSummariser.SessionCensus read = read().censuses().get(0);
        assertThat(read.refusalReason()).as("the refusal must be NAMED").startsWith(reason);
        assertThat(read.line()).as("a refused census is never a valid state").isNull();
        assertThat(read.present())
                .as("a refused census is present-and-unreadable, never *not taken*")
                .isTrue();
        assertThat(read().discardReasons()).anyMatch(r -> r.contains(reason));
        Files.delete(directory.resolve("s1.jsonl"));
    }

    @Test
    void anOmittedKeyIsRefusedByName() throws Exception {
        assertRefused(census("\"atEpochMs\":1000,\"afterSeq\":0,\"state\":\"unbound\","
                + "\"generationId\":null,\"artifactCount\":null"), TraceSummariser.CENSUS_MISSING_FIELD);
    }

    @Test
    void aWrongTypedValueIsRefusedByName() throws Exception {
        assertRefused(census("\"atEpochMs\":1000,\"afterSeq\":0,\"state\":\"bound\","
                        + "\"generationId\":\"g1\",\"artifactCount\":\"41032\",\"linkCount\":null"),
                TraceSummariser.CENSUS_WRONG_TYPE);
        assertRefused(census("\"atEpochMs\":1000,\"afterSeq\":0,\"state\":7,"
                        + "\"generationId\":null,\"artifactCount\":null,\"linkCount\":null"),
                TraceSummariser.CENSUS_WRONG_TYPE);
    }

    @Test
    void anUnrecognisedStateIsRefusedByNameAndNotDefaultedToAnything() throws Exception {
        assertRefused(census("\"atEpochMs\":1000,\"afterSeq\":0,\"state\":\"in-progress\","
                        + "\"generationId\":null,\"artifactCount\":null,\"linkCount\":null"),
                TraceSummariser.CENSUS_UNKNOWN_STATE);
    }

    @Test
    void aNegativeCountIsRefusedByName() throws Exception {
        assertRefused(census("\"atEpochMs\":1000,\"afterSeq\":0,\"state\":\"bound\","
                        + "\"generationId\":\"g1\",\"artifactCount\":-1,\"linkCount\":null"),
                TraceSummariser.CENSUS_NEGATIVE_COUNT);
    }

    @Test
    void aBoundCensusWithoutAGenerationIsRefusedByName() throws Exception {
        assertRefused(census("\"atEpochMs\":1000,\"afterSeq\":0,\"state\":\"bound\","
                        + "\"generationId\":null,\"artifactCount\":41032,\"linkCount\":0"),
                TraceSummariser.CENSUS_BOUND_WITHOUT_GENERATION);
    }

    @Test
    void aSecondCensusLineIsRefusedByNameAndTheRecordIsNotSilentlyDeduplicated() throws Exception {
        write("s1", TraceHeader.SCHEMA_VERSION, ENTRY, census(BOUND_BODY), census(BOUND_BODY));
        TraceSummariser.SessionCensus read = read().censuses().get(0);
        assertThat(read.refusalReason()).isEqualTo(TraceSummariser.CENSUS_DUPLICATE);
        assertThat(read.line())
                .as("the first line is NOT quietly kept: two censuses in one record is a defect "
                        + "about the record, not a choice between them")
                .isNull();
    }

    @Test
    void aNonBoundCensusCarryingAValueIsRefusedRatherThanAdmittedByALaxerReader() throws Exception {
        // The record's own invariants are the last word. A reader that admitted this would undo
        // C4's no-sentinel rule from the read side, having left the write side untouched.
        assertRefused(census("\"atEpochMs\":1000,\"afterSeq\":0,\"state\":\"unbound\","
                        + "\"generationId\":null,\"artifactCount\":0,\"linkCount\":0"),
                TraceSummariser.CENSUS_WRONG_TYPE);
    }
}
