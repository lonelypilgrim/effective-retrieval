package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import io.effective.retrieval.mcp.tools.FindUnreferencedTool;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 191 — two MCP-side honesty seams: (1) the 175 binding-verdict adapter (an unbound facade
 * with a runtime factory and ZERO on-disk candidates REPLACES the generic
 * {@code find_unreferenced.not_indexed} diagnostic with the honest genuine-not-indexed verdict naming
 * {@code index_project}); (2) the served-payload byte path ({@code ResponseJson.toJson} over the
 * shared {@code toPayload} mapping is deterministic and matches the published direct-branch shape,
 * including diagnostic objects — the 149/188 served-bytes discipline).
 */
class FindUnreferencedBindingAndBytesTest {

    @Test
    void unboundFacadeWithZeroCandidatesGetsTheGenuineNotIndexedBindingVerdict() {
        McpRetrievalFacade facade =
                McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.withPlugins(List.of()));
        facade.setAutoBindEnvForTest(() -> null);
        facade.setAutoBindCandidatesForTest(List::of); // zero on-disk projects.

        FindUnreferencedResult result = facade.findUnreferenced(
                new FindUnreferencedRequest("orphan", null, null, null, null, null, null, null));

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_NOT_INDEXED);
        // 175 conventions: the generic find_unreferenced.not_indexed is REPLACED by the binding
        // verdict (index.not_indexed) naming the remediation.
        assertThat(result.diagnostics()).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("index.not_indexed");
            assertThat(d.recommendedAction()).contains("index_project");
        });
    }

    @Test
    void embeddedFacadeWithoutAFactoryKeepsTheToolLevelNotIndexedDiagnostic() {
        // NONE branch: embedded/single-service mode has no on-disk project set to diagnose — the
        // generic envelope is preserved unchanged (no fabricated binding verdict).
        McpRetrievalFacade facade = new McpRetrievalFacade(new RetrievalService());

        FindUnreferencedResult result = facade.findUnreferenced(
                new FindUnreferencedRequest("orphan", null, null, null, null, null, null, null));

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_NOT_INDEXED);
        assertThat(result.diagnostics()).singleElement().satisfies(d ->
                assertThat(d.code()).isEqualTo("find_unreferenced.not_indexed"));
    }

    @Test
    void servedPayloadBytesAreDeterministicAcrossRepeatedMapping() {
        FindUnreferencedResult result = new FindUnreferencedResult(FindUnreferencedResult.STATUS_OK,
                "no_incoming", "art-1", "graph-1", "FRESH", scopeEcho(), 3,
                List.of(new FindUnreferencedResult.Entry("java.method:a#m()", "java.method", "m",
                                "q.a#m", "root"),
                        new FindUnreferencedResult.Entry("java.method:b#m()", "java.method", "m2",
                                "q.b#m", "root")),
                1, "CURSOR", "caveat",
                new FindUnreferencedResult.Provenance(List.of("calls"), List.of("java-source")),
                false,
                List.of(new Diagnostic("find_unreferenced.kind_not_coverable",
                        io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN, "msg",
                        List.of(), null, List.of(), "act", "art-1", "find-unreferenced")));

        String first = ResponseJson.toJson(FindUnreferencedTool.toPayload(result));
        String second = ResponseJson.toJson(FindUnreferencedTool.toPayload(result));

        assertThat(second).isEqualTo(first);
        // Key order is the published insertion order (188: no per-JVM map-order surprises).
        assertThat(first).containsSubsequence("\"status\"", "\"generationId\"", "\"freshness\"",
                "\"mode\"", "\"scopeEcho\"", "\"totalMatched\"", "\"results\"", "\"omittedCount\"",
                "\"nextCursor\"", "\"caveat\"", "\"provenance\"", "\"diagnostics\"");
        // The diagnostic objects serialize the 4 published keys, not the full core record.
        assertThat(first).contains("\"code\":\"find_unreferenced.kind_not_coverable\"")
                .contains("\"severity\":\"WARN\"")
                .contains("\"recommendedAction\":\"act\"");
    }

    private static Map<String, Object> scopeEcho() {
        Map<String, Object> echo = new LinkedHashMap<>();
        echo.put("linkType", null);
        echo.put("kind", null);
        echo.put("module", null);
        echo.put("path", null);
        echo.put("effectiveLimit", 50);
        return echo;
    }
}
