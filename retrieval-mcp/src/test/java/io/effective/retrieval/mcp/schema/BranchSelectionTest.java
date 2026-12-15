package io.effective.retrieval.mcp.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 399 (T004a, T004d, T004e, FR-003) — branch selection, on synthetic schemas.
 *
 * <p>No fixture: the point is the RULE, and a live page cannot exercise a tie or prove that the
 * ignore is keyed on declared type rather than on a constant.
 */
class BranchSelectionTest {

    private static Map<String, Object> branch(List<String> required, Map<String, Object> props) {
        return Map.of("type", "object", "required", required, "properties", props);
    }

    private static ServedSchemas seamOf(List<Map<String, Object>> branches) {
        Map<String, Object> output = Map.of("oneOf", branches);
        return ServedSchemas.over((tool, section) -> "output".equals(section) ? output : Map.of(),
                List.of("t"));
    }

    /** T004d — the ignore must be keyed on declared TYPE, and it must change the winner. */
    @Test
    void theTypeBasedIgnoreDecidesTheWinner() {
        // A: requires one droppable key (absent) + the boolean `truncated` (absent).
        // B: requires two droppable keys, both absent.
        // Counting `truncated` -> A has 2 misses, B has 2 -> a TIE and no winner.
        // Ignoring it by type -> A has 1, B has 2 -> A wins.
        Map<String, Object> a = branch(List.of("rows", "truncated"),
                Map.of("rows", Map.of("type", "array"), "truncated", Map.of("type", "boolean")));
        Map<String, Object> b = branch(List.of("x", "y"),
                Map.of("x", Map.of("type", "array"), "y", Map.of("type", "object")));

        ServedSchemas seam = seamOf(List.of(a, b));
        ServedSchemas.OutputBranch chosen = seam.selectBranch("t", Set.of("generationId"));

        assertThat(chosen.required())
                .as("the boolean absence must NOT count: Rule 1 preserves false, so it says nothing "
                        + "about which branch the page claims. Counting it makes this a tie.")
                .containsExactly("rows", "truncated");
    }

