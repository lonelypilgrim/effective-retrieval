package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.explain.TraverseWhyNot;
import io.effective.retrieval.core.runtime.explain.WhyNot;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 254 (T022) — the {@code traverse} tool's declared output schema documents the optional
 * {@code whyNot {code,message,recovery}} object (present only when {@code data} is empty), per RC-003 /
 * Principle VI, so agents see the field in the tool contract.
 *
 * <h2>Why this file was tightened in feature 345's final review (round 4, I2)</h2>
 *
 * <p>The enum assertion here was {@code codeEnum.toString()).contains(...)} over the four codes that
 * existed when it was written. A {@code .contains} chain is a SUBSET assertion: it can only fail when a
 * declared code disappears, and it is structurally incapable of failing when a code is EMITTED but never
 * declared. Feature 345 added {@code TraverseWhyNot.ABSENCE_NOT_TRUSTWORTHY}, wired it in
 * {@code TraverseReadModel}, shipped it on the wire, and this test stayed green over a
 * {@code traverse} response that its own published {@code outputSchema} forbids.
 *
 * <p>The assertion is therefore keyed on the CONSTANTS rather than on a literal list: reflection over
 * {@code TraverseWhyNot}'s {@code public static final String} codes, compared for exact set equality in
 * BOTH directions. A sixth code cannot ship undeclared, and a declared code with no constant behind it
 * cannot ship either. The same shape covers {@code explain_related}, whose enum carries the identical
 * pre-existing hole (337 introduced {@code absence_not_trustworthy} there and never declared it) —
 * they are one contract on two surfaces, spelled the same on purpose, so they are pinned together.
 */
class TraverseWhyNotSchemaContractTest {

    @Test
    void traverseOutputSchemaDocumentsOptionalWhyNotObject() throws Exception {
        JsonNode schema = schema("mcp/tools/traverse.schema.json");

        // The direct-payload branch is the first oneOf entry of outputSchema.
        JsonNode directPayload = schema.path("outputSchema").path("oneOf").get(0);
        JsonNode whyNot = directPayload.path("properties").path("whyNot");

        assertThat(whyNot.isMissingNode()).as("whyNot must be declared on the direct payload").isFalse();
        assertThat(whyNot.path("type").asText()).isEqualTo("object");
        // whyNot is OPTIONAL — not in the payload's required list (present only when data is empty).
        assertThat(directPayload.path("required").toString()).doesNotContain("whyNot");

        // It declares exactly code/message/recovery as required string fields, with the FR-003 code enum.
        JsonNode required = whyNot.path("required");
        assertThat(required.toString()).contains("code").contains("message").contains("recovery");
        assertThat(whyNot.path("properties").path("message").path("type").asText()).isEqualTo("string");
        assertThat(whyNot.path("properties").path("recovery").path("type").asText()).isEqualTo("string");

        // COMPLETENESS, not containment: every emittable code is declared and every declared code is
        // emittable. `.contains(...)` here is what let absence_not_trustworthy ship undeclared.
        assertThat(declaredValues(whyNot.path("properties").path("code").path("enum")))
                .as("traverse's published whyNot.code enum must equal TraverseWhyNot's code constants "
                        + "exactly. A code on the wire that the declaration denies is a response a "
                        + "validating MCP client rejects, and get_tool_docs serves this enum verbatim, so "
                        + "an agent building a code filter from it silently mis-reads the missing code")
                .containsExactlyInAnyOrderElementsOf(codeConstantsOf(TraverseWhyNot.class));
    }

    /**
     * The same contract on {@code explain_related}, whose {@code whyNot.reason} is the same vocabulary.
     * The hole here is PRE-EXISTING — 337 added {@code WhyNot.ABSENCE_NOT_TRUSTWORTHY} and emitted it
     * without declaring it — but it is the identical one-line defect and 345 makes it far more common,
     * because {@code index.coverage_violation} is now registered with the same suppression.
     */
    @Test
    void explainRelatedOutputSchemaDeclaresEveryWhyNotReasonItCanEmit() throws Exception {
        // Feature 518: the path family is branch 0 (the flow family, branch 1, carries no whyNot).
        JsonNode reasonEnum = schema("mcp/tools/explain_related.schema.json")
                .path("outputSchema").path("oneOf").path(0).path("properties").path("whyNot")
                .path("properties").path("reason").path("enum");

        assertThat(reasonEnum.isArray()).as("explain_related must publish a closed reason enum").isTrue();
        assertThat(declaredValues(reasonEnum))
                .as("explain_related's published whyNot.reason enum must equal WhyNot's reason constants "
                        + "exactly, for the same reason traverse's must")
                .containsExactlyInAnyOrderElementsOf(codeConstantsOf(WhyNot.class));
    }

    /**
     * The falsification cell for the two above. A completeness assertion that could not distinguish a
     * declared-and-emittable set from an emitted-but-undeclared one would be the subset assertion it
     * replaced, wearing a different name — so the comparison is exercised directly against the exact
     * shape that shipped: the real constants versus the real enum with the new code removed.
     */
    @Test
    void theComparisonReportsACodeThatIsEmittableButNotDeclared() throws Exception {
        Set<String> constants = codeConstantsOf(TraverseWhyNot.class);
        Set<String> asItShipped = new LinkedHashSet<>(declaredValues(
                schema("mcp/tools/traverse.schema.json").path("outputSchema").path("oneOf").get(0)
                        .path("properties").path("whyNot").path("properties").path("code").path("enum")));
        assertThat(asItShipped.remove(TraverseWhyNot.ABSENCE_NOT_TRUSTWORTHY))
                .as("the value under test must actually be in the shipped declaration, or this cell "
                        + "proves nothing about the declaration")
                .isTrue();

        assertThat(asItShipped)
                .as("with the new code removed, the declaration is a strict subset of the constants — "
                        + "which is precisely the state that shipped and stayed green")
                .isNotEqualTo(constants);
        // ...and the superseded shape could not tell the two apart at all: every one of the four codes
        // the old assertion named is still present, so its `.contains` chain passes on this set.
        assertThat(asItShipped).contains(TraverseWhyNot.MISSING_ENDPOINT,
                TraverseWhyNot.OVERLOADED_METHOD_ID, TraverseWhyNot.CLASS_NODE_NO_INCOMING,
                TraverseWhyNot.NO_PATH_WITHIN_BOUNDS);
    }

    // ===== helpers =====

    /** Every {@code public static final String} code constant declared on a why-not carrier. */
    private static Set<String> codeConstantsOf(Class<?> carrier) throws Exception {
        Set<String> codes = new LinkedHashSet<>();
        for (Field field : carrier.getDeclaredFields()) {
            int mods = field.getModifiers();
            if (Modifier.isPublic(mods) && Modifier.isStatic(mods) && Modifier.isFinal(mods)
                    && field.getType() == String.class) {
                codes.add((String) field.get(null));
            }
        }
        assertThat(codes).as("no code constants found on " + carrier.getSimpleName()
                + " — the reflection would make both assertions vacuous").isNotEmpty();
        return codes;
    }

    private static Set<String> declaredValues(JsonNode enumNode) {
        Set<String> values = new LinkedHashSet<>();
        enumNode.forEach(node -> values.add(node.asText()));
        return values;
    }

    private static JsonNode schema(String resource) throws Exception {
        try (InputStream in = TraverseWhyNotSchemaContractTest.class.getClassLoader()
                .getResourceAsStream(resource)) {
            assertThat(in).as(resource + " resource").isNotNull();
            return new ObjectMapper().readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
