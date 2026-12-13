package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.structure.ArtifactIdentity;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import io.effective.retrieval.mcp.tools.DescribeArtifactStructureTool;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 230 (FR-021 / I2 / T020a) — validate THREE REAL emitted {@code uncertainty} payloads (collapsed
 * standard, enumerated full, clean) against the LIVE {@code describe_artifact_structure.schema.json}
 * {@code uncertainty} {@code oneOf}. This is PAYLOAD validation (each real payload must match EXACTLY ONE
 * branch), not mere schema-structure inspection — it guards the {@code required}/{@code oneOf} mismatch the
 * pre-impl critique caught.
 */
class DescribeStructureUncertaintySchemaValidationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static ArtifactStructure structureWith(UncertaintyView view) {
        ArtifactIdentity identity = new ArtifactIdentity("java.method:S", "java.method", "m", "S", "S",
                "summary", "src/S.java:L1", "producer");
        return new ArtifactStructure("gen-1", identity, List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), Confidence.EXACT).withUncertainty(view);
    }

    private static UncertaintyView nonCleanView() {
        return new UncertaintyView(false, 2, 0,
                List.of(new UncertaintyView.Link("a", "b", "calls/strategyA")), List.of(), 0, List.of(), false,
                0, null, "note",
                List.of(new UncertaintyView.ReasonCount("calls/strategyA", 2)));
    }

    /** O2 (post-impl): >20 distinct reasons → collapsed payload carries the additive byReasonOmittedCount key. */
    private static UncertaintyView overflowView() {
        List<UncertaintyView.ReasonCount> byReason = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            byReason.add(new UncertaintyView.ReasonCount("reason-" + i, 1));
        }
        return new UncertaintyView(false, 21, 0, List.of(), List.of(), 0, List.of(), true, 1,
                "uncertainty@after=x|y", "note", List.copyOf(byReason), 21, 1);
    }

    private static UncertaintyView cleanView() {
        return new UncertaintyView(true, 0, 0, List.of(), List.of(), 0, List.of(), false, 0, null, null,
                List.of());
    }

    @Test
    void collapsedFullAndCleanPayloadsEachValidateAgainstTheLiveOneOf() throws Exception {
        JsonNode oneOf = liveUncertaintyOneOf();

        // (1) COLLAPSED standard payload (uncertainty present).
        Object collapsed = uncertaintyOf(DescribeArtifactStructureTool.toPayload(
                structureWith(nonCleanView()), DetailLevel.STANDARD));
        assertThat(collapsed).as("collapsed standard payload present").isNotNull();
        assertThat(matchingBranches(oneOf, JSON.valueToTree(collapsed)))
                .as("collapsed payload must match EXACTLY one oneOf branch").isEqualTo(1);

        // (2) ENUMERATED full payload.
        Object full = uncertaintyOf(DescribeArtifactStructureTool.toPayload(
                structureWith(nonCleanView()), DetailLevel.FULL));
        assertThat(full).as("full payload present").isNotNull();
        assertThat(matchingBranches(oneOf, JSON.valueToTree(full)))
                .as("full payload must match EXACTLY one oneOf branch").isEqualTo(1);

        // (3) CLEAN payload (standard detail; emits the existing clean shape, NO collapsed block).
        Object clean = uncertaintyOf(DescribeArtifactStructureTool.toPayload(
                structureWith(cleanView()), DetailLevel.STANDARD));
        assertThat(clean).as("clean payload present").isNotNull();
        assertThat(matchingBranches(oneOf, JSON.valueToTree(clean)))
                .as("clean payload must match EXACTLY one oneOf branch").isEqualTo(1);

        // (4) COLLAPSED OVERFLOW payload (>20 distinct reasons → byReasonOmittedCount present). Must still
        // match EXACTLY the collapsed branch under additionalProperties:false (proves the schema declares the
        // new key) — O2 post-impl.
        Map<String, Object> overflowPayload = DescribeArtifactStructureTool.toPayload(
                structureWith(overflowView()), DetailLevel.STANDARD);
        Object overflow = uncertaintyOf(overflowPayload);
        assertThat(overflow).as("collapsed overflow payload present").isNotNull();
        assertThat(JSON.valueToTree(overflow).has("byReasonOmittedCount"))
                .as("overflow collapsed payload carries byReasonOmittedCount").isTrue();
        assertThat(matchingBranches(oneOf, JSON.valueToTree(overflow)))
                .as("overflow collapsed payload must match EXACTLY one oneOf branch").isEqualTo(1);
    }

    private static Object uncertaintyOf(Map<String, Object> payload) {
        return payload.get("uncertainty");
    }

    private static JsonNode liveUncertaintyOneOf() throws Exception {
        JsonNode schema = JSON.readTree(ContractSnapshotSupport.readSchema(
                "describe_artifact_structure.schema.json"));
        // outputSchema is itself a oneOf [direct-structure, deferred]; the uncertainty slot lives on branch 0.
        JsonNode uncertainty = schema.path("outputSchema").path("oneOf").path(0)
                .path("properties").path("uncertainty");
        JsonNode oneOf = uncertainty.path("oneOf");
        assertThat(oneOf.isArray()).as("the live uncertainty slot is a oneOf").isTrue();
        return oneOf;
    }

    /** Count how many oneOf branches the given payload validates against (must be exactly 1). */
    private static int matchingBranches(JsonNode oneOf, JsonNode payload) {
        int matches = 0;
        for (JsonNode branch : oneOf) {
            if (validates(branch, payload)) {
                matches++;
            }
        }
        return matches;
    }

    /**
     * A focused JSON-Schema validator covering exactly the constructs the uncertainty oneOf uses: object
     * {@code required}, {@code additionalProperties:false}, scalar {@code type}, and nested array/object item
     * {@code required}. Sufficient to prove a real payload matches a branch — and NO other branch.
     */
    private static boolean validates(JsonNode schema, JsonNode value) {
        String type = schema.path("type").asText(null);
        if ("object".equals(type) || schema.has("required") || schema.has("additionalProperties")
                || schema.has("properties")) {
            if (!value.isObject()) {
                return false;
            }
            for (JsonNode req : schema.path("required")) {
                if (!value.has(req.asText())) {
                    return false;
                }
            }
            boolean noAdditional = schema.path("additionalProperties").isBoolean()
                    && !schema.path("additionalProperties").asBoolean();
            JsonNode props = schema.path("properties");
            if (noAdditional) {
                Iterator<String> names = value.fieldNames();
                while (names.hasNext()) {
                    if (!props.has(names.next())) {
                        return false;
                    }
                }
            }
            Iterator<Map.Entry<String, JsonNode>> propIt = props.fields();
            while (propIt.hasNext()) {
                Map.Entry<String, JsonNode> e = propIt.next();
                if (value.has(e.getKey()) && !validates(e.getValue(), value.get(e.getKey()))) {
                    return false;
                }
            }
            return true;
        }
        if ("array".equals(type)) {
            if (!value.isArray()) {
                return false;
            }
            JsonNode items = schema.path("items");
            for (JsonNode element : value) {
                if (!validates(items, element)) {
                    return false;
                }
            }
            return true;
        }
        if (type != null) {
            return switch (type) {
                case "integer" -> value.isIntegralNumber();
                case "string" -> value.isTextual() || value.isNull();
                case "boolean" -> value.isBoolean();
                default -> true;
            };
        }
        // type as array (e.g. ["string","null"]) or absent → accept (the branch-discriminating power is the
        // required-key + additionalProperties checks above).
        List<String> typeUnion = new ArrayList<>();
        for (JsonNode t : schema.path("type")) {
            typeUnion.add(t.asText());
        }
        if (typeUnion.isEmpty()) {
            return true;
        }
        if (value.isNull()) {
            return typeUnion.contains("null");
        }
        return true;
    }
}
