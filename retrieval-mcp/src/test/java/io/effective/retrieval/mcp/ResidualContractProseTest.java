package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Feature 399 (T012, T013a, FR-006) — the contract sentence names EXACTLY the keys that left.
 *
 * <p>Feature 398 shipped one boilerplate sentence pasted onto three branches, promising
 * `followupHandles` on a tool with no such property. "Only keys the branch declares" is necessary
 * and not sufficient: the distinctive contract here is the key SET, and a sentence naming a
 * remaining `required` key — or a Class B key, for which `absent ≡ null ≡ empty` would be false —
 * is wrong in a way no other guard in this feature can see.
 */
class ResidualContractProseTest {

    /** T007's frozen CLASS-A set: tool → the keys removed from its SELECTED branch. */
    static final Map<String, Set<String>> REMOVED = new LinkedHashMap<>();

    /**
     * Feature 518: keys that left a branch's {@code required} because a served reply in some state omits them
     * (the served-reply conformance guard observed it), although the single page recorded here carries them.
     * They are named by the branch's contract sentence like a {@link #REMOVED} key, but they are NOT expected
     * to be absent on this recorded page, so the still-absent and anti-overshoot checks read REMOVED only.
     */
    static final Map<String, Set<String>> WIDENED_518 = new LinkedHashMap<>();

    static {
        REMOVED.put("search_source", Set.of("diagnostics"));
        REMOVED.put("get_code_fragment", Set.of("diagnostics"));
        REMOVED.put("query_graph", Set.of("diagnostics"));
        REMOVED.put("resolve_symbol", Set.of("diagnostics"));
        REMOVED.put("get_test_coverage", Set.of("entries"));
        REMOVED.put("recommend_tests", Set.of("directEvidenceTests", "extendedTests"));
        REMOVED.put("describe_artifact_structure", Set.of("followupHandles", "truncation"));
        REMOVED.put("validate_refactoring", Set.of("findings", "missingEvidence"));
        REMOVED.put("impact", Set.of("impacted", "responseConfidence"));
        REMOVED.put("get_artifact", Set.of("diagnostics", "error"));
        // Feature 518: 399 recorded a flow page (no `to`) against the path branch and removed from/freshness/style,
        // which every path reply carries. The flow family now has its own branch, the three are required again,
        // and the recorded request is a path page (OutputRequiredResidualTest.request).
        REMOVED.put("explain_related", Set.of("diagnostics", "paths"));
        REMOVED.put("manage_project_index",
                Set.of("completedAt", "queuePosition", "requestedAt", "startedAt"));

        WIDENED_518.put("search_source", Set.of("hits", "followupHandles"));
        WIDENED_518.put("describe_artifact_structure", Set.of("sections", "diagnostics"));
        WIDENED_518.put("impact", Set.of("diagnostics"));
        WIDENED_518.put("explain_related", Set.of("generationId"));
    }

    /** Every key a branch's contract sentence must name: {@link #REMOVED} plus {@link #WIDENED_518}. */
    static Map<String, Set<String>> named() {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        REMOVED.forEach((tool, keys) -> out.put(tool, new TreeSet<>(keys)));
        WIDENED_518.forEach((tool, keys) -> out.computeIfAbsent(tool, t -> new TreeSet<>()).addAll(keys));
        return out;
    }

    private final ServedSchemas seam = ServedSchemas.served();

    /** The keys a branch's contract sentence names, parsed from the served description. */
    private static Set<String> namedKeys(String prose) {
        int from = prose.indexOf("for ");
        int to = prose.indexOf(" an absent key");
        if (from < 0 || to < 0 || to < from) {
            return Set.of();
        }
        Set<String> out = new TreeSet<>();
        for (String part : prose.substring(from + 4, to).split(",| and ")) {
            String name = part.trim();
            if (!name.isEmpty()) {
                out.add(name);
            }
        }
        return out;
    }

    /**
     * The branch the tool's page ACTUALLY claimed, via FR-003's selection rule — not
     * {@code nonDeferralBranches(tool).get(0)}, which is right at HEAD and would silently stop being
     * right the moment a page claimed a different branch. Determining the claimed branch is the one
     * thing FR-003 exists to do; a guard that hardcodes index 0 is not using it.
     */
    private ServedSchemas.OutputBranch selectedBranch(String tool) {
        Set<String> wire = OutputRequiredConformanceTest.wireKeys(
                OutputRequiredResidualTest.fixture()
                        .invoke(tool, OutputRequiredResidualTest.request(tool).orElseThrow()));
        return seam.selectBranch(tool, wire);
    }

