package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.mcp.trace.TraceCensusLine;
import io.effective.retrieval.mcp.trace.TraceEntry;
import io.effective.retrieval.mcp.trace.TraceSummariser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 375 slice 1 (FR-001..FR-009): the packaged distribution jar, started in {@code serve}
 * mode with the trace destination supplied <strong>through the process environment</strong>,
 * records one entry per {@code tools/call}.
 *
 * <p><strong>Why this path and not {@code CallTraceEndToEndIT}.</strong> That IT constructs
 * {@code CallTraceRecorder.open(new CallTraceConfig(dir, "env"), ...)} in-JVM, so it can never
 * exercise {@code McpServerMain.main} -> {@code CallTraceConfig.fromEnvironment(System::getenv)}.
 * Before this test, the environment-to-file path through the packaged jar had no coverage of any
 * kind (spec P7), and it is the only path an MCP host takes.
 *
 * <p><strong>One oracle.</strong> Every literal comes from
 * {@code tests/fixtures/public-inputs/trace-oracle.json}, read in place and shared
 * with {@code scripts/measure/375-trace-proof.py}. Nothing is re-typed here.
 *
 * <p><strong>One evaluator.</strong> Every assertion in this class routes through
 * {@link #evaluate}. A second, more lenient reading path is feature 374's exact defect shape: a
 * rigorous named test beside a live path that is not.
 *
 * <p><strong>Fail closed.</strong> A missing directory, a missing file, a header-only file, an
 * unparseable line, a discarded entry, a reader that exits non-zero and a reader that prints
 * nothing are each an explicit named FAIL reason. No check in this class is a truthiness or
 * non-emptiness test over a parsed collection.
 */
class McpTraceEnvironmentProofContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** The environment variable under test. Its VALUE never appears in any committed config. */
    private static final String TRACE_ENV_VAR = "ER_MCP_TRACE_DIR";

    private static final String TOOL_TIER_ENV_VAR = "ER_MCP_TOOL_TIER";

    /**
     * The oracle keys this runner actually consumes. Asserted equal to the oracle's own non-comment
     * key set by {@link #everyOracleExpectationIsConsumedByThisRunner()}: an expectation present in
     * the file but read by nobody is an expectation nobody checks (task T-003).
     */
    private static final Set<String> CONSUMED_ORACLE_KEYS = Set.of(
            "serverJvmFlags",
            "serverEnvironment",
            "handshake",
            "toolCalls",
            "expectedEntryCount",
            "expectedSeq",
            "expectedToolVector",
            "expectedOutcomes",
            "expectedErrorCodes",
            "expectedPredicates",
            "digestRelations",
            "absentFromFileBytes",
            "expectedEntriesDiscarded",
            "failReasons");

    // --- the live session, run once ------------------------------------------------------------

    @TempDir
    static Path scratch;

    private static JsonNode oracle;
    /** The destination handed to the server: a NOT-YET-CREATED child of the temp dir. */
    private static Path liveDestination;
    private static String liveServerStderr;
    private static Accepted liveRecord;

    @BeforeAll
    static void runOneProofSessionAgainstThePackagedJar() throws Exception {
        oracle = JSON.readTree(Files.readString(oraclePath(), StandardCharsets.UTF_8));
        liveDestination = scratch.resolve("live-run").resolve("trace-dest");
        ServerRun run = runPackagedServer(liveDestination, true);
        liveServerStderr = run.stderr();

        Evaluation evaluation = evaluate(liveDestination, liveServerStderr, expectedEntryCount(), PACKAGED_READER);
        // Fail closed at the front door: if the live session did not produce a record, every guard
        // below would otherwise be evaluated against nothing.
        assertThat(evaluation)
                .as("live proof session against the packaged jar; server stderr was:\n%s", liveServerStderr)
                .isInstanceOf(Accepted.class);
        liveRecord = (Accepted) evaluation;
    }

    // --- G1: the hook fires ---------------------------------------------------------------------

    @Test
    void recordedEntryCountEqualsTheToolCallFrameCountAsIntegers() {
        int framesSent = oracle.get("toolCalls").size();
        int handshakeFrames = oracle.get("handshake").size();
        int entriesParsed = liveRecord.entries().size();

        // Both sides enumerated: the frames from the driver's literal list, the entries from the
        // parsed objects. Never derived by searching the file for a pattern (FR-004).
        assertThat(framesSent).isEqualTo(5);
        assertThat(handshakeFrames).isEqualTo(2);
        assertThat(entriesParsed).isEqualTo(framesSent);
        assertThat(entriesParsed).isEqualTo(oracle.get("expectedEntryCount").intValue());
        // Exactly one header line, for exactly one server process.
        assertThat(liveRecord.headers()).hasSize(1);
    }

    @Test
    void theInitializedNotificationProducedNoEntryBecauseItIsNotAToolCall() {
        List<String> recordedTools = new ArrayList<>();
        for (JsonNode entry : liveRecord.entries()) {
            recordedTools.add(entry.path("tool").asText(null));
        }
        // Seven protocol messages were sent; only the five tools/call frames are captured.
        assertThat(oracle.get("handshake").size() + oracle.get("toolCalls").size()).isEqualTo(7);
        assertThat(recordedTools).hasSize(5);
        assertThat(recordedTools).doesNotContain("notifications/initialized", "initialize");
    }

    // --- feature 381: the census, from the PACKAGED jar started through the environment ---------

    @Test
    void thePackagedServerWritesExactlyOneCensusLineWithItsSevenDeclaredKeys() {
        // The end-to-end proof that the census reaches a real record: the same distribution jar an
        // MCP host launches, with the trace destination supplied through the process environment.
        // Nothing in this class stubs the recorder, so a mis-wired emission site fails here.
        List<JsonNode> census = new ArrayList<>();
        for (JsonNode line : liveRecord.nonEntryLines()) {
            if (TraceCensusLine.KIND.equals(line.path("kind").asText(null))) {
                census.add(line);
            }
        }
        assertThat(census).as("at most one census per record, and exactly one when the server "
                + "attempted a status observation -- `initialize` is in the handshake").hasSize(1);

        // The key set is transcribed from data-model.md, not read back from the writer.
        assertThat(fieldNames(census.get(0))).containsExactlyInAnyOrder(
                "kind", "atEpochMs", "afterSeq", "state", "generationId",
                "artifactCount", "linkCount");
        assertThat(census.get(0).path("state").asText())
                .isIn(TraceCensusLine.STATE_BOUND, TraceCensusLine.STATE_UNBOUND,
                        TraceCensusLine.STATE_UNAVAILABLE);
        // The census is NOT an entry: it must not inflate the call count G1 asserts.
        assertThat(liveRecord.entries().size()).isEqualTo(oracle.get("expectedEntryCount").intValue());
    }

    @Test
    void everyNonEntryLineOfTheLiveRecordDeclaresAnAllowlistedKind() {
        for (JsonNode line : liveRecord.nonEntryLines()) {
            assertThat(line.path("kind").asText(null))
                    .as("the line-kind allowlist is CLOSED at three")
                    .isIn(TraceSummariser.LINE_KINDS);
            assertThat(line.path("kind").asText(null)).isNotEqualTo(TraceEntry.KIND);
        }
    }

    // --- G6: order is preserved -----------------------------------------------------------------

    @Test
    void seqIsContiguousAndTheRecordedToolVectorEqualsTheExpectedMappedVector() {
        List<Integer> expectedSeq = intList(oracle.get("expectedSeq"));
        List<String> expectedTools = stringList(oracle.get("expectedToolVector"));

        List<Integer> actualSeq = new ArrayList<>();
        List<String> actualTools = new ArrayList<>();
        for (JsonNode entry : liveRecord.entries()) {
            actualSeq.add(entry.path("seq").intValue());
            actualTools.add(entry.path("tool").asText(null));
        }

        assertThat(actualSeq).containsExactlyElementsOf(expectedSeq);
        // The LAST element is the sentinel <unregistered>, not the requested name: FR-005 requires
        // the requested name to be absent from the file, so asserting it here would fail a CORRECT
        // instrument and could wrongly open FR-010's production-repair fork.
        assertThat(actualTools).containsExactlyElementsOf(expectedTools);
    }

    // --- G4: outcomes discriminate --------------------------------------------------------------

    @Test
    void outcomeAndErrorCodeVectorsEqualTheOracleExactly() {
        List<String> expectedOutcomes = stringList(oracle.get("expectedOutcomes"));
        List<String> expectedErrorCodes = stringList(oracle.get("expectedErrorCodes"));

        List<String> actualOutcomes = new ArrayList<>();
        List<String> actualErrorCodes = new ArrayList<>();
        for (JsonNode entry : liveRecord.entries()) {
            actualOutcomes.add(entry.path("outcome").asText(null));
            actualErrorCodes.add(entry.get("errorCode").isNull() ? null : entry.get("errorCode").asText());
        }

        assertThat(actualOutcomes).containsExactlyElementsOf(expectedOutcomes);
        assertThat(actualErrorCodes).containsExactlyElementsOf(expectedErrorCodes);
    }

    @Test
    void noRequestedToolNameAndNoArgumentValueAppearsInTheRecordBytes() {
        List<String> forbidden = stringList(oracle.get("absentFromFileBytes"));
        // The list is load-bearing; an emptied list would make this test vacuous.
        assertThat(forbidden).hasSize(4);
        for (String needle : forbidden) {
            assertThat(liveRecord.rawBytes())
                    .as("record must not contain the caller-supplied string %s", needle)
                    .doesNotContain(needle);
        }
    }

    // --- G2: content derives from the arguments -------------------------------------------------

    @Test
    void predicatesTrackTheArgumentValueInBothDirections() {
        JsonNode expectedPredicates = oracle.get("expectedPredicates");
        // Two seq positions, each with four exact booleans; a single sampled boolean would let a
        // constant-true predicate set pass.
        assertThat(fieldNames(expectedPredicates)).containsExactly("1", "3");

        for (String seqKey : fieldNames(expectedPredicates)) {
            JsonNode entry = entryBySeq(Integer.parseInt(seqKey));
            JsonNode expectedForSeq = expectedPredicates.get(seqKey);
            for (String parameter : fieldNames(expectedForSeq)) {
                JsonNode expected = expectedForSeq.get(parameter);
                JsonNode observed = entry.path("predicates").path(parameter);
                assertThat(observed.isObject())
                        .as("seq %s must carry predicates for parameter %s; absent predicates are a FAIL, "
                                + "never a skipped check", seqKey, parameter)
                        .isTrue();
                assertThat(fieldNames(observed)).containsExactlyElementsOf(fieldNames(expected));
                for (String predicate : fieldNames(expected)) {
                    assertThat(observed.get(predicate).booleanValue())
                            .as("seq %s, %s.%s", seqKey, parameter, predicate)
                            .isEqualTo(expected.get(predicate).booleanValue());
                }
            }
        }
    }

    // --- G3: the digest discriminates in both directions -----------------------------------------

    @Test
    void digestsAreEqualForIdenticalArgumentsAndDifferForOneChangedValue() {
        JsonNode relations = oracle.get("digestRelations");
        assertThat(relations.size()).isEqualTo(3);
        int equalRelations = 0;
        int differentRelations = 0;
        for (JsonNode relation : relations) {
            String left = digestOf(relation.get("leftSeq").intValue());
            String right = digestOf(relation.get("rightSeq").intValue());
            String kind = relation.get("relation").asText();
            if ("equal".equals(kind)) {
                assertThat(left).as("%s", relation.get("why").asText()).isEqualTo(right);
                equalRelations++;
            } else if ("different".equals(kind)) {
                assertThat(left).as("%s", relation.get("why").asText()).isNotEqualTo(right);
                differentRelations++;
            } else {
                throw new AssertionError("unknown digest relation kind: " + kind);
            }
        }
        // Both legs must be present. A constant digest satisfies only the equal leg; a per-call
        // random satisfies only the different leg. Either alone is not evidence.
        assertThat(equalRelations).isEqualTo(1);
        assertThat(differentRelations).isEqualTo(2);
    }

    // --- T-109a: the packaged reader over the destination the server actually wrote ---------------

    @Test
    void packagedReaderReportsFiveEntriesReadAndZeroEntriesDiscarded() {
        JsonNode readerPayload = liveRecord.readerPayload();
        assertThat(readerPayload.get("entriesRead").intValue())
                .isEqualTo(oracle.get("toolCalls").size());
        assertThat(readerPayload.get("entriesDiscarded").intValue())
                .isEqualTo(oracle.get("expectedEntriesDiscarded").intValue());
        assertThat(readerPayload.get("sessionsRead").intValue()).isEqualTo(1);
    }

    // --- T-107 / T-109b / T-109c: fail-closed, one named test per absent-input shape ---------------

    @Test
    void missingTraceDirectoryFailsTheProofRatherThanPassingWithNothingToCheck(@TempDir Path tmp) throws Exception {
        Path neverCreated = tmp.resolve("no-such-destination");
        assertThat(rejectionReason(evaluate(neverCreated, "", expectedEntryCount(), PACKAGED_READER)))
                .isEqualTo("TRACE_DIR_MISSING");
    }

    @Test
    void directoryWithNoRecordFileFailsTheProofRatherThanPassingWithNothingToCheck(@TempDir Path tmp) throws Exception {
        Path empty = tmp.resolve("empty-destination");
        Files.createDirectories(empty);
        // The shipped reader answers an empty directory with a well-formed zero readout and exit 0
        // (spec Edge Cases; the 373 false-green shape). The evaluator must call it a FAIL.
        assertThat(rejectionReason(evaluate(empty, "", expectedEntryCount(), PACKAGED_READER)))
                .isEqualTo("NO_RECORD_FILE");
    }

    @Test
    void emptyFileFailsTheProofRatherThanPassingWithNothingToCheck(@TempDir Path tmp) throws Exception {
        Path dir = tmp.resolve("empty-file-destination");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("session.jsonl"), "", StandardCharsets.UTF_8);
        assertThat(rejectionReason(evaluate(dir, "", expectedEntryCount(), PACKAGED_READER)))
                .isEqualTo("HEADER_ONLY");
    }

    @Test
    void headerOnlyRecordFailsTheProofRatherThanPassingWithNothingToCheck(@TempDir Path tmp) throws Exception {
        Path dir = tmp.resolve("header-only-destination");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("session.jsonl"), liveRecord.headers().get(0).toString() + "\n",
                StandardCharsets.UTF_8);
        // This is exactly the shape of the three files in the repository's own untracked trace
        // directory, and exactly what a G1 sabotage produces.
        assertThat(rejectionReason(evaluate(dir, "", expectedEntryCount(), PACKAGED_READER)))
                .isEqualTo("HEADER_ONLY");
    }

    @Test
    void unparseableLineFailsTheProofRatherThanBeingSkipped(@TempDir Path tmp) throws Exception {
        Path dir = tmp.resolve("unparseable-destination");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("session.jsonl"),
                liveRecord.headers().get(0).toString() + "\nthis is not json\n", StandardCharsets.UTF_8);
        assertThat(rejectionReason(evaluate(dir, "", expectedEntryCount(), PACKAGED_READER)))
                .isEqualTo("UNPARSEABLE_LINE");
    }

    @Test
    void fewerEntriesThanFramesFailsAsAnEntryCountMismatch(@TempDir Path tmp) throws Exception {
        Path dir = truncatedCopyOfTheLiveRecord(tmp, 3);
        assertThat(rejectionReason(evaluate(dir, "", expectedEntryCount(), PACKAGED_READER)))
                .isEqualTo("ENTRY_COUNT_MISMATCH");
    }

    @Test
    void readerExitingNonZeroFailsTheProofInsteadOfBeingIgnored() throws Exception {
        ReaderInvoker exitsNonZero = directory -> new ReaderResult(2, "{\"entriesRead\":5,\"entriesDiscarded\":0}");
        assertThat(rejectionReason(evaluate(liveDestination, liveServerStderr, expectedEntryCount(), exitsNonZero)))
                .isEqualTo("READER_FAILED");
    }

    @Test
    void readerPrintingNothingFailsTheProofInsteadOfBeingIgnored() throws Exception {
        ReaderInvoker printsNothing = directory -> new ReaderResult(0, "   \n");
        assertThat(rejectionReason(evaluate(liveDestination, liveServerStderr, expectedEntryCount(), printsNothing)))
                .isEqualTo("READER_FAILED");
    }

    @Test
    void readerReportingADiscardedEntryFailsTheProof() throws Exception {
        ReaderInvoker reportsDiscard =
                directory -> new ReaderResult(0, "{\"sessionsRead\":1,\"entriesRead\":5,\"entriesDiscarded\":1}");
        assertThat(rejectionReason(evaluate(liveDestination, liveServerStderr, expectedEntryCount(), reportsDiscard)))
                .isEqualTo("ENTRIES_DISCARDED");
    }

    // --- G5: nothing else writes the file ----------------------------------------------------------

    @Test
    void withTheVariableUnsetTheDestinationPathIsNeverCreated() throws Exception {
        Path destination = scratch.resolve("negative-control").resolve("trace-dest");
        Files.createDirectories(destination.getParent());
        // "Start clean" means no leftover record at the destination, not "no parent exists": an
        // empty parent is normal and must not false-red the control.
        assertThat(Files.exists(destination)).isFalse();

        ServerRun run = runPackagedServer(destination, false);

        assertThat(Files.exists(destination))
                .as("with %s removed from the child environment the server must create nothing; "
                        + "server stderr was:\n%s", TRACE_ENV_VAR, run.stderr())
                .isFalse();
        try (var siblings = Files.list(destination.getParent())) {
            assertThat(siblings.map(Path::getFileName).map(Path::toString).toList()).isEmpty();
        }
        assertThat(rejectionReason(evaluate(destination, run.stderr(), expectedEntryCount(), PACKAGED_READER)))
                .isEqualTo("TRACE_DIR_MISSING");
    }

    @Test
    void thisProofNeverNamesTheRepositoryOwnTraceDirectory() throws Exception {
        String source = Files.readString(
                repoRoot().resolve("tests/contract/McpTraceEnvironmentProofContractTest.java"),
                StandardCharsets.UTF_8);
        // Assembled from parts so this assertion cannot match itself.
        String repositoryTraceDirectory = "." + "er-trace";
        assertThat(source).doesNotContain(repositoryTraceDirectory);
        assertThat(source).contains(TRACE_ENV_VAR);
    }

    // --- G11: an unwritable destination is a DIFFERENT failure from a silent hook --------------------

    @Test
    void unwritableDestinationIsReportedAsItsOwnReasonAndNotAsASilentHook(@TempDir Path tmp) throws Exception {
        Path locked = tmp.resolve("locked-parent");
        Files.createDirectories(locked);
        Path destination = locked.resolve("trace-dest");
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"));
        String stderr;
        try {
            // Never skip: if the lock did not take (running as root, or a filesystem that ignores
            // POSIX modes) this check would silently stop testing anything.
            assertThat(canCreateDirectoryUnder(locked)).as("the locked parent must be unwritable").isFalse();
            stderr = runPackagedServer(destination, true).stderr();
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"));
        }

        assertThat(stderr).contains("trace.dest_unwritable");
        assertThat(Files.exists(destination)).isFalse();

        String unwritableReason =
                rejectionReason(evaluate(destination, stderr, expectedEntryCount(), PACKAGED_READER));
        String silentHookReason = rejectionReason(
                evaluate(truncatedCopyOfTheLiveRecord(tmp, 3), "", expectedEntryCount(), PACKAGED_READER));

        assertThat(unwritableReason).isEqualTo("DEST_UNWRITABLE");
        assertThat(silentHookReason).isEqualTo("ENTRY_COUNT_MISMATCH");
        // Collapsing the two -- for instance by dropping the stderr read -- breaks this line.
        assertThat(unwritableReason).isNotEqualTo(silentHookReason);
    }

    @Test
    void anUnexplainedMissingDirectoryIsNotReportedAsAnUnwritableDestination(@TempDir Path tmp) throws Exception {
        // The stderr read is what separates the two reasons. With no diagnostic on the error stream
        // a missing directory stays TRACE_DIR_MISSING; it must never be excused as a misconfiguration.
        Path neverCreated = tmp.resolve("no-such-destination");
        assertThat(rejectionReason(evaluate(neverCreated, "some unrelated noise\n", expectedEntryCount(),
                PACKAGED_READER))).isEqualTo("TRACE_DIR_MISSING");
    }

    // --- T-003: the oracle and its two runners stay in step -------------------------------------------

    @Test
    void everyOracleExpectationIsConsumedByThisRunner() {
        Set<String> declared = new TreeSet<>();
        for (String key : fieldNames(oracle)) {
            if (!key.startsWith("_")) {
                declared.add(key);
            }
        }
        assertThat(declared).isEqualTo(new TreeSet<>(CONSUMED_ORACLE_KEYS));
    }

    @Test
    void everyFailReasonThisEvaluatorCanReturnIsDeclaredInTheOracle() {
        Set<String> declared = new TreeSet<>(fieldNames(oracle.get("failReasons")));
        // NEGATIVE_CONTROL_LEAK is owned by the operator script's sabotage leg, not by the
        // evaluator; every other declared reason must be reachable here and is exercised above.
        assertThat(declared).isEqualTo(new TreeSet<>(Set.of(
                "TRACE_DIR_MISSING", "NO_RECORD_FILE", "HEADER_ONLY", "ENTRY_COUNT_MISMATCH",
                "UNPARSEABLE_LINE", "ENTRIES_DISCARDED", "READER_FAILED", "DEST_UNWRITABLE",
                "NEGATIVE_CONTROL_LEAK")));
    }

    // ================================================================================================
    // The ONE evaluator. Every assertion above reads its result; there is no second, looser path.
    // ================================================================================================

    private sealed interface Evaluation permits Accepted, Rejected {
    }

    /** A record that satisfied every structural precondition. Guards assert against its contents. */
    private record Accepted(List<JsonNode> headers, List<JsonNode> entries,
                            List<JsonNode> nonEntryLines, String rawBytes,
                            JsonNode readerPayload) implements Evaluation {
    }

    /** A named FAIL reason from the oracle's {@code failReasons}, with the observed detail. */
    private record Rejected(String reason, String detail) implements Evaluation {
    }

    private record ReaderResult(int exitCode, String stdout) {
    }

    @FunctionalInterface
    private interface ReaderInvoker {
        ReaderResult read(Path directory) throws Exception;
    }

    private static final ReaderInvoker PACKAGED_READER = McpTraceEnvironmentProofContractTest::runPackagedReader;

    /**
     * Reads a trace destination and either accepts it or names why it fails. Every rejection branch
     * is written before the happy path, and an absent input is always a rejection -- never a
     * skipped check.
     */
    private static Evaluation evaluate(Path traceDirectory, String serverStderr, int expectedEntries,
                                       ReaderInvoker reader) throws Exception {
        if (!Files.isDirectory(traceDirectory)) {
            boolean unwritableDiagnostic = serverStderr != null && serverStderr.contains("trace.dest_unwritable");
            return unwritableDiagnostic
                    ? new Rejected("DEST_UNWRITABLE", "no directory at " + traceDirectory
                            + " and trace.dest_unwritable on the server error stream")
                    : new Rejected("TRACE_DIR_MISSING", "no directory at " + traceDirectory
                            + " and no trace.dest_unwritable diagnostic");
        }

        List<Path> files;
        try (var listing = Files.list(traceDirectory)) {
            files = listing.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".jsonl"))
                    .sorted()
                    .toList();
        }
        if (files.isEmpty()) {
            return new Rejected("NO_RECORD_FILE", "no .jsonl file in " + traceDirectory);
        }

        List<JsonNode> headers = new ArrayList<>();
        List<JsonNode> entries = new ArrayList<>();
        // Feature 381: allowlisted lines that are neither header nor entry, CARRIED rather than
        // merely tolerated -- a branch that only permits is a branch nothing asserts.
        List<JsonNode> censusAndDiagnosticLines = new ArrayList<>();
        StringBuilder rawBytes = new StringBuilder();
        for (Path file : files) {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            rawBytes.append(content);
            int lineNumber = 0;
            for (String line : content.split("\n", -1)) {
                lineNumber++;
                if (line.isEmpty()) {
                    continue;
                }
                JsonNode parsed;
                try {
                    parsed = JSON.readTree(line);
                } catch (IOException ex) {
                    return new Rejected("UNPARSEABLE_LINE",
                            file.getFileName() + ":" + lineNumber + " is not valid JSON");
                }
                if (parsed.has("schemaVersion")) {
                    headers.add(parsed);
                } else if (TraceEntry.KIND.equals(parsed.path("kind").asText(null))) {
                    entries.add(parsed);
                } else if (TraceSummariser.LINE_KINDS.contains(parsed.path("kind").asText(null))) {
                    // Feature 381: the CLOSED line-kind allowlist. This evaluator refused anything
                    // that was "neither a header nor an entry", which already refused the shipped
                    // `diagnostic` kind -- a legal record carrying one mid-session diagnostic could
                    // never have passed it. A live server now also writes one `census` line per
                    // session, so without this branch every run of this test would fail with
                    // UNPARSEABLE_LINE for a reason unrelated to the property under test. The set
                    // stays CLOSED: an unrecognised kind still rejects below.
                    censusAndDiagnosticLines.add(parsed);
                } else {
                    return new Rejected("UNPARSEABLE_LINE", file.getFileName() + ":" + lineNumber
                            + " declares kind " + parsed.path("kind").asText(null)
                            + ", which is not a header and not in the allowlist "
                            + TraceSummariser.LINE_KINDS);
                }
            }
        }
        if (entries.isEmpty()) {
            // The specialisation of ENTRY_COUNT_MISMATCH that this feature exists to name: a file
            // that is present, well formed, and records nothing. Still a G1 failure.
            return new Rejected("HEADER_ONLY", entries.size() + " entries parsed from " + files.size()
                    + " file(s) while " + expectedEntries + " tools/call frames were sent");
        }

        ReaderResult readerResult = reader.read(traceDirectory);
        if (readerResult.exitCode() != 0 || readerResult.stdout().isBlank()) {
            return new Rejected("READER_FAILED",
                    "mcp-trace exited " + readerResult.exitCode() + " with " + readerResult.stdout().length()
                            + " characters of output");
        }
        JsonNode readerPayload;
        try {
            readerPayload = JSON.readTree(readerResult.stdout());
        } catch (IOException ex) {
            return new Rejected("READER_FAILED", "mcp-trace output is not valid JSON");
        }
        if (!readerPayload.has("entriesRead") || !readerPayload.has("entriesDiscarded")) {
            return new Rejected("READER_FAILED", "mcp-trace output carries no entriesRead/entriesDiscarded");
        }
        if (readerPayload.get("entriesDiscarded").intValue() != 0) {
            return new Rejected("ENTRIES_DISCARDED",
                    "the reader discarded " + readerPayload.get("entriesDiscarded").intValue()
                            + " line(s) on a run that closed stdin and waited");
        }
        if (entries.size() != expectedEntries
                || readerPayload.get("entriesRead").intValue() != expectedEntries) {
            return new Rejected("ENTRY_COUNT_MISMATCH",
                    entries.size() + " parsed entries and " + readerPayload.get("entriesRead").intValue()
                            + " entriesRead against " + expectedEntries + " tools/call frames sent");
        }
        return new Accepted(headers, entries, censusAndDiagnosticLines,
                rawBytes.toString(), readerPayload);
    }

    private static String rejectionReason(Evaluation evaluation) {
        assertThat(evaluation)
                .as("this input must be REJECTED; accepting it would be the fail-open shape")
                .isInstanceOf(Rejected.class);
        return ((Rejected) evaluation).reason();
    }

    // --- subprocess mechanics (copied from McpServeOperatorPathContractTest) -----------------------

    private record ServerRun(int exitCode, String stdout, String stderr) {
    }

    /**
     * Starts the packaged jar in {@code serve} mode, sends the oracle's seven protocol messages,
     * closes stdin and waits. {@code traceEnabled} controls only whether {@link #TRACE_ENV_VAR} is
     * present in the child environment -- everything else about the two legs is identical, which is
     * what makes the negative control a control.
     */
    private static ServerRun runPackagedServer(Path destination, boolean traceEnabled) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home")).resolve("bin/java").toString());
        command.add("-Xmx1g");
        // From the oracle, not retyped here: these are the flags `.mcp.json` passes, so the proof
        // runs the server under the configuration a real MCP host uses -- and the Java runner and
        // the Python one cannot drift apart on them.
        for (JsonNode flag : oracle.get("serverJvmFlags")) {
            command.add(flag.asText());
        }
        command.add("-jar");
        command.add(distributionJar().toString());
        command.add("serve");

        Path workingDirectory = Files.createTempDirectory("er-375-serve-cwd");
        ProcessBuilder builder = new ProcessBuilder(command).directory(workingDirectory.toFile());
        Map<String, String> environment = builder.environment();
        // Pin the registry: an operator shell that exported a different tier could turn
        // search_source into an <unregistered> frame and make a correct instrument look broken.
        environment.remove(TRACE_ENV_VAR);
        environment.remove(TOOL_TIER_ENV_VAR);
        JsonNode pinned = oracle.get("serverEnvironment");
        for (String key : fieldNames(pinned)) {
            environment.put(key, pinned.get(key).asText());
        }
        if (traceEnabled) {
            environment.put(TRACE_ENV_VAR, destination.toString());
        }

        Process process = builder.start();
        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();
        Thread outPump = drain(process.getInputStream(), stdout);
        Thread errPump = drain(process.getErrorStream(), stderr);
        process.getOutputStream().write(protocolMessages().getBytes(StandardCharsets.UTF_8));
        process.getOutputStream().flush();
        process.getOutputStream().close();
        if (!process.waitFor(4, TimeUnit.MINUTES)) {
            process.destroyForcibly();
            throw new IllegalStateException("the packaged server did not exit after stdin was closed");
        }
        outPump.join();
        errPump.join();
        return new ServerRun(process.exitValue(), stdout.toString(), stderr.toString());
    }

    /** The oracle's frame list, verbatim: two handshake messages then five {@code tools/call}. */
    private static String protocolMessages() {
        StringBuilder frames = new StringBuilder();
        for (JsonNode handshake : oracle.get("handshake")) {
            frames.append(handshake.toString()).append('\n');
        }
        for (JsonNode call : oracle.get("toolCalls")) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("name", call.get("name").asText());
            params.put("arguments", call.get("arguments"));
            Map<String, Object> frame = new LinkedHashMap<>();
            frame.put("jsonrpc", "2.0");
            frame.put("id", call.get("id").intValue());
            frame.put("method", "tools/call");
            frame.put("params", params);
            try {
                frames.append(JSON.writeValueAsString(frame)).append('\n');
            } catch (IOException ex) {
                throw new IllegalStateException("cannot serialise the oracle's frame list", ex);
            }
        }
        return frames.toString();
    }

    private static ReaderResult runPackagedReader(Path directory) throws Exception {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home")).resolve("bin/java").toString()));
        for (JsonNode flag : oracle.get("serverJvmFlags")) {
            command.add(flag.asText());
        }
        command.addAll(List.of(
                "-jar",
                distributionJar().toString(),
                "mcp-trace",
                "--dir",
                directory.toString(),
                "--json"));
        Process process = new ProcessBuilder(command)
                .directory(Files.createTempDirectory("er-375-reader-cwd").toFile())
                .start();
        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();
        Thread outPump = drain(process.getInputStream(), stdout);
        Thread errPump = drain(process.getErrorStream(), stderr);
        process.getOutputStream().close();
        if (!process.waitFor(4, TimeUnit.MINUTES)) {
            process.destroyForcibly();
            throw new IllegalStateException("mcp-trace did not exit");
        }
        outPump.join();
        errPump.join();
        return new ReaderResult(process.exitValue(), stdout.toString());
    }

    private static Thread drain(java.io.InputStream stream, StringBuilder sink) {
        Thread thread = new Thread(() -> {
            try {
                sink.append(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // The process is gone; whatever was read is what the caller gets.
            }
        });
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    // --- small helpers -----------------------------------------------------------------------------

    private static int expectedEntryCount() {
        return oracle.get("toolCalls").size();
    }

    private static JsonNode entryBySeq(int seq) {
        for (JsonNode entry : liveRecord.entries()) {
            if (entry.path("seq").intValue() == seq) {
                return entry;
            }
        }
        throw new AssertionError("no entry with seq " + seq);
    }

    private static String digestOf(int seq) {
        JsonNode digest = entryBySeq(seq).get("digest");
        if (digest == null || digest.isNull() || digest.asText().isBlank()) {
            throw new AssertionError("entry seq " + seq + " carries no digest; an absent digest is a FAIL");
        }
        return digest.asText();
    }

    private static Path truncatedCopyOfTheLiveRecord(Path parent, int entriesToKeep) throws IOException {
        Path directory = Files.createTempDirectory(parent, "truncated-record");
        StringBuilder content = new StringBuilder(liveRecord.headers().get(0).toString()).append('\n');
        for (int i = 0; i < entriesToKeep; i++) {
            content.append(liveRecord.entries().get(i).toString()).append('\n');
        }
        Files.writeString(directory.resolve("session.jsonl"), content.toString(), StandardCharsets.UTF_8);
        return directory;
    }

    private static boolean canCreateDirectoryUnder(Path parent) {
        try {
            Files.createDirectory(parent.resolve("write-probe"));
            return true;
        } catch (IOException expected) {
            return false;
        }
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static List<String> stringList(JsonNode array) {
        List<String> values = new ArrayList<>();
        for (JsonNode element : array) {
            values.add(element.isNull() ? null : element.asText());
        }
        return values;
    }

    private static List<Integer> intList(JsonNode array) {
        List<Integer> values = new ArrayList<>();
        for (JsonNode element : array) {
            values.add(element.intValue());
        }
        return values;
    }

    private static Path oraclePath() {
        return repoRoot().resolve("tests/fixtures/public-inputs/trace-oracle.json");
    }

    private static Path distributionJar() throws IOException {
        Path target = repoRoot().resolve("retrieval-distribution/target");
        try (var jars = Files.list(target)) {
            return jars.filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.matches("retrieval-distribution-.+\\.jar")
                                && !name.endsWith("-sources.jar")
                                && !name.endsWith("-javadoc.jar");
                    })
                    .sorted()
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("Distribution jar not found in " + target));
        }
    }

    private static Path repoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        return current.endsWith("retrieval-tests") ? current.getParent() : current;
    }
}
