package io.effective.retrieval.cli.commands;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ArrayDefaultsHoister;
import io.effective.retrieval.mcp.trace.TraceCensusLine;
import io.effective.retrieval.mcp.trace.TraceHeader;
import io.effective.retrieval.mcp.trace.TraceSummariser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T027, T028, T030, T034 — {@code er mcp-trace} reports the census (FR-017, User Story 4).
 *
 * <p><strong>A field nobody reads is a field nobody can be wrong about.</strong> Feature 321 shipped
 * a posture mechanism with nothing claiming it; this class is why 381 does not.
 *
 * <p>Two independent axes are asserted, and the second is the one an implementer collapses:
 * <ul>
 *   <li><strong>SIX</strong> outcomes on {@code state} x {@code artifactCount} — guard C2 / SC-002.</li>
 *   <li><strong>THREE</strong> on {@code linkCount} at a FIXED, non-null {@code artifactCount} —
 *       guard C11 / SC-012, on which hole H2's partial closure rests. The six-outcome table does
 *       not cover it.</li>
 * </ul>
 */
class McpTraceCommandCensusTest {

    @TempDir
    Path root;

    private static final String ENTRY = "{\"kind\":\"entry\",\"seq\":1,\"tool\":\"search_artifacts\","
            + "\"outcome\":\"ok\",\"errorCode\":null,\"shape\":{\"params\":{},\"nestedKeysElided\":0,"
            + "\"unknownTopLevelKeys\":0,\"truncated\":false},\"digest\":\"d\",\"predicates\":null,"
            + "\"durationMs\":1,\"resultBytes\":333,\"deferred\":false,\"generationId\":\"g1\"}";

