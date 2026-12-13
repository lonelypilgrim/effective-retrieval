package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 312 US2 (FR-011, FR-011a, FR-011b, SC-009) — the six parameters six OTHER tools accepted
 * and never advertised.
 *
 * <p>Both FR-011a observations came back <b>narrowing</b>
 * ({@link ParameterAcceptanceObservationTest}), so FR-011b's precedence applies and the new
 * declarations deliberately do <b>not</b> copy their already-shipped siblings' shape: no
 * {@code enum} on {@code deliveryPolicy}, no {@code maxLength} on {@code projectRoot}. Two dual
 * shapes ship, named and filed rather than spread.
 *
 * <p>Asserted on the SERVED documentation, not on the spec's authority table — a table is a plan, and
 * a plan is not evidence of what shipped.
 */
class SiblingParameterDeclarationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final List<String> DELIVERY_POLICY_TOOLS = List.of(
            "assemble_related_context", "describe_artifact_structure", "recommend_tests",
            "trace_boundary_flow", "traverse");

    private static JsonNode property(String tool, String name) {
        return JSON.valueToTree(ToolDocsService.docs(tool, "params")).path("properties").path(name);
    }

    // ---- deliveryPolicy -------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"assemble_related_context", "describe_artifact_structure", "recommend_tests",
            "trace_boundary_flow", "traverse"})
    void deliveryPolicyIsDeclaredWithItsRealDefault(String tool) {
        JsonNode declared = property(tool, "deliveryPolicy");
        assertThat(declared.isMissingNode())
                .as("%s accepts deliveryPolicy and must advertise it (FR-011)", tool)
                .isFalse();
        assertThat(declared.path("type").asText()).as("type on %s", tool).isEqualTo("string");
        assertThat(declared.path("default").asText())
                .as("absent resolves to auto (187 FR-012), so the declared default is true on %s", tool)
                .isEqualTo("auto");
        assertThat(declared.path("description").asText())
                .as("the three values must be named in prose since the set is not closed (%s)", tool)
                .contains("auto").contains("defer").contains("direct");
    }

    @ParameterizedTest
    @ValueSource(strings = {"assemble_related_context", "describe_artifact_structure", "recommend_tests",
            "trace_boundary_flow", "traverse"})
    void deliveryPolicyIsDeclaredWithoutAClosedValueSet(String tool) {
        // SC-009 / FR-010 / FR-011b. The server's parse trims and lower-cases, so it accepts "AUTO" and
        // "  direct  " (proven in ParameterAcceptanceObservationTest). An enum would make a validating
        // client reject those. This assertion is what stops a later "restore consistency" edit from
        // silently re-introducing the narrowing.
        assertThat(narrowingKeywords(property(tool, "deliveryPolicy")))
                .as("no narrowing keyword on %s — the server accepts case variants an enum forbids", tool)
                .isEmpty();
    }

    // ---- projectRoot ----------------------------------------------------------------------------

    @Test
    void projectRootIsDeclaredOnAssembleReviewContext() {
        JsonNode declared = property("assemble_review_context", "projectRoot");
        assertThat(declared.isMissingNode())
                .as("assemble_review_context accepts projectRoot and must advertise it (FR-011)")
                .isFalse();
        assertThat(declared.path("type").asText()).isEqualTo("string");
        assertThat(declared.path("description").asText()).isNotBlank();
    }

    @Test
    void projectRootIsDeclaredWithNeitherOfTheUnenforcedBounds() {
        // SC-009 / FR-010 / FR-011b, and BOTH halves were measured
        // (ParameterAcceptanceObservationTest): a 5,000-character root reaches the tool with no length
        // rejection, and a blank one is ACCEPTED and treated as unset rather than rejected. The plan
        // intended to keep minLength: 1 on the assumption that blank was rejected; the measurement
        // refuted it, so both bounds are dropped.
        JsonNode declared = property("assemble_review_context", "projectRoot");
        assertThat(narrowingKeywords(declared))
                .as("neither bound is enforced by the server, so declaring either narrows only the client")
                .isEmpty();
    }

    // ---- T023a: the non-required check, extended to the six --------------------------------------

    @Test
    void noNewlyDeclaredSiblingIsRequired() {
        // FR-006a/SC-008. SearchControlsDeclarationTest covers the nine on search_artifacts only;
        // without this, a later required-marking on any of these six would pass unnoticed.
        for (String tool : DELIVERY_POLICY_TOOLS) {
            assertThat(requiredNames(tool))
                    .as("omitting deliveryPolicy must stay valid on %s", tool)
                    .doesNotContain("deliveryPolicy");
        }
        assertThat(requiredNames("assemble_review_context"))
                .as("omitting projectRoot must stay valid on assemble_review_context")
                .doesNotContain("projectRoot");
    }

    // ---- T024: both negatives must be capable of failing -----------------------------------------

    @Test
    void theNoNarrowingAndNoRequiredChecksCanActuallyFail() {
        // FR-017 / TQ-006. Every assertion above is NEGATIVE — it passes by the ABSENCE of something,
        // which is indistinguishable from a check that reads the wrong node and finds nothing there.
        //
        // An earlier version of this test asserted `mutatedNode.has("enum")` on a hand-built node. The
        // diff gate correctly called that VACUOUS: it proved Jackson works, not that the predicate the
        // real assertions use fires. These mutations take the ACTUAL SERVED declaration and run it
        // through the SAME `narrowingKeywords` / `requiredNamesOf` helpers the live assertions call.
        ObjectNode servedPolicy = ((ObjectNode) property("traverse", "deliveryPolicy")).deepCopy();
        assertThat(narrowingKeywords(servedPolicy))
                .as("precondition: the served declaration is clean")
                .isEmpty();
        servedPolicy.set("enum", JSON.createArrayNode().add("auto").add("defer").add("direct"));
        assertThat(narrowingKeywords(servedPolicy))
                .as("the SAME helper the live assertions use must flag a restored enum")
                .containsExactly("enum");

        ObjectNode servedRoot =
                ((ObjectNode) property("assemble_review_context", "projectRoot")).deepCopy();
        assertThat(narrowingKeywords(servedRoot)).isEmpty();
        servedRoot.put("maxLength", 4096).put("minLength", 1);
        assertThat(narrowingKeywords(servedRoot))
                .as("and must flag both restored bounds")
                .containsExactlyInAnyOrder("maxLength", "minLength");

        ObjectNode servedSchema =
                ((ObjectNode) JSON.valueToTree(ToolDocsService.docs("traverse", "params"))).deepCopy();
        assertThat(requiredNamesOf(servedSchema))
                .as("precondition: deliveryPolicy is not required today")
                .doesNotContain("deliveryPolicy");
        servedSchema.set("required", JSON.createArrayNode().add("deliveryPolicy"));
        assertThat(requiredNamesOf(servedSchema))
                .as("the SAME extractor the live assertion uses must see a required entry")
                .contains("deliveryPolicy");
    }

    /**
     * Every keyword in a declaration that would make a strictly-validating client reject a value the
     * server accepts. Shared by the live assertions and their breakage proofs so the two cannot
     * diverge — the whole point of the proof is that it exercises the real predicate.
     */
    private static List<String> narrowingKeywords(JsonNode declaration) {
        return List.of("enum", "const", "minLength", "maxLength", "pattern", "minimum", "maximum")
                .stream()
                .filter(declaration::has)
                .toList();
    }

    private static List<String> requiredNames(String tool) {
        return requiredNamesOf(JSON.valueToTree(ToolDocsService.docs(tool, "params")));
    }

    private static List<String> requiredNamesOf(JsonNode schema) {
        JsonNode required = schema.path("required");
        if (!required.isArray()) {
            return List.of();
        }
        return java.util.stream.StreamSupport.stream(required.spliterator(), false)
                .map(JsonNode::asText)
                .toList();
    }
}