    @Test
    void everyEditedBranchNamesExactlyTheKeysThatLeft() {
        List<String> problems = new ArrayList<>();
        named().forEach((tool, removed) -> {
            String prose = selectedBranch(tool).node().path("description").asText("");
            Set<String> named = namedKeys(prose);
            if (!named.equals(new TreeSet<>(removed))) {
                problems.add("%s names %s, removed %s".formatted(tool, named, new TreeSet<>(removed)));
            }
            if (!prose.toLowerCase(Locale.ROOT).contains("absent = null = empty")) {
                problems.add(tool + " does not state the absent = null = empty contract");
            }
        });
        assertThat(problems)
                .as("FR-006: the sentence must name exactly the keys that left this branch's "
                        + "`required` — not a superset, not a remaining required key, and never a "
                        + "Class B key, for which the equivalence would be false")
                .isEmpty();
    }

    /** T013a — the removal delta equals the freeze, exactly. */
    @Test
    void theRemovalDeltaEqualsTheFrozenClassASet() {
        List<String> problems = new ArrayList<>();
        named().forEach((tool, removed) -> {
            Set<String> required = new TreeSet<>(selectedBranch(tool).required());
            removed.forEach(key -> {
                if (required.contains(key)) {
                    problems.add(tool + "." + key + " was frozen as CLASS-A but is still required");
                }
            });
        });
        assertThat(problems)
                .as("every frozen CLASS-A key must have left its branch's `required`")
                .isEmpty();
    }

    /**
     * T014 / SC-005 — Rule 1 must still DROP them. After FR-006 the conformance guard only checks
     * `required ⊆ wire`, which emitting the keys would satisfy just as well; this is the half that
     * proves the fix was to the claim and not to the behaviour, and `#280`/`#387`/`#394` all rest on
     * Rule 1 dropping empties.
     */
    @Test
    void everyRemovedKeyIsStillAbsentOnTheWire() {
        List<String> reappeared = new ArrayList<>();
        REMOVED.forEach((tool, removed) -> {
            Set<String> wire = OutputRequiredConformanceTest.wireKeys(
                    OutputRequiredResidualTest.fixture().invoke(tool, OutputRequiredResidualTest.request(tool).orElseThrow()));
            removed.stream().filter(wire::contains)
                    .forEach(key -> reappeared.add(tool + "." + key));
        });
        assertThat(reappeared)
                .as("a key removed from `required` because Rule 1 drops it must still be dropped; "
                        + "if it reappears the fix was made to the behaviour, not to the claim")
                .isEmpty();
    }

    /** FR-003b — the branches `resolve_symbol`'s page did not claim are untouched. */
    @Test
    void resolveSymbolsUnclaimedBranchesAreUnchanged() {
        List<ServedSchemas.OutputBranch> branches = seam.nonDeferralBranches("resolve_symbol");
        // Feature 507 (FR-004): a fourth branch, UNAVAILABLE, admits the index_unavailable reply.
        assertThat(branches).hasSize(4);
        // Feature 505 FR-010: the candidates branch is now observed (ResolveSymbolLocationSchemaTest
        // .aCandidatesPageWithoutDiagnosticsValidatesWithOrWithoutLocation): a plain ambiguous reply has no
        // diagnostics on the wire, so that one key left `required`, as it had on the unique branch.
        assertThat(branches.get(1).required())
                .as("the candidates branch loses only diagnostics, the key an observed page showed absent")
                .containsExactly("candidates", "omittedCount", "truncated", "generationId",
                        "freshness");
        // Feature 507 (FR-004): the none branch keys on noExactMatch, the key a served NONE reply carries,
        // in place of the empty `none` map the serializer always stripped.
        assertThat(branches.get(2).required())
                .as("the none branch keys on the marker")
                .containsExactly("noExactMatch", "generationId", "freshness", "diagnostics");
        assertThat(branches.get(3).required())
                .as("the unavailable branch")
                .containsExactly("freshness", "diagnostics");
    }
}
