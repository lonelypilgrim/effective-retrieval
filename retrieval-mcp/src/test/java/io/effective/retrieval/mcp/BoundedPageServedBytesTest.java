package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 387 — the bounded page as SERVED, asserted on the real stdout bytes of the callTool seam.
 *
 * <p><b>Part 1 (T004) — byte-identity captures.</b> FR-009 promises that every path which is not a
 * row-carrying map is byte-identical to the merge base. Memory is not evidence for that, so each
 * capture below is a golden text recorded on the unmodified tree at {@code 7003217a9} (resource
 * {@code 387-captures/<name>.txt}) and asserted verbatim afterwards. Regenerate ONLY on the base
 * tree, with {@code -Dcaptures.write=true}; a regeneration on this branch would make the guard
 * vacuous, which is exactly the defect class this project records most often.
 *
 * <p>Handlers are registered under NON-MADD probe names so the direct hard truncation applies
 * (a MADD-supported name would defer above the 32,768 threshold instead).
 */
class BoundedPageServedBytesTest {

    private static final String CAPTURE_DIR = "387-captures/";
    private static final boolean WRITE = Boolean.getBoolean("captures.write");

    // ------------------------------------------------------------------ Part 1: captures (T004)

    @Test
    @DisplayName("(i) a collection over bound keeps the 012 wrapper byte-for-byte")
    void collectionOverBoundIsUnchanged() throws Exception {
        assertCapture("collection", "probe_collection", 1_200,
                in -> List.of("a", "b", "x".repeat(2_500), "d"));
    }

    @Test
    @DisplayName("(ii) a scalar over bound keeps the 012 wrapper byte-for-byte")
    void scalarOverBoundIsUnchanged() throws Exception {
        assertCapture("scalar", "probe_scalar", 600, in -> "s".repeat(3_000));
    }

    @Test
    @DisplayName("(iii) a map WITHOUT a data collection over bound keeps key-shedding byte-for-byte")
    void mapWithoutDataCollectionIsUnchanged() throws Exception {
        assertCapture("map-no-data", "probe_map", 1_300, in -> {
            Map<String, Object> payload = new java.util.LinkedHashMap<>();
            payload.put("generation", "g1");
            payload.put("details", Map.of("aCount", 3));
            payload.put("result", "x".repeat(4_000));
            return payload;
        });
    }

    @Test
    @DisplayName("(iv) a row-carrying page UNDER bound is untouched, at the truncator and on the wire")
    void rowCarryingPageUnderBoundIsUnchanged() throws Exception {
        Map<String, Object> page = RowCarryingPages.search(3, 10);
        Object enforced = new McpResponseTruncator().enforce(
                MaddSeamTestSupport.descriptor("probe_page", 65_536), page);
        assertThat(enforced).isSameAs(page);
        assertCapture("page-under-bound", "probe_page", 65_536, in -> RowCarryingPages.search(3, 10));
    }

    @Test
    @DisplayName("(v) an already-bounded response passed back in is served unchanged")
    void alreadyBoundedResponseIsUnchanged() throws Exception {
        assertCapture("already-bounded", "probe_bounded", 1_000, in -> McpBoundedToolResponse.truncated(
                List.of("kept"), "MCP tool probe_bounded response was truncated; 1 result item(s) were omitted.",
                new McpTruncationMetadata(1_000, 5_000, 120, McpResponseSizer.SIZE_UNIT,
                        "response_too_large", 1),
                List.of(), List.of()));
    }

    @Test
    @DisplayName("(vi) a map whose `data` is a STRING (present, not a collection) keeps key-shedding")
    void mapWithScalarDataIsUnchanged() throws Exception {
        assertCapture("map-scalar-data", "probe_scalar_data", 900, in -> {
            Map<String, Object> payload = new java.util.LinkedHashMap<>();
            payload.put("generationId", "g1");
            payload.put("data", "d".repeat(3_000));
            payload.put("pageInfo", Map.of("returned", 1));
            return payload;
        });
    }


    // ------------------------------------------------------------------ Part 2: US1 on the wire (T008)

