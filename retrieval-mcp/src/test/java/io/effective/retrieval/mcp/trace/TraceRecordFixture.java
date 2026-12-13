package io.effective.retrieval.mcp.trace;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Builds hand-authored trace records so the summariser's counts can be asserted against values
 * derived by hand rather than against whatever the code happened to produce.
 *
 * <p>Deliberately writes JSON directly rather than driving {@link CallTraceRecorder}: a fixture
 * built by the system under test cannot falsify that system.
 */
final class TraceRecordFixture {

    private final List<String> lines = new ArrayList<>();
    private final String sessionId;
    private int seq;

    private TraceRecordFixture(String sessionId, String generationAtStart) {
        this.sessionId = sessionId;
        this.lines.add(ResponseJson.toJsonRaw(new TraceHeader(
                TraceHeader.SCHEMA_VERSION, TraceHeader.CAPTURE_LEVEL, sessionId,
                1_000L, generationAtStart, CallTraceConfig.ENABLED_BY_ENV, List.of())));
    }

    static TraceRecordFixture session(String sessionId, String generationAtStart) {
        return new TraceRecordFixture(sessionId, generationAtStart);
    }

    TraceRecordFixture call(String tool, String generationId) {
        return call(tool, TraceEntry.OUTCOME_OK, generationId, "digest-" + tool, null);
    }

    TraceRecordFixture call(String tool, String outcome, String generationId, String digest,
                            Map<String, PredicateSet> predicates) {
        lines.add(ResponseJson.toJsonRaw(new TraceEntry(TraceEntry.KIND, ++seq, tool, outcome,
                TraceEntry.OUTCOME_OK.equals(outcome) ? null : "code",
                ArgumentShape.empty(), pad(digest), predicates, 1L, 10L, false, generationId)));
        return this;
    }

    /** A predicate-bearing call on {@code search_source}, with explicit bits. */
    TraceRecordFixture sourceSearch(String generationId, boolean identifier, boolean path, boolean meta) {
        return call("search_source", TraceEntry.OUTCOME_OK, generationId,
                "digest-src-" + identifier + path + meta,
                Map.of("query", new PredicateSet(identifier, path, meta, false)));
    }

    Path writeTo(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path file = directory.resolve(sessionId + ".jsonl");
        Files.writeString(file, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        return file;
    }

    List<String> lines() {
        return List.copyOf(lines);
    }

    private static String pad(String seed) {
        String hex = Integer.toHexString(seed.hashCode());
        return (hex + "0".repeat(32)).substring(0, 32).toLowerCase();
    }
}
