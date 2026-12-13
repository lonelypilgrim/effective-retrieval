package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 191 (FR-013/FR-019/FR-021, T1) — descriptor pins (the 262144 maxResponseSize that makes the
 * MADD threshold 32768 unconditional), the 176 unknown-param rejection seam, input→request mapping
 * (limit stays RAW), and the payload contract: EVERY shape (ok / error) carries the full direct-branch
 * required key set and never the deferred discriminator.
 */
class FindUnreferencedToolTest {

    @Test
    void descriptorPinsTheMaxResponseSizeTo262144() {
        // T1/IMP-1: the MADD threshold reads the STATIC descriptor value — min(262144/2, 32768) =
        // 32768. A regression to a smaller value would silently change deferral behavior.
        assertThat(FindUnreferencedTool.MAX_RESPONSE_SIZE).isEqualTo(262_144);

        PluginToolDescriptor descriptor = new FindUnreferencedTool(
                new io.effective.retrieval.mcp.McpRetrievalFacade(
                        new io.effective.retrieval.core.runtime.service.RetrievalService())).descriptor();
        assertThat(descriptor.maxResponseSize()).isEqualTo(262_144);
        assertThat(descriptor.name()).isEqualTo("find_unreferenced");
        assertThat(descriptor.inputSchemaRef()).isEqualTo("mcp/tools/find_unreferenced.schema.json");
        assertThat(descriptor.outputSchemaRef()).isEqualTo("mcp/tools/find_unreferenced.schema.json");
        assertThat(descriptor.cliEquivalentStatus()).isEqualTo("SUPPORTED");
    }

    @Test
    void unknownParameterIsNotInTheAllowedSet() {
        // Feature 266 (US3): the unknown-parameter rejection moved to the CENTRAL seam (McpServerMain.callTool);
        // the tool's KNOWN_KEYS still pins the allowed set. End-to-end rejection through the gateway is asserted
        // in UnknownParameterSeamTest.
        assertThat(FindUnreferencedTool.KNOWN_KEYS).doesNotContain("modeFilter");
        assertThat(FindUnreferencedTool.KNOWN_KEYS).contains("mode", "deliveryPolicy");
    }

    @Test
    void deliveryPolicyIsAKnownKeyNotARejection() {
        // The MADD policy argument arrives in the same arguments map; a strict reject would break
        // explicit deliveryPolicy=defer (adjudication note).
        FindUnreferencedTool tool = new FindUnreferencedTool(
                new io.effective.retrieval.mcp.McpRetrievalFacade(
                        new io.effective.retrieval.core.runtime.service.RetrievalService()));

        Map<String, Object> payload = tool.handle(Map.of("mode", "orphan", "deliveryPolicy", "auto"));

        assertThat(payload.get("error")).isNull();
        assertThat(payload.get("status")).isEqualTo(FindUnreferencedResult.STATUS_NOT_INDEXED);
    }

    @Test
    void inputMapsToTheSharedRequestWithRawLimit() {
        FindUnreferencedRequest request = FindUnreferencedTool.toRequest(Map.of(
                "mode", "no_incoming", "linkType", "calls", "kind", "java.method",
                "module", "org.x.*", "path", "src/**", "limit", 75, "cursor", "abc"));

        assertThat(request.mode()).isEqualTo("no_incoming");
        assertThat(request.linkType()).isEqualTo("calls");
        assertThat(request.kind()).isEqualTo("java.method");
        assertThat(request.moduleGlob()).isEqualTo("org.x.*");
        assertThat(request.pathGlob()).isEqualTo("src/**");
        assertThat(request.limit()).isEqualTo("75"); // RAW — validated in ONE place (the read model).
        assertThat(request.cursor()).isEqualTo("abc");
    }

    // ===== Feature 207 / I-2: productionOnly reachability + threading + docs =====

    @Test
    void productionOnlyFalseIsNotRejectedAndThreadsToTheRequest() {
        // T014C: the opt-out must be in the EXACT allow-list (else invalid_parameters) AND parsed into the
        // shared request. handle(...) must not 176-reject productionOnly.
        FindUnreferencedTool tool = new FindUnreferencedTool(
                new io.effective.retrieval.mcp.McpRetrievalFacade(
                        new io.effective.retrieval.core.runtime.service.RetrievalService()));

        Map<String, Object> payload = tool.handle(Map.of("mode", "no_test", "productionOnly", false));
        assertThat(payload.get("error")).isNull(); // NOT invalid_parameters.

        FindUnreferencedRequest optOut = FindUnreferencedTool.toRequest(Map.of(
                "mode", "no_test", "productionOnly", false));
        assertThat(optOut.productionOnly()).isEqualTo(Boolean.FALSE);
    }

    @Test
    void productionOnlyDefaultsToNullWhenAbsentAndParsesStringTrue() {
        // Absent → null (the read model resolves null to production-only=true). A "true" string is honored.
        assertThat(FindUnreferencedTool.toRequest(Map.of("mode", "no_test")).productionOnly()).isNull();
        assertThat(FindUnreferencedTool.toRequest(Map.of("mode", "no_test", "productionOnly", "true"))
                .productionOnly()).isEqualTo(Boolean.TRUE);
    }

