package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.McpServerMain;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 370 (FR-016b, FR-016c): the two build-failing completeness guards.
 *
 * <p>Both bijection the LIVE gateway registration, not a hand-maintained list. That is the whole
 * point: a new tool must not be able to fall quietly out of every published count, and a
 * predicate-bearing pair must not be able to name a parameter the tool does not declare. Modelled
 * on {@code RoutingCatalogBijectionTest}, which is this project's established shape for exactly
 * this class of drift.
 */
class TraceCommittedResourcesTest {

    private static final Set<String> LEGAL_CLASSES = Set.of("composite", "hit-list", "fragment", "other");

    private final TraceConfigResources resources = TraceConfigResources.load();

    private static Set<String> registeredTools() {
        return McpServerMain.gatewayForTier(true).descriptors().stream()
                .map(PluginToolDescriptor::name)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    // ---------------------------------------------------------------- FR-016b

    @Test
    void everyRegisteredToolIsClassified() {
        Set<String> registered = registeredTools();
        Set<String> classified = resources.toolClasses().keySet();

        assertThat(classified)
                .as("a registered tool with no class would fall out of every count")
                .containsAll(registered);
    }

    @Test
    void everyClassifiedToolIsRegistered() {
        Set<String> registered = registeredTools();

        assertThat(registered)
                .as("a classified tool that is not registered is stale committed data")
                .containsAll(resources.toolClasses().keySet());
    }

    @Test
    void everyClassIsOneOfTheFourLegalValues() {
        assertThat(resources.toolClasses().values()).isSubsetOf(LEGAL_CLASSES);
    }

    @Test
    void eachCountBearingClassHasAtLeastOneMember() {
        // A class with no members makes its count structurally always zero, which would satisfy the
        // sabotage suite by never moving -- the same vacuity FR-016c guards on the other side.
        for (String required : List.of("composite", "hit-list", "fragment")) {
            assertThat(resources.toolClasses().values())
                    .as("class '%s' has no member tool", required)
                    .contains(required);
        }
    }

    // ---------------------------------------------------------------- FR-016c

    @Test
    void thePredicateMappingIsNotEmpty() {
        assertThat(resources.predicateParameters())
                .as("an empty mapping makes count (d) always zero")
                .isNotEmpty();
    }

    @Test
    void everyPredicateBearingPairNamesARegisteredToolAndADeclaredParameter() {
        Set<String> registered = registeredTools();
        DeclaredParameters declared = DeclaredParameters.forTools(registered);

        resources.predicateParameters().forEach((tool, parameters) -> {
            assertThat(registered).as("predicate mapping names unregistered tool '%s'", tool).contains(tool);
            for (String parameter : parameters) {
                assertThat(declared.declares(tool, parameter))
                        .as("tool '%s' does not declare parameter '%s'", tool, parameter)
                        .isTrue();
            }
        });
    }

    @Test
    void anEmptyPredicateMappingIsRejectedRatherThanDegradedTo() {
        // Asserted on the parser directly. The guard must fail LOUDLY: if it degraded to an empty
        // mapping, count (d) would idle at zero forever and the sabotage suite would report a pass
        // it did not earn -- the exact vacuity FR-016c exists to prevent.
        JsonNode empty = ResponseJson.mapper().createArrayNode();

        assertThatThrownBy(() -> TraceConfigResources.parsePredicateParameters(empty))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("vacuous");
    }

    @Test
    void aPredicateEntryMissingItsParameterIsRejected() throws Exception {
        JsonNode malformed = ResponseJson.mapper()
                .readTree("[{\"tool\":\"search_source\"}]");

        assertThatThrownBy(() -> TraceConfigResources.parsePredicateParameters(malformed))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("missing tool or parameter");
    }

    @Test
    void emptyToolClassesAndEmptyCountRulesAreBothRejected() {
        JsonNode emptyObject = ResponseJson.mapper().createObjectNode();
        JsonNode emptyArray = ResponseJson.mapper().createArrayNode();

        assertThatThrownBy(() -> TraceConfigResources.parseToolClasses(emptyObject))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> TraceConfigResources.parseCountRules(emptyArray))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FR-021");
    }

    // ---------------------------------------------------------------- FR-020

    @Test
    void allFourCountRulesArePublishedWithTheirBlockedItems() {
        assertThat(resources.countRules()).hasSize(4);
        assertThat(resources.countRules().stream().map(TraceConfigResources.CountRule::name))
                .containsExactlyInAnyOrder(
                        "compositeVsPrimitiveTrajectories",
                        "repeatCallIncidence",
                        "hitListFollowThrough",
                        "identifierShapedArrivals");
        assertThat(resources.countRules().stream().map(TraceConfigResources.CountRule::blockedItem))
                .containsExactlyInAnyOrder("empryo-rank-4", "empryo-rank-7", "roadmap-241", "roadmap-247");
    }

    @Test
    void everyCountRuleKindIsSupportedBySummariser() {
        assertThat(resources.countRules().stream().map(TraceConfigResources.CountRule::kind))
                .containsExactlyInAnyOrder("trajectory", "repeat", "followThrough", "identifierArrival");
    }

    @Test
    void unclassifiedToolsFallBackToOtherRatherThanThrowingOnTheCallPath() {
        assertThat(resources.classOf("no_such_tool")).isEqualTo("other");
        assertThat(resources.predicateParametersOf("no_such_tool")).isEmpty();
    }
}
