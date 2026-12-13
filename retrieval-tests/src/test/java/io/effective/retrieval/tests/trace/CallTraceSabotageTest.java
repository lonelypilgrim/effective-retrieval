package io.effective.retrieval.tests.trace;

import io.effective.retrieval.mcp.trace.TraceConfigResources;
import io.effective.retrieval.mcp.trace.TraceHeader;
import io.effective.retrieval.mcp.trace.TraceSummariser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-021, SC-004, research D10): the falsifiability suite.
 *
 * <p>This is the feature's central quality control. A published count that survives every
 * corruption of its own input is not measuring anything, and it would still report a clean number
 * to the four blocked items that are waiting on it. Two in-tree lessons paid for this test:
 * feature 360 shipped 3 of 16 negative controls constant-true, and feature 364's two instrument
 * faults were found by review rather than by a run.
 *
 * <p>The system under test is {@link TraceSummariser} -- the same code {@code er mcp-trace}
 * invokes. A parallel hand-counter here would test the hand-counter.
 */
class CallTraceSabotageTest {

    private final TraceSummariser summariser = new TraceSummariser(TraceConfigResources.load());

    // --------------------------------------------------------------- the fixture

    /**
     * Three sessions across two generations, deliberately shaped so every count is non-trivial AND
     * every corruption has something to move.
     *
     * <p>Sessions A and C share generation g1 on purpose. The first draft of this fixture put the
     * two merge candidates in DIFFERENT generations, and the merge then moved nothing at all --
     * because the summariser slices by generation first, so joining two sessions that never shared
     * a slice is invisible to every count. The suite caught that; it is exactly the class of
     * false green FR-021 exists to prevent, and it is recorded here so the shape is not undone.
     */
    private void writeFixture(Path dir) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("sessionA.jsonl"), String.join("\n",
                header("sessionA", "g1"),
                entry(1, "search_artifacts", "g1", "digestA", null),
                entry(2, "search_artifacts", "g1", "digestA", null),
                entry(3, "get_code_fragment", "g1", "digestB", null),
                entry(4, "assemble_related_context", "g1", "digestC", null),
                sourceSearch(5, "g1", true, false),
                sourceSearch(6, "g1", false, true)) + "\n", StandardCharsets.UTF_8);
        // Same generation as A, primitive-only, and repeating one of A's digests -- so a merge
        // changes the trajectory split AND creates a repeat group that did not exist.
        Files.writeString(dir.resolve("sessionC.jsonl"), String.join("\n",
                header("sessionC", "g1"),
                entry(1, "search_artifacts", "g1", "digestA", null),
                entry(2, "search_source", "g1", "digestF", null)) + "\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("sessionB.jsonl"), String.join("\n",
                header("sessionB", "g2"),
                entry(1, "search_source", "g2", "digestD", null),
                entry(2, "get_code_fragment", "g2", "digestE", null)) + "\n", StandardCharsets.UTF_8);
    }

    private static String header(String sessionId, String generationAtStart) {
        // FR-019: this fixture PRODUCES a record, so it must produce the version the producer
        // writes. A literal here would make the fixture describe a version that no longer ships.
        return "{\"schemaVersion\":" + TraceHeader.SCHEMA_VERSION
                + ",\"captureLevel\":\"shape-only\",\"sessionId\":\"" + sessionId
                + "\",\"startedAtEpochMs\":1000,\"generationIdAtStart\":\"" + generationAtStart + "\","
                + "\"enabledBy\":\"env\",\"diagnostics\":[]}";
    }

    private static String entry(int seq, String tool, String generation, String digest, String predicates) {
        return "{\"kind\":\"entry\",\"seq\":" + seq + ",\"tool\":\"" + tool + "\",\"outcome\":\"ok\","
                + "\"shape\":{\"params\":{},\"nestedKeysElided\":0,\"unknownTopLevelKeys\":0,"
                + "\"truncated\":false},\"digest\":\"" + pad(digest) + "\","
                + (predicates == null ? "" : "\"predicates\":" + predicates + ",")
                + "\"durationMs\":1,\"resultBytes\":10,\"deferred\":false,"
                + "\"generationId\":\"" + generation + "\"}";
    }

    private static String sourceSearch(int seq, String generation, boolean identifier, boolean path) {
        String predicates = "{\"query\":{\"matchesIdentifierGrammar\":" + identifier
                + ",\"containsPathSeparator\":" + path
                + ",\"containsGlobOrRegexMetacharacter\":false,\"isFullyQualifiedName\":false}}";
        return entry(seq, "search_source", generation, "digestQ" + seq, predicates);
    }

    private static String pad(String seed) {
        String hex = Integer.toHexString(seed.hashCode());
        return (hex + "0".repeat(32)).substring(0, 32).toLowerCase();
    }

    // ------------------------------------------------------------- the corruptions

    /**
     * Deletes the identifier-shaped source search from sessionA.
     *
     * <p>Which entry is deleted matters. The first draft removed a composite call, which no count
     * except the trajectory could see -- so the identifier-arrival count survived every corruption
     * and was, by FR-021's own rule, unpublishable. Deleting a predicate-bearing entry moves the
     * arrival count, its population, and the call populations of the other counts.
     */
    private static void deleteOneEntry(Path dir) throws IOException {
        Path file = dir.resolve("sessionA.jsonl");
        List<String> lines = new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
        lines.remove(5); // seq 5: the identifier-shaped search_source call
        Files.writeString(file, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    /**
     * Swaps two adjacent entries ACROSS an order-sensitive boundary, rewriting their sequence
     * numbers to stay consistent.
     *
     * <p>Two details are load-bearing, and the first draft of this test got both wrong. Without the
     * seq rewrite this would test malformed-input handling rather than count sensitivity. And the
     * PAIR has to matter: swapping two entries that are already on the same side of every rule
     * moves nothing and proves nothing. This swap moves the only fragment call to before a hit-list
     * call, which is exactly what follow-through is sensitive to.
     */
    private static void swapTwoAdjacentEntries(Path dir) throws IOException {
        Path file = dir.resolve("sessionA.jsonl");
        List<String> lines = new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
        String second = lines.get(2);   // seq 2, search_artifacts (hit-list)
        String third = lines.get(3);    // seq 3, get_code_fragment (fragment)
        lines.set(2, third.replace("\"seq\":3", "\"seq\":2"));
        lines.set(3, second.replace("\"seq\":2", "\"seq\":3"));
        Files.writeString(file, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    /**
     * A TRUE session merge: B's entries move into A's record under a continuous {@code seq}, and
     * B's header is dropped.
     *
     * <p>Naively concatenating the two files would leave B's header as a second line-1, which the
     * reader discards as malformed -- that would move counts through the DISCARD path without ever
     * testing session grouping, and would be a false green.
     */
    private static void mergeTwoSessions(Path dir) throws IOException {
        Path a = dir.resolve("sessionA.jsonl");
        Path b = dir.resolve("sessionC.jsonl");
        List<String> aLines = new ArrayList<>(Files.readAllLines(a, StandardCharsets.UTF_8));
        List<String> bLines = Files.readAllLines(b, StandardCharsets.UTF_8);
        int nextSeq = aLines.size();
        for (int i = 1; i < bLines.size(); i++) {
            aLines.add(bLines.get(i).replaceFirst("\"seq\":\\d+", "\"seq\":" + (nextSeq++)));
        }
        Files.writeString(a, String.join("\n", aLines) + "\n", StandardCharsets.UTF_8);
        Files.delete(b);
    }

    // ------------------------------------------------------------------- the test

    private record Corruption(String name, Sabotage apply) {
    }

    @FunctionalInterface
    private interface Sabotage {
        void apply(Path dir) throws IOException;
    }

    private static final List<Corruption> CORRUPTIONS = List.of(
            new Corruption("delete one entry", CallTraceSabotageTest::deleteOneEntry),
            new Corruption("swap two adjacent entries", CallTraceSabotageTest::swapTwoAdjacentEntries),
            new Corruption("merge two sessions", CallTraceSabotageTest::mergeTwoSessions));

    /** Every published count, keyed by generation, name and field. */
    private Map<String, Object> publishedCounts(Path dir) throws IOException {
        Map<String, Object> flat = new LinkedHashMap<>();
        TraceSummariser.Summary summary = summariser.summarise(dir);
        for (TraceSummariser.GenerationBlock block : summary.generations()) {
            for (TraceSummariser.CountResult count : block.counts()) {
                flat.put(block.generationId() + "/" + count.name() + "/value", count.value());
                flat.put(block.generationId() + "/" + count.name() + "/population", count.population());
            }
        }
        return flat;
    }

    /** The count NAME a flattened key belongs to -- FR-021 is about counts, not about tuples. */
    private static String countName(String key) {
        String[] parts = key.split("/");
        return parts.length >= 2 ? parts[1] : key;
    }

    @Test
    void theFixtureItselfPublishesNonTrivialCounts(@TempDir Path dir) throws Exception {
        // Guards the guard: a fixture whose counts were all zero would be "moved" by nothing, and
        // the suite below would certify a vacuous instrument as falsifiable.
        writeFixture(dir);

        TraceSummariser.Summary summary = summariser.summarise(dir);

        assertThat(summary.entriesRead()).isEqualTo(10);
        assertThat(summary.generations()).hasSize(2);
        Map<String, Object> counts = publishedCounts(dir);
        assertThat(counts).hasSize(16);
        // The previous form here was `noneMatch(v -> v.toString().isEmpty())`, which no LinkedHashMap
        // can ever satisfy -- a constant-true control in the one file whose job is to prevent them,
        // exactly the shape feature 360 shipped three times. What this test must actually establish
        // is that the fixture produces NON-ZERO counts: a fixture whose every count read zero would
        // be "moved" by nothing and would certify a vacuous instrument as falsifiable.
        long nonZeroFields = counts.entrySet().stream()
                .filter(e -> e.getKey().endsWith("/value"))
                .flatMap(e -> ((Map<?, ?>) e.getValue()).values().stream())
                .filter(v -> v instanceof Number number && number.longValue() > 0)
                .count();
        assertThat(nonZeroFields)
                .as("every published count must have something to lose in this fixture")
                .isGreaterThanOrEqualTo(5);
        for (String name : List.of("compositeVsPrimitiveTrajectories", "repeatCallIncidence",
                "hitListFollowThrough", "identifierShapedArrivals")) {
            boolean anyNonZero = counts.entrySet().stream()
                    .filter(e -> e.getKey().contains("/" + name + "/value"))
                    .flatMap(e -> ((Map<?, ?>) e.getValue()).values().stream())
                    .anyMatch(v -> v instanceof Number number && number.longValue() > 0);
            assertThat(anyNonZero).as("count '%s' is zero everywhere in the fixture", name).isTrue();
        }
    }

    @Test
    void everyPublishedCountIsMovedByAtLeastOneCorruption(@TempDir Path baseDir) throws Exception {
        Path pristine = baseDir.resolve("pristine");
        writeFixture(pristine);
        Map<String, Object> baseline = publishedCounts(pristine);
        assertThat(baseline).isNotEmpty();

        Set<String> namesEverMoved = new LinkedHashSet<>();
        Map<String, List<String>> movedBy = new LinkedHashMap<>();

        for (Corruption corruption : CORRUPTIONS) {
            Path corrupted = baseDir.resolve("corrupt-" + corruption.name().replace(' ', '-'));
            writeFixture(corrupted);
            corruption.apply().apply(corrupted);
            Map<String, Object> after = publishedCounts(corrupted);

            List<String> moved = new ArrayList<>();
            for (Map.Entry<String, Object> entry : baseline.entrySet()) {
                Object corruptedValue = after.get(entry.getKey());
                if (corruptedValue == null || !corruptedValue.equals(entry.getValue())) {
                    moved.add(entry.getKey());
                    namesEverMoved.add(countName(entry.getKey()));
                }
            }
            movedBy.put(corruption.name(), moved);
            assertThat(moved)
                    .as("corruption '%s' moved nothing at all, so it certifies nothing",
                            corruption.name())
                    .isNotEmpty();
        }

        // FR-021 is a claim about each PUBLISHED COUNT, not about every (generation, field) tuple:
        // a generation the corruptions never touch is untouched by construction, and requiring its
        // numbers to move would be a test of the fixture rather than of the instrument.
        Set<String> publishedNames = new LinkedHashSet<>();
        baseline.keySet().forEach(key -> publishedNames.add(countName(key)));

        List<String> survivors = publishedNames.stream()
                .filter(name -> !namesEverMoved.contains(name))
                .toList();
        assertThat(survivors)
                .as("these counts survived every corruption, so they measure nothing and must not "
                        + "be published (FR-021). Moved-by map: %s", movedBy)
                .isEmpty();
        assertThat(publishedNames).hasSize(4);
    }

    @Test
    void theSessionMergeChangesGroupingRatherThanMerelyDiscardingALine(@TempDir Path baseDir)
            throws Exception {
        // The false-green this corruption is designed to avoid: if the merge left a stray header,
        // the discard count would move and session grouping would never be exercised.
        Path pristine = baseDir.resolve("pristine");
        writeFixture(pristine);
        Path merged = baseDir.resolve("merged");
        writeFixture(merged);
        mergeTwoSessions(merged);

        TraceSummariser.Summary before = summariser.summarise(pristine);
        TraceSummariser.Summary after = summariser.summarise(merged);

        assertThat(after.entriesDiscarded())
                .as("a true merge damages nothing; every line stays well formed")
                .isZero();
        assertThat(after.entriesRead()).isEqualTo(before.entriesRead());
        assertThat(after.sessionsRead())
                .as("two sessions in the SAME generation became one; that is the property under test")
                .isEqualTo(before.sessionsRead() - 1);
    }

    @Test
    void theCommandAndThisSuiteProduceIdenticalCountsOnTheSameRecord(@TempDir Path dir)
            throws Exception {
        // The weak version of this test asserted `instanceof TraceSummariser`, which a second
        // counter inside McpTraceCommand would have satisfied. This runs the SAME fixture through
        // both entry points and requires the published numbers to match exactly, so a divergent
        // CLI-side counter fails here rather than shipping a summary that disagrees with capture.
        writeFixture(dir);

        TraceSummariser.Summary viaSuite = summariser.summarise(dir);
        TraceSummariser.Summary viaCommand =
                io.effective.retrieval.cli.commands.McpTraceCommand.summariser().summarise(dir);

        assertThat(viaCommand.entriesRead()).isEqualTo(viaSuite.entriesRead());
        assertThat(viaCommand.sessionsRead()).isEqualTo(viaSuite.sessionsRead());
        assertThat(viaCommand.generations()).hasSameSizeAs(viaSuite.generations());
        for (int i = 0; i < viaSuite.generations().size(); i++) {
            TraceSummariser.GenerationBlock expected = viaSuite.generations().get(i);
            TraceSummariser.GenerationBlock actual = viaCommand.generations().get(i);
            assertThat(actual.generationId()).isEqualTo(expected.generationId());
            assertThat(actual.counts()).isEqualTo(expected.counts());
        }
    }
}
