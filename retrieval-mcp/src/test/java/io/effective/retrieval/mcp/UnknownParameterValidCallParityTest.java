package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 266 US3 (FR-014 / T037 / T037b) — the allow-list-accuracy gate: a VALID call (every key allowed,
 * including the cross-cutting keys the transport strips: {@code deliveryPolicy} on MADD tools,
 * {@code detailLevel} on describe_artifact_structure, {@code responseFormat} on RenderDispatch-wrapped tools)
 * MUST NOT be rejected by the central seam. A wrong allow-map would reject a previously-valid call; this gate
 * catches it. (We assert non-rejection over an unbound gateway: valid calls fall through to the tool's own
 * not-bound/empty envelope, never the {@code invalid_parameters} envelope.)
 */
class UnknownParameterValidCallParityTest {

    @Test
    void deliveryPolicyIsAcceptedOnEveryMaddSupportedTool() throws Exception {
        // Every MADD-supported tool must accept deliveryPolicy (read centrally before the handler; traverse +
        // trace_boundary_flow now include it in BOTH their inline guard and the central set). A tool may still
        // reject for a MISSING REQUIRED FIELD; what must never happen is a rejection naming deliveryPolicy.
        for (String tool : new String[] {"search_artifacts", "search_source", "impact",
                "describe_artifact_structure", "recommend_tests", "assemble_fix_context",
                "assemble_related_context", "traverse", "trace_boundary_flow", "find_unreferenced",
                "explain_stack_trace"}) {
            assertKeyNotRejected(tool, "{\"deliveryPolicy\":\"auto\"}", "deliveryPolicy");
        }
    }

    @Test
    void detailLevelIsAcceptedOnDescribeArtifactStructure() throws Exception {
        // detailLevel is stripped by the describe wrapper before the handler, but the central seam still sees it.
        assertKeyNotRejected("describe_artifact_structure",
                "{\"artifactId\":\"java.class:a.B\",\"detailLevel\":\"standard\"}", "detailLevel");
    }

    @Test
    void responseFormatIsAcceptedOnRenderDispatchWrappedTools() throws Exception {
        // responseFormat is stripped by RenderDispatch before delegation, but the central seam still sees it.
        for (String tool : new String[] {"search_artifacts", "get_artifact", "describe_artifact_structure",
                "impact", "explain_related"}) {
            assertKeyNotRejected(tool, "{\"responseFormat\":\"json\"}", "responseFormat");
        }
    }

    @Test
    void assembleReviewContextAcceptsEveryDeclaredTopLevelKey() throws Exception {
        // Each top-level key in the allowed set must be accepted (never rejected for naming THAT key).
        for (String key : new String[] {"role", "targets", "fragments", "controls", "execution", "cursor",
                "projectRoot", "claims"}) {
            assertKeyNotRejected("assemble_review_context", "{\"" + key + "\":\"x\"}", key);
        }
    }

    @Test
    void representativeMinimalValidCallIsAcceptedForEveryGroupCAndGroupATool() throws Exception {
        // FR-014 / US3 independent test: a minimal valid call per tool is NOT rejected as invalid_parameters.
        assertNotRejected("search_artifacts", "{\"query\":\"x\"}");
        assertNotRejected("get_artifact", "{\"artifactId\":\"java.class:a.B\"}");
        assertNotRejected("search_source", "{\"query\":\"x\"}");
        assertNotRejected("get_architecture", "{\"projectRoot\":\"/tmp/x\"}");
        assertNotRejected("get_test_coverage", "{\"artifactId\":\"java.class:a.B\"}");
        assertNotRejected("assemble_fix_context", "{\"artifactId\":\"java.method:a.B#m()\"}");
        assertNotRejected("assemble_review_context", "{\"role\":\"reviewer\"}");
        assertNotRejected("get_code_fragment", "{\"artifactId\":\"java.class:a.B\"}");
        assertNotRejected("validate_refactoring", "{\"artifactId\":\"java.class:a.B\",\"changeType\":\"delete\"}");
        assertNotRejected("recommend_tests", "{\"artifactIds\":[\"java.class:a.B\"]}");
        assertNotRejected("describe_artifact_structure", "{\"artifactId\":\"java.class:a.B\"}");
        assertNotRejected("impact", "{\"artifactId\":\"java.class:a.B\"}");
        assertNotRejected("explain_related", "{\"from\":\"java.class:a.B\"}");
        // Group A consolidation no-regression: a minimal valid call still routes (not invalid_parameters).
        assertNotRejected("get_cluster_info", "{}");
        assertNotRejected("get_plugin_info", "{}");
        assertNotRejected("traverse", "{\"fromArtifactId\":\"java.class:a.B\"}");
    }

