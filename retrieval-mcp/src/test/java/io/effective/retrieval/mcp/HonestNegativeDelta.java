package io.effective.retrieval.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 507 (T013): how a FROZEN pre-507 {@code search_artifacts} page is compared to a page served after 507,
 * without re-capturing it (the 407 rule: a regenerated baseline proves only that the build equals itself).
 *
 * <p>507's whole delta on a served search page is the {@code noExactMatch: true} key and at most one trailing
 * {@code search.no_exact_match} hint. This strips exactly that, and only when it is well formed: the key exists
 * iff {@code queryGrounding} or the pointer does (Amendment A1's name arm), sits right after
 * {@code queryGrounding} (or, without it, right after {@code tokenizationMode}), and is the boolean true; the
 * pointer exists only with the key, is the last hint, and carries the patch {@code {tool: resolve_symbol, name}}. Anything else throws, so a pin compared through this still reds on a
 * stray, dropped or misplaced marker, and on every non-507 change.
 *
 * <p>Final diff gate (Opus, Important): the strip must not re-compact the served side, or a regression in the
 * served path's own compaction (an un-hoisted row array, an emitted empty value) would be normalised away
 * before the comparison. So a page without the delta is returned byte for byte; a page with it must already be
 * a fixed point of plain Jackson or of the shipped {@link ResponseJson} (re-serialising its parse gives the same
 * bytes), and is re-serialised by that one, so the only bytes that change are 507's (an emptied hint list is
 * dropped, as the pre-507 page never had it). The {@link #strip(com.fasterxml.jackson.databind.JsonNode)} form edits the tree in
 * place and never re-serialises.
 *
 * <p>Feature 516 (T015) adds two bytes to that delta, on a marked page only: the summary suffix
 * {@link #SUMMARY_SUFFIX}, and {@code responseConfidence.excludedGraphRows} with a confidence over the
 * request-matched rows. The strip removes the suffix and, when the count is present, restores the all-rows
 * confidence from the page's own rows (row {@code confidence} after {@code dataDefaults}, or grouped
 * {@code files[].artifacts} after {@code artifactDefaults}). Before restoring, it requires {@code excludedGraphRows}
 * to be the page's GRAPH row count and the served basis to be the confidence over its non-GRAPH rows (final diff
 * gate r1, Opus Important 2), so a wrong basis with the right total still throws. A suffix or a count on an
 * unmarked page, or a marked page without the suffix, throws.
 */
public final class HonestNegativeDelta {

    public static final String KEY = "noExactMatch";
    public static final String HINT = SearchDiagnosticCodes.NO_EXACT_MATCH;
    public static final String CLI_LINE = "NoExactMatch: true";
    /** Feature 516 (FR-005): the summary suffix of a marked page. */
    public static final String SUMMARY_SUFFIX = "; none is named by the request (noExactMatch)";
    private static final List<String> BAND_ORDER = List.of("EXACT", "INFERRED", "HEURISTIC", "MANUAL");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private HonestNegativeDelta() {
    }

    /** True when {@code servedJson} carries the marker (the caller's non-vacuity count). */
    public static boolean fires(String servedJson) {
        return parse(servedJson).containsKey(KEY);
    }

