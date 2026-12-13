package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Feature 199 (US2): the build-time drift guard. The {@link ToolDocsService} documentation catalog MUST be
 * set-equal — in BOTH directions — to the full Advanced-tier registered tool surface, so {@code get_tool_docs}
 * can never again silently reject a registered tool (and never document a phantom one). The authoritative
 * reference is {@code McpServerMain.gatewayForTier(true).descriptors()} mapped to {@code .name()} — NOT the
 * hand-maintained {@code McpServerMain.toolNames()} list that feature 441 retired (it omitted six registered tools).
 *
 * <p>The extraction lives in {@link RegisteredToolRoster#full()} (feature 441), the one test-side source of the
 * registered roster; this guard reads it rather than repeating the descriptor walk.
 */
class ToolDocsCatalogDriftTest {

    /** The authoritative registered surface: every Advanced-tier descriptor name. */
    private static Set<String> registeredAdvancedToolNames() {
        return RegisteredToolRoster.full();
    }

    @Test
    void documentedCatalogEqualsRegisteredSurfaceBothDirections() {
        Set<String> registered = registeredAdvancedToolNames();
        Set<String> documented = new TreeSet<>(ToolDocsService.toolNames());

        Set<String> registeredButUndocumented = new TreeSet<>(registered);
        registeredButUndocumented.removeAll(documented);
        Set<String> documentedButUnregistered = new TreeSet<>(documented);
        documentedButUnregistered.removeAll(registered);

        assertThat(registeredButUndocumented)
                .as("registered tools missing a get_tool_docs manual entry (offenders): %s",
                        registeredButUndocumented)
                .isEmpty();
        assertThat(documentedButUnregistered)
                .as("documented tools that are NOT registered (offenders): %s", documentedButUnregistered)
                .isEmpty();
        // Belt-and-suspenders: full set-equality once both diffs are empty.
        assertThat(documented)
                .as("documented catalog must equal the Advanced-tier registered surface")
                .isEqualTo(registered);
    }

    @Test
    void previouslyBrokenToolsAreNowDocumented() {
        Set<String> documented = new TreeSet<>(ToolDocsService.toolNames());
        assertThat(documented).contains(
                "assemble_related_context", "read_cached_result", "get_tool_docs");
    }

    /**
     * Feature 272 (T045) — the new {@code structural_search} surface MUST be a first-class catalog citizen:
     * registered Advanced-tier, get_tool_docs-documented, AND assigned to a family (the routing/family
     * bijection guards enforce the full set-equality; this is the explicit positive pin so a regression that
     * drops structural_search reports HERE with a clear message).
     */
    @Test
    void structuralSearchIsRegisteredDocumentedAndCatalogued() {
        assertThat(registeredAdvancedToolNames())
                .as("structural_search must be registered on the Advanced tier")
                .contains("structural_search");
        assertThat(new TreeSet<>(ToolDocsService.toolNames()))
                .as("structural_search must have a get_tool_docs manual entry")
                .contains("structural_search");
        assertThat(new TreeSet<>(
                io.effective.retrieval.mcp.tools.RoutingCatalog.instance().routingToolNames()))
                .as("structural_search must have an explicit routing record (family assignment)")
                .contains("structural_search");
    }

    /**
     * Pure-logic regression: prove the both-directions diff computation itself catches a removal AND an
     * addition, WITHOUT mutating production. Given a synthetic documented set derived from the real registered
     * surface but with one name dropped (synthetic removal) and one bogus name added (synthetic addition), the
     * two diffs must report exactly those two names — proving the guard's logic, not just today's data.
     */
    @Test
    void diffComputationCatchesSyntheticRemovalAndAddition() {
        Set<String> registered = registeredAdvancedToolNames();
        // Pick a stable real registered name to "remove" from the synthetic documented set.
        String removedName = registered.iterator().next();
        String addedName = "synthetic_phantom_tool";

        Set<String> syntheticDocumented = new TreeSet<>(registered);
        syntheticDocumented.remove(removedName); // documented set missing one registered name
        syntheticDocumented.add(addedName);      // documented set carries one extra (unregistered) name

        Set<String> registeredButUndocumented = new TreeSet<>(registered);
        registeredButUndocumented.removeAll(syntheticDocumented);
        Set<String> documentedButUnregistered = new TreeSet<>(syntheticDocumented);
        documentedButUnregistered.removeAll(registered);

        assertThat(registeredButUndocumented)
                .as("removal direction must report exactly the dropped registered name")
                .containsExactly(removedName);
        assertThat(documentedButUnregistered)
                .as("addition direction must report exactly the extra documented name")
                .containsExactly(addedName);
    }
}
