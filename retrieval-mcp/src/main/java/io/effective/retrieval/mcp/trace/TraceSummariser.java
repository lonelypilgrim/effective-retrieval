package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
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
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Reads a directory of trace records and publishes the four counts (FR-016a to FR-020).
 *
 * <p>This is the ONE counter. {@code McpTraceCommand} parses arguments and renders; the sabotage
 * suite drives this class directly. A parallel hand-counter in either place would test itself
 * rather than the system.
 *
 * <p><strong>Generation slicing (FR-018, research D11).</strong> A session belongs to generation G
 * iff it has at least one entry bound to G, and its counts in G are evaluated over ONLY the entries
 * bound to G. A session spanning two generations is judged independently in each. Entries with no
 * generation form a separate unbound slice. Classifying a whole session from the header's
 * {@code generationIdAtStart} is forbidden: it silently pools the trajectory substrate.
 */
public final class TraceSummariser {

    public static final String UNBOUND = "unbound";

    /**
     * The record versions this reader accepts (feature 381, FR-020).
     *
     * <p><strong>A SET, not an equality.</strong> The shipped check was
     * {@code schemaVersion != TraceHeader.SCHEMA_VERSION}, which discards a whole file rather than
     * skipping one unknown line — so the version bump alone would have made this reader throw away
     * feature 375's committed version-1 corpus, deleting the evidence base feature 381 was built
     * on. A version OUTSIDE the set is still discarded with a named reason and is never partially
     * parsed.
     *
     * <p>The literals are the declaration, and they belong here. No test may pin them: every
     * assertion states the relation — the producer's constant is a member, a version outside the
     * set is discarded (FR-019).
     */
    public static final Set<Integer> SUPPORTED_SCHEMA_VERSIONS = Set.of(1, 2);

    /**
     * The closed line-kind allowlist (FR-021). A line whose {@code kind} is outside it is SKIPPED
     * and never partially parsed — already this class's behaviour for anything that is not an
     * entry, made an asserted invariant rather than an accident.
     */
    public static final Set<String> LINE_KINDS =
            Set.of(TraceEntry.KIND, TraceDiagnosticLine.KIND, TraceCensusLine.KIND);

    // --- FR-005a: the reader refuses a malformed census with a NAMED reason, never by mapping it
    // onto a valid state, onto 0, or onto absence. A lenient reader would undo the no-sentinel rule
    // from the read side having left the write side untouched.
    public static final String CENSUS_MISSING_FIELD = "census.missing_field";
    public static final String CENSUS_WRONG_TYPE = "census.wrong_type";
    public static final String CENSUS_UNKNOWN_STATE = "census.unknown_state";
    public static final String CENSUS_NEGATIVE_COUNT = "census.negative_count";
    public static final String CENSUS_BOUND_WITHOUT_GENERATION = "census.bound_without_generation";
    public static final String CENSUS_DUPLICATE = "census.duplicate";

    /** The census line's declared key set (data-model.md), in the order the contract lists it. */
    private static final List<String> CENSUS_KEYS = List.of(
            "kind", "atEpochMs", "afterSeq", "state", "generationId", "artifactCount", "linkCount");

    private final TraceConfigResources resources;

    public TraceSummariser(TraceConfigResources resources) {
        this.resources = resources;
    }

    // ---------------------------------------------------------------- results

    public record CountResult(String name, String blockedItem,
                              Map<String, Object> value, Map<String, Object> population) {
    }

    public record GenerationBlock(String generationId, List<CountResult> counts) {
    }

    /**
     * One session's census, as READ (feature 381).
     *
     * <p>Three of the four outcomes live in this record and the fourth lives in its shape: a valid
     * census has a {@code line}; a malformed one has a {@code refusalReason} and NO line; and
     * <em>no census taken</em> is BOTH null. The fourth fact is an absence, and no value can
     * imitate it.
     */
    public record SessionCensus(String sessionId, TraceCensusLine line, String refusalReason) {

        /** True when the record carried a census line at all — valid or refused. */
        public boolean present() {
            return line != null || refusalReason != null;
        }
    }

    public record Summary(int sessionsRead, int entriesRead, int entriesDiscarded,
                          int sessionsWithZeroCalls, List<String> discardReasons,
                          List<GenerationBlock> generations, List<SessionCensus> censuses) {
    }

    // ------------------------------------------------------------------ read

    private record Entry(String sessionId, String tool, String outcome, String digest,
                         String generationId, int seq, Map<String, PredicateSet> predicates) {
    }

    private static final class Reading {
        final List<Entry> entries = new ArrayList<>();
        final Set<String> sessions = new LinkedHashSet<>();
        int sessionsWithZeroCalls;
        int discarded;
        final List<String> reasons = new ArrayList<>();
        final List<SessionCensus> censuses = new ArrayList<>();
    }

