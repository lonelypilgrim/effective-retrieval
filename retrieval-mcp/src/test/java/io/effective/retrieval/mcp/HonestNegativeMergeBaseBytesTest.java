package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 507 (SC-002, FR-007, US3): every panel request the marker does not fire on equals the bytes the merge
 * base served for it, and every request it fires on equals them once {@code noExactMatch} and the
 * {@code search.no_exact_match} hint are removed.
 *
 * <p>The bytes in {@code src/test/resources/negative507/} were captured by running THIS class against the merge
 * base's production code ({@code b4e877c47}) with {@code -Der507.capture=<dir>}, so none is hand-written. The
 * recipe is {@code specs/507-honest-negative-marker/measurement/capture507.sh}.
 *
 * <p>Feature 515 widened {@link #strip} by one key, {@code tokenNearMisses}, which a firing resolve may now carry.
 */
class HonestNegativeMergeBaseBytesTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final String KEY = "noExactMatch";
    static final String HINT = "search.no_exact_match";

    @TempDir
    Path projectRoot;

    @Test
    void everyPanelRequestEqualsTheMergeBaseBytesOnceTheMarkerIsRemoved() throws Exception {
        MaddSeamTestSupport seam = HonestNegativeFixture.seam(projectRoot);
        String capture = System.getProperty("er507.capture");
        int fired = 0;
        int silent = 0;
        for (Map.Entry<String, Map<String, Object>> e : HonestNegativeFixture.searchPanel().entrySet()) {
            String served = seam.callText("search_artifacts", e.getValue());
            if (capture != null) {
                write(capture, e.getKey(), served);
                continue;
            }
            if (compare(e.getKey(), served)) {
                fired++;
            } else {
                silent++;
            }
        }
        for (Map.Entry<String, Map<String, Object>> e : HonestNegativeFixture.resolvePanel().entrySet()) {
            String name = "resolve-" + e.getKey();
            String served = seam.callText("resolve_symbol", e.getValue());
            if (capture != null) {
                write(capture, name, served);
                continue;
            }
            if (compare(name, served)) {
                fired++;
            } else {
                silent++;
            }
        }
        if (capture == null) {
            // Both halves of the rule are exercised: a panel where nothing fires would green the identity
            // half vacuously, and one where everything fires would never test raw byte equality.
            assertThat(fired).as("firing panel requests").isEqualTo(16);
            assertThat(silent).as("silent panel requests").isEqualTo(11);
        }
    }

    /** Returns whether the marker fired on {@code served}; asserts the identity rule either way. */
    private static boolean compare(String name, String served) throws Exception {
        String base = mergeBase(name);
        JsonNode tree = JSON.readTree(served);
        if (!tree.has(KEY)) {
            assertThat(served).as("%s: a silent response is byte-identical to the merge base", name)
                    .isEqualTo(base);
            assertThat(hintCount(tree)).as("%s: no hint without the marker", name).isZero();
            return false;
        }
        assertThat(served).as("%s: the marker fired, so the bytes differ", name).isNotEqualTo(base);
        assertThat(JSON.writeValueAsString(strip(tree, name.startsWith("resolve-"))))
                .as("%s: equal once the marker is removed", name)
                .isEqualTo(JSON.writeValueAsString(JSON.readTree(base)));
        return true;
    }

    /** One merge-base capture, parsed. */
    static JsonNode capturedJson(String name) throws Exception {
        try (java.io.InputStream in = HonestNegativeMergeBaseBytesTest.class.getResourceAsStream(
                "/negative507/" + name + ".json")) {
            assertThat(in).as(name).isNotNull();
            return JSON.readTree(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    /**
     * Removes the key and every {@code search.no_exact_match} hint, keeping every other key in order. Feature 515
     * adds {@code tokenNearMisses} beside the marker on a firing resolve; on a resolve reply it is removed too
     * (515 SC-002 rule 2), since these captures predate both features. A search page never carries it (FR-008),
     * so there it is kept and would fail the comparison (diff gate O4).
     */
    static JsonNode strip(JsonNode served, boolean resolveReply) {
        ObjectNode copy = served.deepCopy();
        copy.remove(KEY);
        // Feature 516 (T015): a marked search page's summary carries the suffix; it is validated, then removed.
        String summary = served.path("summary").asText("");
        boolean suffixed = summary.endsWith(HonestNegativeDelta.SUMMARY_SUFFIX);
        if (!resolveReply && suffixed != served.has(KEY)) {
            throw new AssertionError("516: the summary suffix must exist iff noExactMatch does: " + summary);
        }
        if (suffixed) {
            copy.put("summary", summary.substring(0, summary.length() - HonestNegativeDelta.SUMMARY_SUFFIX.length()));
        }
        if (served.path("responseConfidence").has("excludedGraphRows")) {
            throw new AssertionError("516: a 507 capture page now carries excludedGraphRows; compare it through "
                    + "HonestNegativeDelta.strip, which restores the all-rows confidence");
        }
        if (resolveReply) {
            copy.remove("tokenNearMisses");
        }
        if (copy.get("refinementHints") instanceof ArrayNode hints) {
            for (int i = hints.size() - 1; i >= 0; i--) {
                if (HINT.equals(hints.get(i).path("reason").asText())) {
                    hints.remove(i);
                }
            }
        }
        return copy;
    }

    static int hintCount(JsonNode served) {
        int n = 0;
        for (JsonNode hint : served.path("refinementHints")) {
            if (HINT.equals(hint.path("reason").asText())) {
                n++;
            }
        }
        return n;
    }

    private static void write(String capture, String name, String served) throws Exception {
        Path dir = Files.createDirectories(Path.of(capture));
        Files.writeString(dir.resolve(name + ".json"), served, StandardCharsets.UTF_8);
    }

    static String mergeBase(String name) throws Exception {
        try (InputStream in = HonestNegativeMergeBaseBytesTest.class.getResourceAsStream(
                "/negative507/" + name + ".json")) {
            assertThat(in).as("captured merge-base bytes for %s", name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
