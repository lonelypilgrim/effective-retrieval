package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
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
 * Feature 269 (US1/US4, FR-001/FR-002a/FR-008/FR-009): the load-bearing bijection guard. It runs over the
 * SERVED {@code catalog} payload — {@code ToolDocsService.docs(null, "catalog")} (the exact JSON the MCP/CLI
 * surface emits) — NOT the raw resource or the model in isolation, so a dispatch/slicing bug that served an
 * incomplete or altered family map fails even when the underlying data is correct.
 *
 * <p>Asserts: (a) {@code families[*].id} equals EXACTLY the fixed 8-family order; (b) the multiset union of
 * every family's {@code primary}+{@code secondary} is a TRUE bijection with the live Advanced-tier registry
 * (set-equal both directions AND every multiplicity == 1); (c) intra-family {@code primary}/{@code secondary}
 * disjointness. PLUS pure-logic regressions proving the multiset diff catches a synthetic dropped/phantom
 * name and a within-one-family duplicate — the logic, not just today's data.
 */
class RoutingCatalogBijectionTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final List<String> EXPECTED_FAMILY_ORDER = List.of(
            "start", "inspect", "relate", "assemble", "verify", "audit", "operate", "support");

    /** The authoritative live surface — the SAME source ToolDocsCatalogDriftTest reads. */
    private static Set<String> registeredAdvancedToolNames() {
        return McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(PluginToolDescriptor::name)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static JsonNode servedCatalog() {
        return JSON.valueToTree(ToolDocsService.docs(null, "catalog"));
    }

    @Test
    void servedCatalogHasExactlyTheEightFamiliesInFixedOrder() {
        JsonNode families = servedCatalog().get("families");
        List<String> ids = new ArrayList<>();
        families.forEach(f -> ids.add(f.get("id").asText()));

        assertThat(ids)
                .as("catalog must list exactly the 8 fixed families in start->support order")
                .containsExactlyElementsOf(EXPECTED_FAMILY_ORDER);
    }

    @Test
    void coveredToolsAreATrueMultisetBijectionWithTheLiveRegistry() {
        List<String> covered = flattenCovered(servedCatalog());
        Set<String> registered = registeredAdvancedToolNames();

        // (a) distinct-set equality both directions.
        Set<String> distinctCovered = new TreeSet<>(covered);
        Set<String> registeredButUncovered = new TreeSet<>(registered);
        registeredButUncovered.removeAll(distinctCovered);
        Set<String> coveredButUnregistered = new TreeSet<>(distinctCovered);
        coveredButUnregistered.removeAll(registered);

        assertThat(registeredButUncovered)
                .as("live tools missing from the catalog (offenders): %s", registeredButUncovered)
                .isEmpty();
        assertThat(coveredButUnregistered)
                .as("catalog entries for non-registered tools (offenders): %s", coveredButUnregistered)
                .isEmpty();
        assertThat(distinctCovered)
                .as("covered distinct set must equal the live Advanced surface")
                .isEqualTo(registered);

        // (b) every multiplicity == 1 across the WHOLE flattened multiset.
        Map<String, Long> multiplicity = multiset(covered);
        List<String> duplicated = multiplicity.entrySet().stream()
                .filter(e -> e.getValue() != 1L)
                .map(Map.Entry::getKey)
                .sorted()
                .collect(Collectors.toList());
        assertThat(duplicated)
                .as("each tool must appear EXACTLY once across all family lists (offenders): %s", duplicated)
                .isEmpty();
    }

    @Test
    void primaryAndSecondaryAreDisjointWithinEachFamily() {
        JsonNode families = servedCatalog().get("families");
        families.forEach(family -> {
            String id = family.get("id").asText();
            Set<String> primary = new TreeSet<>(textList(family.get("primary")));
            Set<String> secondary = new TreeSet<>(textList(family.get("secondary")));
            Set<String> overlap = new TreeSet<>(primary);
            overlap.retainAll(secondary);
            assertThat(overlap)
                    .as("family '%s' primary/secondary must be disjoint (overlap): %s", id, overlap)
                    .isEmpty();
        });
    }

    @Test
    void multisetDiffLogicCatchesSyntheticDropAndPhantom() {
        // Pure-logic regression — no production mutation. Derive a synthetic covered multiset from the live
        // surface, drop one real name, add one phantom, and prove the both-directions diff reports exactly
        // those two.
        List<String> registered = new ArrayList<>(registeredAdvancedToolNames());
        String dropped = registered.get(0);
        String phantom = "synthetic_phantom_tool";

        List<String> synthetic = new ArrayList<>(registered);
        synthetic.remove(dropped);
        synthetic.add(phantom);

        Set<String> distinct = new TreeSet<>(synthetic);
        Set<String> live = new TreeSet<>(registered);
        Set<String> missing = new TreeSet<>(live);
        missing.removeAll(distinct);
        Set<String> extra = new TreeSet<>(distinct);
        extra.removeAll(live);

        assertThat(missing).as("drop direction").containsExactly(dropped);
        assertThat(extra).as("phantom direction").containsExactly(phantom);
    }

    @Test
    void multiplicityCheckCatchesIntraFamilyDuplicateEvenWhenSetUnionPasses() {
        // A name duplicated within ONE family list keeps the distinct set equal to the live surface (set-union
        // false-greens), but the FR-008(b) multiplicity check must catch it.
        List<String> registered = new ArrayList<>(registeredAdvancedToolNames());
        String duplicated = registered.get(0);

        List<String> covered = new ArrayList<>(registered);
        covered.add(duplicated); // same name twice

        // Set-union would pass:
        assertThat(new TreeSet<>(covered)).isEqualTo(new TreeSet<>(registered));
        // Multiplicity catches it:
        Map<String, Long> multiplicity = multiset(covered);
        assertThat(multiplicity.get(duplicated)).as("duplicate must register multiplicity 2").isEqualTo(2L);
    }

    private static List<String> flattenCovered(JsonNode catalog) {
        List<String> covered = new ArrayList<>();
        catalog.get("families").forEach(family -> {
            covered.addAll(textList(family.get("primary")));
            covered.addAll(textList(family.get("secondary")));
        });
        return covered;
    }

    private static List<String> textList(JsonNode arrayNode) {
        List<String> out = new ArrayList<>();
        if (arrayNode != null && arrayNode.isArray()) {
            arrayNode.forEach(n -> out.add(n.asText()));
        }
        return out;
    }

    private static Map<String, Long> multiset(List<String> names) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String name : names) {
            counts.merge(name, 1L, Long::sum);
        }
        return counts;
    }
}
