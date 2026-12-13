package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.runtime.output.ArrayDefaultsHoister;
import io.effective.retrieval.core.runtime.output.HoistPolicy;
import io.effective.retrieval.core.runtime.output.MapOrderCanonicalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 407 (ROADMAP #324, FR-003..FR-006): the {@code groupBy=file} projection of a
 * {@code search_artifacts} page — the same rows, nested under one object per source file.
 *
 * <p>A page-layer rewrite of the rows {@code SearchArtifactsTool.toPayload} has already built (before
 * {@code ResponseJson} compacts them): ranking, scores, ids and every envelope key are untouched. A
 * member is its flat row with every key copied in the row's own order — never a whitelist, so a key
 * added to the row later reaches the member without an edit here — except that {@code location} becomes
 * {@code lines}/{@code startLine}/{@code endLine}, {@code rangePrecision}, {@code coordinateSource} at the
 * same position (its {@code path} moves to the file object), and {@code module}/{@code moduleSource} are
 * dropped when every member of the file carries the same pair, which the file object then carries once.
 *
 * <p>Reconstruction (stated on the schema): {@code file = {...filesDefaults, ...file}};
 * {@code member = {...artifactDefaults, ...member}}; the file's module pair onto the member; then
 * {@code location = {path, startLine, endLine, rangePrecision, coordinateSource}}, and the keys back into
 * {@link #CANONICAL_MEMBER_KEY_ORDER}.
 *
 * <p>{@link #CANONICAL_MEMBER_KEY_ORDER} is the ONE statement of a flat search row's key order:
 * {@code ArtifactRefFactory.compactRef}'s order, then {@code toPayload}'s append order (plan D7). The grouped
 * reconstruction and the frozen-baseline comparison ({@code BaselineFallout}) both re-insert keys by it, so
 * the two cannot drift apart.
 */
public final class GroupedSearchPage {

    /** compactRef order, then toPayload append order. Optional keys sit where they are emitted. */
    public static final List<String> CANONICAL_MEMBER_KEY_ORDER = List.of(
            // ArtifactRefFactory.compactRef
            "id", "name", "qualifiedName", "kind", "module", "moduleSource", "location", "confidence",
            // SearchArtifactsTool.toPayload, appended in this order
            "matchPhase", "rank", "score", "evidenceAvailable",
            "contentMatchRole", "matchedTable", "contentSourceStatus",
            "matchedFields", "explanation", "matchedTokens",
            "rankExplanation",
            "members", "omittedMemberCount", "memberFollowupHandle",
            "seedSubjectId");

    /** Wrapper key for the page-wide member hoist; any name the policy does not exempt. */
    private static final String MEMBERS = "m";

    private GroupedSearchPage() {
    }

    /** The grouped page body: {@code files[]} and the page-wide member constants (possibly empty). */
    public record Projection(List<Map<String, Object>> files, Map<String, Object> artifactDefaults) {
    }

    /**
     * Projects a flat page's pre-compaction rows. Files are ordered by their first member's rank and
     * members ascend by rank (a stable sort, so equal ranks keep page order); a row with no
     * {@code location.path} is its own file object without a {@code path}; a blank one is its own file
     * object too (blank paths never group), carrying that blank {@code path} so the row reconstructs.
     */
    public static Projection project(List<Map<String, Object>> flatRows) {
        // Pass 0 first, as ResponseJson.compact orders it: the copies below (and the hoister's) are
        // LinkedHashMaps, which erase the order-less runtime classes MapOrderCanonicalizer keys on.
        List<Map<String, Object>> rows = new ArrayList<>(flatRows.size());
        for (Map<String, Object> row : flatRows) {
            @SuppressWarnings("unchecked")
            Map<String, Object> canonical = (Map<String, Object>) MapOrderCanonicalizer.canonicalize(row);
            rows.add(canonical);
        }
        rows.sort(Comparator.comparingDouble(GroupedSearchPage::rankOf));

        // 1. Group, file-major, in order of each file's first (lowest-rank) member.
        Map<String, List<Map<String, Object>>> byPath = new LinkedHashMap<>();
        List<List<Map<String, Object>>> groups = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String path = pathOf(row);
            if (path == null) {
                List<Map<String, Object>> alone = new ArrayList<>();
                alone.add(row);
                groups.add(alone);
                continue;
            }
            List<Map<String, Object>> group = byPath.get(path);
            if (group == null) {
                group = new ArrayList<>();
                byPath.put(path, group);
                groups.add(group);
            }
            group.add(row);
        }

        // 2. One file object per group; members keep every row key, rewriting location / lifted module.
        List<Map<String, Object>> files = new ArrayList<>(groups.size());
        List<Map<String, Object>> allMembers = new ArrayList<>(rows.size());
        List<Integer> memberCounts = new ArrayList<>(groups.size());
        for (List<Map<String, Object>> group : groups) {
            Map<String, Object> file = new LinkedHashMap<>();
            // A blank path never groups (it names no file), but its row is still reconstructed exactly:
            // the singleton file object carries the blank string the flat row carried (FR-005).
            String path = rawPathOf(group.get(0));
            if (path != null) {
                file.put("path", path);
            }
            boolean liftModule = unanimousModulePair(group);
            if (liftModule) {
                Map<String, Object> first = group.get(0);
                file.put("module", first.get("module"));
                if (first.containsKey("moduleSource")) {
                    file.put("moduleSource", first.get("moduleSource"));
                }
            }
            for (Map<String, Object> row : group) {
                allMembers.add(member(row, liftModule));
            }
            memberCounts.add(group.size());
            files.add(file);
        }

        // 3. Page-wide member constants by the FR-008 policy (the dataDefaults rule), then redistribute.
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put(MEMBERS, allMembers);
        @SuppressWarnings("unchecked")
        Map<String, Object> hoisted = (Map<String, Object>) ArrayDefaultsHoister.hoist(wrapper, HoistPolicy.DEFAULT);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> members = (List<Map<String, Object>>) hoisted.get(MEMBERS);
        @SuppressWarnings("unchecked")
        Map<String, Object> artifactDefaults = hoisted.get(MEMBERS + ArrayDefaultsHoister.DEFAULTS_SUFFIX)
                instanceof Map<?, ?> d ? (Map<String, Object>) d : new LinkedHashMap<>();
        int at = 0;
        for (int i = 0; i < files.size(); i++) {
            int n = memberCounts.get(i);
            files.get(i).put("artifacts", new ArrayList<Object>(members.subList(at, at + n)));
            at += n;
        }
        return new Projection(files, artifactDefaults);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> member(Map<String, Object> row, boolean moduleLifted) {
        Map<String, Object> member = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            String key = e.getKey();
            if (moduleLifted && (key.equals("module") || key.equals("moduleSource"))) {
                continue;
            }
            if (key.equals("location") && e.getValue() instanceof Map<?, ?> location) {
                Map<String, Object> loc = (Map<String, Object>) location;
                Object start = loc.get("startLine");
                Object end = loc.get("endLine");
                if (start != null && end != null) {
                    member.put("lines", List.of(start, end));
                } else if (start != null) {
                    member.put("startLine", start);
                } else if (end != null) {
                    member.put("endLine", end);
                }
                for (Map.Entry<String, Object> l : loc.entrySet()) {
                    String lk = l.getKey();
                    if (!lk.equals("path") && !lk.equals("startLine") && !lk.equals("endLine")) {
                        member.put(lk, l.getValue());
                    }
                }
                continue;
            }
            member.put(key, e.getValue());
        }
        return member;
    }

    /** True when every row carries a module and all rows carry the JSON-equal module/moduleSource pair. */
    private static boolean unanimousModulePair(List<Map<String, Object>> group) {
        Map<String, Object> first = group.get(0);
        if (!first.containsKey("module")) {
            return false;
        }
        for (Map<String, Object> row : group) {
            if (!row.containsKey("module")
                    || !Objects.equals(row.get("module"), first.get("module"))
                    || row.containsKey("moduleSource") != first.containsKey("moduleSource")
                    || !Objects.equals(row.get("moduleSource"), first.get("moduleSource"))) {
                return false;
            }
        }
        return true;
    }

    private static String rawPathOf(Map<String, Object> row) {
        return row.get("location") instanceof Map<?, ?> location && location.get("path") instanceof String path
                ? path : null;
    }

    private static String pathOf(Map<String, Object> row) {
        if (row.get("location") instanceof Map<?, ?> location && location.get("path") instanceof String path
                && !path.isBlank()) {
            return path;
        }
        return null;
    }

    private static double rankOf(Map<String, Object> row) {
        return row.get("rank") instanceof Number n ? n.doubleValue() : Double.MAX_VALUE;
    }
}