    /** Writes a one-session record into its own directory and returns the rendered table. */
    private String render(String name, String... censusLines) throws IOException {
        Path dir = root.resolve(name);
        Files.createDirectories(dir);
        StringBuilder record = new StringBuilder("{\"schemaVersion\":" + TraceHeader.SCHEMA_VERSION
                + ",\"captureLevel\":\"shape-only\",\"sessionId\":\"" + name
                + "\",\"startedAtEpochMs\":1000,\"generationIdAtStart\":null,"
                + "\"enabledBy\":\"env\",\"diagnostics\":[]}\n");
        record.append(ENTRY).append('\n');
        for (String line : censusLines) {
            record.append(line).append('\n');
        }
        Files.writeString(dir.resolve(name + ".jsonl"), record.toString(), StandardCharsets.UTF_8);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = McpTraceCommand.run(new String[]{"--dir", dir.toString()},
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), 0, 2, 1);
        assertThat(exit).as("stderr was: %s", err.toString(StandardCharsets.UTF_8)).isZero();
        return out.toString(StandardCharsets.UTF_8);
    }

    private static String census(String state, String generationId, String artifacts, String links) {
        return "{\"kind\":\"census\",\"atEpochMs\":1000,\"afterSeq\":1,\"state\":\"" + state
                + "\",\"generationId\":" + (generationId == null ? "null" : "\"" + generationId + "\"")
                + ",\"artifactCount\":" + artifacts + ",\"linkCount\":" + links + "}";
    }

    /** Just the `index census` block, so the assertion cannot pass on unrelated output drift. */
    private static String censusBlock(String rendered) {
        List<String> block = new ArrayList<>();
        boolean inBlock = false;
        for (String line : rendered.split("\n")) {
            if (line.equals("index census")) {
                inBlock = true;
                continue;
            }
            if (inBlock) {
                if (line.isBlank()) {
                    break;
                }
                block.add(line.substring(line.indexOf(':') + 1).trim());
            }
        }
        assertThat(block).as("the renderer produced no index-census block:\n%s", rendered).hasSize(1);
        return block.get(0);
    }

    // --- SIX outcomes on the state x artifactCount axis (C2 / SC-002) ----------------------------

    @Test
    void theSixStateByArtifactCountOutcomesRenderSixPairwiseDistinctStrings() throws Exception {
        Set<String> readings = new LinkedHashSet<>();
        readings.add(censusBlock(render("bound-nonzero",
                census(TraceCensusLine.STATE_BOUND, "g1", "41032", "128773"))));
        readings.add(censusBlock(render("bound-zero",
                census(TraceCensusLine.STATE_BOUND, "g1", "0", "0"))));
        readings.add(censusBlock(render("bound-null-count",
                census(TraceCensusLine.STATE_BOUND, "g1", "null", "null"))));
        readings.add(censusBlock(render("unavailable",
                census(TraceCensusLine.STATE_UNAVAILABLE, null, "null", "null"))));
        readings.add(censusBlock(render("unbound",
                census(TraceCensusLine.STATE_UNBOUND, null, "null", "null"))));
        readings.add(censusBlock(render("not-taken")));

        assertThat(readings)
                .as("four outcomes would merge `unavailable` into `unbound` and bound+null into "
                        + "bound+0 -- the sentinel collapse, moved from the writer into the reader")
                .hasSize(6);
    }

    @Test
    void aBoundEmptyIndexSaysThereWasNothingToGetAndABoundPopulatedOneDoesNot() throws Exception {
        // H1, closed. Neither reading consults a byte count.
        String empty = censusBlock(render("empty", census(TraceCensusLine.STATE_BOUND, "g1", "0", "0")));
        String populated = censusBlock(render("populated",
                census(TraceCensusLine.STATE_BOUND, "g1", "41032", "128773")));
        assertThat(empty).contains("there was nothing to get").contains("0 artifacts");
        assertThat(populated).doesNotContain("there was nothing to get").contains("41032 artifacts");
        assertThat(empty).isNotEqualTo(populated);
    }

    @Test
    void theThreeArtifactCountReadingsAreDistinctAsCLASSIFICATIONSAtAFixedLinkCount()
            throws Exception {
        // The mirror of the link-axis check, and it is not redundant with the six-string test: a
        // renderer that prints the raw number produces distinct STRINGS even when the classifier
        // has stopped looking at the count. Measured -- the C2 sabotage left the six-string test
        // green while this one goes red.
        assertThat(new LinkedHashSet<>(List.of(
                io.effective.retrieval.mcp.trace.CensusReading
                        .classify(TraceCensusLine.STATE_BOUND, 41032, 7),
                io.effective.retrieval.mcp.trace.CensusReading
                        .classify(TraceCensusLine.STATE_BOUND, 0, 7),
                io.effective.retrieval.mcp.trace.CensusReading
                        .classify(TraceCensusLine.STATE_BOUND, null, 7))))
                .as("populated, measured-empty and not-measurable, with the link axis held still")
                .hasSize(3);
    }

    @Test
    void aBoundNullCountIsNotRenderedAsAZero() throws Exception {
        String unmeasurable = censusBlock(render("unmeasurable",
                census(TraceCensusLine.STATE_BOUND, "g1", "null", "null")));
        assertThat(unmeasurable).contains("not measurable").doesNotContain("0 artifacts");
    }

    @Test
    void unavailableAndUnboundAreDifferentSentences() throws Exception {
        // "There is no index" and "we could not find out" are different facts.
        assertThat(censusBlock(render("u1", census(TraceCensusLine.STATE_UNAVAILABLE, null, "null", "null"))))
                .isNotEqualTo(censusBlock(render("u2",
                        census(TraceCensusLine.STATE_UNBOUND, null, "null", "null"))));
    }

    // --- THREE on the INDEPENDENT linkCount axis (C11 / SC-012) ----------------------------------

    @Test
    void atAFixedArtifactCountTheThreeLinkCountReadingsAreDistinct() throws Exception {
        String zero = censusBlock(render("links-zero",
                census(TraceCensusLine.STATE_BOUND, "g1", "41032", "0")));
        String some = censusBlock(render("links-some",
                census(TraceCensusLine.STATE_BOUND, "g1", "41032", "128773")));
        String unknown = censusBlock(render("links-null",
                census(TraceCensusLine.STATE_BOUND, "g1", "41032", "null")));

        // A LinkedHashSet, not Set.of: Set.of THROWS on a duplicate, so the collapse this guard
        // exists to catch would surface as an IllegalArgumentException from the JDK instead of as
        // this assertion, and the failure would not name the three readings it compared.
        assertThat(new LinkedHashSet<>(List.of(zero, some, unknown)))
                .as("linkCount 0, >0 and null must not share a rendering at a fixed artifactCount")
                .containsExactlyInAnyOrder(zero, some, unknown)
                .hasSize(3);
        assertThat(zero).contains("no relations existed");
        assertThat(unknown).contains("navigable link count not measurable");
        assertThat(some).contains("128773 navigable links");
    }

    @Test
    void theThreeLinkCountReadingsAreDistinctAsClassificationsAndNotOnlyAsStrings() {
        // The rendering distinction must rest on the CLASSIFIER, not on the wording. Three
        // distinct sentences over one classification would be cosmetic.
        assertThat(new LinkedHashSet<>(List.of(
                io.effective.retrieval.mcp.trace.CensusReading
                        .classify(TraceCensusLine.STATE_BOUND, 41032, 0),
                io.effective.retrieval.mcp.trace.CensusReading
                        .classify(TraceCensusLine.STATE_BOUND, 41032, 128773),
                io.effective.retrieval.mcp.trace.CensusReading
                        .classify(TraceCensusLine.STATE_BOUND, 41032, null))))
                .hasSize(3);
    }

    // --- the --json payload, whose null handling is NOT the record's -------------------------------

    @Test
    void theJsonPayloadSeparatesTheSixOutcomesEvenThoughItsNullKeysAreStripped() throws Exception {
        // MEASURED, not assumed, and published because it is a real difference between two
        // surfaces. The RECORD writes explicit JSON nulls (FR-006, guard C4). The CLI's `--json`
        // payload goes through the project's shared strict-JSON layer, whose Rule 1 omits null
        // entries from MAPS -- so a bound census with an unmeasurable count carries no
        // `artifactCount` key at all, while a measured 0 keeps `artifactCount: 0` (numbers,
        // including 0, are preserved). The six outcomes stay separable in JSON because the six
        // `reading` values are pairwise DISTINCT; the counts alone would NOT separate them.
        //
        // `reading` is NOT always present ON THE ROW, and the first version of this comment said it
        // was. Rule 3 hoists every field that is constant across a large enough array into a sibling
        // `indexCensusDefaults`, so on a directory at or above that threshold whose sessions agree,
        // the row keeps only `sessionId`. What survives is the merge -- see
        // everyCensusFieldSurvivesTheJsonLargeArrayCompactionOnceTheDefaultsAreMergedBack below --
        // and the separability argument holds because DIFFERING readings block their own hoist,
        // which is asserted rather than asserted-about.
        Map<String, Object> nullCount = jsonPayload("json-null",
                census(TraceCensusLine.STATE_BOUND, "g1", "null", "null"));
        Map<String, Object> zeroCount = jsonPayload("json-zero",
                census(TraceCensusLine.STATE_BOUND, "g1", "0", "0"));

        assertThat(nullCount).doesNotContainKey("artifactCount");
        assertThat(zeroCount).containsEntry("artifactCount", 0);
        assertThat(nullCount.get("reading"))
                .as("the distinction the stripped key would have carried is carried by `reading`")
                .isNotEqualTo(zeroCount.get("reading"));
        assertThat(String.valueOf(nullCount.get("reading"))).contains("not measurable");
    }

    /** The single `indexCensus` row of the JSON payload, read back through the CLI's own writer. */
    private Map<String, Object> jsonPayload(String name, String... censusLines) throws IOException {
        Path dir = root.resolve(name);
        Files.createDirectories(dir);
        StringBuilder record = new StringBuilder("{\"schemaVersion\":" + TraceHeader.SCHEMA_VERSION
                + ",\"captureLevel\":\"shape-only\",\"sessionId\":\"" + name
                + "\",\"startedAtEpochMs\":1000,\"generationIdAtStart\":null,"
                + "\"enabledBy\":\"env\",\"diagnostics\":[]}\n");
        record.append(ENTRY).append('\n');
        for (String line : censusLines) {
            record.append(line).append('\n');
        }
        Files.writeString(dir.resolve(name + ".jsonl"), record.toString(), StandardCharsets.UTF_8);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int exit = McpTraceCommand.run(new String[]{"--dir", dir.toString(), "--json"},
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(ByteArrayOutputStream.nullOutputStream(), true, StandardCharsets.UTF_8),
                0, 2, 1);
        assertThat(exit).isZero();
        com.fasterxml.jackson.databind.JsonNode payload;
        try {
            payload = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(out.toString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new AssertionError("the --json output is not JSON", ex);
        }
        com.fasterxml.jackson.databind.JsonNode rows = payload.path("indexCensus");
        assertThat(rows.isArray() && rows.size() == 1)
                .as("one session, one census row; payload was: %s", payload).isTrue();
        Map<String, Object> row = new java.util.LinkedHashMap<>();
        rows.get(0).fields().forEachRemaining(e -> row.put(e.getKey(),
                e.getValue().isInt() ? e.getValue().asInt() : e.getValue().asText()));
        return row;
    }

    // --- the fourth outcome, and the refusals (C12 / SC-013) --------------------------------------

    @Test
    void aRecordWithNoCensusLineSaysTheCensusWasNotTaken() throws Exception {
        assertThat(censusBlock(render("absent"))).isEqualTo(McpTraceCommand.CENSUS_NOT_TAKEN);
    }

    @Test
    void everyMalformedCensusIsRefusedByNameAndNeverRenderedAsAStateAsZeroOrAsNotTaken()
            throws Exception {
        record Case(String name, String line, String reason) {
        }
        List<Case> cases = List.of(
                new Case("missing", "{\"kind\":\"census\",\"atEpochMs\":1,\"afterSeq\":1,"
                        + "\"state\":\"unbound\",\"generationId\":null,\"artifactCount\":null}",
                        TraceSummariser.CENSUS_MISSING_FIELD),
                new Case("wrongtype", census(TraceCensusLine.STATE_BOUND, "g1", "\"41032\"", "null"),
                        TraceSummariser.CENSUS_WRONG_TYPE),
                new Case("unknownstate", census("in-progress", null, "null", "null"),
                        TraceSummariser.CENSUS_UNKNOWN_STATE),
                new Case("negative", census(TraceCensusLine.STATE_BOUND, "g1", "-1", "null"),
                        TraceSummariser.CENSUS_NEGATIVE_COUNT),
                new Case("nogeneration", census(TraceCensusLine.STATE_BOUND, null, "41032", "0"),
                        TraceSummariser.CENSUS_BOUND_WITHOUT_GENERATION));

        for (Case one : cases) {
            String reading = censusBlock(render(one.name(), one.line()));
            assertThat(reading).as(one.name()).contains(one.reason());
            assertThat(reading).as(one.name())
                    .doesNotContain(McpTraceCommand.CENSUS_NOT_TAKEN)
                    .doesNotContain("bound to generation")
                    .doesNotContain("no project was bound")
                    .doesNotContain("the index state could not be read");
        }

        String duplicate = censusBlock(render("duplicate",
                census(TraceCensusLine.STATE_BOUND, "g1", "41032", "0"),
                census(TraceCensusLine.STATE_BOUND, "g1", "41032", "0")));
        assertThat(duplicate).contains(TraceSummariser.CENSUS_DUPLICATE);
    }

    @Test
    void aRefusedCensusIsDistinctFromEveryValidStateAndFromNotTaken() throws Exception {
        Set<String> readings = new LinkedHashSet<>();
        readings.add(censusBlock(render("r-valid", census(TraceCensusLine.STATE_UNBOUND, null, "null", "null"))));
        readings.add(censusBlock(render("r-absent")));
        readings.add(censusBlock(render("r-bad", census("in-progress", null, "null", "null"))));
        assertThat(readings).hasSize(3);
    }

    // --- the shape the payload SHIPS in: many sessions, and Rule 3's constant hoist ---------------

    /**
     * Runs {@code --json} over a directory holding MANY sessions and returns the parsed root.
     *
     * <p>Deliberately separate from {@link #jsonPayload}, which builds a ONE-session directory. The
     * project's shared strict-JSON layer treats a large homogeneous array differently from a small
     * one, and one session is never the shape an operator's trace directory is in.
     *
     * <p>A {@code null} entry writes a session with NO census line — the fourth outcome.
     */
    private JsonNode jsonRoot(String name, List<String> censusPerSession) throws IOException {
        Path dir = root.resolve(name);
        Files.createDirectories(dir);
        for (int i = 0; i < censusPerSession.size(); i++) {
            String sessionId = String.format("s%03d", i);
            StringBuilder record = new StringBuilder("{\"schemaVersion\":" + TraceHeader.SCHEMA_VERSION
                    + ",\"captureLevel\":\"shape-only\",\"sessionId\":\"" + sessionId
                    + "\",\"startedAtEpochMs\":1000,\"generationIdAtStart\":null,"
                    + "\"enabledBy\":\"env\",\"diagnostics\":[]}\n");
            record.append(ENTRY).append('\n');
            String line = censusPerSession.get(i);
            if (line != null) {
                record.append(line).append('\n');
            }
            Files.writeString(dir.resolve(sessionId + ".jsonl"), record.toString(),
                    StandardCharsets.UTF_8);
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int exit = McpTraceCommand.run(new String[]{"--dir", dir.toString(), "--json"},
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(ByteArrayOutputStream.nullOutputStream(), true, StandardCharsets.UTF_8),
                0, 2, 1);
        assertThat(exit).isZero();
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(out.toString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new AssertionError("the --json output is not JSON", ex);
        }
    }

    /**
     * Every census row as a consumer must read it: <code>{...indexCensusDefaults, ...row}</code>.
     *
     * <p>The defaults key is DERIVED from {@link ArrayDefaultsHoister#DEFAULTS_SUFFIX}, never spelled
     * here, so renaming the suffix moves this helper with it instead of silently turning the merge
     * into a no-op — which would leave the tests below green while reading nothing.
     *
     * <p>An ABSENT defaults sibling is not an error: the merge is then the identity, and the callers
     * still require each row to carry every field. That is the right invariant either way — the
     * claim is that no field is LOST, not that a hoist happened.
     */
    private static List<Map<String, Object>> mergedCensusRows(JsonNode rootNode) {
        Map<String, Object> defaults =
                flatten(rootNode.path("indexCensus" + ArrayDefaultsHoister.DEFAULTS_SUFFIX));
        List<Map<String, Object>> merged = new ArrayList<>();
        for (JsonNode row : rootNode.path("indexCensus")) {
            Map<String, Object> one = new LinkedHashMap<>(defaults);
            one.putAll(flatten(row));
            merged.add(one);
        }
        return merged;
    }

    private static Map<String, Object> flatten(JsonNode node) {
        Map<String, Object> out = new LinkedHashMap<>();
        node.fields().forEachRemaining(e -> out.put(e.getKey(),
                e.getValue().isInt() ? e.getValue().asInt() : e.getValue().asText()));
        return out;
    }

    @Test
    void everyCensusFieldSurvivesTheJsonLargeArrayCompactionOnceTheDefaultsAreMergedBack()
            throws Exception {
        // THE MODAL CASE, not a corner one. On one machine every session is bound to the same
        // generation with the same counts, so every key except `sessionId` is constant across the
        // array and Rule 3 strips all of them from every row into one sibling block. A consumer
        // reading `indexCensus[i].state` then gets nothing, silently.
        //
        // The threshold is DERIVED from the hoister, never pinned here: this test is about the
        // merge being lossless AT the array size the layer acts on, whatever that size is.
        int sessions = Math.max(ArrayDefaultsHoister.DEFAULT_MIN_ARRAY_SIZE, 2);
        String uniform = census(TraceCensusLine.STATE_BOUND, "g1", "41032", "128773");
        JsonNode rootNode = jsonRoot("hoist-uniform", Collections.nCopies(sessions, uniform));

        // A PRECONDITION, stated out loud rather than assumed: if the compaction stopped acting on
        // this payload the merge below would pass trivially and certify nothing about the shape
        // that ships. Same discipline as the layering scan's "must have read real classes" check.
        //
        // It asserts the ROWS were STRIPPED, deliberately NOT that a defaults sibling exists: where
        // the constants went is the CLAIM, and a precondition that also asserted the claim would
        // report a lost field as "the hoist did not fire", which is the wrong diagnosis.
        List<Map<String, Object>> rawRows = new ArrayList<>();
        for (JsonNode row : rootNode.path("indexCensus")) {
            rawRows.add(flatten(row));
        }
        assertThat(rawRows)
                .as("an absent or renamed `indexCensus` array fails HERE, on a count, rather than "
                        + "further down on a null row; payload was: %s", rootNode)
                .hasSize(sessions);
        assertThat(rawRows.get(0))
                .as("the uniform case must actually exercise the constant hoist, or it certifies "
                        + "nothing about it; payload was: %s", rootNode)
                .doesNotContainKey("state");

        List<Map<String, Object>> rows = mergedCensusRows(rootNode);
        assertThat(rows).hasSize(sessions);
        for (Map<String, Object> row : rows) {
            assertThat(row)
                    .as("a consumer merging {...defaults, ...row} must see EVERY census field")
                    .containsEntry("state", TraceCensusLine.STATE_BOUND)
                    .containsEntry("generationId", "g1")
                    .containsEntry("artifactCount", 41032)
                    .containsEntry("linkCount", 128773)
                    .containsKey("sessionId")
                    .containsKey("reading");
            assertThat(String.valueOf(row.get("reading"))).contains("41032 artifacts");
        }
        assertThat(rows.stream().map(one -> one.get("sessionId")).distinct().count())
                .as("the per-session identity is the one field that is never constant")
                .isEqualTo(sessions);
    }

    @Test
    void differingReadingsSurviveTheLargeArrayCompactionSoTheOutcomesStaySeparable() throws Exception {
        // The other half, and the one that carries the separability claim. A hoist that took the
        // FIRST row's `reading` and stripped it from the rest would leave every session reporting
        // the first session's diagnosis -- the four-way collapse this feature exists to prevent,
        // moved out of the writer and out of the reader and into the serialization layer.
        List<String> distinct = List.of(
                census(TraceCensusLine.STATE_BOUND, "g1", "41032", "128773"),
                census(TraceCensusLine.STATE_BOUND, "g1", "0", "0"),
                census(TraceCensusLine.STATE_BOUND, "g1", "null", "null"),
                census(TraceCensusLine.STATE_UNAVAILABLE, null, "null", "null"),
                census(TraceCensusLine.STATE_UNBOUND, null, "null", "null"));
        List<String> perSession = new ArrayList<>(distinct);
        perSession.add(null); // the sixth outcome: a session that took no census at all
        int outcomes = perSession.size();
        // Padded UP to the hoist threshold, whatever it is, so the array is large enough for Rule 3
        // to act on. A repeat adds no new outcome, which is why `outcomes` is fixed before padding.
        while (perSession.size() < ArrayDefaultsHoister.DEFAULT_MIN_ARRAY_SIZE) {
            perSession.add(distinct.get(0));
        }

        List<Map<String, Object>> rows = mergedCensusRows(jsonRoot("hoist-mixed", perSession));

        assertThat(rows).hasSize(perSession.size());
        assertThat(rows.stream().map(one -> String.valueOf(one.get("reading"))).distinct().toList())
                .as("the six outcomes must remain pairwise distinct after the array compaction")
                .hasSize(outcomes);
    }

}