    @Test
    @DisplayName("served stdout carries top-level data (the prefix), truncation, and no result key")
    void servedStdoutCarriesTopLevelDataAndNoResult() throws Exception {
        Map<String, Object> page = RowCarryingPages.search(60, 900);
        List<String> ids = RowCarryingPages.ids(RowCarryingPages.rowsOf(page));
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("probe_rows", 16_384, in -> RowCarryingPages.search(60, 900));

        String text = s.callText("probe_rows", Map.of());
        JsonNode served = parse(text);

        assertThat(text.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(16_384);
        assertThat(served.has("result")).as("no 012 wrapper on the row-carrying path").isFalse();
        assertThat(served.path("truncated").asBoolean()).isTrue();
        JsonNode data = served.path("data");
        assertThat(data.isArray()).isTrue();
        int k = data.size();
        assertThat(k).isBetween(1, 59);
        List<String> servedIds = new java.util.ArrayList<>();
        data.forEach(row -> servedIds.add(row.path("id").asText()));
        assertThat(servedIds).isEqualTo(ids.subList(0, k));
        assertThat(served.path("truncation").path("droppedResults").asInt()).isEqualTo(60 - k);
        assertThat(served.path("generationId").asText()).isEqualTo(RowCarryingPages.GENERATION);
    }

    @Test
    @DisplayName("PC-7 for the new shape: inner-map insertion order does not change the served bytes")
    void determinismAcrossInsertionOrders() throws Exception {
        // Side A: order-less HashMaps (the canonicalizer sorts them). Side B: LinkedHashMaps in
        // SORTED key order (preserved verbatim). Byte-identical output proves A was canonicalized —
        // a reversed LinkedHashMap would NOT be a valid comparison, since insertion order is a
        // contract the canonicalizer keeps on purpose (188 pass 0).
        MaddSeamTestSupport a = new MaddSeamTestSupport();
        a.register("probe_rows", 16_384, in -> reorderedInnerMaps(RowCarryingPages.search(60, 900), false));
        MaddSeamTestSupport b = new MaddSeamTestSupport();
        b.register("probe_rows", 16_384, in -> reorderedInnerMaps(RowCarryingPages.search(60, 900), true));

        String textA = a.callText("probe_rows", Map.of());
        String textB = b.callText("probe_rows", Map.of());

        assertThat(parse(textA).path("data").size()).isBetween(1, 59);
        assertThat(textB).isEqualTo(textA);
    }

    /**
     * Replaces pageInfo / responseConfidence with an order-less HashMap ({@code sorted == false}) or
     * a LinkedHashMap whose insertion order is the sorted key order ({@code sorted == true}).
     */
    private static Map<String, Object> reorderedInnerMaps(Map<String, Object> page, boolean sorted) {
        for (String key : List.of("pageInfo", "responseConfidence")) {
            Map<?, ?> original = (Map<?, ?>) page.get(key);
            List<Map.Entry<?, ?>> entries = new java.util.ArrayList<>(original.entrySet());
            Map<Object, Object> replacement;
            if (sorted) {
                entries.sort(java.util.Comparator.comparing(e -> String.valueOf(e.getKey())));
                replacement = new java.util.LinkedHashMap<>();
            } else {
                java.util.Collections.reverse(entries);
                replacement = new java.util.HashMap<>();
            }
            for (Map.Entry<?, ?> e : entries) {
                replacement.put(e.getKey(), e.getValue());
            }
            page.put(key, replacement);
        }
        return page;
    }


    // ------------------------------------------------------------------ Part 3: US2 on the wire (T019, T019a)

    @Test
    @DisplayName("both zero-row states carry NO `data` key on the wire, but truncated:true and a truncation record")
    void zeroRowStatesCarryNoDataKeyOnTheWire() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("probe_first_row", 65_536, in -> RowCarryingPages.search(1, 70_000));
        // Feature 394: heavy in `summary`, which the advisory-hint shed cannot remove. On an oversized
        // `refinementHints` this page now serves its rows, and this test is about the zero-row states.
        s.register("probe_envelope", 65_536, in -> RowCarryingPages.searchHeavySummary(5, 40, 70_000));

        for (String tool : List.of("probe_first_row", "probe_envelope")) {
            String text = s.callText(tool, Map.of());
            // The exact key token `"data":` — `"dataDefaults":` cannot match it, an emitted `"data":[]` would.
            assertThat(text).as(tool + " wire has no data key").doesNotContain("\"data\":");
            assertThat(text).contains("\"truncated\":true");
            assertThat(text).contains("\"truncation\":");
            assertThat(text).doesNotContain("\"result\":");
        }
        JsonNode firstRow = parse(s.callText("probe_first_row", Map.of()));
        assertThat(firstRow.path("truncation").path("reason").asText()).isEqualTo("first_item_too_large");
        JsonNode envelope = parse(s.callText("probe_envelope", Map.of()));
        assertThat(envelope.path("truncation").path("reason").asText()).isEqualTo("envelope_too_large");
        assertThat(envelope.path("truncation").path("droppedResults").asInt()).isEqualTo(5);
    }

