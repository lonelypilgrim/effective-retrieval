package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofPath;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.render.TraverseRenderer;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 254 (FR-009 / SC-003) — TRUE byte/string-equality goldens for the wire form an agent actually
 * receives on a NON-EMPTY result, pinned against committed pre-feature golden files. Unlike the
 * absence-of-{@code whyNot} assertions elsewhere, these assert exact equality against checked-in bytes, so
 * ANY reordering, spurious null, or stray {@code whyNot} key on a populated payload fails the test:
 *
 * <ul>
 *   <li>(a) a non-empty {@code traverse} JSON payload ({@link TraverseRenderer#toPayload}); and</li>
 *   <li>(b) a found-path {@code explain_related} JSON payload ({@link ExplainRelatedTool#toPayload}).</li>
 * </ul>
 *
 * <p>Both serialize through {@link ResponseJson#toJson} — the SAME compacting transport the MCP server +
 * CLI apply. Goldens were generated from current output, eyeballed for correctness (no {@code whyNot} key;
 * fields in pre-feature order), and committed under {@code src/test/resources/whynot254/}. Regenerate with
 * {@code -Der.regen.golden} (gated; never runs in the suite).
 */
class WhyNotByteIdentityGoldenTest {

    private static final String TRAVERSE_GOLDEN = "/whynot254/traverse-nonempty-golden.json";
    private static final String EXPLAIN_GOLDEN = "/whynot254/explain-related-found-path-golden.json";

    /** A deterministic non-empty (found-path) traverse result — whyNot is null on a populated payload. */
    private static RetrievalService.TraverseResult nonEmptyTraverse() {
        RetrievalService.TraversePath path = new RetrievalService.TraversePath(
                List.of("java.class:a.b.Repo", "java.class:a.b.RepoImpl"),
                List.of("implements"), 1, 1.0);
        return new RetrievalService.TraverseResult("FRESH", List.of(path), false, List.of());
    }

    /** A deterministic found-path explain_related proof trace — whyNot is null on a found-path result. */
    private static ProofTrace foundPathTrace() {
        ProofHop hop = new ProofHop("java.class:a.b.RepoImpl", "implements", "java.class:a.b.Repo",
                "EXACT", null, null, false, List.of("ev-1"));
        Map<String, Integer> mix = new LinkedHashMap<>();
        mix.put("EXACT", 1);
        mix.put("INFERRED", 0);
        mix.put("HEURISTIC", 0);
        mix.put("MANUAL", 0);
        ProofPath path = new ProofPath(List.of(hop), 1, "EXACT", mix, 1.0);
        EvidenceRecord ev = new EvidenceRecord("ev-1", "java.class:a.b.RepoImpl", "src/RepoImpl.java",
                1, 1, "implements Repo", "EXACT", "p", "", null);
        return new ProofTrace("java.class:a.b.RepoImpl", "java.class:a.b.Repo", "generation-1", "FRESH",
                "proof", List.of(path), null, List.of(ev), false, List.of());
    }

    @Test
    void nonEmptyTraversePayloadIsByteIdenticalToPreFeatureGolden() throws Exception {
        Map<String, Object> payload = TraverseRenderer.toPayload(nonEmptyTraverse());
        // Additive contract: a populated payload carries NO whyNot key.
        assertThat(payload).doesNotContainKey("whyNot");
        String served = ResponseJson.toJson(payload);
        assertThat(served).doesNotContain("whyNot");

        if (Boolean.getBoolean("er.regen.golden")) {
            Files.writeString(Path.of("src/test/resources/whynot254/traverse-nonempty-golden.json"), served);
            return;
        }
        String golden = readResource(TRAVERSE_GOLDEN).strip();
        assertThat(served).isEqualTo(golden);
        assertThat(served.getBytes(StandardCharsets.UTF_8))
                .isEqualTo(golden.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void foundPathExplainRelatedPayloadIsByteIdenticalToPreFeatureGolden() throws Exception {
        Map<String, Object> payload = ExplainRelatedTool.toPayload(foundPathTrace());
        // A found-path proof trace has no whyNot block.
        assertThat(payload).doesNotContainKey("whyNot");
        String served = ResponseJson.toJson(payload);
        assertThat(served).doesNotContain("whyNot");

        if (Boolean.getBoolean("er.regen.golden")) {
            Files.writeString(Path.of("src/test/resources/whynot254/explain-related-found-path-golden.json"),
                    served);
            return;
        }
        String golden = readResource(EXPLAIN_GOLDEN).strip();
        assertThat(served).isEqualTo(golden);
        assertThat(served.getBytes(StandardCharsets.UTF_8))
                .isEqualTo(golden.getBytes(StandardCharsets.UTF_8));
    }

    private String readResource(String path) throws Exception {
        try (InputStream in = getClass().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("missing golden resource " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
