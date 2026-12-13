package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 507 final diff gate (Opus, Important): {@link HonestNegativeDelta} must never normalise the served
 * side, or every frozen pin threaded through it would stop seeing a regression in the served path's own
 * compaction.
 */
@SuppressWarnings("unchecked")
class HonestNegativeDeltaTest {

    private static Map<String, Object> page(boolean fired) {
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("generationId", "gen-507");
        page.put("tokenizationMode", "identifier");
        if (fired) {
            page.put(HonestNegativeDelta.KEY, true);
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("tool", "resolve_symbol");
            patch.put("name", "orderExportV2Action");
            Map<String, Object> hint = new LinkedHashMap<>();
            hint.put("reason", HonestNegativeDelta.HINT);
            hint.put("suggestedPatch", patch);
            hint.put("expectedEffect", "resolve_symbol on this name returns nearMisses.");
            page.put("refinementHints", List.of(hint));
        }
        page.put("summary", "0 ranked result(s)" + (fired ? HonestNegativeDelta.SUMMARY_SUFFIX : ""));
        return page;
    }

    /** Feature 516: a marked page with two BM25 HEURISTIC rows and one GRAPH EXACT row, as served. */
    private static Map<String, Object> markedWithGraph(boolean disclosed) {
        Map<String, Object> page = page(true);
        page.put("summary", "3 ranked result(s)" + HonestNegativeDelta.SUMMARY_SUFFIX);
        page.put("data", List.of(row("A", "BM25", null), row("B", "BM25", null), row("C", "GRAPH", "EXACT")));
        page.put("dataDefaults", Map.of("confidence", "HEURISTIC"));
        Map<String, Object> confidence = new LinkedHashMap<>();
        confidence.put("highest", "HEURISTIC");
        confidence.put("lowest", "HEURISTIC");
        confidence.put("countsByBand", Map.of("HEURISTIC", 2));
        if (disclosed) {
            confidence.put("excludedGraphRows", 1);
        }
        page.put("responseConfidence", confidence);
        return page;
    }

