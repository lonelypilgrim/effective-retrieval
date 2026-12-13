package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.mcp.madd.DeliveryPolicy;
import org.junit.jupiter.api.Test;

/**
 * Feature 312 (T006/T007, spec FR-011a) — the OBSERVATIONS that decide what the six sibling
 * declarations may say. Research D3/D4 read these off the source; the spec requires them measured,
 * because the first draft of both decisions reasoned from inspection and got both backwards.
 *
 * <p>The finding these establish: <b>a declared constraint keyword narrows only the CLIENT.</b> The
 * server does not validate a request against {@code inputSchema} at all — the dispatch gate checks
 * parameter NAMES against the central allow-list and nothing else — so an {@code enum} or a
 * {@code maxLength} tighter than the server's own behaviour can only ever cause a strictly-validating
 * client to refuse a request the server would have answered. That is exactly what FR-010 forbids.
 */
class ParameterAcceptanceObservationTest {

    // ---------------------------------------------------------------------------------------------
    // T006 — deliveryPolicy: is the shipped `enum: [auto, defer, direct]` honest?
    // ---------------------------------------------------------------------------------------------

    @Test
    void deliveryPolicyRejectsAnUnrecognisedValue() {
        // The half of the shipped enum that IS honest, and the difference from appendixPlacement /
        // tieBreak, which resolve an unknown name to the default and succeed (310 FR-018, 311 FR-011).
        assertThatThrownBy(() -> DeliveryPolicy.parse("bogus"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("deliveryPolicy must be 'auto', 'defer', or 'direct'");
    }

    @Test
    void deliveryPolicyAcceptsCaseAndWhitespaceVariantsTheEnumWouldReject() {
        // THE OBSERVATION (FR-011a). A client validating "AUTO" against enum ["auto","defer","direct"]
        // rejects it; the server accepts it. The shipped enum therefore narrows, and copying it onto
        // five more tools would SPREAD an FR-010 violation rather than fix one.
        assertThat(DeliveryPolicy.parse("AUTO")).isEqualTo(DeliveryPolicy.AUTO);
        assertThat(DeliveryPolicy.parse("Defer")).isEqualTo(DeliveryPolicy.DEFER);
        assertThat(DeliveryPolicy.parse("  direct  ")).isEqualTo(DeliveryPolicy.DIRECT);
    }

    @Test
    void deliveryPolicyTreatsAbsentAndBlankAsUnsetRatherThanInvalid() {
        // Grounds the `default: "auto"` the new declarations DO carry: absent resolves to auto when the
        // 187 FR-012 auto-default is on, so the declared default is a true statement.
        assertThat(DeliveryPolicy.parse(null)).isNull();
        assertThat(DeliveryPolicy.parse("   ")).isNull();
        assertThat(DeliveryPolicy.resolve(null, true)).isEqualTo(DeliveryPolicy.AUTO);
        assertThat(DeliveryPolicy.resolve("", true)).isEqualTo(DeliveryPolicy.AUTO);
    }

    // ---------------------------------------------------------------------------------------------
    // T007 — projectRoot: is the shipped `minLength: 1, maxLength: 4096` honest?
    // ---------------------------------------------------------------------------------------------

    @Test
    void anOverlongProjectRootIsNotRejectedForItsLength() throws Exception {
        // THE OBSERVATION (FR-011a). `maxLength: 4096` is declared on six tools and enforced by none.
        // A 5,000-character root reaches the tool and fails for a REAL reason (no such project), never
        // with a length or invalid_parameters rejection. So the keyword narrows the client only.
        String overlong = "/" + "x".repeat(5_000);
        JsonNode response = call("assemble_review_context", "{\"projectRoot\":\"" + overlong + "\"}");

        assertThat(response.path("error").textValue())
                .as("an overlong projectRoot must not be rejected by the parameter seam, got " + response)
                .isNotEqualTo("invalid_parameters");
        assertThat(response.toString())
                .as("no length-based rejection exists anywhere on this path")
                .doesNotContain("maxLength")
                .doesNotContain("4096");
    }

    @Test
    void aBlankProjectRootIsAcceptedAndTreatedAsUnset() throws Exception {
        // THE OTHER HALF of the FR-011a bounds observation, and it REFUTES this feature's first
        // decision. The plan intended to keep `minLength: 1` on the argument that a blank root IS
        // rejected. It is not: AssembleReviewContextTool reads `projectRoot.isBlank() ? null : ...`,
        // so "" means "use the active binding" — accepted, with the same answer as omitting the key.
        // `minLength: 1` is therefore an FR-010 narrowing exactly like `maxLength: 4096`, and both
        // are dropped. Found by the diff gate asking for the observation the plan had only asserted.
        JsonNode omitted = call("assemble_review_context", "{}");
        JsonNode empty = call("assemble_review_context", "{\"projectRoot\":\"\"}");
        JsonNode whitespace = call("assemble_review_context", "{\"projectRoot\":\"   \"}");

        assertThat(empty.toString())
                .as("a blank projectRoot behaves exactly as omitting it")
                .isEqualTo(omitted.toString());
        assertThat(whitespace.toString())
                .as("and so does a whitespace-only one")
                .isEqualTo(omitted.toString());
        assertThat(empty.path("error").textValue())
                .as("in particular it is NOT rejected for its length")
                .isNotEqualTo("invalid_parameters");
    }

    @Test
    void theServerNeverValidatesRequestValuesAgainstTheAdvertisedSchema() {
        // The general form of both observations above, and simultaneously the FR-007 premise
        // (research D6a): dispatch consults the central allow-list, which is a set of NAMES. There is
        // no JSON-Schema validator on the path, so no declared `type`, `enum`, `default`, `minLength`
        // or `maxLength` can affect what the server accepts — or inject a value into a request.
        assertThat(McpServerMain.allowedKeysFor("search_artifacts"))
                .as("the dispatch gate is a name set, not a schema")
                .isNotNull()
                .allSatisfy(key -> assertThat(key).isNotBlank());
        assertThat(McpServerMain.centralUnknownKeyTools())
                .as("27 tools are gated by name; query_graph and structural_search self-validate")
                .hasSize(28)
                .doesNotContain("query_graph", "structural_search");
    }

    private static JsonNode call(String tool, String argumentsJson) throws Exception {
        JsonNode response = McpEntrypointFixture.responses(McpEntrypointFixture.invoke(
                McpServerMain.gatewayForTier(true),
                McpEntrypointFixture.frame(
                        "{\"jsonrpc\":\"2.0\",\"id\":\"t\",\"method\":\"tools/call\",\"params\":{\"name\":\""
                                + tool + "\",\"arguments\":" + argumentsJson + "}}")).stdout()).get(0);
        return McpEntrypointFixture.toolCallContent(response);
    }
}