    /** {@link #strip(String)}'s validation on a parsed page; the delta is removed from a copy of the tree. */
    public static com.fasterxml.jackson.databind.JsonNode strip(com.fasterxml.jackson.databind.JsonNode page) {
        Map<String, Object> validated;
        try {
            validated = parse(MAPPER.writeValueAsString(page));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        boolean marked = validated.containsKey(KEY);
        validate(validated);
        com.fasterxml.jackson.databind.node.ObjectNode copy = page.deepCopy();
        copy.remove(KEY);
        if (marked) {
            copy.put("summary", (String) validated.get("summary"));
            if (page.path("responseConfidence").has("excludedGraphRows")) {
                copy.set("responseConfidence", MAPPER.valueToTree(validated.get("responseConfidence")));
            }
        }
        if (copy.get("refinementHints") instanceof com.fasterxml.jackson.databind.node.ArrayNode hints) {
            for (int i = hints.size() - 1; i >= 0; i--) {
                if (HINT.equals(hints.get(i).path("reason").asText(null))) {
                    hints.remove(i);
                }
            }
            if (hints.isEmpty()) {
                copy.remove("refinementHints");
            }
        }
        return copy;
    }

    /**
     * The served page with 507's delta removed; throws when the delta is malformed. Without a delta the served
     * bytes come back unchanged; with one, the served bytes must be {@link ResponseJson}'s own form.
     */
    public static String strip(String servedJson) {
        Map<String, Object> page = parse(servedJson);
        if (!validate(page)) {
            return servedJson;
        }
        // The serializer whose fixed point the served bytes are: plain Jackson (which normalises nothing) first,
        // then the shipped ResponseJson. Re-serialising the stripped page with it changes only 507's bytes.
        // One trailing newline is the lane's framing, not part of the page.
        String suffix = servedJson.endsWith("\n") ? "\n" : "";
        String body = servedJson.substring(0, servedJson.length() - suffix.length());
        if (writePlain(parse(body)).equals(body)) {
            return writePlain(page) + suffix;
        }
        if (!ResponseJson.toJson(parse(body)).equals(body)) {
            throw new AssertionError("507: the served page is a fixed point of neither plain Jackson nor ResponseJson, "
                    + "so stripping it would re-compact the served side; served=" + servedJson);
        }
        return ResponseJson.toJson(page) + suffix;
    }

    private static String writePlain(Map<String, Object> page) {
        try {
            return MAPPER.writeValueAsString(page);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Validates the delta and removes it from {@code page}; true when there was one to remove. */
    @SuppressWarnings("unchecked")
    private static boolean validate(Map<String, Object> page) {
        List<String> keys = new ArrayList<>(page.keySet());
        boolean grounded = page.containsKey("queryGrounding");
        boolean pointed = page.get("refinementHints") instanceof List<?> all
                && all.stream().anyMatch(h -> h instanceof Map<?, ?> m && HINT.equals(m.get("reason")));
        boolean marked = page.containsKey(KEY);
        if ((grounded || pointed) != marked) {
            throw new AssertionError("507: noExactMatch must exist iff queryGrounding or the pointer does; grounded="
                    + grounded + " pointed=" + pointed + " marked=" + marked);
        }
        if (marked) {
            if (!Boolean.TRUE.equals(page.get(KEY))) {
                throw new AssertionError("507: noExactMatch must be the boolean true, was " + page.get(KEY));
            }
            String anchor = grounded ? "queryGrounding" : "tokenizationMode";
            if (keys.indexOf(KEY) != keys.indexOf(anchor) + 1) {
                throw new AssertionError("507: noExactMatch must follow " + anchor + "; keys " + keys);
            }
            page.remove(KEY);
        }
        validate516(page, marked);
        int pointers = 0;
        if (page.get("refinementHints") instanceof List<?> hints) {
            List<Object> kept = new ArrayList<>();
            for (int i = 0; i < hints.size(); i++) {
                Map<String, Object> hint = (Map<String, Object>) hints.get(i);
                if (!HINT.equals(hint.get("reason"))) {
                    kept.add(hint);
                    continue;
                }
                pointers++;
                Map<String, Object> patch = (Map<String, Object>) hint.get("suggestedPatch");
                if (!marked || i != hints.size() - 1 || patch == null
                        || !List.of("tool", "name").equals(new ArrayList<>(patch.keySet()))
                        || !"resolve_symbol".equals(patch.get("tool"))) {
                    throw new AssertionError("507: a malformed or unmarked resolve pointer at hint " + i + ": " + hint);
                }
            }
            if (pointers > 1) {
                throw new AssertionError("507: more than one resolve pointer");
            }
            if (kept.isEmpty()) {
                page.remove("refinementHints"); // the pre-507 page omitted an empty hint list
            } else {
                page.put("refinementHints", kept);
            }
        }
        return marked || pointers > 0;
    }

    /**
     * Feature 516: removes the summary suffix of a marked page and, when {@code excludedGraphRows} is present,
     * restores the all-rows confidence; throws when either byte is on an unmarked page or the suffix is missing.
     */
    @SuppressWarnings("unchecked")
    private static void validate516(Map<String, Object> page, boolean marked) {
        Object summary = page.get("summary");
        boolean suffixed = summary instanceof String s && s.endsWith(SUMMARY_SUFFIX);
        if (marked != suffixed) {
            throw new AssertionError("516: the summary suffix must exist iff noExactMatch does; marked=" + marked
                    + " summary=" + summary);
        }
        if (suffixed) {
            String s = (String) summary;
            page.put("summary", s.substring(0, s.length() - SUMMARY_SUFFIX.length()));
        }
        if (!(page.get("responseConfidence") instanceof Map<?, ?> confidence)
                || !confidence.containsKey("excludedGraphRows")) {
            return;
        }
        if (!marked) {
            throw new AssertionError("516: excludedGraphRows on an unmarked page: " + confidence);
        }
        Object excluded = confidence.get("excludedGraphRows");
        if (!(excluded instanceof Integer count) || count < 1) {
            throw new AssertionError("516: excludedGraphRows must be an integer >= 1, was " + excluded);
        }
        List<String> keys = new ArrayList<>(((Map<String, Object>) confidence).keySet());
        if (keys.indexOf("excludedGraphRows") != keys.size() - 1) {
            throw new AssertionError("516: excludedGraphRows must be the last responseConfidence key; keys " + keys);
        }
        // Final diff gate r1 (Opus, Important 2): the served basis is checked before it is replaced, so a pin
        // compared through this still reds when the page counts the wrong rows with the right total.
        List<String[]> rows = rowPhasesAndBands(page);
        List<String> all = rows.stream().map(row -> row[1]).toList();
        List<String> matched = rows.stream().filter(row -> !"GRAPH".equals(row[0])).map(row -> row[1]).toList();
        int graph = rows.size() - matched.size();
        if (count != graph) {
            throw new AssertionError("516: excludedGraphRows must be the GRAPH row count; excluded=" + count
                    + " graph=" + graph);
        }
        Map<String, Object> served = new LinkedHashMap<>((Map<String, Object>) confidence);
        served.remove("excludedGraphRows");
        Map<String, Object> expected = bandSummary(matched);
        if (!served.equals(expected)) {
            throw new AssertionError("516: the served basis must be the confidence over the non-GRAPH rows; served="
                    + served + " expected=" + expected);
        }
        page.put("responseConfidence", bandSummary(all));
    }

    /** highest, lowest and countsByBand over {@code bands} in band order; empty when there is none (Rule 1). */
    private static Map<String, Object> bandSummary(List<String> bands) {
        Map<String, Object> summary = new LinkedHashMap<>();
        Map<String, Object> counts = new LinkedHashMap<>();
        for (String band : BAND_ORDER) {
            long n = bands.stream().filter(band::equals).count();
            if (n > 0) {
                counts.put(band, Math.toIntExact(n));
            }
        }
        if (counts.isEmpty()) {
            return summary;
        }
        List<String> present = new ArrayList<>(counts.keySet());
        summary.put("highest", present.get(0));
        summary.put("lowest", present.get(present.size() - 1));
        summary.put("countsByBand", counts);
        return summary;
    }

    /** Every row's served {matchPhase, band}, after the page-level defaults; throws on a row without either. */
    @SuppressWarnings("unchecked")
    private static List<String[]> rowPhasesAndBands(Map<String, Object> page) {
        List<String[]> rows = new ArrayList<>();
        if (page.get("data") instanceof List<?> data) {
            collectRows(rows, data, page.get("dataDefaults"));
        } else if (page.get("files") instanceof List<?> files) {
            for (Object file : files) {
                if (((Map<String, Object>) file).get("artifacts") instanceof List<?> artifacts) {
                    collectRows(rows, artifacts, page.get("artifactDefaults"));
                }
            }
        }
        return rows;
    }

    private static void collectRows(List<String[]> out, List<?> rows, Object defaults) {
        for (Object row : rows) {
            Map<?, ?> r = (Map<?, ?>) row;
            Map<?, ?> d = defaults instanceof Map<?, ?> m ? m : Map.of();
            Object band = r.containsKey("confidence") ? r.get("confidence") : d.get("confidence");
            Object phase = r.containsKey("matchPhase") ? r.get("matchPhase") : d.get("matchPhase");
            if (!BAND_ORDER.contains(band) || !(phase instanceof String)) {
                throw new AssertionError("516: a row without a served band and phase: " + row);
            }
            out.add(new String[]{(String) phase, (String) band});
        }
    }

    /**
     * The CLI text rendering with 507's delta removed: the {@code NoExactMatch: true} line, which must directly
     * follow the grounding's {@code checkedTokens} line, and the pointer's line in the refinement-hint block
     * (the block header goes when the pointer was its only line). Throws when the line is misplaced.
     */
    public static String stripCliText(String text) {
        List<String> lines = new ArrayList<>(text.lines().toList());
        int marker = lines.indexOf(CLI_LINE);
        boolean grounded = lines.stream().anyMatch(l -> l.startsWith("Grounding: "));
        boolean pointed = lines.stream().anyMatch(l -> l.startsWith("  " + HINT + " "));
        if ((grounded || pointed) != (marker >= 0)) {
            throw new AssertionError("507: the CLI marker line must exist iff the grounding or pointer line does");
        }
        if (marker >= 0) {
            if (grounded && (marker == 0 || !lines.get(marker - 1).startsWith("  checkedTokens="))) {
                throw new AssertionError("507: the CLI marker line must follow checkedTokens");
            }
            lines.remove(marker);
        }
        // Feature 516: the summary line carries the suffix iff the page is marked; a Confidence line with
        // excludedGraphRows cannot be restored from text, so it is refused rather than compared.
        boolean suffixed = !lines.isEmpty() && lines.get(0).endsWith(SUMMARY_SUFFIX);
        if (suffixed != (marker >= 0)) {
            throw new AssertionError("516: the CLI summary suffix must exist iff the marker line does");
        }
        if (suffixed) {
            lines.set(0, lines.get(0).substring(0, lines.get(0).length() - SUMMARY_SUFFIX.length()));
        }
        if (lines.stream().anyMatch(l -> l.startsWith("Confidence: ") && l.contains(", excludedGraphRows="))) {
            throw new AssertionError("516: a CLI Confidence line with excludedGraphRows cannot be restored");
        }
        int header = lines.indexOf("Refinement hints:");
        if (header >= 0) {
            int end = header + 1;
            while (end < lines.size() && lines.get(end).startsWith("  ")) {
                end++;
            }
            int pointer = -1;
            for (int i = header + 1; i < end; i++) {
                if (lines.get(i).startsWith("  " + HINT + " ")) {
                    pointer = i;
                }
            }
            if (pointer >= 0) {
                if (marker < 0 || pointer != end - 1) {
                    throw new AssertionError("507: the CLI pointer line must be the last hint of a marked page");
                }
                lines.remove(pointer);
                if (pointer == header + 1) {
                    lines.remove(header);
                }
            }
        }
        String joined = String.join("\n", lines);
        return text.endsWith("\n") && !joined.isEmpty() ? joined + "\n" : joined;
    }

    /**
     * A flattened {@code key=value} dump of a response ({@code refinementHints[i].reason=...} lines) with the
     * pointer's three lines removed; the pointer must be the highest hint index. Throws when it is not.
     */
    public static String stripFlatHintLines(String dump) {
        return stripFlatHintLines(dump, false);
    }

    /**
     * {@link #stripFlatHintLines(String)} for a dump whose response is marked by its grounding ({@code grounded},
     * which the dump does not print) or by its pointer. Feature 516: a marked dump's {@code summary=} line must
     * end with the suffix, which is removed; an unmarked one must not.
     */
    public static String stripFlatHintLines(String dump, boolean grounded) {
        dump = stripFlatSummary(dump, grounded || dump.lines().anyMatch(
                line -> line.strip().matches("refinementHints\\[\\d+]\\.reason=" + java.util.regex.Pattern.quote(HINT))));
        List<String> lines = new ArrayList<>(dump.lines().toList());
        int last = -1;
        int pointer = -1;
        for (String line : lines) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*refinementHints\\[(\\d+)]\\.reason=(.*)$")
                    .matcher(line);
            if (m.matches()) {
                int index = Integer.parseInt(m.group(1));
                last = Math.max(last, index);
                if (HINT.equals(m.group(2))) {
                    pointer = index;
                }
            }
        }
        if (pointer < 0) {
            return dump;
        }
        if (pointer != last) {
            throw new AssertionError("507: the resolve pointer must be the last hint, was " + pointer + " of " + last);
        }
        String prefix = "refinementHints[" + pointer + "].";
        lines.removeIf(line -> line.strip().startsWith(prefix));
        String joined = String.join("\n", lines);
        return dump.endsWith("\n") ? joined + "\n" : joined;
    }

    private static String stripFlatSummary(String dump, boolean marked) {
        List<String> lines = new ArrayList<>(dump.lines().toList());
        int at = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).strip().startsWith("summary=")) {
                at = i;
                break;
            }
        }
        boolean suffixed = at >= 0 && lines.get(at).endsWith(SUMMARY_SUFFIX);
        if (suffixed != marked) {
            throw new AssertionError("516: the dump's summary suffix must exist iff the response is marked; marked="
                    + marked);
        }
        if (!suffixed) {
            return dump;
        }
        lines.set(at, lines.get(at).substring(0, lines.get(at).length() - SUMMARY_SUFFIX.length()));
        String joined = String.join("\n", lines);
        return dump.endsWith("\n") ? joined + "\n" : joined;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) {
        try {
            return MAPPER.readValue(json, LinkedHashMap.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("not a JSON object: " + e.getOriginalMessage(), e);
        }
    }
}
