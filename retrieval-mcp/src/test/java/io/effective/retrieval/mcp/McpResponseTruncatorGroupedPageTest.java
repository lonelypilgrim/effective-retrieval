package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.McpResponseTruncatorRowCarryingTest.served;
import static io.effective.retrieval.mcp.McpResponseTruncatorRowCarryingTest.truncation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.mcp.tools.GroupedSearchPage;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 407 (FR-012, T024): a {@code groupBy=file} page through the gateway's row-carrying branch.
 *
 * <p>Every case is RED before {@link RowCarrier}: the truncator routed only {@code data} pages to the
 * row branch, so an over-bound grouped page went to {@code truncateMap}, which sheds envelope KEYS from
 * the tail and wraps the survivors in {@code McpBoundedToolResponse} — the served object is not the
 * page, and its "dropped results" are keys.
 */
class McpResponseTruncatorGroupedPageTest {

    private static final McpResponseSizer SIZER = new McpResponseSizer();
    private final McpResponseTruncator truncator = new McpResponseTruncator(SIZER);

    private static PluginToolDescriptor search() {
        return new SearchArtifactsTool().descriptor();
    }

    // ------------------------------------------------------------------ fixtures

    /** Flat rows with locations over {@code files} paths, interleaved so rank order is not file order. */
    private static List<Map<String, Object>> locatedRows(int count, int files, int padding) {
        List<Map<String, Object>> rows = RowCarryingPages.rows(count, padding);
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> location = new LinkedHashMap<>();
            location.put("path", "src/main/java/com/example/F" + (i % files) + ".java");
            location.put("startLine", 10 * i + 1);
            location.put("endLine", 10 * i + 5);
            location.put("rangePrecision", "DECLARATION");
            location.put("coordinateSource", "PARSER");
            rows.get(i).put("location", location);
        }
        return rows;
    }

    /** {@code flat} with {@code data} replaced, in place, by the projection's {@code files} + {@code artifactDefaults}. */
    private static Map<String, Object> grouped(Map<String, Object> flat) {
        GroupedSearchPage.Projection projection = GroupedSearchPage.project(RowCarryingPages.rowsOf(flat));
        Map<String, Object> page = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : flat.entrySet()) {
            if ("data".equals(entry.getKey())) {
                page.put("files", projection.files());
                page.put("artifactDefaults", projection.artifactDefaults());
            } else {
                page.put(entry.getKey(), entry.getValue());
            }
        }
        return page;
    }

    private static Map<String, Object> searchPage(int rows, int files, int padding, String hintBody) {
        Map<String, Object> page = RowCarryingPages.search(0, 0, hintBody);
        page.put("data", locatedRows(rows, files, padding));
        page.put("pageInfo", RowCarryingPages.pageInfo(rows));
        return page;
    }

    private static Map<String, Object> file(String path, int... ranks) {
        List<Map<String, Object>> members = new ArrayList<>();
        for (int rank : ranks) {
            Map<String, Object> member = new LinkedHashMap<>();
            member.put("id", "java.method:" + path + "#" + rank);
            member.put("rank", rank);
            members.add(member);
        }
        Map<String, Object> file = new LinkedHashMap<>();
        file.put("path", path);
        file.put("artifacts", members);
        return file;
    }

    private static Map<String, Object> page(Map<String, Object>... files) {
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("files", List.of(files));
        page.put("artifactDefaults", Map.of("kind", "java.method"));
        return page;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> filesOf(Map<String, Object> served) {
        return (List<Map<String, Object>>) served.get("files");
    }

    @SuppressWarnings("unchecked")
    private static List<Object> ranksOf(Map<String, Object> served) {
        List<Object> ranks = new ArrayList<>();
        for (Map<String, Object> file : filesOf(served)) {
            for (Map<String, Object> member : (List<Map<String, Object>>) file.get("artifacts")) {
                ranks.add(member.get("rank"));
            }
        }
        return ranks;
    }

    private static int membersOf(Map<String, Object> served) {
        return served.get("files") == null ? 0 : ranksOf(served).size();
    }

    // ------------------------------------------------------------------ the carrier

    @Test
    @DisplayName("keepFirst(2) over A{1,3} B{2} keeps A{1}, B{2}: the two smallest ranks, not the first two members")
    @SuppressWarnings("unchecked")
    void keepFirstSelectsByRankAcrossFiles() {
        RowCarrier carrier = RowCarrier.of(page(file("A", 1, 3), file("B", 2))).orElseThrow();
        assertThat(carrier).isInstanceOf(RowCarrier.GroupedRows.class);
        assertThat(carrier.size()).isEqualTo(3);

        Map<String, Object> kept = carrier.keepFirst(2);

        List<Map<String, Object>> files = (List<Map<String, Object>>) kept.get("files");
        assertThat(files).extracting(f -> f.get("path")).containsExactly("A", "B");
        assertThat((List<Map<String, Object>>) files.get(0).get("artifacts")).extracting(m -> m.get("rank"))
                .containsExactly(1);
        assertThat((List<Map<String, Object>>) files.get(1).get("artifacts")).extracting(m -> m.get("rank"))
                .containsExactly(2);
        assertThat(kept.get("artifactDefaults")).isEqualTo(Map.of("kind", "java.method"));
    }

    @Test
    @DisplayName("a file the cut empties is removed, and keepFirst(0) drops artifactDefaults with the members")
    @SuppressWarnings("unchecked")
    void emptiedFilesAreRemovedAndKZeroDropsTheDefaults() {
        RowCarrier carrier = RowCarrier.of(page(file("A", 1, 3), file("B", 2), file("C", 4))).orElseThrow();

        assertThat((List<Map<String, Object>>) carrier.keepFirst(3).get("files"))
                .extracting(f -> f.get("path")).containsExactly("A", "B");
        Map<String, Object> zero = carrier.keepFirst(0);
        assertThat((List<?>) zero.get("files")).isEmpty();
        assertThat(zero).containsKey("artifactDefaults");
        assertThat(zero.get("artifactDefaults")).as("null = absent from the served page").isNull();
    }

    @Test
    @DisplayName("guard: a rank carried by two members (across files) fails closed")
    void aDuplicateRankAcrossFilesFiresTheGuard() {
        assertThatThrownBy(() -> RowCarrier.of(page(file("A", 1, 3), file("B", 3))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("rank 3.0");
    }

    @Test
    @DisplayName("guard: members that do not strictly ascend within a file fail closed")
    void aDescendingFileFiresTheGuard() {
        assertThatThrownBy(() -> RowCarrier.of(page(file("A", 3, 1))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("strictly ascend");
        assertThatThrownBy(() -> RowCarrier.of(page(file("A", 2, 2))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("guard: files out of rank order across the page are accepted, and selection still goes by rank")
    @SuppressWarnings("unchecked")
    void aCrossFileOrderInversionDoesNotFireTheGuard() {
        RowCarrier carrier = RowCarrier.of(page(file("B", 2), file("A", 1, 3))).orElseThrow();
        List<Map<String, Object>> files = (List<Map<String, Object>>) carrier.keepFirst(1).get("files");
        assertThat(files).extracting(f -> f.get("path")).containsExactly("A");
    }

    @Test
    @DisplayName("a member's rank may come from artifactDefaults; a member with no numeric rank at all fails closed")
    void theRankIsReadThroughTheDefaults() {
        Map<String, Object> member = new LinkedHashMap<>();
        member.put("id", "x");
        Map<String, Object> file = new LinkedHashMap<>();
        file.put("path", "A");
        file.put("artifacts", List.of(member));
        Map<String, Object> withDefault = new LinkedHashMap<>();
        withDefault.put("files", List.of(file));
        withDefault.put("artifactDefaults", Map.of("rank", 1));
        assertThat(RowCarrier.of(withDefault).orElseThrow().size()).isEqualTo(1);

        Map<String, Object> without = new LinkedHashMap<>(withDefault);
        without.put("artifactDefaults", Map.of());
        assertThatThrownBy(() -> RowCarrier.of(without)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no numeric rank");

        // Diff-gate fold (Codex r1 I5): the defaults fallback must not lend a rank to a member that is
        // not a row at all.
        Map<String, Object> scalarFile = new LinkedHashMap<>();
        scalarFile.put("path", "A");
        scalarFile.put("artifacts", List.of("not-a-map"));
        Map<String, Object> scalar = new LinkedHashMap<>();
        scalar.put("files", List.of(scalarFile));
        scalar.put("artifactDefaults", Map.of("rank", 1));
        assertThatThrownBy(() -> RowCarrier.of(scalar)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not an object");
    }

    @Test
    @DisplayName("shape, not tool: data wins; files without artifacts collections is not row-carrying")
    void theCarrierIsRecognisedByShape() {
        assertThat(RowCarrier.of(Map.of("data", List.of()))).get().isInstanceOf(RowCarrier.DataRows.class);
        assertThat(RowCarrier.of(Map.of("files", List.of("a.java", "b.java")))).isEmpty();
        assertThat(RowCarrier.of(Map.of("files", List.of(Map.of("path", "a.java"))))).isEmpty();
        assertThat(RowCarrier.of(Map.of("summary", "x"))).isEmpty();
    }

    // ------------------------------------------------------------------ through enforce

    @Test
    @DisplayName("an over-bound grouped page is served in place: the K smallest ranks, file-major, page keys kept")
    void anOverBoundGroupedPageIsServedInPlace() {
        Map<String, Object> page = grouped(searchPage(100, 7, 800, "x".repeat(64)));

        Map<String, Object> served = served(truncator.enforce(search(), page));

        int k = membersOf(served);
        assertThat(k).isBetween(1, 99);
        assertThat(ranksOf(served)).as("exactly ranks 1..K survive, wherever their file sits")
                .containsExactlyInAnyOrderElementsOf(java.util.stream.IntStream.rangeClosed(1, k).boxed().toList());
        assertThat(served).doesNotContainKey("data").containsKey("artifactDefaults");
        assertThat(served.get("truncated")).isEqualTo(true);
        assertThat(served.get("continuation")).as("FR-007: withheld").isNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> pageInfo = (Map<String, Object>) served.get("pageInfo");
        assertThat(pageInfo.get("returned")).as("reconciled from the member count").isEqualTo(k);
        assertThat(pageInfo.get("hasMore")).isEqualTo(true);
        assertThat(truncation(served).reason()).isEqualTo("response_too_large");
        assertThat(truncation(served).droppedResults()).isEqualTo(100 - k);
        assertThat(SIZER.estimateUtf8Bytes(served)).isLessThanOrEqualTo(search().maxResponseSize());
        List<String> keys = new ArrayList<>(served.keySet());
        assertThat(keys.indexOf("files")).as("the page's own key order").isEqualTo(1);
        assertThat(keys.indexOf("artifactDefaults")).isEqualTo(2);
    }

    @Test
    @DisplayName("K = 1 gate: a page whose first member fits beside the envelope serves at least that member")
    void oneMemberIsServedWheneverTheOneMemberObjectFits() {
        Map<String, Object> page = grouped(searchPage(40, 5, 400, "x".repeat(64)));
        McpResponseSizer.SizeEstimate original = SIZER.estimate(page);
        RowCarrier carrier = RowCarrier.of(page).orElseThrow();
        int oneMemberBytes = SIZER.estimateUtf8Bytes(truncator.servedPage(
                MaddSeamTestSupport.descriptor("search_artifacts", 1 << 20), page, carrier, 1, original,
                "response_too_large"));

        Map<String, Object> served = served(truncator.enforce(
                MaddSeamTestSupport.descriptor("search_artifacts", oneMemberBytes), page));

        assertThat(ranksOf(served)).containsExactly(1);
        assertThat(truncation(served).reason()).isEqualTo("response_too_large");
    }

    @Test
    @DisplayName("envelope_too_large on a grouped page is exactly the 387 survivor set")
    void theSurvivorSetIsUnchanged() {
        Map<String, Object> page = grouped(searchPage(5, 2, 40, "x".repeat(64)));
        page.put("summary", "s".repeat(70_000));

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(new ArrayList<>(served.keySet()))
                .isEqualTo(List.of("truncated", "generationId", "truncation", "diagnostics", "followUpHints"));
        assertThat(truncation(served).reason()).isEqualTo("envelope_too_large");
        assertThat(truncation(served).droppedResults()).as("members, not files").isEqualTo(5);
    }

    @Test
    @DisplayName("394: the hint-shed retry counts members and recovers them")
    void theHintShedRetryRecoversMembers() {
        Map<String, Object> page = grouped(searchPage(5, 2, 40, "h".repeat(70_000)));

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(membersOf(served)).isEqualTo(5);
        assertThat(served).doesNotContainKey("refinementHints");
        assertThat(new ArrayList<Object>((List<?>) served.get("diagnostics"))).contains(McpResponseTruncator.HINTS_SHED_CODE);
        assertThat(truncation(served).droppedResults()).isZero();
    }

    @Test
    @DisplayName("K = 0 (first_item_too_large) serves no files and no artifactDefaults")
    void kZeroCarriesNoDefaults() {
        Map<String, Object> page = grouped(searchPage(3, 2, 40_000, "x".repeat(64)));
        page.put("summary", "s".repeat(30_000));

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(truncation(served).reason()).isEqualTo("first_item_too_large");
        assertThat(membersOf(served)).isZero();
        assertThat(served).doesNotContainKey("artifactDefaults");
    }

    @Test
    @DisplayName("a cached (compacted) grouped page: K = 0 drops filesDefaults with the files, K > 0 keeps it in place")
    void filesDefaultsFollowsTheFiles() {
        // Diff-gate fold (Opus O6): read_cached_result bounds the COMPACTED page, which may carry
        // filesDefaults. At K = 0 the files are gone, so a surviving filesDefaults is an orphan.
        Map<String, Object> zeroPage = grouped(searchPage(3, 2, 40_000, "x".repeat(64)));
        zeroPage.put("filesDefaults", Map.of("module", "orders"));
        zeroPage.put("summary", "s".repeat(30_000));
        Map<String, Object> zero = served(truncator.enforce(search(), zeroPage));
        assertThat(truncation(zero).reason()).isEqualTo("first_item_too_large");
        assertThat(zero).doesNotContainKey("filesDefaults").doesNotContainKey("artifactDefaults");

        Map<String, Object> page = grouped(searchPage(100, 7, 800, "x".repeat(64)));
        page.put("filesDefaults", Map.of("module", "orders"));
        Map<String, Object> bounded = served(truncator.enforce(search(), page));
        assertThat(membersOf(bounded)).isBetween(1, 99);
        assertThat(bounded.get("filesDefaults")).isEqualTo(Map.of("module", "orders"));
    }

    /**
     * Eleven one-member files sharing one large module header (hoisted only from 8 files on), plus two
     * members too large to serve: K = 7 does not fit while K = 11 does.
     */
    private static Map<String, Object> eightFileBoundaryPage() {
        int bound = search().maxResponseSize();
        String module = "m".repeat(bound / 5);
        List<Map<String, Object>> files = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            List<Map<String, Object>> members = new ArrayList<>();
            members.add(Map.of("id", "java.method:F" + i + "#a", "rank", i + 1));
            if (i < 2) {
                members.add(Map.of("id", "java.method:F" + i + "#big", "rank", 12 + i, "snippet", "p".repeat(bound)));
            }
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("path", "src/F" + i + ".java");
            header.put("module", module);
            header.put("moduleSource", "DECLARED");
            header.put("artifacts", members);
            files.add(header);
        }
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("files", files);
        page.put("artifactDefaults", Map.of("kind", "java.method"));
        page.put("pageInfo", RowCarryingPages.pageInfo(13));
        page.put("truncated", false);
        return page;
    }

    @Test
    @DisplayName("served size is not monotone in K once filesDefaults hoists at 8 files: the LARGEST fitting K is served")
    void theLargestFittingKIsServedAcrossTheEightFileHoistBoundary() {
        // Diff-gate fold (Codex r1 I1). Ranks 1..11 are one small member in each of eleven files that share
        // one large module header; ranks 12 and 13 are members too large to serve. Below 8 files every
        // header carries the module; from 8 files on, the compactor hoists it into filesDefaults once. So
        // K = 7 does not fit while K = 11 does, and a binary search assuming monotone size (first probe
        // K = 7 of 13) settles below 7.
        int bound = search().maxResponseSize();
        Map<String, Object> page = eightFileBoundaryPage();
        RowCarrier carrier = RowCarrier.of(page).orElseThrow();
        McpResponseSizer.SizeEstimate original = SIZER.estimate(page, bound);
        assertThat(SIZER.estimateUtf8Bytes(truncator.servedPage(search(), page, carrier, 7, original,
                McpResponseTruncator.REASON_RESPONSE_TOO_LARGE), bound))
                .as("precondition: K = 7 (no filesDefaults yet) does not fit").isGreaterThan(bound);
        assertThat(SIZER.estimateUtf8Bytes(truncator.servedPage(search(), page, carrier, 11, original,
                McpResponseTruncator.REASON_RESPONSE_TOO_LARGE), bound))
                .as("precondition: K = 11 fits").isLessThanOrEqualTo(bound);

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(membersOf(served)).isEqualTo(11);
        assertThat(ranksOf(served)).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11);
        assertThat(SIZER.estimateUtf8Bytes(served, bound)).isLessThanOrEqualTo(bound);
    }

    /** Counts whole-PAGE sizings: estimates of a map that carries `files` (a member priced alone has none). */
    private static final class CountingSizer extends McpResponseSizer {
        int pageSizings;

        @Override
        public SizeEstimate estimate(Object value, int maxBytes) {
            if (value instanceof Map<?, ?> m && m.containsKey("files")) {
                pageSizings++;
            }
            return super.estimate(value, maxBytes);
        }
    }

    /** {@code members} one-member files, interleaved with {@code bigEvery}-th members padded large. */
    private static Map<String, Object> manyFilePage(int members, int padding) {
        List<Map<String, Object>> files = new ArrayList<>();
        for (int i = 0; i < members; i++) {
            Map<String, Object> member = new LinkedHashMap<>();
            member.put("id", "java.method:F" + i + "#m");
            member.put("rank", i + 1);
            member.put("snippet", "s".repeat(padding));
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("path", "src/F" + i + ".java");
            header.put("module", "core");
            header.put("moduleSource", "DECLARED");
            header.put("artifacts", List.of(member));
            files.add(header);
        }
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("files", files);
        page.put("artifactDefaults", Map.of("kind", "java.method"));
        page.put("pageInfo", RowCarryingPages.pageInfo(members));
        page.put("truncated", false);
        return page;
    }

    @Test
    @DisplayName("a 1,000-member over-bound grouped page is bounded with a small number of page sizings")
    void aLargeGroupedPageIsBoundedWithinAWorkBudget() {
        // Diff-gate fold (Codex r2): the first fold re-sized the page at EVERY K above the binary search's
        // answer — 2,940 sizings and 8.35 s on a 1,000-member page. One probe per file segment, under a
        // member-bytes ceiling, bounds it.
        CountingSizer counting = new CountingSizer();
        McpResponseTruncator bounded = new McpResponseTruncator(counting);
        Map<String, Object> page = manyFilePage(1_000, 2_000);

        Map<String, Object> served = served(bounded.enforce(search(), page));

        int k = membersOf(served);
        assertThat(k).isBetween(1, 999);
        assertThat(counting.pageSizings).as("page sizings for K = %d", k).isLessThanOrEqualTo(120);
        assertThat(SIZER.estimateUtf8Bytes(served, search().maxResponseSize()))
                .isLessThanOrEqualTo(search().maxResponseSize());
    }

    @Test
    @DisplayName("the pruned scan serves exactly the brute-force largest fitting K")
    void thePrunedScanAgreesWithBruteForce() {
        for (int padding : new int[] {300, 1_200, 5_000}) {
            Map<String, Object> page = manyFilePage(60, padding);
            int brute = bruteForceK(page);
            assertThat(membersOf(served(truncator.enforce(search(), page))))
                    .as("padding %d", padding).isEqualTo(brute);
        }
    }

    /** The largest K whose served page fits, found by sizing every K from the top: the scan's oracle. */
    private int bruteForceK(Map<String, Object> page) {
        RowCarrier carrier = RowCarrier.of(page).orElseThrow();
        int bound = search().maxResponseSize();
        McpResponseSizer.SizeEstimate original = SIZER.estimate(page, bound);
        for (int k = carrier.size(); k >= 1; k--) {
            if (SIZER.estimateUtf8Bytes(truncator.servedPage(search(), page, carrier, k, original,
                    McpResponseTruncator.REASON_RESPONSE_TOO_LARGE), bound) <= bound) {
                return k;
            }
        }
        return 0;
    }

    /**
     * Eleven files share one large module header (hoisted only from 8 files on); ranks 1..11 open them,
     * and ranks 12..14 are extra members of the LAST file, so K = 11..14 is one segment. The extras are
     * sized so the answer sits strictly inside that segment, above its entry point.
     */
    private static Map<String, Object> midSegmentPage(int lastExtraBytes) {
        int bound = search().maxResponseSize();
        String module = "m".repeat(bound / 5);
        int[] extras = {bound * 3 / 10, bound * 3 / 10, lastExtraBytes};
        List<Map<String, Object>> files = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            List<Map<String, Object>> members = new ArrayList<>();
            members.add(Map.of("id", "java.method:F" + i + "#a", "rank", i + 1));
            if (i == 10) {
                for (int e = 0; e < extras.length; e++) {
                    members.add(Map.of("id", "java.method:F10#x" + e, "rank", 12 + e, "snippet", "p".repeat(extras[e])));
                }
            }
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("path", "src/F" + i + ".java");
            header.put("module", module);
            header.put("artifacts", members);
            files.add(header);
        }
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("files", files);
        page.put("artifactDefaults", Map.of("kind", "java.method"));
        page.put("pageInfo", RowCarryingPages.pageInfo(14));
        page.put("truncated", false);
        return page;
    }

    @Test
    @DisplayName("the largest fitting K inside a multi-member segment is served, whether or not the ceiling cuts the segment")
    void theAnswerInsideAMultiMemberSegmentIsServed() {
        // Diff-gate fold (Opus r3 I1): every earlier fixture had one-member segments, so neither
        // `return lo` nor `return start` in place of the in-segment search failed a test. Here the
        // segment is K = 11..14 and the answer is K = 13. The second case makes the third extra larger
        // than the bound, so the member-bytes ceiling (13) cuts the segment before its end (14).
        int bound = search().maxResponseSize();
        for (int lastExtra : new int[] {bound * 3 / 10, bound + 1}) {
            Map<String, Object> page = midSegmentPage(lastExtra);
            RowCarrier carrier = RowCarrier.of(page).orElseThrow();
            McpResponseSizer.SizeEstimate original = SIZER.estimate(page, bound);
            assertThat(SIZER.estimateUtf8Bytes(truncator.servedPage(search(), page, carrier, 7, original,
                    McpResponseTruncator.REASON_RESPONSE_TOO_LARGE), bound))
                    .as("precondition: the 387 search's first probe, K = 7 of 14, does not fit").isGreaterThan(bound);
            int brute = bruteForceK(page);
            assertThat(brute).as("precondition: the answer is strictly inside segment 11..14").isEqualTo(13);

            assertThat(membersOf(served(truncator.enforce(search(), page))))
                    .as("third extra %d bytes", lastExtra).isEqualTo(brute);
        }
    }

    @Test
    @DisplayName("a 1,000-member page of small one-member files is bounded within the same work budget")
    void manySmallOneMemberFilesAreBoundedWithinAWorkBudget() {
        // Diff-gate fold (Opus r3 I2): with small members the file headers are a large share of the page,
        // so a ceiling priced on members alone sits far above the answer and the scan probes every K
        // between them. Pricing each file's irreducible header bytes too keeps the ceiling near the answer.
        CountingSizer counting = new CountingSizer();
        McpResponseTruncator bounded = new McpResponseTruncator(counting);
        Map<String, Object> page = manyFilePage(1_000, 50);

        int k = membersOf(served(bounded.enforce(search(), page)));

        assertThat(k).isEqualTo(bruteForceK(page));
        assertThat(counting.pageSizings).as("page sizings for K = %d", k).isLessThanOrEqualTo(120);
    }

    @Test
    @DisplayName("a header-heavy projected page (long distinct paths, short members) is bounded within the work budget")
    void aHeaderHeavyProjectedPageIsBoundedWithinAWorkBudget() {
        // Diff-gate fold (Codex r3): 1,000 short members whose distinct paths carry a 100-character prefix
        // took 1,947 page sizings, because members alone fit under the bound and the ceiling admitted
        // every segment. A distinct path is never hoisted, so the floor now prices it.
        List<Map<String, Object>> rows = RowCarryingPages.rows(1_000, 8);
        String prefix = "src/main/java/" + "p".repeat(86);
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> location = new LinkedHashMap<>();
            location.put("path", prefix + "/F" + i + ".java");
            location.put("startLine", 1);
            location.put("endLine", 5);
            rows.get(i).put("location", location);
        }
        Map<String, Object> flat = RowCarryingPages.search(0, 0, "x".repeat(64));
        flat.put("data", rows);
        flat.put("pageInfo", RowCarryingPages.pageInfo(rows.size()));
        Map<String, Object> page = grouped(flat);
        CountingSizer counting = new CountingSizer();
        McpResponseTruncator bounded = new McpResponseTruncator(counting);

        int k = membersOf(served(bounded.enforce(search(), page)));

        assertThat(k).isEqualTo(bruteForceK(page));
        assertThat(counting.pageSizings).as("page sizings for K = %d", k).isLessThanOrEqualTo(120);
    }

    @Test
    @DisplayName("the 394 hint-shed retry also finds the largest fitting K across the eight-file hoist boundary")
    void theHintShedRetryFindsTheLargestKAcrossTheHoistBoundary() {
        // Codex r3 test request: the retry and the boundary were exercised separately. With hints that
        // leave no room for any member, the first pass serves too few; the retry, hints shed, must serve
        // the same 11 members the boundary test serves without hints.
        Map<String, Object> page = eightFileBoundaryPage();
        page.put("refinementHints", RowCarryingPages.refinementHints("h".repeat(70_000)));
        page.put("diagnostics", new ArrayList<>(List.of("retrieval.ok")));

        Map<String, Object> served = served(truncator.enforce(search(), page));

        assertThat(ranksOf(served)).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11);
        assertThat(served).doesNotContainKey("refinementHints");
        assertThat(new ArrayList<Object>((List<?>) served.get("diagnostics"))).contains(McpResponseTruncator.HINTS_SHED_CODE);
    }

    @Test
    @DisplayName("a file with several unique header strings is charged their exact bytes: the floor never cuts below brute force")
    void severalUniqueHeaderStringsPerFileKeepTheFloorBelowTheServedBytes() {
        // Diff-gate fold (Opus r4 I1): the header term charged estimate({k1:v1,...}) - 2 + n, which counts
        // the map's inner commas twice, overshooting by n - 1 bytes per file. With seven distinct header
        // strings on each of 1,000 one-member files, the overshoot outgrows the envelope slack and the
        // ceiling cuts below the largest fitting K.
        Map<String, Object> page = manyFilePage(1_000, 10);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> files = (List<Map<String, Object>>) page.get("files");
        for (int i = 0; i < files.size(); i++) {
            files.get(i).put("module", "module-" + i);
            files.get(i).put("moduleSource", "src-" + i);
            for (int k = 0; k < 4; k++) {
                files.get(i).put("tag" + k, "t" + k + "-" + i);
            }
        }

        // The served K alone does not show it: the 387 search reaches the answer on this monotone page, and
        // the scan never returns below it. The invariant the scan relies on is pinned directly.
        int brute = bruteForceK(page);
        assertThat(truncator.groupedCeiling((RowCarrier.GroupedRows) RowCarrier.of(page).orElseThrow(),
                search().maxResponseSize())).as("the bytes floor's ceiling vs brute force %d", brute)
                .isGreaterThanOrEqualTo(brute);
        assertThat(membersOf(served(truncator.enforce(search(), page)))).isEqualTo(brute);
    }

    /** Codex r4's counterexample, through the real projection: distinct paths and sources, 70 distinct modules. */
    private static Map<String, Object> codexR4Page() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "a" + i);
            row.put("rank", i + 1);
            row.put("module", i < 70 ? "d" + i : "M".repeat(100));
            row.put("moduleSource", "s" + i);
            row.put("location", new LinkedHashMap<>(Map.of("path", "F" + i)));
            rows.add(row);
        }
        Map<String, Object> flat = new LinkedHashMap<>();
        flat.put("data", rows);
        flat.put("pageInfo", RowCarryingPages.pageInfo(rows.size()));
        flat.put("truncated", false);
        return grouped(flat);
    }

    @Test
    @DisplayName("Codex r4: three unique header strings per file — the served K is the brute-force K, not 3 below it")
    void theServedKMatchesBruteForceWithSeveralUniqueHeaderStrings() {
        // At 3fab9744e this served 831 members while 834 fit (65,515 bytes): the floor priced K = 834 at
        // 65,723 by counting each file's inner header commas twice, and the ceiling cut below the answer.
        Map<String, Object> page = codexR4Page();

        assertThat(membersOf(served(truncator.enforce(search(), page)))).isEqualTo(bruteForceK(page));
    }

    @Test
    @DisplayName("the bytes floor's ceiling is never below the brute-force largest fitting K on any fixture")
    void theCeilingIsNeverBelowTheBruteForceK() {
        List<Map<String, Object>> pages = new ArrayList<>();
        pages.add(eightFileBoundaryPage());
        pages.add(midSegmentPage(search().maxResponseSize() * 3 / 10));
        pages.add(midSegmentPage(search().maxResponseSize() + 1));
        pages.add(manyFilePage(1_000, 50));
        pages.add(manyFilePage(300, 400));
        pages.add(codexR4Page());
        for (Map<String, Object> page : pages) {
            int brute = bruteForceK(page);
            assertThat(truncator.groupedCeiling((RowCarrier.GroupedRows) RowCarrier.of(page).orElseThrow(),
                    search().maxResponseSize())).isGreaterThanOrEqualTo(brute);
        }
    }

    @Test
    @DisplayName("NaN, infinite and negative-zero ranks fire the guard")
    void nonFiniteAndNegativeZeroRanksFireTheGuard() {
        // Diff-gate fold (Opus r3 O1): `rank <= NaN` is false, so a NaN rank kept zero members at K = n;
        // and -0.0 and 0.0 are distinct HashMap keys but equal under `<=`, so K = 1 served two members.
        for (double bad : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            Map<String, Object> page = new LinkedHashMap<>();
            page.put("files", List.of(Map.of("path", "A.java", "artifacts", List.of(Map.of("id", "a", "rank", bad)))));
            assertThatThrownBy(() -> RowCarrier.of(page)).as("rank %s", bad)
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("non-finite");
        }
        Map<String, Object> zeros = new LinkedHashMap<>();
        zeros.put("files", List.of(
                Map.of("path", "A.java", "artifacts", List.of(Map.of("id", "a", "rank", 0.0))),
                Map.of("path", "B.java", "artifacts", List.of(Map.of("id", "b", "rank", -0.0)))));
        assertThatThrownBy(() -> RowCarrier.of(zeros)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("more than one member");
    }

    @Test
    @DisplayName("FR-012 property, REPORTED: K grouped vs K flat over the same rows at several bounds")
    void kGroupedVersusKFlatIsReported() {
        StringBuilder report = new StringBuilder("bound\tK_flat\tK_grouped\n");
        int groupedAhead = 0;
        for (int bound : List.of(8_192, 16_384, 32_768, 65_536)) {
            Map<String, Object> flat = searchPage(100, 9, 300, "x".repeat(64));
            PluginToolDescriptor probe = MaddSeamTestSupport.descriptor("search_artifacts", bound);
            Map<String, Object> servedFlat = served(truncator.enforce(probe, flat));
            Map<String, Object> servedGrouped = served(truncator.enforce(probe, grouped(flat)));
            int kFlat = ((List<?>) servedFlat.get("data")).size();
            int kGrouped = membersOf(servedGrouped);
            report.append(bound).append('\t').append(kFlat).append('\t').append(kGrouped).append('\n');
            // No direction is asserted (spec I5): each K is decided on its own bytes, and both are pages.
            assertThat(kFlat).isBetween(1, 100);
            assertThat(kGrouped).isBetween(1, 100);
            assertThat(ranksOf(servedGrouped)).as("grouped survivors are a rank prefix too")
                    .containsExactlyInAnyOrderElementsOf(
                            java.util.stream.IntStream.rangeClosed(1, kGrouped).boxed().toList());
            if (kGrouped > kFlat) {
                groupedAhead++;
            }
        }
        System.out.println("[407 FR-012] K grouped vs K flat (100 rows / 9 files / 300-byte padding)\n" + report
                + "grouped ahead at " + groupedAhead + " of 4 bounds");
    }
}
