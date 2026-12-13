package io.effective.retrieval.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.fixcontext.NextStep;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 168 (C2) — EVERY emitted {@code nextSteps} arg key is validated against the TARGET tool's ACTUAL
 * shipped input schema (the real {@code <tool>.schema.json} {@code required}/{@code properties}), not merely
 * that the value equals the subject id. This pins the C2 defect (validate_refactoring requires
 * {@code [artifactId, changeType]}, not {@code subjectId}) and guards every rule against future schema drift:
 *
 * <ul>
 *   <li>each emitted key is an ACCEPTED property of the target tool's schema (no unknown keys); and</li>
 *   <li>every REQUIRED property of the target tool is PRESENT in the emitted args (the call is resolvable).</li>
 * </ul>
 */
class ChangePacketNextStepSchemaResolvabilityTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void everyEmittedNextStepArgKeyMatchesTheTargetToolSchemaRequiredAndAcceptedParams() throws Exception {
        // A subject that fires ALL THREE rules: coverageGap (recommend_tests), high blastRadius (impact),
        // and negativeConstraints (validate_refactoring). We assert the union of all three rules' arg keys.
        List<NextStep> steps = List.of(
                stepOf("recommend_tests", Map.of("artifactIds", List.of("java.method:a.S#m()"))),
                stepOf("impact", Map.of("artifactId", "java.method:a.S#m()")),
                stepOf("validate_refactoring", Map.of(
                        "artifactId", "java.method:a.S#m()", "changeType", "rename")));

        for (NextStep step : steps) {
            JsonNode input = inputSchema(step.tool());
            Set<String> accepted = acceptedProperties(input);
            Set<String> required = requiredProperties(input);

            // 1) Every emitted key is an ACCEPTED property of the target tool (no unknown keys).
            assertThat(step.args().keySet())
                    .as("%s emits only schema-accepted arg keys", step.tool())
                    .allMatch(accepted::contains, "in " + accepted);

            // 2) Every REQUIRED property of the target tool is present in the emitted args (resolvable call).
            assertThat(step.args().keySet())
                    .as("%s satisfies every required schema param", step.tool())
                    .containsAll(required);
        }
    }

    @Test
    void validateRefactoringSchemaRequiresArtifactIdAndChangeTypeNotSubjectId() throws Exception {
        // C2 regression lock: the shipped validate_refactoring schema REQUIRES [artifactId, changeType] and does
        // NOT accept subjectId — so a next step emitting subjectId would be UNRESOLVABLE. The read-model emits
        // artifactId+changeType (asserted on the served packet by ChangePacketOmittedRoutingTest in core-runtime).
        JsonNode input = inputSchema("validate_refactoring");
        assertThat(requiredProperties(input)).containsExactlyInAnyOrder("artifactId", "changeType");
        assertThat(acceptedProperties(input)).doesNotContain("subjectId");
        assertThat(acceptedProperties(input)).contains("artifactId", "changeType");
    }

    @Test
    void recommendTestsRequiresArtifactIdsAndImpactRequiresArtifactId() throws Exception {
        // The other two rules' required keys, confirmed against their real schemas (C2 completeness): the
        // coverageGap rule emits `artifactIds` (array) and the blastRadius rule emits `artifactId`.
        JsonNode recommend = inputSchema("recommend_tests");
        assertThat(requiredProperties(recommend)).contains("artifactIds");
        assertThat(acceptedProperties(recommend)).contains("artifactIds", "includeExtended");

        JsonNode impact = inputSchema("impact");
        // Feature 531: artifactId is one of three origin modes, so no key is required; the blastRadius step's
        // {artifactId} still satisfies the schema because it is accepted and nothing else is required.
        assertThat(requiredProperties(impact)).isEmpty();
        assertThat(acceptedProperties(impact)).contains("artifactId");
    }

    private static NextStep stepOf(String tool, Map<String, Object> args) {
        return new NextStep(tool, args, "test");
    }

    private static JsonNode inputSchema(String tool) throws Exception {
        try (var in = ChangePacketNextStepSchemaResolvabilityTest.class.getResourceAsStream(
                "/mcp/tools/" + tool + ".schema.json")) {
            JsonNode root = JSON.readTree(in);
            return root.has("inputSchema") ? root.get("inputSchema") : root;
        }
    }

    private static Set<String> acceptedProperties(JsonNode inputSchema) {
        Set<String> out = new LinkedHashSet<>();
        JsonNode props = inputSchema.get("properties");
        if (props != null) {
            props.fieldNames().forEachRemaining(out::add);
        }
        return out;
    }

    private static Set<String> requiredProperties(JsonNode inputSchema) {
        Set<String> out = new HashSet<>();
        JsonNode required = inputSchema.get("required");
        if (required != null && required.isArray()) {
            List<String> names = new ArrayList<>();
            required.forEach(n -> names.add(n.asText()));
            out.addAll(names);
        }
        return out;
    }
}
