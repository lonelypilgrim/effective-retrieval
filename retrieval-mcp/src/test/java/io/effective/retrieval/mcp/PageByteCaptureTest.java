package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 398 (T029, FR-013) — capture the served RETRIEVAL PAGE bytes for a fixed set of
 * well-formed requests, so the same capture can be taken on a {@code master} worktree and compared.
 *
 * <p>FR-013 is about pages, not about schema documents: the schema documents DO change — that is the
 * edit — and {@code ToolDocsService} serves those separately. Writing the capture to a file rather
 * than asserting an in-tree golden is what lets the comparison be made against a tree that does not
 * contain this feature.
 */
class PageByteCaptureTest {

    @TempDir
    static Path tempDir;

    @Test
    void captureServedPages() throws Exception {
        SchemaConformanceFixture fixture = SchemaConformanceFixture.boundTo(tempDir.resolve("fx"));
        String artifactId = fixture.anArtifactId();

        Map<String, Map<String, Object>> requests = new LinkedHashMap<>();
        requests.put("search_artifacts:rows", Map.of("query", "Greeter"));
        requests.put("search_artifacts:zero", Map.of("query", "zzzzNoSuchSymbolZzzz"));
        requests.put("search_artifacts:grouped", Map.of("query", "Greeter", "groupBy", "file"));
        requests.put("structural_search:rows", Map.of("match", Map.of("kind", "java.class")));
        requests.put("traverse:rows", Map.of("fromArtifactId", artifactId));
        requests.put("resolve_symbol:rows", Map.of("name", "Greeter"));
        requests.put("impact:rows", Map.of("artifactId", artifactId));
        requests.put("search_source:rows",
                Map.of("query", "greet", "projectRoot", fixture.root().toString()));

        StringBuilder capture = new StringBuilder();
        for (Map.Entry<String, Map<String, Object>> e : requests.entrySet()) {
            String tool = e.getKey().substring(0, e.getKey().indexOf(':'));
            String json = ResponseJson.toJson(fixture.invoke(tool, e.getValue()));
            // generationId is a fresh UUID per call on some tools; it is nondeterministic by
            // contract and is normalised out rather than being allowed to defeat the comparison.
            json = json.replaceAll("\"generationId\":\"[^\"]*\"", "\"generationId\":\"<gen>\"");
            capture.append(e.getKey()).append('\t').append(json.length()).append('\t')
                    .append(json).append('\n');
        }
        // Default under target/ so an ordinary `clean verify` never writes into the working
        // tree; -DpageCapture.out sends it elsewhere for the base-vs-head comparison.
        Path out = Path.of(System.getProperty("pageCapture.out", "target/page-capture.tsv"));
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.writeString(out, capture.toString());
        System.out.println("wrote page capture to " + out.toAbsolutePath());
        assertThat(capture.length()).isGreaterThan(0);
    }

}