    @Test
    void productionOnlyMalformedStringResolvesToTheSafeHonestDefaultTrue() {
        // FIX (207 critique): the javadoc promises "any other value resolves to true (the safe default)".
        // Explicit "false" opts out (true→false); explicit "true" keeps the production-only default; a
        // malformed string ("maybe") must NOT silently flip to false — it stays the safe default true
        // (test source excluded).
        assertThat(FindUnreferencedTool.toRequest(Map.of("mode", "no_test", "productionOnly", "false"))
                .productionOnly()).isEqualTo(Boolean.FALSE);
        assertThat(FindUnreferencedTool.toRequest(Map.of("mode", "no_test", "productionOnly", "true"))
                .productionOnly()).isEqualTo(Boolean.TRUE);
        assertThat(FindUnreferencedTool.toRequest(Map.of("mode", "no_test", "productionOnly", "maybe"))
                .productionOnly()).isEqualTo(Boolean.TRUE);
    }

    @Test
    void manualDocumentsProductionOnlyAndItsDefault() {
        // T017: the authoritative docs string (surfaced verbatim by get_tool_docs/ToolDocsService).
        assertThat(FindUnreferencedTool.MANUAL)
                .contains("productionOnly")
                .contains("default true")
                .contains("src/test/");
    }

    @Test
    void everyPayloadShapeCarriesTheFullDirectBranchRequiredKeySet() {
        // FR-021 honesty: ok, error, and not-indexed envelopes all validate against branch 0 of the
        // published oneOf (and never branch 1: status is never the string "deferred").
        FindUnreferencedResult ok = new FindUnreferencedResult(FindUnreferencedResult.STATUS_OK,
                "orphan", "art-1", "graph-1", "FRESH", new LinkedHashMap<>(Map.of("effectiveLimit", 50)),
                1,
                List.of(new FindUnreferencedResult.Entry("java.method:a#m()", "java.method", "m",
                        "a.m.qualified", "root")),
                0, null, "caveat", new FindUnreferencedResult.Provenance(List.of("any"), List.of()),
                false, List.of());
        FindUnreferencedResult invalid = new FindUnreferencedResult(
                FindUnreferencedResult.STATUS_INVALID, "orphan", "art-1", "graph-1", "FRESH",
                new LinkedHashMap<>(), 0, List.of(), 0, null, "caveat",
                new FindUnreferencedResult.Provenance(List.of(), List.of()), false,
                List.of(new Diagnostic("find_unreferenced.invalid_mode", DiagnosticSeverity.WARN,
                        "bad", List.of(), null, List.of(), "fix", "art-1", "find-unreferenced")));

        for (FindUnreferencedResult result : List.of(ok, invalid)) {
            Map<String, Object> payload = FindUnreferencedTool.toPayload(result);
            assertThat(payload.keySet()).contains("generationId", "freshness", "mode", "scopeEcho",
                    "totalMatched", "results", "caveat", "provenance", "diagnostics");
            assertThat(payload.get("status")).isNotEqualTo("deferred");
            assertThat(payload).doesNotContainKey("resultHandle");
        }

        Map<String, Object> okPayload = FindUnreferencedTool.toPayload(ok);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> results = (List<Map<String, Object>>) okPayload.get("results");
        assertThat(results).singleElement().satisfies(entry -> {
            assertThat(entry.get("artifactId")).isEqualTo("java.method:a#m()");
            assertThat(entry.get("kind")).isEqualTo("java.method");
            assertThat(entry.get("name")).isEqualTo("m");
            assertThat(entry.get("qualifiedName")).isEqualTo("a.m.qualified");
            assertThat(entry.get("module")).isEqualTo("root");
        });
        // Conditional keys: absent when not applicable (no null-stuffing).
        assertThat(okPayload).doesNotContainKey("omittedCount");
        assertThat(okPayload).doesNotContainKey("nextCursor");
        assertThat(okPayload).doesNotContainKey("cleanNegative");
    }

    @Test
    void truncatedPayloadCarriesOmittedCountNextCursorAndCleanNegative() {
        FindUnreferencedResult truncated = new FindUnreferencedResult(FindUnreferencedResult.STATUS_OK,
                "no_test", "art-1", "graph-1", "FRESH", new LinkedHashMap<>(), 10,
                List.of(new FindUnreferencedResult.Entry("java.method:a#m()", "java.method", "m",
                        "q", "root")),
                9, "CURSOR_TOKEN", "caveat",
                new FindUnreferencedResult.Provenance(List.of("tests"), List.of()), true, List.of());

        Map<String, Object> payload = FindUnreferencedTool.toPayload(truncated);

        assertThat(payload.get("omittedCount")).isEqualTo(9);
        assertThat(payload.get("nextCursor")).isEqualTo("CURSOR_TOKEN");
        assertThat(payload.get("cleanNegative")).isEqualTo(true);
        assertThat(payload.get("totalMatched")).isEqualTo(10);
    }

    @Test
    void unboundFacadeReturnsTheHonestNotIndexedEnvelopeNeverAnEmptySuccess() {
        // FR-018/175 conventions through the embedded (single-service) facade.
        FindUnreferencedTool tool = new FindUnreferencedTool(
                new io.effective.retrieval.mcp.McpRetrievalFacade(
                        new io.effective.retrieval.core.runtime.service.RetrievalService()));

        Map<String, Object> payload = tool.handle(Map.of("mode", "no_test"));

        assertThat(payload.get("status")).isEqualTo(FindUnreferencedResult.STATUS_NOT_INDEXED);
        assertThat(payload.get("freshness")).isEqualTo("NOT_INDEXED");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        assertThat(diagnostics).singleElement().satisfies(d ->
                assertThat(d.get("code")).isEqualTo("find_unreferenced.not_indexed"));
        assertThat(payload.get("caveat")).isNotNull(); // honesty fields present even on errors.
    }
}
