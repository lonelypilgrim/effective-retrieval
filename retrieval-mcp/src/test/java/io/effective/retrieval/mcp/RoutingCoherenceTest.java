package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 372, FR-010 / FR-011 / FR-012 — the served routing metadata must not instruct a host to do
 * something impossible.
 *
 * <p>Feature 269 shipped {@code whenToUse} / {@code useInsteadOf} / {@code pairsWith} /
 * {@code avoidWhen} / {@code nextCalls} as <b>metadata only</b>, guarded for <i>reference liveness</i>
 * ({@code RoutingCatalogReferencesTest}) and <i>catalog↔registry bijection</i>
 * ({@code RoutingCatalogBijectionTest}). Neither guard reads what the metadata <b>means</b>, and at
 * HEAD that left two live contradictions:
 *
 * <ul>
 *   <li>{@code get_artifact} and {@code describe_artifact_structure} each declared precedence over
 *       the other — an unsatisfiable instruction; and</li>
 *   <li>{@code search_source} claimed precedence over {@code search_artifacts} while its own served
 *       manual reads <i>"FALLBACK, subordinate to search_artifacts. Use ONLY when… search_artifacts
 *       is empty"</i>, and its own {@code avoidWhen} agreed with the manual.</li>
 * </ul>
 *
 * <p><b>Why the rules are pure functions over their inputs.</b> A rule that reads the committed
 * catalog internally cannot be planted against, so the only evidence it works would be that it fired
 * once on the real file — evidence which <i>expires</i> the moment that file is corrected. Features
 * 360 and 371 both shipped controls that had quietly become constant-true. These take their data as
 * an argument, so each is exercised in both directions permanently: green on the served catalog
 * ({@link #theServedCatalogIsCoherent()}), red on a planted fixture.
 *
 * <p><b>FR-012 takes two arguments and that is deliberate.</b> Subordination is read from
 * {@link #SUBORDINATION}, a committed mapping — never by parsing manual prose. A guard whose
 * correctness depends on English phrasing is how feature 371 produced seven counting errors and a
 * text scan that flagged its own javadoc.
 *
 * <p><b>Deliberately NOT a rule: {@code avoidWhen} prose.</b> The obvious fourth rule — "{@code
 * useInsteadOf} must not contradict {@code avoidWhen}" — cannot fire. {@code search_source}'s
 * {@code avoidWhen} reads "A typed artifact lookup would be more precise" and never contains the
 * string {@code search_artifacts}, so a peer-id scan passes straight over the live contradiction.
 * That correction is a reviewed catalog edit (FR-014), verified by reading the diff, not by a guard.
 */
class RoutingCoherenceTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Tool → the tools its own served {@code MANUAL} declares it subordinate to (FR-012, A-3).
     *
     * <p>Committed data, pinned by {@link #theSubordinationMappingIsExactlyThis()} so widening it is
     * a reviewed diff rather than a quiet edit — the treatment feature 371 gave its exemption list
     * after learning that an exemption a future reader cannot see is how an audit rots.
     */
    static final Map<String, Set<String>> SUBORDINATION =
            Map.of("search_source", Set.of("search_artifacts"));

    // ---------------------------------------------------------------- the three rules

    /** FR-010 — no two tools may each name the other in {@code useInsteadOf}. */
    static List<String> antisymmetry(Map<String, Map<String, List<String>>> routing) {
        Set<String> seen = new LinkedHashSet<>();
        List<String> violations = new ArrayList<>();
        for (Map.Entry<String, Map<String, List<String>>> e : routing.entrySet()) {
            for (String peer : useInsteadOf(routing, e.getKey())) {
                if (useInsteadOf(routing, peer).contains(e.getKey())) {
                    String pair = e.getKey().compareTo(peer) < 0
                            ? e.getKey() + " <-> " + peer : peer + " <-> " + e.getKey();
                    if (seen.add(pair)) {
                        violations.add(pair);
                    }
                }
            }
        }
        return violations;
    }

    /**
     * FR-011 — no tool may name the same peer in both {@code useInsteadOf} and {@code nextCalls}.
     * "I am preferred over X" and "call X next" cannot both hold.
     */
    static List<String> deferenceConsistency(Map<String, Map<String, List<String>>> routing) {
        List<String> violations = new ArrayList<>();
        for (String tool : routing.keySet()) {
            Set<String> both = new TreeSet<>(useInsteadOf(routing, tool));
            both.retainAll(field(routing, tool, "nextCalls"));
            if (!both.isEmpty()) {
                violations.add(tool + " -> " + both);
            }
        }
        return violations;
    }

    /** FR-012 — a tool declared subordinate must not claim precedence over its superior. */
    static List<String> subordinationRespected(Map<String, Map<String, List<String>>> routing,
                                               Map<String, Set<String>> subordination) {
        List<String> violations = new ArrayList<>();
        for (Map.Entry<String, Set<String>> e : subordination.entrySet()) {
            Set<String> claimed = new TreeSet<>(useInsteadOf(routing, e.getKey()));
            claimed.retainAll(e.getValue());
            if (!claimed.isEmpty()) {
                violations.add(e.getKey() + " claims precedence over its superior " + claimed);
            }
        }
        return violations;
    }

    private static List<String> useInsteadOf(Map<String, Map<String, List<String>>> routing, String tool) {
        return field(routing, tool, "useInsteadOf");
    }

    private static List<String> field(Map<String, Map<String, List<String>>> routing, String tool,
                                      String name) {
        return routing.getOrDefault(tool, Map.of()).getOrDefault(name, List.of());
    }

    // ---------------------------------------------------------------- the served catalog

    /** Reads the SERVED routing records — the same surface an agent sees, not the raw file. */
    private static Map<String, Map<String, List<String>>> servedRouting() {
        Map<String, Map<String, List<String>>> out = new LinkedHashMap<>();
        for (PluginToolDescriptor d : McpServerMain.gatewayForTier(true).descriptors().stream()
                .sorted(java.util.Comparator.comparing(PluginToolDescriptor::name))
                .collect(Collectors.toList())) {
            JsonNode record = JSON.valueToTree(ToolDocsService.docs(d.name(), "routing"));
            Map<String, List<String>> fields = new LinkedHashMap<>();
            for (String f : List.of("useInsteadOf", "pairsWith", "nextCalls")) {
                List<String> values = new ArrayList<>();
                record.path(f).forEach(n -> values.add(n.asText()));
                fields.put(f, values);
            }
            out.put(d.name(), fields);
        }
        return out;
    }

    private static Map<String, Map<String, List<String>>> fixture(String... spec) {
        // spec entries look like "tool|useInsteadOf=a,b|nextCalls=c"
        Map<String, Map<String, List<String>>> routing = new LinkedHashMap<>();
        for (String entry : spec) {
            String[] parts = entry.split("\\|");
            Map<String, List<String>> fields = new LinkedHashMap<>();
            for (int i = 1; i < parts.length; i++) {
                String[] kv = parts[i].split("=", 2);
                fields.put(kv[0], kv.length < 2 || kv[1].isEmpty() ? List.of() : List.of(kv[1].split(",")));
            }
            routing.put(parts[0], fields);
        }
        return routing;
    }

    // ---------------------------------------------------------------- lasting GREEN oracle (T026)

    @Test
    @DisplayName("the SERVED routing catalog satisfies all three coherence rules")
    void theServedCatalogIsCoherent() {
        Map<String, Map<String, List<String>>> routing = servedRouting();

        // The first version of this guard asserted routing.size() == descriptors().size() -- TRUE BY
        // CONSTRUCTION, since servedRouting() puts exactly one entry per descriptor. If
        // ToolDocsService returned an EMPTY record for every tool, that assertion still passed and all
        // three rules below still passed, vacuously: precisely the condition its own rationale named.
        // The final Opus review caught it. This asserts the CONTENT is real instead.
        long withPrecedence = routing.values().stream()
                .filter(fields -> !fields.getOrDefault("useInsteadOf", List.of()).isEmpty())
                .count();
        assertThat(withPrecedence)
                .as("the served records must actually carry precedence data, or the three rules below "
                        + "are satisfied by an empty map rather than by a coherent catalog. The "
                        + "baseline measured 10 before this feature corrected two of them")
                .isEqualTo(8);

        // SOFT assertions deliberately: a hard assertion stops at the first rule and hides the other
        // two, so a red run would report one violation and leave a reader believing it is the only
        // one. On the pre-fix catalog this reports all three at once.
        org.assertj.core.api.SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(antisymmetry(routing))
                    .as("FR-010: two tools each claiming precedence over the other is an "
                            + "unsatisfiable instruction to a host")
                    .isEmpty();
            softly.assertThat(deferenceConsistency(routing))
                    .as("FR-011: a tool naming the same peer in useInsteadOf and nextCalls says both "
                            + "'I am preferred over X' and 'call X next'")
                    .isEmpty();
            softly.assertThat(subordinationRespected(routing, SUBORDINATION))
                    .as("FR-012: a tool whose own manual declares it subordinate must not claim "
                            + "precedence over its superior")
                    .isEmpty();
        });
    }

    @Test
    @DisplayName("the subordination mapping is exactly this — widening it must be a reviewed diff")
    void theSubordinationMappingIsExactlyThis() {
        assertThat(SUBORDINATION).containsExactly(
                java.util.Map.entry("search_source", Set.of("search_artifacts")));
    }

    // ---------------------------------------------------------------- lasting RED controls (T019-T022)

    @Test
    @DisplayName("PLANT: antisymmetry finds a 2-cycle")
    void antisymmetryFindsAPlantedCycle() {
        List<String> violations = antisymmetry(fixture(
                "alpha|useInsteadOf=beta",
                "beta|useInsteadOf=alpha",
                "gamma|useInsteadOf="));

        assertThat(violations).containsExactly("alpha <-> beta");
    }

    @Test
    @DisplayName("PLANT: deferenceConsistency finds a useInsteadOf/nextCalls clash")
    void deferenceConsistencyFindsAPlantedClash() {
        List<String> violations = deferenceConsistency(fixture(
                "alpha|useInsteadOf=beta|nextCalls=beta",
                "gamma|useInsteadOf=delta|nextCalls=epsilon"));

        assertThat(violations).containsExactly("alpha -> [beta]");
    }

    @Test
    @DisplayName("PLANT: subordinationRespected finds a subordinate claiming precedence")
    void subordinationRespectedFindsAPlantedClash() {
        List<String> violations = subordinationRespected(
                fixture("lexical|useInsteadOf=typed", "typed|useInsteadOf="),
                Map.of("lexical", Set.of("typed")));

        assertThat(violations).containsExactly("lexical claims precedence over its superior [typed]");
    }

    @Test
    @DisplayName("NEGATIVE CONTROL: a coherent map yields zero violations from all three rules")
    void aCoherentMapYieldsNoViolations() {
        // A rule that fires on clean input is as broken as one that stays silent on dirty input.
        Map<String, Map<String, List<String>>> coherent = fixture(
                "typed|useInsteadOf=|nextCalls=fragment",
                "lexical|useInsteadOf=|nextCalls=fragment",
                "fragment|useInsteadOf=|nextCalls=");

        assertThat(antisymmetry(coherent)).isEmpty();
        assertThat(deferenceConsistency(coherent)).isEmpty();
        assertThat(subordinationRespected(coherent, Map.of("lexical", Set.of("typed")))).isEmpty();
    }
}