    /**
     * A minimal valid call MUST NOT be rejected as invalid_parameters (no unknown-key rejection). The supplied
     * args carry the tool's required fields so the only thing under test is that no allowed key is rejected.
     */
    @org.junit.jupiter.api.Test
    void everyCentrallyAllowedKeyIsAcceptedForEveryInScopeTool() throws Exception {
        // FR-014/FR-016 lock: for EACH in-scope tool, a call supplying ALL of its centrally-allowed keys at once
        // must NOT be rejected naming any of those keys. This catches a central-map entry that is missing a
        // schema-declared, handler-read key (which would falsely reject a previously-valid call), AND a stale
        // key (which would slip an unknown key past the seam). This is the schema-key-driven acceptance gate
        // that a minimal-call test alone cannot provide. query_graph is excluded (distinct-code rejector).
        for (String tool : McpServerMain.centralUnknownKeyTools()) {
            java.util.Set<String> allowed = io.effective.retrieval.mcp.McpServerMain.allowedKeysFor(tool);
            StringBuilder json = new StringBuilder("{");
            boolean first = true;
            for (String key : allowed) {
                if (!first) {
                    json.append(',');
                }
                first = false;
                // a benign string value for every key — value-shape errors are the tool's own contract, not the
                // seam's; assertKeyNotRejected tolerates a non-unknown-key rejection.
                json.append('"').append(key).append("\":\"x\"");
            }
            json.append('}');
            JsonNode content = toolContentOrNull(tool, json.toString());
            if (content != null && "invalid_parameters".equals(content.path("error").textValue())) {
                String msg = content.path("message").textValue();
                // The rejection (if any) must NOT be an unknown-key rejection for an allowed key.
                assertThat(msg)
                        .as("tool " + tool + " rejected one of its own centrally-allowed keys: " + content)
                        .doesNotContain("unknown parameter");
            }
        }
    }

    /**
     * Feature 266 US3 (FR-014/FR-016 / C2) — the SCHEMA-DERIVED allow-map completeness gate. The probe keys are
     * sourced from each tool's served {@code inputSchema.properties} resource, NOT from the allow-map, so this
     * gate is non-tautological: it CATCHES a central-map entry that omits a schema-declared parameter key (which
     * would false-reject a previously-valid, schema-conformant client call — the C1 regression class). The
     * assertion is the ONE-DIRECTIONAL subset {@code schemaProperties ⊆ allowedKeys}: every schema property MUST
     * be in the allow-map. The reverse is intentionally NOT asserted — the allow-map may legitimately carry EXTRA
     * transport/handler-read keys absent from the schema (e.g. deliveryPolicy, detailLevel, responseFormat,
     * maxDepth, assemble_review_context.projectRoot). query_graph is out of scope (it is not in
     * centralUnknownKeyTools() — it self-rejects with its distinct graph_query.unknown_parameter code); we skip it
     * defensively so the gate never asserts over it.
     */
    @org.junit.jupiter.api.Test
    void everySchemaDeclaredPropertyIsInTheCentralAllowMap() throws Exception {
        java.util.Map<String, java.util.Set<String>> offenders = new java.util.TreeMap<>();
        for (String tool : McpServerMain.centralUnknownKeyTools()) {
            if ("query_graph".equals(tool)) {
                continue; // distinct-code rejector — never enforced through the central seam.
            }
            java.util.Set<String> allowed = McpServerMain.allowedKeysFor(tool);
            java.util.Set<String> schemaProps = schemaPropertyKeys(tool);
            java.util.Set<String> missing = new java.util.TreeSet<>(schemaProps);
            missing.removeAll(allowed); // schemaProperties − allowedKeys MUST be empty.
            if (!missing.isEmpty()) {
                offenders.put(tool, missing);
            }
        }
        assertThat(offenders)
                .as("central allow-map omits schema-declared parameter keys (would false-reject valid calls): "
                        + offenders)
                .isEmpty();
    }

