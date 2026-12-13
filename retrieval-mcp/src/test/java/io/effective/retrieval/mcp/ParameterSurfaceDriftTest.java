package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 312 US3 (FR-013..FR-018a) — the drift guard. See
 * {@code specs/312-mcp-search-controls-schema/contracts/parameter-surface.md}.
 *
 * <p>For every registered tool, exactly one of:
 * <ol>
 *   <li><b>covered</b> — its advertised parameter set EQUALS its accepted parameter set; or</li>
 *   <li><b>self-validating</b> — it is {@code query_graph} or {@code structural_search}, which reject
 *       unknown nested parameters with their own code and are deliberately absent from the central
 *       allow-list.</li>
 * </ol>
 *
 * <p>There is no third case and <b>no exemption list</b>. Nine parameters were added to the accepted
 * list on one tool and nobody touched the advertised list, nine separate times; six more went the same
 * way on six other tools. This test is what makes the tenth impossible to miss.
 */
class ParameterSurfaceDriftTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Deliberately absent from the central allow-list — they self-reject (McpServerMain FR-015). */
    private static final Set<String> SELF_VALIDATING = Set.of("query_graph", "structural_search");

    private static TreeSet<String> registeredTools() {
        return McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(PluginToolDescriptor::name)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static TreeSet<String> advertised(String tool) {
        JsonNode props = JSON.valueToTree(ToolDocsService.docs(tool, "params")).path("properties");
        TreeSet<String> names = new TreeSet<>();
        props.fieldNames().forEachRemaining(names::add);
        return names;
    }

    /** The whole surface as {tool -> (advertised, accepted)}; accepted is null for self-validating. */
    private static Map<String, Map.Entry<Set<String>, Set<String>>> surface() {
        Map<String, Map.Entry<Set<String>, Set<String>>> out = new LinkedHashMap<>();
        for (String tool : registeredTools()) {
            Set<String> accepted = McpServerMain.allowedKeysFor(tool);
            out.put(tool, Map.entry(advertised(tool),
                    accepted == null ? Set.of() : new TreeSet<>(accepted)));
        }
        return out;
    }

    // ---- FR-013 / FR-014: both directions, on the real tree ------------------------------------

    @Test
    void everyCoveredToolAdvertisesExactlyWhatItAccepts() {
        List<String> violations = violationsOf(surface(), SELF_VALIDATING);
        assertThat(violations)
                .as("a tool that accepts a parameter it never advertises leaves an agent unable to "
                        + "discover it; a tool that advertises one it does not accept fails the call "
                        + "with invalid_parameters BEFORE the tool is reached (FR-013/FR-014)")
                .isEmpty();
    }

    @Test
    void theSelfValidatingToolsAreNamedRatherThanSilentlySkipped() {
        // FR-015: an unexplained skip is how a real gap hides behind a documented one.
        TreeSet<String> registered = registeredTools();
        for (String tool : SELF_VALIDATING) {
            assertThat(registered).as("%s must still be a registered tool", tool).contains(tool);
            assertThat(McpServerMain.allowedKeysFor(tool))
                    .as("%s is deliberately outside the central allow-list because it self-rejects", tool)
                    .isNull();
        }
        assertThat(McpServerMain.centralUnknownKeyTools())
                .as("and neither may drift INTO the central map without this test being revisited")
                .doesNotContain("query_graph", "structural_search");
    }

    // ---- FR-018: anti-vacuity -------------------------------------------------------------------

    @Test
    void theGuardExaminesTheWholeSurfaceAndSaysHowMuchOfIt() {
        assertThat(coverageViolationsOf(surface(), SELF_VALIDATING))
                .as("the surface must be 30 registered = 28 centrally gated + 2 self-validating; a "
                        + "surface that shrank would otherwise iterate zero tools and 'pass'")
                .isEmpty();
    }

    // ---- FR-017 / TQ-006: the guard is PROVEN to fail, in all three ways -------------------------

    @Test
    void removingADeclarationIsCaught() {
        // Direction 1: accepted but unadvertised — the 15 real violations this feature fixed.
        Map<String, Map.Entry<Set<String>, Set<String>>> mutated = surface();
        Map.Entry<Set<String>, Set<String>> entry = mutated.get("search_artifacts");
        TreeSet<String> advertisedMinusOne = new TreeSet<>(entry.getKey());
        advertisedMinusOne.remove("graphExpand");
        mutated.put("search_artifacts", Map.entry(advertisedMinusOne, entry.getValue()));

        List<String> violations = violationsOf(mutated, SELF_VALIDATING);
        assertThat(violations).hasSize(1);
        assertThat(violations.get(0))
                .as("the failure must name BOTH the tool and the parameter, or it is not actionable")
                .contains("search_artifacts")
                .contains("graphExpand")
                .contains("accepted but not advertised");
    }

    @Test
    void advertisingSomethingUnacceptedIsCaught() {
        // Direction 2: advertised but unaccepted. ZERO real violations exist today, which makes this
        // the direction most likely to be written wrong and never noticed — hence the mutation.
        Map<String, Map.Entry<Set<String>, Set<String>>> mutated = surface();
        Map.Entry<Set<String>, Set<String>> entry = mutated.get("traverse");
        TreeSet<String> advertisedPlusOne = new TreeSet<>(entry.getKey());
        advertisedPlusOne.add("notARealParameter");
        mutated.put("traverse", Map.entry(advertisedPlusOne, entry.getValue()));

        List<String> violations = violationsOf(mutated, SELF_VALIDATING);
        assertThat(violations).hasSize(1);
        assertThat(violations.get(0))
                .contains("traverse")
                .contains("notARealParameter")
                .contains("advertised but not accepted");
    }

    @Test
    void anEmptySurfaceIsCaughtRatherThanPassingVacuously() {
        // FR-018 / TQ-006. An earlier version of this test asserted `violationsOf(empty).isEmpty()` and
        // `0 < 29` — two tautologies over a literal empty map, which the fresh-Opus final reviewer
        // correctly called out as a proof that cannot fail. It is now run through the SAME
        // `coverageViolationsOf` predicate the live assertion calls, so a broken predicate fails here too.
        Map<String, Map.Entry<Set<String>, Set<String>>> empty = new LinkedHashMap<>();
        assertThat(coverageViolationsOf(empty, SELF_VALIDATING))
                .as("an empty surface must be REPORTED, not silently accepted — the pair-wise loop finds "
                        + "no violations in it, so only the coverage predicate can catch it")
                .isNotEmpty()
                .anySatisfy(v -> assertThat(v).contains("registered tools: expected 30, found 0"));

        // A surface that is the RIGHT SIZE but mis-partitioned must fail too — and must fail for the
        // right REASON. Swapping a self-validating tool for a differently-named one keeps the size at
        // 30, so the size branch cannot fire; the covered count moves to 29, so that branch DOES also
        // fire. What isolates the membership branch here is therefore the MESSAGE-SPECIFIC assertion,
        // not the input. (An earlier comment claimed the input isolated it. It does not — caught on
        // re-review, and it matters because "only X can fire" is the kind of claim that stops the next
        // reader from checking.)
        //
        // The first version of this block merely dropped `query_graph` and asserted `.isNotEmpty()`.
        // The fresh-Opus re-review showed that was STILL an overclaim: dropping a tool takes size to
        // 29, so the size branch fires first and the membership branch stayed unexercised — deleting
        // it outright left this test green. Same failure class as the one this proof exists to fix,
        // one level down. Hence message-specific assertions from here on.
        Map<String, Map.Entry<Set<String>, Set<String>>> misPartitioned = surface();
        Map.Entry<Set<String>, Set<String>> displaced = misPartitioned.remove("query_graph");
        misPartitioned.put("query_graph_renamed", displaced);
        assertThat(misPartitioned).as("the swap preserves the surface SIZE").hasSize(30);
        assertThat(coverageViolationsOf(misPartitioned, SELF_VALIDATING))
                .as("the membership branch must name the missing tool — the covered-count branch also "
                        + "fires here, so only this message proves the membership branch ran")
                .anySatisfy(v -> assertThat(v)
                        .contains("self-validating tool 'query_graph' is no longer registered"));

        // And dropping one outright must be caught by BOTH branches, named separately so the two can
        // never again be mistaken for each other.
        Map<String, Map.Entry<Set<String>, Set<String>>> missing = surface();
        missing.remove("query_graph");
        assertThat(coverageViolationsOf(missing, SELF_VALIDATING))
                .anySatisfy(v -> assertThat(v).contains("registered tools: expected 30, found 29"))
                .anySatisfy(v -> assertThat(v)
                        .contains("self-validating tool 'query_graph' is no longer registered"));
    }

    /**
     * FR-018's anti-vacuity rule as a predicate, shared by the live assertion and its breakage proof so
     * the two cannot diverge — the whole point of a proof is that it exercises the real check.
     */
    private static List<String> coverageViolationsOf(
            Map<String, Map.Entry<Set<String>, Set<String>>> surface, Set<String> selfValidating) {
        List<String> violations = new ArrayList<>();
        if (surface.size() != 30) {
            violations.add("registered tools: expected 30, found " + surface.size());
        }
        long covered = surface.keySet().stream().filter(t -> !selfValidating.contains(t)).count();
        if (covered != 28L) {
            violations.add("centrally gated tools: expected 28, found " + covered);
        }
        if (selfValidating.size() != 2) {
            violations.add("self-validating tools: expected 2, found " + selfValidating.size());
        }
        for (String tool : selfValidating) {
            if (!surface.containsKey(tool)) {
                violations.add("self-validating tool '" + tool + "' is no longer registered");
            }
        }
        return violations;
    }

    /** The rule itself, extracted so the real tree and the mutated copies run identical logic. */
    private static List<String> violationsOf(
            Map<String, Map.Entry<Set<String>, Set<String>>> surface, Set<String> selfValidating) {
        List<String> violations = new ArrayList<>();
        surface.forEach((tool, sets) -> {
            if (selfValidating.contains(tool)) {
                return;
            }
            TreeSet<String> missing = new TreeSet<>(sets.getValue());
            missing.removeAll(sets.getKey());
            missing.forEach(p -> violations.add(
                    tool + ": '" + p + "' is accepted but not advertised"));
            TreeSet<String> extra = new TreeSet<>(sets.getKey());
            extra.removeAll(sets.getValue());
            extra.forEach(p -> violations.add(
                    tool + ": '" + p + "' is advertised but not accepted"));
        });
        return violations;
    }
}
