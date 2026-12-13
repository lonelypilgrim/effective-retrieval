package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.FactResponseSchemaTest.matchesSchema;
import static io.effective.retrieval.mcp.OutputClosureFixture.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.fixcontext.FixContextReadModel;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 440 (US1, FR-002/003/009/010/011) — real replies from the real gateway validate against the output
 * schema exactly as {@code get_tool_docs} serves it.
 *
 * <p>Before 440 the served output schemas of these three tools referenced definitions that only existed at the
 * resource root, which is never served. Once the references resolved, the real replies exposed sixteen more
 * mismatches (FR-004 stops in spec rounds 2 to 4, {@code evidence/extra-mismatch.json}): thirteen nested
 * {@code required} keys that Rule 1 strips when empty or null, and three stale neighbour identity names. A reply is validated in its restored form
 * ({@code {...KDefaults, ...row}}), which is the consumer contract the server documents.
 *
 * <p>Every witness first asserts the fixture facts that put the relocated definitions into the reply, so a pass
 * cannot be vacuous, and every positive whose reply carries relocated content has a negative inside a relocated
 * or corrected definition.
 */
public class OutputClosureReplyTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir Path root;

    private static JsonNode served(String tool) {
        return ServedSchemas.served().outputSchema(tool);
    }

    private JsonNode reply(State state, String tool, Map<String, Object> args) throws Exception {
        try (var fixture = new OutputClosureFixture(root, state)) {
            return restore(JSON.readTree(fixture.call(tool, args)));
        }
    }

    /**
     * FR-011 — the documented row-defaults contract: for every object holding an array {@code K} and an object
     * {@code KDefaults}, each row becomes {@code {...KDefaults, ...row}} with {@code location} merged one level,
     * outer rows before nested arrays. The defaults key is dropped. Returns a restored copy; the input is untouched.
     */
    public static JsonNode restore(JsonNode value) {
        if (value.isArray()) {
            ArrayNode out = JSON.createArrayNode();
            value.forEach(item -> out.add(restore(item)));
            return out;
        }
        if (!value.isObject()) {
            return value.deepCopy();
        }
        ObjectNode out = JSON.createObjectNode();
        value.fields().forEachRemaining(entry -> {
            String key = entry.getKey();
            boolean defaultsOfAnArray = key.endsWith("Defaults") && entry.getValue().isObject()
                    && value.path(key.substring(0, key.length() - "Defaults".length())).isArray();
            if (defaultsOfAnArray) {
                return;
            }
            JsonNode defaults = value.path(key + "Defaults");
            if (entry.getValue().isArray() && defaults.isObject()) {
                ArrayNode rows = JSON.createArrayNode();
                for (JsonNode raw : entry.getValue()) {
                    ObjectNode row = ((ObjectNode) defaults).deepCopy();
                    row.setAll(((ObjectNode) raw).deepCopy());
                    if (defaults.path("location").isObject() && raw.path("location").isObject()) {
                        ObjectNode location = ((ObjectNode) defaults.get("location")).deepCopy();
                        location.setAll(((ObjectNode) raw.get("location")).deepCopy());
                        row.set("location", location);
                    }
                    rows.add(restore(row));
                }
                out.set(key, rows);
            } else {
                out.set(key, restore(entry.getValue()));
            }
        });
        return out;
    }

    /** Replaces an existing property with a wrong-typed value. */
    private static ObjectNode mutate(JsonNode reply, String pointer, String field, Object wrong) {
        ObjectNode copy = reply.deepCopy();
        ObjectNode parent = (ObjectNode) copy.at(pointer);
        assertThat(parent.has(field)).as("mutation target %s/%s exists", pointer, field).isTrue();
        parent.set(field, JSON.valueToTree(wrong));
        return copy;
    }

    /** Sets a property that may be absent on the wire (a key FR-009 removed from {@code required}). */
    private static ObjectNode inject(JsonNode reply, String pointer, String field, Object wrong) {
        ObjectNode copy = reply.deepCopy();
        JsonNode parent = copy.at(pointer);
        assertThat(parent.isObject()).as("injection parent %s is an object", pointer).isTrue();
        ((ObjectNode) parent).set(field, JSON.valueToTree(wrong));
        return copy;
    }

    @Test
    void architectureReplyConformsAndItsRelocatedListsAreEnforced() throws Exception {
        JsonNode reply = reply(State.INDEXED, "get_architecture", Map.of());
        assertThat(reply.path("kinds").path("entries")).as("countList populated").isNotEmpty();
        assertThat(reply.path("topDegree").path("anchors")).as("anchorList populated").isNotEmpty();

        assertThat(matchesSchema(served("get_architecture"), reply)).as("real reply: %s", reply).isTrue();
        assertThat(matchesSchema(served("get_architecture"),
                mutate(reply, "/kinds/entries/0", "count", "many"))).as("countList.entries[].count").isFalse();
        assertThat(matchesSchema(served("get_architecture"),
                mutate(reply, "/topDegree/anchors/0", "degree", "high"))).as("anchorList.anchors[].degree").isFalse();
    }

    @Test
    void unboundArchitectureReplyConforms() throws Exception {
        JsonNode reply = reply(State.UNBOUND, "get_architecture", Map.of());
        assertThat(reply.path("status").asText()).isEqualTo("architecture.not_indexed");
        assertThat(matchesSchema(served("get_architecture"), reply)).as("real reply: %s", reply).isTrue();
    }

    @Test
    void fixContextDirectPacketConformsAndEveryRelocatedOrCorrectedDefinitionIsEnforced() throws Exception {
        JsonNode reply = reply(State.INDEXED, "assemble_fix_context",
                Map.of("artifactId", HANDLE, "deliveryPolicy", "direct"));
        JsonNode callers = reply.path("callers");
        assertThat(callers.path("truncated").asBoolean()).as("callers truncate: %s", callers).isTrue();
        assertThat(callers.path("omittedCount").asInt()).isEqualTo(CALLERS - FixContextReadModel.MAX_CALLERS);
        assertThat(reply.path("packingEvidence").has("callers")).as("packingEvidence emitted").isTrue();
        assertThat(reply.path("callees").path("neighbors")).isNotEmpty();
        assertThat(reply.path("likelyChangeFiles").path("paths")).isNotEmpty();
        assertThat(reply.path("doNotTouchFiles").path("paths")).isNotEmpty();
        assertThat(reply.path("risk").isObject()).isTrue();
        // FR-009: keys removed from `required` are still emitted wherever they carry content.
        assertThat(reply.path("risk").path("subScores").findValues("reasons")).as("subScores[].reasons").isNotEmpty();
        assertThat(reply.path("risk").path("subScores").findValues("missingEvidence"))
                .as("subScores[].missingEvidence").isNotEmpty();
        // ...and pinned absent where FR-009's evidence observed them absent, so the absent-case witness stays real.
        List<JsonNode> subScores = new ArrayList<>();
        reply.path("risk").path("subScores").forEach(subScores::add);
        assertThat(subScores).as("a subScore without reasons").anyMatch(sub -> !sub.has("reasons"));
        assertThat(subScores).as("a subScore without missingEvidence").anyMatch(sub -> !sub.has("missingEvidence"));
        for (String key : List.of("/risk/configWarnings", "/packingEvidence/weights", "/packingEvidence/configWarnings")) {
            assertThat(reply.at(key).isMissingNode()).as("%s stripped on this packet", key).isTrue();
        }
        // FR-010: neighbours carry the uniform identity names.
        assertThat(callers.path("neighbors").get(0).has("id")).isTrue();
        assertThat(callers.path("neighbors").get(0).has("targetId")).isFalse();

        JsonNode schema = served("assemble_fix_context");
        assertThat(matchesSchema(schema, reply)).as("real reply: %s", reply).isTrue();
        assertThat(branches(schema, reply)).containsExactly(0);
        ObjectNode oldNamesOnly = reply.deepCopy();
        ((ArrayNode) oldNamesOnly.at("/callers/neighbors")).set(0, JSON.valueToTree(Map.of(
                "targetId", HANDLE, "targetKind", "java.method", "targetName", "call", "confidence", "EXACT",
                "resolutionStrategy", "unknown", "interfaceCoverage", false)));
        for (ObjectNode bad : List.of(
                mutate(reply, "/callers/neighbors/0", "id", 7),
                oldNamesOnly,
                mutate(reply, "/callers", "omittedCount", "one"),
                mutate(reply, "/likelyChangeFiles", "truncated", "no"),
                mutate(reply, "/risk", "dominantAxis", 3),
                mutate(reply, "/packingEvidence/callers", "kept", "fifty"),
                inject(reply, "/callers", "neighbors", "none"),
                inject(reply, "/likelyChangeFiles", "paths", 1),
                inject(reply, "/risk", "configWarnings", "none"),
                inject(reply, "/risk/subScores/0", "reasons", "none"),
                inject(reply, "/risk/subScores/0", "missingEvidence", 1),
                inject(reply, "/packingEvidence/callers", "weights", "none"),
                inject(reply, "/packingEvidence/callers", "configWarnings", 1))) {
            assertThat(branches(schema, bad)).as("no branch accepts %s", bad).isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"UNKNOWN_SUBJECT", "UNBOUND"})
    void fixContextWithoutAResolvableSubjectConforms(String variant) throws Exception {
        JsonNode reply = variant.equals("UNBOUND")
                ? reply(State.UNBOUND, "assemble_fix_context", Map.of("artifactId", HANDLE, "deliveryPolicy", "direct"))
                : reply(State.INDEXED, "assemble_fix_context", Map.of("artifactId", UNKNOWN, "deliveryPolicy", "direct"));
        assertThat(reply.path("callers").has("neighbors")).as("an empty list is stripped: %s", reply).isFalse();
        assertThat(reply.path("likelyChangeFiles").has("paths")).isFalse();
        JsonNode schema = served("assemble_fix_context");
        assertThat(matchesSchema(schema, reply)).as("real reply: %s", reply).isTrue();
        assertThat(branches(schema, mutate(reply, "/callers", "truncated", "no"))).as("neighborList.truncated").isEmpty();
    }

    @Test
    void fixContextDeferredEnvelopeConformsThroughTheDeferredBranch() throws Exception {
        JsonNode reply = reply(State.INDEXED, "assemble_fix_context",
                Map.of("artifactId", HANDLE, "deliveryPolicy", "defer"));
        assertThat(reply.path("status").asText()).as("a deferred envelope: %s", reply).isEqualTo("deferred");
        JsonNode schema = served("assemble_fix_context");
        assertThat(matchesSchema(schema, reply)).as("real envelope: %s", reply).isTrue();
        assertThat(branches(schema, reply)).containsExactly(1);
    }

    @Test
    void reviewRepliesConformForResolvedAndUnresolvedTargets() throws Exception {
        JsonNode resolved = reply(State.INDEXED, "assemble_review_context", Map.of("role", "code-reviewer",
                "targets", List.of(Map.of("ref", HANDLE, "kind", "artifactId"))));
        JsonNode unresolved = reply(State.INDEXED, "assemble_review_context", Map.of("role", "code-reviewer",
                "targets", List.of(Map.of("ref", UNKNOWN, "kind", "artifactId"))));
        assertThat(resolved.path("meta").path("resolvedTargets")).as("resolved: %s", resolved).hasSize(1);
        assertThat(resolved.path("meta").has("unresolvedTargets")).as("stripped when empty").isFalse();
        assertThat(unresolved.path("meta").path("unresolvedTargets")).as("unresolved: %s", unresolved).hasSize(1);
        // FR-009: present where the fixture gives them content, stripped (Rule 1) on the unresolved call.
        assertThat(resolved.path("meta").path("cursor").isTextual()).as("resolved cursor").isTrue();
        assertThat(resolved.path("deterministic").path("targets")).as("resolved targets").hasSize(1);
        for (String key : List.of("/meta/resolvedTargets", "/meta/cursor", "/deterministic/targets")) {
            assertThat(unresolved.at(key).isMissingNode()).as("unresolved %s stripped", key).isTrue();
        }
        // diagnostics: stripped when there are none, emitted with the target.unresolved warning otherwise.
        assertThat(resolved.at("/meta/diagnostics").isMissingNode()).as("resolved diagnostics stripped").isTrue();
        assertThat(unresolved.path("meta").path("diagnostics").findValuesAsText("code"))
                .as("unresolved diagnostics").contains("target.unresolved");
        assertThat(resolved.path("meta").path("generation").isObject()).as("resolved generation").isTrue();
        assertThat(unresolved.path("meta").path("generation").isObject()).as("unresolved generation").isTrue();

        JsonNode schema = served("assemble_review_context");
        assertThat(matchesSchema(schema, resolved)).as("real reply: %s", resolved).isTrue();
        assertThat(matchesSchema(schema, unresolved)).as("real reply: %s", unresolved).isTrue();
        assertThat(matchesSchema(schema, mutate(resolved, "/meta/resolvedTargets/0", "resolution", 1))).isFalse();
        assertThat(matchesSchema(schema, mutate(unresolved, "/meta/unresolvedTargets/0", "resolution", 1))).isFalse();
        assertThat(matchesSchema(schema, inject(resolved, "/meta", "unresolvedTargets", "none"))).isFalse();
        assertThat(matchesSchema(schema, inject(resolved, "/meta", "diagnostics", "none"))).isFalse();
        assertThat(matchesSchema(schema, inject(unresolved, "/meta", "resolvedTargets", "none"))).isFalse();
        assertThat(matchesSchema(schema, inject(unresolved, "/meta", "cursor", 7))).isFalse();
        assertThat(matchesSchema(schema, inject(unresolved, "/deterministic", "targets", "none"))).isFalse();
    }

    @Test
    void unboundReviewReplyConformsWithoutAGeneration() throws Exception {
        JsonNode reply = reply(State.UNBOUND, "assemble_review_context", Map.of("role", "code-reviewer",
                "targets", List.of(Map.of("ref", HANDLE, "kind", "artifactId"))));
        assertThat(reply.at("/meta/freshness").asText()).as("unbound: %s", reply).isEqualTo("NOT_INDEXED");
        assertThat(reply.path("meta").path("diagnostics").findValuesAsText("code")).contains("freshness.not_indexed");
        // FR-009: both generation ids are null, so Rule 1 strips them and then the empty map.
        assertThat(reply.at("/meta/generation").isMissingNode()).as("generation stripped").isTrue();

        JsonNode schema = served("assemble_review_context");
        assertThat(matchesSchema(schema, reply)).as("real reply: %s", reply).isTrue();
        assertThat(matchesSchema(schema, inject(reply, "/meta", "generation", "none"))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"get_architecture", "assemble_fix_context", "assemble_review_context"})
    void theAllSectionServesTheSameOutputSchema(String tool) {
        JsonNode all = JSON.valueToTree(ToolDocsService.docs(tool, "all"));
        assertThat(all.path("output")).isEqualTo(JSON.valueToTree(ToolDocsService.docs(tool, "output")));
    }

    @Test
    void restoreMergesRowDefaultsAndLocationsWithoutTouchingItsInput() throws Exception {
        JsonNode wire = JSON.readTree("""
                {"rows":[{"id":"a","location":{"line":1}},{"id":"b","kind":"own"}],
                 "rowsDefaults":{"kind":"shared","location":{"path":"A.java","line":0}},
                 "nested":{"items":[{"n":1}],"itemsDefaults":{"m":2}}}""");
        String before = wire.toString();

        JsonNode restored = restore(wire);

        assertThat(restored).isEqualTo(JSON.readTree("""
                {"rows":[{"kind":"shared","location":{"path":"A.java","line":1},"id":"a"},
                         {"kind":"own","location":{"path":"A.java","line":0},"id":"b"}],
                 "nested":{"items":[{"m":2,"n":1}]}}"""));
        assertThat(wire.toString()).as("input untouched").isEqualTo(before);
    }

    @Test
    void aCompactedRowFailsValidationUntilItIsRestored() throws Exception {
        JsonNode schema = JSON.readTree("""
                {"type":"object","properties":{"rows":{"type":"array","items":{"type":"object",
                 "required":["id","kind"],"properties":{"id":{"type":"string"},"kind":{"type":"string"}}}}}}""");
        JsonNode wire = JSON.readTree("""
                {"rows":[{"id":"a"}],"rowsDefaults":{"kind":"java.method"}}""");
        assertThat(matchesSchema(schema, wire)).as("raw compacted row").isFalse();
        assertThat(matchesSchema(schema, restore(wire))).as("restored row").isTrue();
    }

    /** Indexes of the {@code oneOf} branches that accept the value, each scoped with the output's own $defs. */
    static List<Integer> branches(JsonNode schema, JsonNode value) {
        List<Integer> result = new ArrayList<>();
        for (int i = 0; i < schema.path("oneOf").size(); i++) {
            ObjectNode scoped = ((ObjectNode) schema.path("oneOf").get(i)).deepCopy();
            if (schema.has("$defs")) scoped.set("$defs", schema.get("$defs"));
            if (matchesSchema(scoped, value)) result.add(i);
        }
        return result;
    }
}