    @Test
    @DisplayName("a genuine zero-hit page is truncated:false with no truncation record — not confusable with a bounded one")
    void zeroHitPageIsNotConfusableWithABoundedOne() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("probe_empty", 65_536, in -> RowCarryingPages.search(0, 10));

        String text = s.callText("probe_empty", Map.of());

        assertThat(text).doesNotContain("\"data\":");
        assertThat(text).contains("\"truncated\":false");
        assertThat(text).doesNotContain("\"truncation\":");
    }

    @Test
    @DisplayName("served-size oracle: final wire bytes <= bound and returnedSize == sizer(final object)")
    void servedSizeOracle() throws Exception {
        // Feature 394 RENAMED the last case, it did not fix it: `envelope-by-hint` still passes under
        // 394 (the oracle is size, and the size holds whether the page is recovered or not), but its
        // name no longer described what it produced -- the shed recovers those five rows. It is now
        // `envelope-by-summary`, weight moved to a key the shed cannot remove, so the case keeps
        // exercising the envelope_too_large branch its name claims.
        record Case(String name, int bound, int rows, int padding, String hint, int summaryBytes) { }
        List<Case> cases = List.of(
                new Case("k-large", 65_536, 100, 800, "x".repeat(64), 0),
                new Case("k-mid", 16_384, 60, 900, "x".repeat(64), 0),
                new Case("k-small", 4_096, 20, 1_500, "x".repeat(64), 0),
                new Case("first-row", 65_536, 1, 70_000, "x".repeat(64), 0),
                new Case("envelope-by-summary", 65_536, 5, 40, "x".repeat(64), 70_000));
        for (Case c : cases) {
            Supplier<Map<String, Object>> page = () -> {
                Map<String, Object> built = RowCarryingPages.search(c.rows(), c.padding(), c.hint());
                if (c.summaryBytes() > 0) {
                    built.put("summary", "s".repeat(c.summaryBytes()));
                }
                return built;
            };
            MaddSeamTestSupport s = new MaddSeamTestSupport();
            s.register("probe_" + c.name(), c.bound(), in -> page.get());
            String text = s.callText("probe_" + c.name(), Map.of());
            JsonNode served = parse(text);
            Object servedObject = new McpResponseTruncator().enforce(
                    MaddSeamTestSupport.descriptor("probe_" + c.name(), c.bound()), page.get());

            assertThat(text.getBytes(StandardCharsets.UTF_8).length).as(c.name() + " wire <= bound")
                    .isLessThanOrEqualTo(c.bound());
            assertThat(served.path("truncation").path("returnedSize").asInt()).as(c.name() + " returnedSize")
                    .isEqualTo(new McpResponseSizer().estimateUtf8Bytes(servedObject));
            assertThat(served.path("truncation").path("returnedSize").asInt()).as(c.name() + " returnedSize == wire bytes")
                    .isEqualTo(text.getBytes(StandardCharsets.UTF_8).length);
        }
    }

    @Test
    @DisplayName("TQ-007: a cached search page read back over a smaller bound is served page-shaped")
    void cachedSearchPageReadBackOverASmallerBoundIsServedPageShaped() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("search_artifacts", 262_144, in -> RowCarryingPages.search(60, 900));
        List<String> ids = RowCarryingPages.ids(RowCarryingPages.rowsOf(RowCarryingPages.search(60, 900)));
        String handle = s.call("search_artifacts", Map.of("deliveryPolicy", "defer")).path("resultHandle").asText();
        assertThat(handle).isNotBlank();

        String text = s.callText("read_cached_result",
                Map.of("resultHandle", handle, "delivery", "full", "maxResponseSize", 16_384));
        JsonNode served = parse(text);

        assertThat(served.has("result")).isFalse();
        assertThat(served.path("truncated").asBoolean()).isTrue();
        List<String> servedIds = new java.util.ArrayList<>();
        served.path("data").forEach(row -> servedIds.add(row.path("id").asText()));
        int k = servedIds.size();
        assertThat(k).isBetween(1, 59);
        assertThat(servedIds).isEqualTo(ids.subList(0, k));
        assertThat(served.path("truncation").path("droppedResults").asInt()).isEqualTo(60 - k);
        assertThat(text.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(16_384);
    }


    // ------------------------------------------------------------------ Part 4: US3 on the wire (T026)

    @Test
    @DisplayName("the wire carries no continuation and no cursor when rows were withheld")
    void wireCarriesNoContinuationAndANullCursor() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("probe_rows", 16_384, in -> RowCarryingPages.search(60, 900));

        String text = s.callText("probe_rows", Map.of());
        JsonNode served = parse(text);

        // Rule 1 strips nulls, so BOTH are absent on the wire — asserted as absence, the exact form.
        assertThat(text).doesNotContain("\"continuation\":");
        assertThat(served.path("pageInfo").has("cursor")).isFalse();
        assertThat(served.path("pageInfo").path("hasMore").asBoolean()).isTrue();
        assertThat(served.path("pageInfo").path("returned").asInt()).isEqualTo(served.path("data").size());
    }

    @Test
    @DisplayName("a last page (hasMore=false) reduced to a prefix reads as incomplete")
    void lastPageReducedToAPrefixReadsAsIncomplete() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("probe_rows", 16_384, in -> {
            Map<String, Object> page = RowCarryingPages.search(60, 900);
            ((Map<String, Object>) page.get("pageInfo")).put("hasMore", false);
            return page;
        });

        String text = s.callText("probe_rows", Map.of());

        assertThat(text).contains("\"hasMore\":true");
        assertThat(text).doesNotContain("\"hasMore\":false");
    }

    @Test
    @DisplayName("a bounded traverse page on the wire: prefix of paths, truncated:true, no result, within bound")
    void boundedTraversePageOnTheWire() throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("traverse", 16_384, in -> RowCarryingPages.traverse(60, 1_200));

        String text = s.callText("traverse", Map.of("deliveryPolicy", "direct"));
        JsonNode served = parse(text);

        assertThat(text.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(16_384);
        assertThat(served.has("result")).isFalse();
        assertThat(served.path("truncated").asBoolean()).isTrue();
        int k = served.path("data").size();
        assertThat(k).isBetween(1, 59);
        assertThat(served.path("data").get(0).path("artifactIds").get(0).asText()).isEqualTo("java.class:com.example.A0");
        assertThat(served.path("truncation").path("droppedResults").asInt()).isEqualTo(60 - k);
        assertThat(served.path("followUpHints").get(0).path("targetTool").asText()).isEqualTo("traverse");
        // traverse's required responseSizeBytes is a fixed point over the payload that embeds it: on a
        // bounded page it must equal the served size, which must equal the wire bytes.
        int wire = text.getBytes(StandardCharsets.UTF_8).length;
        assertThat(served.path("responseSizeBytes").asInt()).isEqualTo(served.path("truncation").path("returnedSize").asInt());
        assertThat(served.path("responseSizeBytes").asInt()).isEqualTo(wire);
    }

    // ------------------------------------------------------------------ helpers

    private static void assertCapture(String name, String tool, int bound,
                                      java.util.function.Function<Map<String, Object>, Object> handler)
            throws Exception {
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register(tool, bound, handler);
        String served = s.callText(tool, Map.of());
        if (WRITE) {
            Path out = Path.of("src/test/resources", CAPTURE_DIR, name + ".txt");
            Files.createDirectories(out.getParent());
            Files.writeString(out, served, StandardCharsets.UTF_8);
            return;
        }
        assertThat(served)
                .as("served bytes for %s must equal the merge-base capture", name)
                .isEqualTo(capture(name));
    }

    static String capture(String name) throws IOException {
        try (InputStream in = BoundedPageServedBytesTest.class.getClassLoader()
                .getResourceAsStream(CAPTURE_DIR + name + ".txt")) {
            if (in == null) {
                throw new IllegalStateException("missing capture " + name + " — record it on the base tree");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static JsonNode parse(String text) throws IOException {
        return McpEntrypointFixture.JSON.readTree(text);
    }
}
