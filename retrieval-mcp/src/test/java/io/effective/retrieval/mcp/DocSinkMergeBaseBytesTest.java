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
 * Feature 506 (SC-002, FR-009, T001): every panel request served with the control off equals the bytes the
 * merge base served for it.
 *
 * <p>The bytes in {@code src/test/resources/docsink506/} were captured by running THIS class against the
 * merge base's production code ({@code a1bac2585}) with {@code -Der506.capture=<dir>}, so none is
 * hand-written. The recipe is {@code specs/506-doc-sink-below-code/measurement/capture506.sh}.
 */
class DocSinkMergeBaseBytesTest {

    @TempDir
    Path projectRoot;

    @Test
    void everyControlOffPanelRequestEqualsTheMergeBaseBytes() throws Exception {
        MaddSeamTestSupport seam = DocSinkFixture.seam(projectRoot);
        String capture = System.getProperty("er506.capture");
        for (Map.Entry<String, Map<String, Object>> e : DocSinkFixture.panel().entrySet()) {
            String served = seam.callText("search_artifacts", e.getValue());
            if (capture != null) {
                Path dir = Files.createDirectories(Path.of(capture));
                Files.writeString(dir.resolve(e.getKey() + ".json"), served, StandardCharsets.UTF_8);
                continue;
            }
            // Feature 507 (T013): compared through HonestNegativeDelta, never re-captured.
            assertThat(HonestNegativeDelta.strip(served)).as(e.getKey()).isEqualTo(mergeBase(e.getKey()));
        }
        MaddSeamTestSupport anchor = DocSinkFixture.anchorSeam(Files.createDirectories(projectRoot.resolve("anchor")));
        for (Map.Entry<String, Map<String, Object>> e : DocSinkFixture.anchorPanel().entrySet()) {
            String served = anchor.callText("search_artifacts", e.getValue());
            String name = "anchor-" + e.getKey();
            if (capture != null) {
                Files.writeString(Path.of(capture).resolve(name + ".json"), served, StandardCharsets.UTF_8);
                continue;
            }
            assertThat(HonestNegativeDelta.strip(served)).as(name).isEqualTo(mergeBase(name));
        }
    }

    static String mergeBase(String name) throws Exception {
        try (InputStream in = DocSinkMergeBaseBytesTest.class.getResourceAsStream("/docsink506/" + name + ".json")) {
            assertThat(in).as("captured merge-base bytes for %s", name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
