package io.effective.retrieval.tests.output;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.GroupedSearchPage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 407 (T029, plan D7): how a FROZEN pre-feature {@code search_artifacts} baseline is compared to
 * a page served after feature 407's hoister change, without regenerating the baseline.
 *
 * <p>A regenerated baseline "proves only that the build equals itself", so the 384/385/386 captures stay
 * on disk as they were. Instead the frozen capture is un-hoisted by the documented merge — every key of
 * its {@code dataDefaults} re-inserted into each row at its CANONICAL position
 * ({@link GroupedSearchPage#CANONICAL_MEMBER_KEY_ORDER}, never prepended: {@code evidenceAvailable}, the
 * last natural key, is old-hoisted on every moved baseline, so a front merge would reorder them all) —
 * and re-serialised through the shipped {@link ResponseJson}. If the only change since the capture is
 * the hoist rule, those bytes equal the served bytes exactly. Nothing else is normalised: a reordered
 * key, a dropped key, a co-moving code or hint all still differ.
 *
 * <p>The one other feature-407 change a frozen page can legitimately show is FR-014's advisory, and it
 * is a per-fixture EXPECTATION, never a rule: {@code expectAdvisoryWithheld} says whether this fixture's
 * query resolves a subject (decided by serving it, recorded in {@code evidence/golden-fallout.md}). It
 * reds both ways — withheld when not expected, expected but still present.
 */
public final class BaselineFallout {

    public static final String ADVISORY = "retrieval.bm25_false_positive_risk";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private BaselineFallout() {
    }

    /** Asserts {@code servedJson} differs from {@code frozenJson} by the hoist rule (and the advisory) only. */
    public static void assertOnlyHoistDelta(String frozenJson, String servedJson, boolean expectAdvisoryWithheld) {
        String problem = explain(frozenJson, servedJson, expectAdvisoryWithheld);
        if (problem != null) {
            throw new AssertionError(problem);
        }
    }

    /** {@code null} when the delta is the hoist rule (and the expected advisory) only, else why not. */
    public static String explain(String frozenJson, String servedJson, boolean expectAdvisoryWithheld) {
        String advisory = advisoryProblem(frozenJson, servedJson, expectAdvisoryWithheld);
        if (advisory != null) {
            return advisory;
        }
        String expected = expectedServedBytes(frozenJson, expectAdvisoryWithheld);
        return expected.equals(servedJson) ? null : "not a hoist-only delta; " + firstDifference(expected, servedJson);
    }

    /**
     * The bytes a frozen capture serves under feature 407's hoister: un-hoisted at canonical positions,
     * the advisory removed when it is expected to be withheld, re-serialised through {@link ResponseJson}.
     */
    public static String expectedServedBytes(String frozenJson, boolean expectAdvisoryWithheld) {
        Map<String, Object> page = parse(frozenJson);
        unhoistData(page);
        if (expectAdvisoryWithheld) {
            withholdAdvisory(page);
        }
        return ResponseJson.toJson(page);
    }

    /** The advisory half on its own: {@code null} when the served page matches the expectation. */
    public static String advisoryProblem(String frozenJson, String servedJson, boolean expectAdvisoryWithheld) {
        boolean frozenHas = diagnostics(parse(frozenJson)).contains(ADVISORY);
        boolean servedHas = diagnostics(parse(servedJson)).contains(ADVISORY);
        if (expectAdvisoryWithheld) {
            if (!frozenHas) {
                return "expectAdvisoryWithheld, but the frozen baseline never carried " + ADVISORY
                        + " — the expectation is wrong, not the page";
            }
            if (servedHas) {
                return "expected " + ADVISORY + " withheld (the query resolves a subject), but it is still served";
            }
            return null;
        }
        if (frozenHas != servedHas) {
            return ADVISORY + (servedHas ? " appeared" : " was withheld")
                    + " on a fixture not expected to change it; served diagnostics "
                    + diagnostics(parse(servedJson));
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    static void unhoistData(Map<String, Object> page) {
        Object defaults = page.remove("dataDefaults");
        if (!(defaults instanceof Map<?, ?> d) || !(page.get("data") instanceof List<?> rows)) {
            return;
        }
        List<Object> merged = new ArrayList<>(rows.size());
        for (Object row : rows) {
            merged.add(mergeAtCanonicalPositions((Map<String, Object>) d, (Map<String, Object>) row));
        }
        page.put("data", merged);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> mergeAtCanonicalPositions(Map<String, Object> defaults, Map<String, Object> row) {
        Map<String, Object> union = new LinkedHashMap<>(defaults);
        union.putAll(row);
        if (defaults.get("location") instanceof Map<?, ?> dl) {
            Map<String, Object> location = new LinkedHashMap<>((Map<String, Object>) dl);
            if (row.get("location") instanceof Map<?, ?> rl) {
                location.putAll((Map<String, Object>) rl);
            }
            union.put("location", location);
        }
        List<String> order = GroupedSearchPage.CANONICAL_MEMBER_KEY_ORDER;
        for (String key : union.keySet()) {
            if (!order.contains(key)) {
                throw new IllegalStateException("row key '" + key + "' has no canonical position; "
                        + "add it to GroupedSearchPage.CANONICAL_MEMBER_KEY_ORDER");
            }
        }
        // Keys the row itself carries keep their relative order (a non-hoist reorder must still red);
        // hoisted keys are slotted in at their canonical index relative to them.
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> rowKeys = new ArrayList<>(row.keySet());
        int next = 0;
        for (String key : order) {
            if (!union.containsKey(key) || row.containsKey(key)) {
                continue;
            }
            // flush every row key canonically before this hoisted key
            while (next < rowKeys.size() && order.indexOf(rowKeys.get(next)) < order.indexOf(key)) {
                out.put(rowKeys.get(next), union.get(rowKeys.get(next)));
                next++;
            }
            out.put(key, union.get(key));
        }
        while (next < rowKeys.size()) {
            out.put(rowKeys.get(next), union.get(rowKeys.get(next)));
            next++;
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void withholdAdvisory(Map<String, Object> page) {
        List<Object> codes = new ArrayList<>(diagnostics(page));
        codes.remove(ADVISORY);
        page.put("diagnostics", codes);
        if (page.get("data") instanceof List<?> rows) {
            for (Object row : rows) {
                if (row instanceof Map<?, ?> r && r.get("rankExplanation") instanceof Map<?, ?> ex
                        && ex.containsKey("bm25FalsePositiveRisk")) {
                    ((Map<String, Object>) ex).put("bm25FalsePositiveRisk", false);
                }
            }
        }
    }

    private static List<?> diagnostics(Map<String, Object> page) {
        return page.get("diagnostics") instanceof List<?> l ? l : List.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) {
        try {
            return MAPPER.readValue(json, LinkedHashMap.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("not a JSON object: " + e.getOriginalMessage(), e);
        }
    }

    private static String firstDifference(String expected, String actual) {
        int i = 0;
        int max = Math.min(expected.length(), actual.length());
        while (i < max && expected.charAt(i) == actual.charAt(i)) {
            i++;
        }
        int from = Math.max(0, i - 80);
        return "first difference at offset " + i + "\n  expected: ..."
                + expected.substring(from, Math.min(expected.length(), i + 120)) + "\n  actual:   ..."
                + actual.substring(from, Math.min(actual.length(), i + 120));
    }
}
