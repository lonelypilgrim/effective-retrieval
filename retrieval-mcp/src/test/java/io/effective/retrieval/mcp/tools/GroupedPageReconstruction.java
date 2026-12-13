package io.effective.retrieval.mcp.tools;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 407 (T020): the test-scope reference reconstruction of a grouped page, exactly the four
 * schema-stated steps plus the canonical re-order — what a consumer is told to do, written once.
 *
 * <p>Works on the pre-compaction payload {@code toPayload} returns AND on a served page parsed back from
 * {@code ResponseJson} bytes (where {@code filesDefaults} may exist and empties are stripped).
 */
public final class GroupedPageReconstruction {

    private GroupedPageReconstruction() {
    }

    /** The flat rows the grouped page stands for, in ascending rank. */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> flatRows(Map<String, Object> groupedPage) {
        Map<String, Object> filesDefaults = groupedPage.get("filesDefaults") instanceof Map<?, ?> fd
                ? (Map<String, Object>) fd : Map.of();
        Map<String, Object> artifactDefaults = groupedPage.get("artifactDefaults") instanceof Map<?, ?> ad
                ? (Map<String, Object>) ad : Map.of();
        List<Map<String, Object>> rows = new ArrayList<>();
        Object files = groupedPage.get("files");
        if (!(files instanceof List<?> fileList)) {
            return rows;
        }
        for (Object f : fileList) {
            // (1) filesDefaults -> file object
            Map<String, Object> file = new LinkedHashMap<>(filesDefaults);
            file.putAll((Map<String, Object>) f);
            for (Object m : (List<Object>) file.get("artifacts")) {
                // (2) artifactDefaults -> member
                Map<String, Object> member = new LinkedHashMap<>(artifactDefaults);
                member.putAll((Map<String, Object>) m);
                // (3) the header's module pair -> member
                if (file.containsKey("module")) {
                    member.put("module", file.get("module"));
                }
                if (file.containsKey("moduleSource")) {
                    member.put("moduleSource", file.get("moduleSource"));
                }
                // (4) location = {path, startLine, endLine, rangePrecision, coordinateSource}
                Map<String, Object> location = new LinkedHashMap<>();
                if (file.containsKey("path")) {
                    location.put("path", file.get("path"));
                }
                Object lines = member.remove("lines");
                if (lines instanceof List<?> l) {
                    location.put("startLine", l.get(0));
                    location.put("endLine", l.get(1));
                }
                if (member.containsKey("startLine")) {
                    location.put("startLine", member.remove("startLine"));
                }
                if (member.containsKey("endLine")) {
                    location.put("endLine", member.remove("endLine"));
                }
                if (member.containsKey("rangePrecision")) {
                    location.put("rangePrecision", member.remove("rangePrecision"));
                }
                if (member.containsKey("coordinateSource")) {
                    location.put("coordinateSource", member.remove("coordinateSource"));
                }
                member.put("location", location);
                rows.add(canonicalOrder(member));
            }
        }
        rows.sort(Comparator.comparingDouble(r -> ((Number) r.get("rank")).doubleValue()));
        return rows;
    }

    /**
     * The rows a SERVED page stands for, whichever shape it is: a grouped page by the four steps, a
     * flat page by the two-level {@code dataDefaults} merge the schema states
     * ({@code row = {...d, ...row}; row.location = {...d.location, ...row.location}}). Both end in the
     * canonical key order and ascending rank, so the two shapes of one query compare equal.
     */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> flatRowsFromWire(String json) throws java.io.IOException {
        Map<String, Object> page = new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, Map.class);
        if (page.containsKey("files")) {
            return flatRows(page);
        }
        Map<String, Object> defaults = page.get("dataDefaults") instanceof Map<?, ?> d
                ? (Map<String, Object>) d : Map.of();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Object r : page.get("data") instanceof List<?> data ? data : List.of()) {
            Map<String, Object> row = new LinkedHashMap<>(defaults);
            row.putAll((Map<String, Object>) r);
            if (defaults.get("location") instanceof Map<?, ?> dl) {
                Map<String, Object> location = new LinkedHashMap<>((Map<String, Object>) dl);
                if (((Map<String, Object>) r).get("location") instanceof Map<?, ?> rl) {
                    location.putAll((Map<String, Object>) rl);
                }
                row.put("location", location);
            }
            rows.add(canonicalOrder(row));
        }
        rows.sort(Comparator.comparingDouble(r -> ((Number) r.get("rank")).doubleValue()));
        return rows;
    }

    /** (5) keys back into the canonical row order; a key with no canonical position fails. */
    public static Map<String, Object> canonicalOrder(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : GroupedSearchPage.CANONICAL_MEMBER_KEY_ORDER) {
            if (row.containsKey(key)) {
                out.put(key, row.get(key));
            }
        }
        if (out.size() != row.size()) {
            List<String> stray = new ArrayList<>(row.keySet());
            stray.removeAll(out.keySet());
            throw new AssertionError("row keys with no canonical position: " + stray);
        }
        return out;
    }
}
