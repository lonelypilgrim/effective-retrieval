package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.output.EvidenceSummary;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 338 (FR-010, tasks T024/T025) — the two MCP output schemas whose envelope carries an
 * {@code evidence} key describe what is actually served there.
 *
 * <p><b>T025 as written was based on a false premise, and following it made things worse.</b> The
 * task said these schemas should {@code $ref} the served evidence item. They must not. Both keys are
 * populated by {@link EvidenceSummary#of} — a compact
 * {@code {count, bestConfidence, primary{...}}} <em>object</em>, not a list of served
 * {@link Evidence} records:
 * {@code ClusterPacketRenderer:88-91} and {@code DescribeArtifactStructureTool:155}.
 *
 * <p>The pre-338 declaration was already wrong — a bare {@code "type": "array"} for something that
 * is an object. The first attempt at T025 added {@code items: {$ref: evidence.schema.json}} on top,
 * which upgraded a vague wrong declaration into a specific false one: a generated client would have
 * expected a list of eight-field records and received a three-key summary. Caught by the round-2
 * review, not by the test that was written alongside it — that test substring-searched the file for
 * {@code "evidence.schema.json"} and validated nothing against real output, which is exactly the
 * shape of check that cannot notice it is describing the wrong thing.
 *
 * <p>So this class asserts the declaration against {@link EvidenceSummary#of} output rather than
 * against a string. That is the only form of this test that could have failed on the bug it now
 * guards.
 */
class EvidenceSchemaRefTest {

    /** The MCP output schemas whose envelope carries an {@code evidence} summary (T025). */
    private static final List<String> SCHEMAS_WITH_EVIDENCE = List.of(
            "get_cluster_info.schema.json",
            "describe_artifact_structure.schema.json");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode schema(String name) throws IOException {
        try (InputStream in = EvidenceSchemaRefTest.class.getResourceAsStream("/mcp/tools/" + name)) {
            assertThat(in).as("%s must be on the classpath", name).isNotNull();
            return MAPPER.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /** Every node under an {@code "evidence"} key anywhere in the schema, at any depth. */
    private static List<JsonNode> evidenceNodes(JsonNode root) {
        List<JsonNode> found = new ArrayList<>();
        collect(root, found);
        return found;
    }

    private static void collect(JsonNode node, List<JsonNode> found) {
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> field = it.next();
                if ("evidence".equals(field.getKey()) && field.getValue().isObject()
                        && field.getValue().has("type")) {
                    found.add(field.getValue());
                }
                collect(field.getValue(), found);
            }
        } else if (node.isArray()) {
            node.forEach(child -> collect(child, found));
        }
    }

    /** The served summary, with every optional key populated so the shape is maximal. */
    private static Map<String, Object> servedSummary() {
        return EvidenceSummary.of(List.of(new Evidence("java-source", "src/main/Widget.java",
                10, 40, "snippet", "declares", Confidence.EXACT, EvidencePrecision.PARTIAL_LINE)));
    }

    @Test
    @DisplayName("the envelope evidence declaration matches the keys EvidenceSummary actually emits")
    void theDeclarationMatchesTheServedShape() throws IOException {
        Map<String, Object> served = servedSummary();
        @SuppressWarnings("unchecked")
        Map<String, Object> servedPrimary = (Map<String, Object>) served.get("primary");

        for (String name : SCHEMAS_WITH_EVIDENCE) {
            // The ENVELOPE evidence node is the one whose declared properties include "count" —
            // describe_artifact_structure also carries a nested per-constraint evidence array with a
            // different shape, which this feature must not touch.
            JsonNode envelope = evidenceNodes(schema(name)).stream()
                    .filter(n -> n.path("properties").has("count"))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError(name + ": no envelope evidence summary"));

            assertThat(envelope.path("type").asText())
                    .as("%s: EvidenceSummary.of returns a Map, so the key is an object — declaring "
                            + "an array here promises a generated client a list it never receives",
                            name)
                    .isEqualTo("object");

            List<String> declared = new ArrayList<>();
            envelope.path("properties").fieldNames().forEachRemaining(declared::add);
            assertThat(declared)
                    .as("%s: the declared keys must be exactly what EvidenceSummary emits", name)
                    .containsExactlyInAnyOrderElementsOf(served.keySet());

            List<String> declaredPrimary = new ArrayList<>();
            envelope.path("properties").path("primary").path("properties").fieldNames()
                    .forEachRemaining(declaredPrimary::add);
            assertThat(declaredPrimary)
                    .as("%s: primary's declared keys must be exactly what primaryMap emits — "
                            + "including 338's precision, which is the only reason this feature "
                            + "touches these files at all", name)
                    .containsExactlyInAnyOrderElementsOf(servedPrimary.keySet());
        }
    }

    /*
     * DEFERRED, deliberately, with the reason recorded.
     * {@code evidence} is declared
     * {@code required} in both schemas, but {@code EvidenceSummary.of} returns {@code null} for an
     * empty list ({@code EvidenceSummary:38-40}) and both call sites guard on that, so the key is
     * OMITTED rather than emitted empty — and the empty case is reachable ({@code ClusterPacket:53}
     * normalises null evidence to {@code List.of()}). The declaration is therefore false, and it was
     * false before this feature.
     *
     * <p>338 does not fix it. Removing {@code evidence} from those arrays was attempted and
     * <em>reverted</em>: feature MADD pins the direct-branch required array <b>verbatim</b>
     * ({@code MaddOutputSchemaOneOfTest.inlineDirectBranchPreservesTheVerbatimRequiredArray}, its
     * FR-003), and the change turned that contract red along with {@code ResultHandleTest}. Honouring
     * one feature's honesty rule by breaking another's frozen contract is not this feature's call to
     * make; the fix belongs in a change that owns both.
     *
     * Recorded here rather than only in evidence.md, because this is where someone will be standing
     * when they wonder why theDeclarationMatchesTheServedShape checks the shape but not the
     * requiredness. Deliberately a BLOCK comment, not javadoc: a javadoc comment with no member of
     * its own attaches to the next declaration regardless of blank lines, which would have made this
     * the documentation of precisionMembersAndNoWrongRef and left its own closing sentence pointing
     * at the wrong method. Features 328 and 329 shipped that defect; this is the third sighting.
     */


    @Test
    @DisplayName("the published precision members equal the enum, and no served-record $ref is used")
    void precisionMembersAndNoWrongRef() throws IOException {
        List<String> members = java.util.Arrays.stream(EvidencePrecision.values())
                .map(Enum::name).toList();

        for (String name : SCHEMAS_WITH_EVIDENCE) {
            JsonNode envelope = evidenceNodes(schema(name)).stream()
                    .filter(n -> n.path("properties").has("count"))
                    .findFirst().orElseThrow();

            List<String> published = new ArrayList<>();
            envelope.path("properties").path("primary").path("properties").path("precision")
                    .path("enum").forEach(n -> published.add(n.asText()));
            assertThat(published)
                    .as("%s: the member list must equal the enum exactly", name)
                    .containsExactlyInAnyOrderElementsOf(members);

            try (InputStream in = EvidenceSchemaRefTest.class
                    .getResourceAsStream("/mcp/tools/" + name)) {
                String raw = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                assertThat(raw)
                        .as("%s must NOT point at the served-record schema: this key carries a "
                                + "summary, and the $ref would be a specific false promise", name)
                        .doesNotContain("evidence.schema.json");
            }
        }
    }
}