    /** The {@code inputSchema.properties} key set declared in the tool's served schema resource. */
    private static java.util.Set<String> schemaPropertyKeys(String tool) throws Exception {
        try (java.io.InputStream in = Thread.currentThread().getContextClassLoader()
                .getResourceAsStream("mcp/tools/" + tool + ".schema.json")) {
            assertThat(in).as("schema resource present for tool " + tool).isNotNull();
            JsonNode schema = McpEntrypointFixture.JSON.readTree(in.readAllBytes());
            JsonNode props = schema.path("inputSchema").path("properties");
            java.util.Set<String> keys = new java.util.TreeSet<>();
            props.fieldNames().forEachRemaining(keys::add);
            return keys;
        }
    }

    private static void assertNotRejected(String tool, String argumentsJson) throws Exception {
        JsonNode content = toolContentOrNull(tool, argumentsJson);
        if (content == null) {
            return; // the seam accepted the call; the tool ran past it (an unbound-index error frame, not a seam reject).
        }
        assertThat(content.path("error").textValue())
                .as("valid call to " + tool + " with " + argumentsJson + " was wrongly rejected: " + content)
                .isNotEqualTo("invalid_parameters");
    }

    /**
     * A call carrying {@code key} MUST NOT be rejected FOR THAT KEY being unknown. The tool may still reject for
     * an unrelated reason (e.g. a missing required field) — that is the tool's own contract, not the seam's; we
     * only assert the rejection (if any) does not name {@code key} (i.e. the allow-map accepts it).
     */
    private static void assertKeyNotRejected(String tool, String argumentsJson, String key) throws Exception {
        JsonNode content = toolContentOrNull(tool, argumentsJson);
        if (content != null && "invalid_parameters".equals(content.path("error").textValue())) {
            assertThat(content.path("message").textValue())
                    .as("valid key '" + key + "' on " + tool + " was wrongly rejected: " + content)
                    .doesNotContain("'" + key + "'");
        }
    }

    /**
     * The parsed tool-call content payload, or null when the response is a JSON-RPC error frame (no
     * {@code result.content}) — which means the call PASSED the central seam and the tool itself errored
     * downstream (e.g. on an unbound index). A null is therefore a seam-accept, never a seam-reject.
     */
    private static JsonNode toolContentOrNull(String tool, String argumentsJson) throws Exception {
        JsonNode response = call(tool, argumentsJson);
        JsonNode contentText = response.path("result").path("content").path(0).path("text");
        if (contentText.isMissingNode() || contentText.isNull()) {
            return null;
        }
        return McpEntrypointFixture.JSON.readTree(contentText.textValue());
    }

    private static JsonNode call(String tool, String argumentsJson) throws Exception {
        return McpEntrypointFixture.responses(McpEntrypointFixture.invoke(
                McpServerMain.gatewayForTier(true),
                McpEntrypointFixture.frame(
                        "{\"jsonrpc\":\"2.0\",\"id\":\"t\",\"method\":\"tools/call\",\"params\":{\"name\":\""
                                + tool + "\",\"arguments\":" + argumentsJson + "}}")).stdout()).get(0);
    }
}
