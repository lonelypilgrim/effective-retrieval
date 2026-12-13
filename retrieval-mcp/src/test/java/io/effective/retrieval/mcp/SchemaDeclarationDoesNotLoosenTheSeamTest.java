package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 312 (FR-008/FR-009) — declaring fifteen parameters must not loosen the dispatch seam that
 * decides what is accepted.
 *
 * <p>The risk is specific and not hypothetical: this feature's whole premise is that the schema is
 * documentation, so if any code path ever started deriving admission from the advertised properties,
 * the newly declared names would silently widen what nine tools accept. These assertions fail if that
 * ever becomes true.
 */
class SchemaDeclarationDoesNotLoosenTheSeamTest {

    @ParameterizedTest
    @ValueSource(strings = {"graphExpandd", "tie_break", "tieBreakk", "role_demote", "appendixPlacment"})
    void aNearMissOfANewlyDeclaredParameterIsStillRejected(String key) throws Exception {
        // Near-misses are the case a looser matcher lets through, and the case an agent is most likely
        // to produce now that the real names are finally discoverable.
        JsonNode rejected = call("search_artifacts",
                "{\"query\":\"order\",\"" + key + "\":\"x\"}");
        assertThat(rejected.path("error").textValue())
                .as("'%s' is not an accepted parameter and must still be rejected", key)
                .isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains(key);
    }

    @Test
    void aNewlyDeclaredParameterIsStillRejectedOnToolsThatDoNotAcceptIt() throws Exception {
        // The nine are allow-listed on search_artifacts ONLY. Documenting them there must not make them
        // acceptable anywhere else — which is what a schema-derived allow-list would have done.
        for (String control : new String[] {"graphExpand", "tieBreak", "appendixPlacement", "roleDemote"}) {
            JsonNode rejected = call("get_architecture", "{\"" + control + "\":true}");
            assertThat(rejected.path("error").textValue())
                    .as("'%s' is not accepted by get_architecture", control)
                    .isEqualTo("invalid_parameters");
            assertThat(rejected.path("message").textValue()).contains(control);
        }
    }

    @Test
    void deliveryPolicyStaysRejectedOnAToolThatDoesNotTakeIt() throws Exception {
        // US2 declared deliveryPolicy on five more tools. It must NOT have become universally accepted.
        JsonNode rejected = call("get_architecture", "{\"deliveryPolicy\":\"auto\"}");
        assertThat(rejected.path("error").textValue()).isEqualTo("invalid_parameters");
        assertThat(rejected.path("message").textValue()).contains("deliveryPolicy");
    }

    @Test
    void everyNewlyDeclaredParameterIsAcceptedWhereItIsDeclared() throws Exception {
        // The converse, so the test above cannot pass by everything being rejected everywhere.
        for (String control : new String[] {"graphExpand", "implExpand", "subjectSeed", "memberSeed",
                "recallFloor", "roleDemote"}) {
            JsonNode accepted = call("search_artifacts",
                    "{\"query\":\"order\",\"" + control + "\":true}");
            assertThat(accepted.path("error").textValue())
                    .as("'%s' is declared AND allow-listed on search_artifacts, got %s", control, accepted)
                    .isNotEqualTo("invalid_parameters");
        }
        for (String named : new String[] {"appendixPlacement", "tieBreak"}) {
            // The two registry-backed STRING names, which the boolean loop above cannot cover.
            assertThat(call("search_artifacts",
                    "{\"query\":\"order\",\"" + named + "\":\"trailing\"}").path("error").textValue())
                    .as("'%s' is declared AND allow-listed on search_artifacts", named)
                    .isNotEqualTo("invalid_parameters");
        }
        assertThat(call("search_artifacts", "{\"query\":\"order\",\"maxDepth\":3}").path("error").textValue())
                .isNotEqualTo("invalid_parameters");
        assertThat(call("assemble_review_context", "{\"projectRoot\":\"/tmp\"}").path("error").textValue())
                .isNotEqualTo("invalid_parameters");
        assertThat(call("traverse", "{\"fromArtifactId\":\"x\",\"deliveryPolicy\":\"auto\"}")
                .path("error").textValue())
                .isNotEqualTo("invalid_parameters");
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