    private static Map<String, Object> row(String name, String phase, String band) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("matchPhase", phase);
        if (band != null) {
            row.put("confidence", band);
        }
        return row;
    }

    @Test
    void aWellFormedDeltaStripsToThePreFeatureBytes() {
        String served = ResponseJson.toJson(page(true));
        assertThat(HonestNegativeDelta.fires(served)).isTrue();
        assertThat(HonestNegativeDelta.strip(served)).isEqualTo(ResponseJson.toJson(page(false)));
    }

    @Test
    void aPageWithoutTheDeltaComesBackByteForByteEvenWhenItIsNotCompact() {
        // An emitted empty value and a space ResponseJson would never write: the pin must see them.
        String served = "{\"generationId\":\"gen-507\", \"rows\":[],\"summary\":\"\"}";
        assertThat(HonestNegativeDelta.strip(served)).isSameAs(served);
    }

    @Test
    void aFiredPageKeepsEveryNon507ByteOrIsRefused() {
        String compact = ResponseJson.toJson(page(true));
        // An emitted empty value: plain Jackson round-trips it, so the strip keeps it and the pin still sees it.
        String withEmpty = compact.replace("\"summary\"", "\"emptied\":[],\"summary\"");
        assertThat(withEmpty).as("sabotage applied").isNotEqualTo(compact);
        assertThat(HonestNegativeDelta.strip(withEmpty)).contains("\"emptied\":[]")
                .isNotEqualTo(ResponseJson.toJson(page(false)));
        // A byte neither serializer writes: refused rather than normalised away.
        String spaced = compact.replace("\"summary\":", "\"summary\": ");
        assertThat(spaced).as("sabotage applied").isNotEqualTo(compact);
        assertThatThrownBy(() -> HonestNegativeDelta.strip(spaced)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("fixed point");
    }

    @Test
    void theTreeFormRemovesOnlyTheDelta() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode fired = mapper.readTree(ResponseJson.toJson(page(true)));
        com.fasterxml.jackson.databind.node.ObjectNode withEmpty = fired.deepCopy();
        withEmpty.putArray("emptied");
        assertThat(HonestNegativeDelta.strip(withEmpty).has("emptied")).as("not re-compacted").isTrue();
        assertThat(HonestNegativeDelta.strip(fired)).isEqualTo(mapper.readTree(ResponseJson.toJson(page(false))));
    }

    @Test
    void the516DeltaStripsTheSuffixAndRestoresTheAllRowsConfidence() throws Exception {
        Map<String, Object> expected = markedWithGraph(false);
        expected.remove(HonestNegativeDelta.KEY);
        expected.remove("refinementHints");
        expected.put("summary", "3 ranked result(s)");
        Map<String, Object> allRows = new LinkedHashMap<>();
        allRows.put("highest", "EXACT");
        allRows.put("lowest", "HEURISTIC");
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("EXACT", 1);
        counts.put("HEURISTIC", 2);
        allRows.put("countsByBand", counts);
        expected.put("responseConfidence", allRows);
        String served = ResponseJson.toJson(markedWithGraph(true));

        assertThat(HonestNegativeDelta.strip(served)).isEqualTo(ResponseJson.toJson(expected));
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        assertThat(HonestNegativeDelta.strip(mapper.readTree(served)))
                .isEqualTo(mapper.readTree(ResponseJson.toJson(expected)));
    }

    @Test
    void a516ByteOutOfPlaceIsRefused() {
        Map<String, Object> unsuffixed = page(true);
        unsuffixed.put("summary", "0 ranked result(s)");
        Map<String, Object> strayed = page(false);
        strayed.put("summary", "0 ranked result(s)" + HonestNegativeDelta.SUMMARY_SUFFIX);
        Map<String, Object> unmarkedCount = markedWithGraph(true);
        unmarkedCount.remove(HonestNegativeDelta.KEY);
        unmarkedCount.remove("refinementHints");
        unmarkedCount.put("summary", "3 ranked result(s)");
        Map<String, Object> wrongSum = markedWithGraph(true);
        ((Map<String, Object>) wrongSum.get("responseConfidence")).put("excludedGraphRows", 2);
        Map<String, Object> notLast = markedWithGraph(true);
        Map<String, Object> reordered = new LinkedHashMap<>();
        reordered.put("excludedGraphRows", 1);
        reordered.putAll((Map<String, Object>) notLast.get("responseConfidence"));
        notLast.put("responseConfidence", reordered);

        assertThatThrownBy(() -> HonestNegativeDelta.strip(ResponseJson.toJson(unsuffixed)))
                .isInstanceOf(AssertionError.class).hasMessageContaining("suffix");
        assertThatThrownBy(() -> HonestNegativeDelta.strip(ResponseJson.toJson(strayed)))
                .isInstanceOf(AssertionError.class).hasMessageContaining("suffix");
        assertThatThrownBy(() -> HonestNegativeDelta.strip(ResponseJson.toJson(unmarkedCount)))
                .isInstanceOf(AssertionError.class).hasMessageContaining("unmarked");
        assertThatThrownBy(() -> HonestNegativeDelta.strip(ResponseJson.toJson(wrongSum)))
                .isInstanceOf(AssertionError.class).hasMessageContaining("row count");
        assertThatThrownBy(() -> HonestNegativeDelta.strip(ResponseJson.toJson(notLast)))
                .isInstanceOf(AssertionError.class).hasMessageContaining("last");
    }

    @Test
    void aWrongBasisWithTheRightTotalIsRefused() {
        // Final diff gate r1 (Opus, Important 2): the count and the sum are right, but the basis is not the
        // non-GRAPH rows' confidence (row B is EXACT, so the request-matched basis is EXACT 1 + HEURISTIC 1).
        Map<String, Object> page = markedWithGraph(true);
        page.put("data", List.of(row("A", "BM25", null), row("B", "BM25", "EXACT"), row("C", "GRAPH", "EXACT")));
        Map<String, Object> highestWrong = markedWithGraph(true);
        ((Map<String, Object>) highestWrong.get("responseConfidence")).put("highest", "EXACT");

        assertThatThrownBy(() -> HonestNegativeDelta.strip(ResponseJson.toJson(page)))
                .isInstanceOf(AssertionError.class).hasMessageContaining("served basis");
        assertThatThrownBy(() -> HonestNegativeDelta.strip(ResponseJson.toJson(highestWrong)))
                .isInstanceOf(AssertionError.class).hasMessageContaining("served basis");
    }

    @Test
    void theTextFormsStripTheSuffixOnlyOnAMarkedResponse() {
        String marked = "2 ranked result(s)" + HonestNegativeDelta.SUMMARY_SUFFIX + "\n"
                + "Confidence: highest=HEURISTIC, lowest=HEURISTIC, counts={HEURISTIC=2}\n"
                + "Grounding: none\n  checkedTokens=[x]\n" + HonestNegativeDelta.CLI_LINE + "\n";
        assertThat(HonestNegativeDelta.stripCliText(marked)).isEqualTo("2 ranked result(s)\n"
                + "Confidence: highest=HEURISTIC, lowest=HEURISTIC, counts={HEURISTIC=2}\n"
                + "Grounding: none\n  checkedTokens=[x]\n");
        assertThatThrownBy(() -> HonestNegativeDelta.stripCliText(marked.replace(HonestNegativeDelta.SUMMARY_SUFFIX, "")))
                .isInstanceOf(AssertionError.class).hasMessageContaining("suffix");
        assertThatThrownBy(() -> HonestNegativeDelta.stripCliText(marked.replace("counts={HEURISTIC=2}",
                "counts={HEURISTIC=2}, excludedGraphRows=1"))).isInstanceOf(AssertionError.class)
                .hasMessageContaining("excludedGraphRows");

        String dump = "generationId=g\nsummary=0 ranked result(s)" + HonestNegativeDelta.SUMMARY_SUFFIX + "\n";
        assertThat(HonestNegativeDelta.stripFlatHintLines(dump, true)).isEqualTo("generationId=g\nsummary=0 ranked result(s)\n");
        assertThatThrownBy(() -> HonestNegativeDelta.stripFlatHintLines(dump)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("marked=false");
        assertThatThrownBy(() -> HonestNegativeDelta.stripFlatHintLines("summary=0 ranked result(s)\n", true))
                .isInstanceOf(AssertionError.class).hasMessageContaining("marked=true");
    }
}