    public Summary summarise(Path directory) throws IOException {
        if (directory == null || !Files.isDirectory(directory)) {
            throw new IOException("trace directory not readable: " + directory);
        }
        Reading reading = new Reading();
        List<Path> files;
        try (Stream<Path> stream = Files.list(directory)) {
            files = stream.filter(p -> p.getFileName().toString().endsWith(".jsonl")).sorted().toList();
        }
        for (Path file : files) {
            readRecord(file, reading);
        }
        return summarise(reading);
    }

    private void readRecord(Path file, Reading reading) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            reading.discarded++;
            reading.reasons.add(file.getFileName() + ": unreadable record");
            return;
        }
        if (lines.isEmpty()) {
            reading.discarded++;
            reading.reasons.add(file.getFileName() + ": missing header");
            return;
        }
        JsonNode header;
        try {
            header = ResponseJson.mapper().readTree(lines.get(0));
        } catch (Exception ex) {
            reading.discarded++;
            reading.reasons.add(file.getFileName() + ": unreadable header");
            return;
        }
        if (!SUPPORTED_SCHEMA_VERSIONS.contains(header.path("schemaVersion").asInt(-1))) {
            reading.discarded++;
            reading.reasons.add(file.getFileName() + ": unknown schemaVersion");
            return;
        }
        String sessionId = header.path("sessionId").asText(file.getFileName().toString());
        reading.sessions.add(sessionId);

        int before = reading.entries.size();
        SessionCensus census = null;
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank()) {
                continue;
            }
            JsonNode node;
            try {
                node = ResponseJson.mapper().readTree(line);
            } catch (Exception ex) {
                // A truncated final line is the expected case after an abrupt kill (FR-004).
                reading.discarded++;
                reading.reasons.add(file.getFileName() + ": malformed line " + (i + 1));
                continue;
            }
            String kind = node.path("kind").asText();
            if (TraceCensusLine.KIND.equals(kind)) {
                census = readCensus(file, sessionId, node, census, reading);
                continue;
            }
            if (!TraceEntry.KIND.equals(kind)) {
                // A diagnostic line, or a kind this reader does not know: SKIPPED, never partially
                // parsed. LINE_KINDS makes the closed set explicit for the guards that assert it.
                continue;
            }
            reading.entries.add(toEntry(sessionId, node));
        }
        reading.censuses.add(census == null ? new SessionCensus(sessionId, null, null) : census);
        if (reading.entries.size() == before) {
            reading.sessionsWithZeroCalls++;
        }
    }

    /**
     * Parses one {@code kind: "census"} line, or REFUSES it with a named reason (FR-005a).
     *
     * <p>Nothing here maps a malformed line onto a valid state, onto {@code 0}, or onto absence.
     * Absence is the FOURTH outcome and belongs to a record that carried no census line at all; a
     * line that was present and unreadable is a different fact and is reported as one.
     */
    private SessionCensus readCensus(Path file, String sessionId, JsonNode node,
                                     SessionCensus existing, Reading reading) {
        if (existing != null) {
            return refuse(file, sessionId, CENSUS_DUPLICATE, reading);
        }
        for (String key : CENSUS_KEYS) {
            if (!node.has(key)) {
                return refuse(file, sessionId, CENSUS_MISSING_FIELD + " (" + key + ")", reading);
            }
        }
        if (!node.path("atEpochMs").isIntegralNumber() || !node.path("afterSeq").isIntegralNumber()
                || !node.path("state").isTextual()
                || !isTextOrNull(node.path("generationId"))
                || !isIntOrNull(node.path("artifactCount"))
                || !isIntOrNull(node.path("linkCount"))) {
            return refuse(file, sessionId, CENSUS_WRONG_TYPE, reading);
        }
        String state = node.path("state").asText();
        if (!TraceCensusLine.STATE_BOUND.equals(state)
                && !TraceCensusLine.STATE_UNBOUND.equals(state)
                && !TraceCensusLine.STATE_UNAVAILABLE.equals(state)) {
            return refuse(file, sessionId, CENSUS_UNKNOWN_STATE + " (" + state + ")", reading);
        }
        Integer artifactCount = intOrNull(node.path("artifactCount"));
        Integer linkCount = intOrNull(node.path("linkCount"));
        if ((artifactCount != null && artifactCount < 0) || (linkCount != null && linkCount < 0)
                || node.path("afterSeq").asInt() < 0) {
            return refuse(file, sessionId, CENSUS_NEGATIVE_COUNT, reading);
        }
        String generationId = node.path("generationId").isNull() ? null
                : node.path("generationId").asText();
        if (TraceCensusLine.STATE_BOUND.equals(state)
                && (generationId == null || generationId.isBlank())) {
            return refuse(file, sessionId, CENSUS_BOUND_WITHOUT_GENERATION, reading);
        }
        try {
            return new SessionCensus(sessionId, new TraceCensusLine(kindOf(node),
                    node.path("atEpochMs").asLong(), node.path("afterSeq").asInt(),
                    state, generationId, artifactCount, linkCount), null);
        } catch (IllegalArgumentException ex) {
            // The record's own invariants are the last word: a shape they refuse (a non-bound line
            // carrying a value, say) is refused here too rather than admitted by a laxer reader.
            return refuse(file, sessionId, CENSUS_WRONG_TYPE, reading);
        }
    }

    private SessionCensus refuse(Path file, String sessionId, String reason, Reading reading) {
        reading.reasons.add(file.getFileName() + ": " + reason);
        return new SessionCensus(sessionId, null, reason);
    }

    private static String kindOf(JsonNode node) {
        return node.path("kind").asText();
    }

    private static boolean isTextOrNull(JsonNode node) {
        return node.isTextual() || node.isNull();
    }

    private static boolean isIntOrNull(JsonNode node) {
        return node.isIntegralNumber() || node.isNull();
    }

    private static Integer intOrNull(JsonNode node) {
        return node.isNull() ? null : node.asInt();
    }

    private Entry toEntry(String sessionId, JsonNode node) {
        Map<String, PredicateSet> predicates = new TreeMap<>();
        JsonNode predicateNode = node.path("predicates");
        if (predicateNode.isObject()) {
            predicateNode.fields().forEachRemaining(e -> predicates.put(e.getKey(), new PredicateSet(
                    e.getValue().path("matchesIdentifierGrammar").asBoolean(false),
                    e.getValue().path("containsPathSeparator").asBoolean(false),
                    e.getValue().path("containsGlobOrRegexMetacharacter").asBoolean(false),
                    e.getValue().path("isFullyQualifiedName").asBoolean(false))));
        }
        JsonNode generation = node.path("generationId");
        return new Entry(
                sessionId,
                node.path("tool").asText(""),
                node.path("outcome").asText(TraceEntry.OUTCOME_OK),
                node.path("digest").asText(""),
                generation.isNull() || generation.isMissingNode() ? null : generation.asText(),
                node.path("seq").asInt(0),
                predicates);
    }

    // ----------------------------------------------------------------- count

    private Summary summarise(Reading reading) {
        // Slice key: generation first, then session. A session with entries in two generations
        // appears in both, judged independently in each (research D11).
        Map<String, Map<String, List<Entry>>> byGeneration = new TreeMap<>();
        for (Entry entry : reading.entries) {
            String generation = entry.generationId() == null ? UNBOUND : entry.generationId();
            byGeneration
                    .computeIfAbsent(generation, k -> new LinkedHashMap<>())
                    .computeIfAbsent(entry.sessionId(), k -> new ArrayList<>())
                    .add(entry);
        }

        List<GenerationBlock> blocks = new ArrayList<>();
        for (Map.Entry<String, Map<String, List<Entry>>> generation : byGeneration.entrySet()) {
            List<CountResult> counts = new ArrayList<>();
            for (TraceConfigResources.CountRule rule : resources.countRules()) {
                counts.add(switch (rule.kind()) {
                    case "trajectory" -> trajectory(rule, generation.getValue());
                    case "repeat" -> repeat(rule, generation.getValue());
                    case "followThrough" -> followThrough(rule, generation.getValue());
                    case "identifierArrival" -> identifierArrival(rule, generation.getValue());
                    default -> new CountResult(rule.name(), rule.blockedItem(),
                            ordered("unsupportedRuleKind", rule.kind()), Map.of());
                });
            }
            blocks.add(new GenerationBlock(generation.getKey(), counts));
        }
        return new Summary(reading.sessions.size(), reading.entries.size(), reading.discarded,
                reading.sessionsWithZeroCalls, List.copyOf(reading.reasons), blocks,
                List.copyOf(reading.censuses));
    }

    /** (a) Sessions reaching a composite tool vs sessions with calls but none composite. */
    private CountResult trajectory(TraceConfigResources.CountRule rule,
                                   Map<String, List<Entry>> slices) {
        int composite = 0;
        int primitive = 0;
        for (List<Entry> slice : slices.values()) {
            // Every slice here has at least one entry by construction: slices are created by
            // computeIfAbsent(...).add(entry). A session with no calls in this generation has no
            // slice at all, which is how it belongs to neither arm.
            boolean reachedComposite = slice.stream()
                    .anyMatch(e -> "composite".equals(resources.classOf(e.tool())));
            if (reachedComposite) {
                composite++;
            } else {
                primitive++;
            }
        }
        return new CountResult(rule.name(), rule.blockedItem(),
                ordered("composite", composite, "primitive", primitive),
                // Named for what it IS: sessions with at least one call in this generation. It is
                // definitionally composite + primitive, so it does not add information on its own
                // -- FR-017 still requires it, because a reader quoting "7 composite" needs to see
                // the denominator rather than infer it.
                ordered("sessionsWithCallsInGeneration", slices.size()));
    }

    /** (b) Calls sharing tool and digest within one session and generation. */
    private CountResult repeat(TraceConfigResources.CountRule rule,
                               Map<String, List<Entry>> slices) {
        int events = 0;
        int groups = 0;
        int calls = 0;
        for (List<Entry> slice : slices.values()) {
            calls += slice.size();
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (Entry entry : slice) {
                counts.merge(entry.tool() + " " + entry.digest(), 1, Integer::sum);
            }
            for (int size : counts.values()) {
                if (size > 1) {
                    groups++;
                    events += size - 1;
                }
            }
        }
        return new CountResult(rule.name(), rule.blockedItem(),
                ordered("events", events, "groups", groups),
                ordered("calls", calls));
    }

    /** (c) Successful hit-list calls followed by ANY later successful fragment call. */
    private CountResult followThrough(TraceConfigResources.CountRule rule,
                                      Map<String, List<Entry>> slices) {
        int followed = 0;
        int hitListCalls = 0;
        for (List<Entry> slice : slices.values()) {
            List<Entry> ordered = new ArrayList<>(slice);
            ordered.sort((a, b) -> Integer.compare(a.seq(), b.seq()));
            for (int i = 0; i < ordered.size(); i++) {
                Entry entry = ordered.get(i);
                if (!TraceEntry.OUTCOME_OK.equals(entry.outcome())
                        || !"hit-list".equals(resources.classOf(entry.tool()))) {
                    continue;
                }
                hitListCalls++;
                for (int j = i + 1; j < ordered.size(); j++) {
                    Entry later = ordered.get(j);
                    if (TraceEntry.OUTCOME_OK.equals(later.outcome())
                            && "fragment".equals(resources.classOf(later.tool()))) {
                        followed++;
                        break;
                    }
                }
            }
        }
        return new CountResult(rule.name(), rule.blockedItem(),
                ordered("followed", followed),
                ordered("successfulHitListCalls", hitListCalls));
    }

    /**
     * (d) Identifier-shaped values arriving on a predicate-bearing (tool, parameter) pair.
     *
     * <p>The two exclusion clauses are <strong>defence, not definition</strong>. For anything
     * {@link DerivedPredicates} produces they cannot bind: the identifier grammar
     * {@code [A-Za-z_$][A-Za-z0-9_$]*} contains neither a path separator nor a glob/regex
     * metacharacter, so {@code matchesIdentifierGrammar} already implies both. They are kept
     * because this class reads FILES -- hand-authored, merged, or edited records can carry
     * predicate combinations the capture path would never emit, and a summariser that trusted its
     * input would count them. Stated here rather than left to look like a live condition.
     */
    private CountResult identifierArrival(TraceConfigResources.CountRule rule,
                                          Map<String, List<Entry>> slices) {
        int identifierShaped = 0;
        int onPairs = 0;
        // Per-pair as well as total. The mapping names three (tool, parameter) pairs, and a single
        // pooled number under one name is actively misleading: a session with 2 search_source calls
        // and 38 resolve_symbol calls would report the resolve_symbol rate as if it were the
        // source-search rate, and ROADMAP #247 would be decided on it. Found by the third final
        // review; no test caught it because every count-(d) fixture used one tool.
        Map<String, Integer> shapedByPair = new TreeMap<>();
        Map<String, Integer> callsByPair = new TreeMap<>();
        for (List<Entry> slice : slices.values()) {
            for (Entry entry : slice) {
                Set<String> mapped = resources.predicateParametersOf(entry.tool());
                for (String parameter : mapped) {
                    PredicateSet predicates = entry.predicates().get(parameter);
                    if (predicates == null) {
                        continue;
                    }
                    String pair = entry.tool() + "." + parameter;
                    onPairs++;
                    callsByPair.merge(pair, 1, Integer::sum);
                    shapedByPair.putIfAbsent(pair, 0);
                    if (predicates.matchesIdentifierGrammar()
                            && !predicates.containsPathSeparator()
                            && !predicates.containsGlobOrRegexMetacharacter()) {
                        identifierShaped++;
                        shapedByPair.merge(pair, 1, Integer::sum);
                    }
                }
            }
        }
        return new CountResult(rule.name(), rule.blockedItem(),
                ordered("identifierShaped", identifierShaped, "byPair", shapedByPair),
                ordered("callsOnPredicateBearingPairs", onPairs, "byPair", callsByPair));
    }

    private static Map<String, Object> ordered(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }
}
