package io.effective.retrieval.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 387 test fixture — builds tool payloads in the REAL shape the row-carrying tools hand the
 * gateway, so the truncator is exercised on the branch production takes rather than on a bare list.
 *
 * <p>The {@code search_artifacts} shape is the ten-key insertion order {@code SearchArtifactsTool}
 * emits ({@code generationId data summary truncated diagnostics responseConfidence continuation
 * refinementHints pageInfo tokenizationMode}; the wire's {@code dataDefaults} is inserted after
 * {@code data} by the serializer's hoist, not by the tool); the {@code structural_search} shape is its
 * eight-key order. Rows are {@link LinkedHashMap}s with a stable {@code id}, a {@code rank}, a
 * per-row {@code matchPhase}, three constant fields (so {@code dataDefaults} hoisting has something
 * to hoist) and a padding string that sets the row's size. No assertions live here.
 */
final class RowCarryingPages {

    static final String GENERATION = "gen-387";

    private RowCarryingPages() {
    }

    /** A {@code search_artifacts}-shaped page of {@code rows} rows, each padded to about {@code padding} bytes. */
    static Map<String, Object> search(int rows, int padding) {
        return search(rows, padding, "x".repeat(64));
    }

    /** As {@link #search(int, int)} with a caller-chosen refinement-hint body (large ⇒ envelope-heavy pages). */
    static Map<String, Object> search(int rows, int padding, String hintBody) {
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("generationId", GENERATION);
        page.put("data", rows(rows, padding));
        // No `dataDefaults` here: the tool never emits it. ResponseJson's Rule 3 hoist INSERTS it after
        // `data` at serialization time, and skips the hoist when the key is already present.
        page.put("summary", summary(rows));
        page.put("truncated", false);
        page.put("diagnostics", new ArrayList<>(List.of("retrieval.ok")));
        page.put("responseConfidence", responseConfidence());
        page.put("continuation", continuation());
        page.put("refinementHints", refinementHints(hintBody));
        page.put("pageInfo", pageInfo(rows));
        page.put("tokenizationMode", "identifier-aware");
        return page;
    }

    /**
     * Feature 394 — a {@code search_artifacts}-shaped page whose envelope is heavy in {@code summary},
     * a key the gateway's advisory-hint shed CANNOT remove, with an ordinary small
     * {@code refinementHints}.
     *
     * <p>Feature 387's {@code envelope_too_large} cases were fixtured on an oversized
     * {@code refinementHints}, which feature 394 now sheds to recover the rows. This factory keeps
     * those cases testing what they were built to test — packing priority, and the survivor set — on
     * an envelope that is genuinely unfittable rather than one the gateway can repair. The served
     * object therefore still carries {@code refinementHints} on the branches that keep the page.
     */
    static Map<String, Object> searchHeavySummary(int rows, int padding, int summaryBytes) {
        Map<String, Object> page = search(rows, padding);
        page.put("summary", "s".repeat(summaryBytes));
        return page;
    }

    /** A {@code structural_search}-shaped page (eight keys, no continuation, no tokenizationMode). */
    static Map<String, Object> structural(int rows, int padding) {
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("generationId", GENERATION);
        page.put("data", rows(rows, padding));
        page.put("summary", summary(rows));
        page.put("truncated", false);
        page.put("diagnostics", new ArrayList<>(List.of("retrieval.ok")));
        page.put("responseConfidence", responseConfidence());
        page.put("refinementHints", refinementHints("x".repeat(64)));
        page.put("pageInfo", pageInfo(rows));
        return page;
    }

    /**
     * A {@code traverse}-shaped page: {@code TraverseRenderer.toPayload}'s key order, path rows under
     * {@code data}, no {@code pageInfo}, no {@code continuation}. The third row-carrying producer at
     * HEAD (found by the fresh-Opus final review; the spec's premise had counted two).
     */
    static Map<String, Object> traverse(int paths, int padding) {
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("generationId", GENERATION);
        Map<String, Object> completeness = new LinkedHashMap<>();
        completeness.put("state", "COMPLETE");
        completeness.put("reason", "all hops resolved");
        page.put("completeness", completeness); // production emits a map (CompletenessPayload.of)
        List<Map<String, Object>> data = new ArrayList<>(paths);
        for (int i = 0; i < paths; i++) {
            Map<String, Object> path = new LinkedHashMap<>();
            path.put("artifactIds", List.of("java.class:com.example.A" + i, "java.method:com.example.B" + i + ".m"));
            path.put("linkTypes", List.of("calls"));
            path.put("hopCount", 1);
            path.put("totalConfidence", "EXACT");
            path.put("hops", List.of(Map.of("sourceLocation", "src/A" + i + ".java:L" + i + "-" + "p".repeat(Math.max(0, padding)))));
            data.add(path);
        }
        page.put("data", data);
        page.put("summary", paths + " path(s) found; complete.");
        page.put("followupHandles", List.of());
        page.put("truncated", false);
        page.put("diagnostics", new ArrayList<>(List.of("traverse.ok")));
        page.put("freshness", "CURRENT");
        page.put("responseSizeBytes", 999_999); // the renderer's self-measured size of the UNTRUNCATED payload
        return page;
    }

    static List<Map<String, Object>> rows(int count, int padding) {
        List<Map<String, Object>> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "java.class:com.example.Row" + i);
            row.put("rank", i + 1);
            row.put("matchPhase", i % 3 == 0 ? "GRAPH" : "BM25");
            row.put("kind", "java.class");
            row.put("module", "core");
            row.put("coordinateSource", "PARSER");
            // Per-row DISTINCT padding: the sizer measures ResponseJson.compact(...), and a value that
            // is constant across every row is hoisted into dataDefaults (Rule 3) — identical padding
            // would make a 100-row page a few hundred bytes and the bound would never engage.
            row.put("explanation", "row" + i + ":" + "p".repeat(Math.max(0, padding)));
            rows.add(row);
        }
        return rows;
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> rowsOf(Map<?, ?> page) {
        return (List<Map<String, Object>>) page.get("data");
    }

    static List<String> ids(List<Map<String, Object>> rows) {
        List<String> ids = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            ids.add((String) row.get("id"));
        }
        return ids;
    }

    static Map<String, Object> pageInfo(int returned) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("total", returned);
        info.put("returned", returned);
        info.put("hasMore", false);
        info.put("omittedCount", 0);
        info.put("cursor", "cursor-after-" + returned);
        info.put("byteEstimate", 1);
        info.put("tokenEstimate", 1);
        return info;
    }

    static Map<String, Object> continuation() {
        Map<String, Object> cont = new LinkedHashMap<>();
        cont.put("cursor", "cursor-next");
        cont.put("followupQuery", "same query");
        cont.put("diagnostics", List.of());
        return cont;
    }

    /** Both tool schemas type {@code summary} as a string, and the tools emit {@code "N ranked result(s)"}. */
    private static String summary(int rows) {
        return rows + " ranked result(s)";
    }

    private static Map<String, Object> responseConfidence() {
        Map<String, Object> confidence = new LinkedHashMap<>();
        confidence.put("level", "HIGH");
        confidence.put("reason", "exact");
        return confidence;
    }

    static List<Map<String, Object>> refinementHints(String body) {
        Map<String, Object> hint = new LinkedHashMap<>();
        hint.put("type", "NARROW");
        hint.put("suggestedPatch", Map.of("pathFilter", body));
        hint.put("expectedEffect", "fewer rows");
        return new ArrayList<>(List.of(hint));
    }
}
