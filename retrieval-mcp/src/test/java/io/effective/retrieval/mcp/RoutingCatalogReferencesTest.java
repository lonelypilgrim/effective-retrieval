package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.RoutingCatalog;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 269 (US1/US2/US3, FR-002/FR-004/FR-005/FR-010/FR-010a): reference-integrity + completeness guards.
 *
 * <ul>
 *   <li>FR-002: each family's {@code recommendedNext} ∈ section vocab, ≠ {@code all}, and when per-tool the
 *       family has ≥1 tool; {@code nextCallHint} non-empty.</li>
 *   <li>FR-004: exactly the 5 pinned recipe ids+titles in order.</li>
 *   <li>FR-005: every live tool has a complete routing record (all 5 fields present), checked via the SERVED
 *       {@code docs(name,"routing")} payload, even under the registry source of truth.</li>
 *   <li>FR-010: every list reference (useInsteadOf/pairsWith/nextCalls + workflow step tools) is a live
 *       tool.</li>
 *   <li>FR-010a: every prose tool-shaped token resolves to a live tool (denylist always-fails removed
 *       names); positive + negative fixtures prove discrimination.</li>
 * </ul>
 */
class RoutingCatalogReferencesTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Set<String> PER_TOOL_SECTIONS =
            Set.of("params", "output", "manual", "examples", "routing");
    private static final Set<String> SECTION_VOCAB =
            Set.of("params", "output", "manual", "examples", "catalog", "workflows", "routing");
    private static final Pattern TOOL_SHAPE = Pattern.compile("[a-z][a-z0-9_]*");
    private static final String REMOVED_TOOL = "recommend_next_steps";

    private static Set<String> liveTools() {
        return McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(PluginToolDescriptor::name)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    // ---- FR-002: family recommendedNext + pairing + nextCallHint ----

    @Test
    void everyFamilyRecommendedNextIsASectionAndNeverAll() {
        JsonNode families = JSON.valueToTree(ToolDocsService.docs(null, "catalog")).get("families");
        families.forEach(family -> {
            String id = family.get("id").asText();
            String next = family.get("recommendedNext").asText();
            assertThat(SECTION_VOCAB)
                    .as("family '%s' recommendedNext '%s' must be a non-all section", id, next)
                    .contains(next);
            assertThat(next).as("family '%s' recommendedNext must NOT be 'all'", id).isNotEqualTo("all");

            if (PER_TOOL_SECTIONS.contains(next)) {
                int tools = family.get("primary").size() + family.get("secondary").size();
                assertThat(tools)
                        .as("family '%s' has a per-tool recommendedNext but no tool to pair with", id)
                        .isGreaterThanOrEqualTo(1);
            }
        });
    }

    @Test
    void everyFamilyHasANonEmptyNextCallHintSteeringToThisFamily() {
        JsonNode families = JSON.valueToTree(ToolDocsService.docs(null, "catalog")).get("families");
        families.forEach(family -> {
            String id = family.get("id").asText();
            JsonNode hint = family.get("nextCallHint");
            assertThat(hint).as("family '%s' must carry a nextCallHint", id).isNotNull();
            assertThat(hint.asText())
                    .as("family '%s' nextCallHint must be non-empty and steer to a tool from this family", id)
                    .isNotBlank()
                    .containsIgnoringCase("this family");
        });
    }

    // ---- FR-004: workflow ids + titles ----

    @Test
    void workflowsAreExactlyTheFivePinnedIdsAndTitlesInOrder() {
        JsonNode workflows = JSON.valueToTree(ToolDocsService.docs(null, "workflows")).get("workflows");
        List<String> ids = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        workflows.forEach(w -> {
            ids.add(w.get("id").asText());
            titles.add(w.get("title").asText());
        });

        assertThat(ids).containsExactly(
                "understand-feature", "modify-method", "review-change",
                "debug-stack-trace", "audit-architecture");
        assertThat(titles).containsExactly(
                "Understand a feature", "Modify one method", "Review a change",
                "Debug a stack trace", "Audit architecture");
    }

    // ---- FR-005: routing completeness via the SERVED surface ----

    @Test
    void everyLiveToolHasAnEXPLICITRoutingEntryInTheData() {
        // FR-005 rationale: a newly registered tool must not ship with MISSING routing metadata. The served
        // routingFor() synthesizes an all-empty record via getOrDefault, so the served-record guard below
        // alone cannot tell "no entry" from "all-empty entry". This guard closes that gap by asserting the
        // catalog.json `routing` block's key set is a TRUE bijection with the live registry — the same drift
        // class FR-008 enforces for families. A tool added to the registry but forgotten in catalog.json
        // fails HERE.
        assertThat(new TreeSet<>(RoutingCatalog.instance().routingToolNames()))
                .as("routing block must carry an explicit record for EXACTLY the live registered surface")
                .isEqualTo(liveTools());
    }

    @Test
    void everyLiveToolHasACompleteServedRoutingRecord() {
        Set<String> live = liveTools();
        for (String tool : live) {
            JsonNode record = JSON.valueToTree(ToolDocsService.docs(tool, "routing"));
            assertThat(record.has("toolName")).as("%s routing missing toolName", tool).isTrue();
            assertThat(record.get("toolName").asText()).isEqualTo(tool);
            for (String field : List.of("whenToUse", "useInsteadOf", "pairsWith", "avoidWhen", "nextCalls")) {
                assertThat(record.has(field))
                        .as("%s routing record missing field '%s' (must be present, empty-where-N/A)", tool, field)
                        .isTrue();
                assertThat(record.get(field).isNull())
                        .as("%s routing field '%s' must never be null", tool, field)
                        .isFalse();
            }
        }
    }

    // ---- Wire-shape contract: the deliberate absent-equiv-empty compaction (Cursor diff-gate finding) ----

    @Test
    void servedObjectAlwaysCarriesAllFiveFieldsAndNonEmptyValuesSurviveTheWire() {
        // The served OBJECT uniformly carries all five fields (FR-005), and ANY non-empty value is present on
        // the wire.
        //
        // Feature 372 (FR-013/TQ-007): this test previously used get_artifact and pinned
        // "useInsteadOf":["describe_artifact_structure"] as expected bytes -- which was HALF OF A
        // MUTUAL CYCLE. describe_artifact_structure declared precedence right back, so the served
        // catalog told a host each tool was preferred over the other, and this assertion held that
        // contradiction in place as an expectation. get_artifact's useInsteadOf is now empty (its own
        // avoidWhen and nextCalls both defer to describe_artifact_structure, so it was the wrong
        // side), and the example moves to describe_artifact_structure -- the COHERENT side, which
        // still carries a non-empty useInsteadOf and so still exercises what this test is for.
        Object served = ToolDocsService.docs("describe_artifact_structure", "routing");
        JsonNode object = JSON.valueToTree(served);
        for (String field : List.of("whenToUse", "useInsteadOf", "pairsWith", "avoidWhen", "nextCalls")) {
            assertThat(object.has(field)).as("served Object must carry %s", field).isTrue();
        }
        String wire = ResponseJson.toJson(served);
        assertThat(wire)
                .as("non-empty routing values survive the wire compaction")
                .contains("\"useInsteadOf\":[\"get_artifact\"]")
                .contains("\"nextCalls\":[\"get_code_fragment\",\"impact\"]");
    }

    @Test
    void emptyRoutingFieldsAreStrippedFromTheWireLikeEveryOtherToolField() {
        // get_code_fragment has empty useInsteadOf + nextCalls. Per the surface-wide ResponseJson
        // absent-equiv-empty convention, those empties are stripped from the wire bytes — routing is NOT
        // special cased. This pins the DELIBERATE decision so it cannot silently regress to a one-off shape.
        Object served = ToolDocsService.docs("get_code_fragment", "routing");
        JsonNode object = JSON.valueToTree(served);
        // Object level: all five present, empties are genuinely empty (not null).
        assertThat(object.get("useInsteadOf").isArray()).isTrue();
        assertThat(object.get("useInsteadOf")).isEmpty();
        assertThat(object.get("nextCalls")).isEmpty();
        // Wire level: empties stripped (the documented surface convention).
        String wire = ResponseJson.toJson(served);
        assertThat(wire)
                .as("empty routing lists are compacted off the wire, same as any tool's empty field")
                .doesNotContain("useInsteadOf")
                .doesNotContain("nextCalls")
                .contains("\"toolName\":\"get_code_fragment\"")
                .contains("pairsWith"); // a non-empty list survives
    }

    // ---- FR-010: list references resolve to live tools ----

    @Test
    void everyListReferenceResolvesToALiveTool() {
        Set<String> live = liveTools();
        List<String> refs = RoutingCatalog.instance().allReferencedTools();
        Set<String> dangling = refs.stream()
                .filter(r -> !live.contains(r))
                .collect(Collectors.toCollection(TreeSet::new));
        assertThat(dangling)
                .as("dangling list references (routing lists + workflow steps) to non-live tools: %s", dangling)
                .isEmpty();
        // The removed tool must never appear.
        assertThat(refs).doesNotContain(REMOVED_TOOL);
    }

    // ---- FR-010a: prose tool-token scan ----

    @Test
    void proseStringsNameNoNonLiveToolTokens() {
        Set<String> live = liveTools();
        List<String> offenders = new ArrayList<>();
        for (String prose : RoutingCatalog.instance().proseStrings()) {
            for (String token : danglingProseTokens(prose, live)) {
                offenders.add(token + "  (in: \"" + prose + "\")");
            }
        }
        assertThat(offenders)
                .as("prose strings must not name a removed/phantom tool-shaped token: %s", offenders)
                .isEmpty();
    }

    @Test
    void proseScanFlagsASyntheticRemovedToolReference() {
        // POSITIVE fixture: prose naming the removed tool is detected.
        Set<String> live = liveTools();
        List<String> tokens = danglingProseTokens(
                "This used to call recommend_next_steps to suggest follow-ups.", live);
        assertThat(tokens).contains(REMOVED_TOOL);
    }

    @Test
    void proseScanPassesOrdinaryProseWithNoToolToken() {
        // NEGATIVE fixture: ordinary prose with no tool-shaped multi-word token passes clean.
        Set<String> live = liveTools();
        List<String> tokens = danglingProseTokens(
                "Use this first to orient before drilling into a specific class.", live);
        assertThat(tokens).isEmpty();
    }

    /**
     * Extract tool-shaped tokens from {@code prose} that are NOT live tools. A token offends when it is the
     * known-removed tool (always, regardless of shape) OR it has the {@code *_*} multi-segment shape AND is
     * not a live tool. Single-word lowercase prose words (e.g. "orient", "class") are intentionally ignored
     * to avoid false positives — a tool name always carries at least one underscore on this surface.
     */
    private static List<String> danglingProseTokens(String prose, Set<String> live) {
        List<String> offenders = new ArrayList<>();
        Matcher m = TOOL_SHAPE.matcher(prose);
        Set<String> seen = new LinkedHashSet<>();
        while (m.find()) {
            String token = m.group();
            if (!seen.add(token)) {
                continue;
            }
            if (token.equals(REMOVED_TOOL)) {
                offenders.add(token);
                continue;
            }
            boolean toolShaped = token.contains("_");
            if (toolShaped && !live.contains(token)) {
                offenders.add(token);
            }
        }
        return offenders;
    }
}
