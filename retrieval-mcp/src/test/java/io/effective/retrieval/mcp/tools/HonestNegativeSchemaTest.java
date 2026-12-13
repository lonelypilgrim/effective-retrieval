package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.mcp.OutputClosureReplyTest;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 507 (SC-003, FR-004/FR-005/FR-008, TQ-004): the SERVED output schemas admit {@code noExactMatch}.
 *
 * <p>The replies validated here are the bytes the merge base served for the synthetic panel
 * ({@code src/test/resources/negative507/}), with the marker added exactly where 507 adds it. So the test
 * checks the schema against real served shapes rather than hand-built ones. At the merge base the NONE replies
 * validate against no branch: the serializer strips the empty {@code none: {}} that the old NONE branch
 * required (505's recorded successor).
 */
class HonestNegativeSchemaTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> NONE_CASES = List.of("neg-class", "neg-method", "neg-bean", "neg-table",
            "neg-action", "neg-typo", "neg-kind");

    private static JsonNode captured(String name) throws Exception {
        try (InputStream in = HonestNegativeSchemaTest.class.getResourceAsStream("/negative507/" + name + ".json")) {
            assertThat(in).as(name).isNotNull();
            return JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static JsonNode withMarker(JsonNode reply) {
        ObjectNode copy = reply.deepCopy();
        copy.put("noExactMatch", true);
        return copy;
    }

    private static List<String> violations(JsonNode schema, JsonNode reply) {
        return SchemaValidator.validate(schema, OutputClosureReplyTest.restore(reply)).stream()
                .map(SchemaValidator.Violation::toString).toList();
    }

    /**
     * One resolve branch validated alone, carrying the output schema's definitions: without them every $ref is
     * unresolvable and a "fails the branch" assertion passes vacuously, so an unresolvable ref fails here.
     */
    private static List<String> branchViolations(JsonNode branch, JsonNode reply) {
        ObjectNode copy = branch.deepCopy();
        copy.set("definitions", resolveSchema().path("definitions"));
        List<String> found = violations(copy, reply);
        assertThat(found).as("every $ref resolves").noneMatch(v -> v.contains("unresolvable"));
        return found;
    }

    /** The first {@code oneOf} branch (searched depth-first, so a MADD wrapper is transparent) declaring {@code key}. */
    private static JsonNode unavailableBranch() {
        JsonNode unavailable = null;
        for (JsonNode branch : resolveSchema().path("oneOf")) {
            if (branch.has("not") && branch.path("not").has("anyOf")) {
                unavailable = branch;
            }
        }
        assertThat(unavailable).as("a branch excluding unique, candidates and noExactMatch").isNotNull();
        return unavailable;
    }

    static JsonNode branchDeclaring(JsonNode schema, String key) {
        for (JsonNode branch : schema.path("oneOf")) {
            if (branch.path("properties").has(key)) {
                return branch;
            }
            JsonNode nested = branchDeclaring(branch, key);
            if (nested != null) {
                return nested;
            }
        }
        return null;
    }

    private static JsonNode resolveSchema() {
        return ServedSchemas.served().outputSchema("resolve_symbol");
    }

    private static JsonNode searchSchema() {
        return ServedSchemas.served().outputSchema("search_artifacts");
    }

    @Test
    void everyServedNoneReplyValidatesOnceItCarriesTheMarker() throws Exception {
        boolean sawNearMisses = false;
        boolean sawNoNearMisses = false;
        for (String name : NONE_CASES) {
            JsonNode reply = captured("resolve-" + name);
            assertThat(reply.has("none")).as("%s: the serializer strips the empty none map", name).isFalse();
            sawNearMisses |= reply.has("nearMisses");
            sawNoNearMisses |= !reply.has("nearMisses");
            assertThat(violations(resolveSchema(), withMarker(reply))).as(name).isEmpty();
        }
        assertThat(sawNearMisses).as("the panel holds a NONE reply WITH near misses").isTrue();
        assertThat(sawNoNearMisses).as("the panel holds a NONE reply WITHOUT near misses").isTrue();
    }

    @Test
    void aNoneReplyWithoutTheMarkerFailsTheNoneBranch() throws Exception {
        // Negative control: the marker is what the NONE branch now keys on. Without it, the reply has the bare
        // envelope shape, which only the UNAVAILABLE branch admits (key-only: the schema cannot read which
        // diagnostic code a reply carries, so the served tests pin that a checked absence is always marked).
        JsonNode unmarked = captured("resolve-neg-class");
        assertThat(branchViolations(branchDeclaring(resolveSchema(), "none"), unmarked)).as("the NONE branch alone")
                .isNotEmpty();
        assertThat(branchViolations(unavailableBranch(), unmarked)).as("the UNAVAILABLE branch alone").isEmpty();
        assertThat(branchViolations(unavailableBranch(), withMarker(unmarked))).as("a marked reply is never UNAVAILABLE")
                .isNotEmpty();
        ObjectNode wrong = (ObjectNode) withMarker(captured("resolve-neg-class"));
        wrong.put("noExactMatch", false);
        assertThat(violations(resolveSchema(), wrong)).as("const true").isNotEmpty();
    }

    @Test
    void uniqueAndCandidatesRepliesStillValidateAndNeverAsNone() throws Exception {
        JsonNode noneBranch = branchDeclaring(resolveSchema(), "none");
        for (String name : List.of("resolve-pos-class", "resolve-pos-table", "resolve-pos-bean",
                "resolve-pos-method", "resolve-quiet-candidates")) {
            JsonNode reply = captured(name);
            assertThat(violations(resolveSchema(), reply)).as(name).isEmpty();
            assertThat(branchViolations(noneBranch, reply)).as("%s fails the NONE branch alone", name).isNotEmpty();
        }
    }

    @Test
    void theNoneBranchKeysOnTheMarkerAndDeclaresTheStrippedKeys() {
        JsonNode noneBranch = branchDeclaring(resolveSchema(), "none");
        List<String> required = new ArrayList<>();
        noneBranch.path("required").forEach(n -> required.add(n.asText()));
        assertThat(required).containsExactly("noExactMatch", "generationId", "freshness", "diagnostics");
        assertThat(noneBranch.path("properties").path("noExactMatch").path("const").booleanValue()).isTrue();
        assertThat(noneBranch.path("properties").has("none")).isTrue();
        assertThat(noneBranch.path("properties").path("nearMisses").path("type").asText()).isEqualTo("array");
    }

    @Test
    void theUnavailableBranchRequiresTheEnvelopeAndForbidsEveryOtherDiscriminator() {
        JsonNode unavailable = unavailableBranch();
        List<String> required = new ArrayList<>();
        unavailable.path("required").forEach(n -> required.add(n.asText()));
        // An unbound reply has no generation: the serializer omits the null generationId, so it is not required.
        assertThat(required).containsExactly("freshness", "diagnostics");
        List<String> forbidden = new ArrayList<>();
        for (JsonNode disjunct : unavailable.path("not").path("anyOf")) {
            disjunct.path("required").forEach(n -> forbidden.add(n.asText()));
        }
        assertThat(forbidden).containsExactlyInAnyOrder("unique", "candidates", "noExactMatch");
    }

    @Test
    void theSearchSchemaDeclaresTheMarkerOptionalAndDocumentsTheScore() throws Exception {
        JsonNode direct = branchDeclaring(searchSchema(), "queryGrounding");
        JsonNode marker = direct.path("properties").path("noExactMatch");
        assertThat(marker.path("const").booleanValue()).isTrue();
        assertThat(marker.path("description").asText()).contains("queryGrounding").contains("resolve_symbol");
        List<String> required = new ArrayList<>();
        direct.path("required").forEach(n -> required.add(n.asText()));
        assertThat(required).doesNotContain("noExactMatch");
        assertThat(direct.path("properties").path("data").path("items").path("properties").path("score")
                .path("description").asText()).contains("page").contains("matchPhase").contains("noExactMatch");

        JsonNode firing = withMarker(captured("neg-class"));
        assertThat(violations(searchSchema(), firing)).isEmpty();
        ((ObjectNode) firing).put("noExactMatch", false);
        assertThat(violations(searchSchema(), firing)).as("const true").isNotEmpty();
    }
}