    /** T004e — a genuine tie fails loudly instead of picking by declaration order. */
    @Test
    void aTieFailsLoudly() {
        Map<String, Object> a = branch(List.of("p"), Map.of("p", Map.of("type", "array")));
        Map<String, Object> b = branch(List.of("q"), Map.of("q", Map.of("type", "array")));

        assertThatThrownBy(() -> seamOf(List.of(a, b)).selectBranch("t", Set.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("tie");
    }

    @Test
    void theDeferralBranchIsNeverACandidate() {
        Map<String, Object> success = branch(List.of("rows"), Map.of("rows", Map.of("type", "array")));
        Map<String, Object> deferral = branch(List.of("resultHandle"),
                Map.of("resultHandle", Map.of("type", "string"), "status", Map.of("const", "deferred")));

        ServedSchemas.OutputBranch chosen =
                seamOf(List.of(success, deferral)).selectBranch("t", Set.of());

        assertThat(chosen.required()).containsExactly("rows");
    }

    @Test
    void deferredConstIsExcludedButReaderStatusEnumRemainsACandidate() {
        Map<String, Object> carrier = branch(List.of("status", "caveat"),
                Map.of("status", Map.of("type", "string"), "caveat", Map.of("type", "string")));
        Map<String, Object> control = branch(List.of("status", "snapshotId", "meta"),
                Map.of("status", Map.of("type", "string", "enum", List.of("stale", "expired", "deferred")),
                        "snapshotId", Map.of("type", "string"), "meta", Map.of("type", "object"),
                        "resultHandle", Map.of("type", "string")));
        ServedSchemas seam = seamOf(List.of(control, carrier));
        assertThat(seam.nonDeferralBranches("t")).hasSize(2);
        assertThat(seam.selectBranch("t", Set.of("status", "snapshotId", "meta", "resultHandle")).index()).isZero();
        assertThat(seam.selectBranch("t", Set.of("status", "caveat")).index()).isEqualTo(1);
        Map<String, Object> deferred = branch(List.of("status", "resultHandle", "snapshotId", "meta"),
                Map.of("status", Map.of("const", "deferred"), "resultHandle", Map.of("type", "string"),
                        "snapshotId", Map.of("type", "string"), "meta", Map.of("type", "object")));
        assertThat(seamOf(List.of(carrier, deferred)).nonDeferralBranches("t")).hasSize(1);
    }

    /** T004a — the inertness pin: FR-003 is load-bearing for exactly one tool in the live catalog. */
    @Test
    void catalogHasOnlyTheKnownNonDeferralBranches() {
        ServedSchemas seam = ServedSchemas.served();
        for (String tool : seam.names()) {
            // Feature 507: resolve_symbol gained its UNAVAILABLE branch (index_unavailable), so it has 4.
            // Feature 518: reply families the schemas did not describe became branches (plan D5): get_tool_docs per
            // section family, get_cluster_info list/none/one, and a not-found or failure branch on five tools;
            // read_cached_result gained the originating-payload branch.
            int expected = switch (tool) {
                case "get_tool_docs" -> 6;
                case "resolve_symbol" -> 4;
                // Feature 523: trace_boundary_flow's forward, reverse, no-rows and gateway-bound branches.
                case "trace_boundary_flow" -> 4;
                // Feature 533: manage_project_index gained the receipts answer and receipts refusal branches.
                case "manage_project_index" -> 4;
                case "query_graph", "check_facts", "validate_refactoring", "get_cluster_info", "read_cached_result" -> 3;
                // Target proof, forward flow and a whole-proof delivery omission (539).
                case "explain_related" -> 3;
                case "impact", "detect_smells", "describe_artifact_structure", "get_artifact", "get_code_fragment",
                        "assemble_fix_context" -> 2;
                default -> 1;
            };
            assertThat(seam.nonDeferralBranches(tool))
                    .as("%s non-deferral branch count — a SECOND multi-branch tool would enter "
                            + "best-match selection with no FR-003b protection on its unclaimed "
                            + "branches, silently", tool)
                    .hasSize(expected);
        }
    }

    @Test
    void missingRequiredConstDiscriminatorCannotClaimAnEmptyNormalPage() {
        Map<String, Object> normal = branch(List.of("status", "rows", "confidence", "diagnostics"),
                Map.of("status", Map.of("type", "string"), "rows", Map.of("type", "array"),
                        "confidence", Map.of("type", "object"), "diagnostics", Map.of("type", "array")));
        Map<String, Object> refusal = branch(List.of("status", "truncated", "truncation"),
                Map.of("status", Map.of("const", "refused"), "truncated", Map.of("type", "boolean", "const", true),
                        "truncation", Map.of("type", "object")));
        ServedSchemas seam = seamOf(List.of(normal, refusal));
        assertThat(seam.selectBranch("t", Set.of("status")).index()).isZero();
        assertThat(seam.selectBranch("t", Set.of("status", "truncated", "truncation")).index()).isEqualTo(1);
    }

    @Test
    void simpleForbiddenPresenceRejectsOnlyTheIneligibleBranch() {
        Map<String, Object> success = branch(List.of("origin", "freshness"),
                Map.of("origin", Map.of("type", "string"), "freshness", Map.of("type", "string")));
        Map<String, Object> fallback = new java.util.LinkedHashMap<>(branch(List.of("freshness", "truncation"),
                Map.of("freshness", Map.of("type", "string"), "truncation", Map.of("type", "object"))));
        fallback.put("not", Map.of("required", List.of("origin")));
        assertThat(seamOf(List.of(success, fallback)).selectBranch("t", Set.of("origin", "freshness", "truncation")).index())
                .isZero();
        assertThat(seamOf(List.of(success, fallback)).selectBranch("t", Set.of("freshness", "truncation")).index())
                .isEqualTo(1);
        fallback.put("not", Map.of("required", List.of("origin"), "properties", Map.of("origin", Map.of("const", "special"))));
        assertThatThrownBy(() -> seamOf(List.of(success, fallback)).selectBranch("t", Set.of("origin", "freshness", "truncation")))
                .as("a key-only selector cannot evaluate a value-aware not clause")
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("tie");
    }

    @Test
    void anyOfSingleKeyExclusionRejectsTheBranchWhenAnyListedKeyIsPresent() {
        // Feature 507: resolve_symbol's UNAVAILABLE branch forbids unique, candidates and noExactMatch.
        Map<String, Object> none = branch(List.of("noExactMatch", "generationId"),
                Map.of("noExactMatch", Map.of("const", true), "generationId", Map.of("type", "string")));
        Map<String, Object> unavailable = new java.util.LinkedHashMap<>(branch(List.of("generationId"),
                Map.of("generationId", Map.of("type", "string"))));
        unavailable.put("not", Map.of("anyOf", List.of(Map.of("required", List.of("unique")),
                Map.of("required", List.of("noExactMatch")))));
        assertThat(seamOf(List.of(none, unavailable)).selectBranch("t", Set.of("noExactMatch", "generationId")).index())
                .as("a marked page is excluded from the unavailable branch").isZero();
        assertThat(seamOf(List.of(none, unavailable)).selectBranch("t", Set.of("generationId")).index())
                .as("an unmarked page cannot claim the const-discriminated branch").isEqualTo(1);
        // Without the exclusion the marked page would tie; a non-single-key disjunct is not read as one.
        unavailable.put("not", Map.of("anyOf", List.of(Map.of("required", List.of("unique", "noExactMatch")))));
        assertThatThrownBy(() -> seamOf(List.of(none, unavailable)).selectBranch("t", Set.of("noExactMatch", "generationId")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("tie");
    }

    @Test
    void positiveAnyOfSingleKeyRequiresOneListedKeyOnTheWire() {
        // Feature 523: trace_boundary_flow's family branches claim a page only when one of their row keys is present.
        Map<String, Object> forward = new java.util.LinkedHashMap<>(branch(List.of("subject"),
                Map.of("subject", Map.of("type", "string"), "candidates", Map.of("type", "array"))));
        forward.put("anyOf", List.of(Map.of("required", List.of("candidates")),
                Map.of("required", List.of("tables"))));
        Map<String, Object> none = new java.util.LinkedHashMap<>(branch(List.of("subject"),
                Map.of("subject", Map.of("type", "string"), "diagnostics", Map.of("type", "array"))));
        none.put("not", Map.of("anyOf", List.of(Map.of("required", List.of("candidates")),
                Map.of("required", List.of("tables")))));
        ServedSchemas seam = seamOf(List.of(forward, none));
        assertThat(seam.selectBranch("t", Set.of("subject", "diagnostics")).index())
                .as("a page with no listed key cannot claim the anyOf branch").isEqualTo(1);
        assertThat(seam.selectBranch("t", Set.of("subject", "tables")).index())
                .as("one listed key claims it").isZero();
        // Without the positive rule the row-less page would tie both branches at 0 misses; a disjunct that is not
        // a single required key is not read as one.
        forward.put("anyOf", List.of(Map.of("required", List.of("candidates", "tables"))));
        assertThatThrownBy(() -> seamOf(List.of(forward, none)).selectBranch("t", Set.of("subject", "diagnostics")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("tie");
    }

    @Test
    void readerControlRemainsCoveredWhenItGainsATypedPayloadAlternative() {
        ServedSchemas seam = ServedSchemas.served();
        // Feature 518: + the status-less originating-payload branch (a delivery-* reply served verbatim).
        assertThat(seam.outputBranches("read_cached_result")).hasSize(3);
        assertThat(seam.nonDeferralBranches("read_cached_result")).hasSize(3);
        assertThat(seam.nonDeferralBranches("read_cached_result").get(0).properties()).containsKey("resultHandle");
        assertThat(seam.outputBranches("find_unreferenced")).hasSize(2);
        assertThat(seam.nonDeferralBranches("find_unreferenced")).hasSize(1);
    }

    @Test
    void everyExcludedBranchIsTheDeferralEnvelope() {
        ServedSchemas seam = ServedSchemas.served();
        for (String tool : seam.names()) {
            List<ServedSchemas.OutputBranch> all = seam.outputBranches(tool);
            if (all.size() == 1) {
                continue;
            }
            List<ServedSchemas.OutputBranch> kept = seam.nonDeferralBranches(tool);
            all.stream().filter(b -> !kept.contains(b)).forEach(b ->
                    assertThat(b.properties())
                            .as("%s: an excluded branch declares a deferred status and resultHandle", tool)
                            .containsKey("resultHandle"));
            all.stream().filter(b -> !kept.contains(b)).forEach(b ->
                    assertThat(b.node().path("properties").path("status").path("const").asText()).isEqualTo("deferred"));
        }
    }
}
