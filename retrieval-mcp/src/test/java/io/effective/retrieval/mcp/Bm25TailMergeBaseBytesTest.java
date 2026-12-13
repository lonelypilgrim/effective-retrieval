package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 508 (SC-002, FR-006, T001): every panel request served with the control off equals the bytes the
 * merge base served for it.
 *
 * <p>The bytes in {@code src/test/resources/bm25tail508/} were captured by running THIS class against the
 * merge base's production code ({@code 9d27ec3b2}) with {@code -Der508.capture=<dir>}, so none is
 * hand-written. The recipe is {@code specs/508-multi-token-bm25-tail/measurement/capture508.sh}.
 *
 * <p>Feature 515 changed one string in {@code single-token.json}: the no-exact-match pointer's
 * {@code expectedEffect} now names both near-miss lists. Feature 516 (T015) re-captured the two marked pages
 * with the same switch and kept only its delta: {@code single-token.json}'s summary suffix and its confidence
 * over the request-matched rows ({@code EXACT 5} to {@code EXACT 4} plus {@code excludedGraphRows: 1}, the one
 * GRAPH row), and {@code no-new-row.json}'s summary suffix. Every other byte is still the 508 capture.
 */
class Bm25TailMergeBaseBytesTest {

    @TempDir
    Path projectRoot;

    @Test
    void everyControlOffPanelRequestEqualsTheMergeBaseBytes() throws Exception {
        MaddSeamTestSupport seam = Bm25TailFixture.seam(projectRoot);
        String capture = System.getProperty("er508.capture");
        for (Map.Entry<String, Map<String, Object>> e : Bm25TailFixture.panel().entrySet()) {
            String served = seam.callText("search_artifacts", e.getValue());
            if (capture != null) {
                Path dir = Files.createDirectories(Path.of(capture));
                Files.writeString(dir.resolve(e.getKey() + ".json"), served, StandardCharsets.UTF_8);
                continue;
            }
            assertThat(served).as(e.getKey()).isEqualTo(mergeBase(e.getKey()));
        }
    }

    static String mergeBase(String name) throws Exception {
        try (InputStream in = Bm25TailMergeBaseBytesTest.class.getResourceAsStream("/bm25tail508/" + name + ".json")) {
            assertThat(in).as("captured merge-base bytes for %s", name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
