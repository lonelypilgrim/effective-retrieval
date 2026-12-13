package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 339 — completeness on {@code traverse}, plus FR-010's removal of the false completeness claim.
 *
 * <p>The budget diagnostic distinguishes a server work cutoff from a caller path-count cutoff.
 */
class TraverseCompletenessTest {

    @Test
    void aNonEmptyUncutWalkCarriesNoCompletenessKey() {
        assertThat(TraverseRenderer.toPayload(result(List.of(path()), false, List.of()), null))
                .doesNotContainKey("completeness");
    }

    @Test
    void anEmptyWalkSaysEmptyAndPrecedesData() {
        Map<String, Object> payload =
                TraverseRenderer.toPayload(result(List.of(), false, List.of()), openRegistry());

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block).containsEntry("state", "empty").containsEntry("posture", "open");

        List<String> keys = new ArrayList<>(payload.keySet());
        assertThat(keys.indexOf("completeness")).isEqualTo(keys.indexOf("data") - 1);
    }

    @Test
    void anEmptyWalkThatExhaustedTheNodeBudgetIsBudgetPartial() {
        Map<String, Object> payload = TraverseRenderer.toPayload(
                result(List.of(), false, List.of("trace.search_budget_exhausted")), openRegistry());

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block)
                .as("a budget diagnostic also covers results from callers that do not set truncated")
                .containsEntry("state", "budget-partial");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bounds = (List<Map<String, Object>>) block.get("bounds");
        assertThat(bounds.get(0)).containsEntry("name", "traceNodeBudget")
                .containsEntry("relaxable", false);
    }

    @Test
    void aScopedWalkOverOnlyClosedTypesReportsClosed() {
        Map<String, Object> payload = TraverseRenderer.toPayload(
                result(List.of(), false, List.of(), Set.of("declares")), closedRegistry());

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block)
                .as("FR-018: traverse is one of the two surfaces whose scope is a requested filter, so "
                        + "it can be pointed at a CLOSED type without touching production declarations")
                .containsEntry("posture", "closed");
    }

    @Test
    void anUnscopedWalkFoldsOverEveryRegisteredType() {
        Map<String, Object> payload = TraverseRenderer.toPayload(
                result(List.of(), false, List.of(), Set.of()), closedRegistry());

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block)
                .as("an empty filter means 'all types', not 'no types' — expanding it at the call site is "
                        + "what keeps the fold's empty-set case meaning what FR-015 says it means")
                .containsEntry("posture", "open");
    }

    @Test
    void anEmptyWalkNoLongerClaimsToBeComplete() {
        Map<String, Object> payload =
                TraverseRenderer.toPayload(result(List.of(), false, List.of()), null);

        assertThat((String) payload.get("summary"))
                .as("FR-010: 'complete.' over zero paths asserts both that nothing was found and that "
                        + "nothing was missed. The second half is a claim this renderer cannot make, and "
                        + "it is the false 'showing N of N' that teaches an agent to distrust real "
                        + "complete answers")
                .isEqualTo("0 path(s) found.")
                .doesNotContain("complete");
    }

    @Test
    void aNonEmptyWalkKeepsTheOriginalSummaryWording() {
        assertThat((String) TraverseRenderer
                .toPayload(result(List.of(path()), false, List.of()), null).get("summary"))
                .as("only the N=0 wording changes, so only N=0 goldens move")
                .isEqualTo("1 path(s) found; complete.");
    }

    @Test
    void theExistingWhyNotBlockIsUnchangedAndSitsBesideTheNewOne() {
        io.effective.retrieval.core.runtime.explain.TraverseWhyNot whyNot =
                new io.effective.retrieval.core.runtime.explain.TraverseWhyNot(
                        io.effective.retrieval.core.runtime.explain.TraverseWhyNot.NO_PATH_WITHIN_BOUNDS,
                        "no path", "raise maxDepth");
        RetrievalService.TraverseResult r = new RetrievalService.TraverseResult("FRESH", List.of(), false,
                List.of(), whyNot, Map.of(), Map.of(), Set.of());

        Map<String, Object> payload = TraverseRenderer.toPayload(r, openRegistry());

        assertThat(payload)
                .as("FR-011: the two answer different questions and neither wraps the other. whyNot says "
                        + "why THIS query found nothing; completeness says what may be concluded from it. "
                        + "Collapsing them would bury feature 337's absence_not_trustworthy, which is a "
                        + "distinct code precisely so an agent filtering on codes can tell a claim about "
                        + "the graph from a claim about the index")
                .containsKey("whyNot")
                .containsKey("completeness");

        @SuppressWarnings("unchecked")
        Map<String, Object> wn = (Map<String, Object>) payload.get("whyNot");
        assertThat(wn)
                .as("the pre-339 shape is untouched — same keys, same code")
                .containsEntry("code",
                        io.effective.retrieval.core.runtime.explain.TraverseWhyNot.NO_PATH_WITHIN_BOUNDS)
                .containsKeys("message", "recovery");
    }

    @Test
    void whyNotAndCompletenessCannotContradictEachOtherOnTheBudgetCase() {
        RetrievalService.TraverseResult r = result(List.of(), false,
                List.of("trace.search_budget_exhausted"));

        @SuppressWarnings("unchecked")
        Map<String, Object> block =
                (Map<String, Object>) TraverseRenderer.toPayload(r, openRegistry()).get("completeness");

        assertThat(block)
                .as("a response whose diagnostics say the search budget was exhausted must not also "
                        + "present itself as a plain empty result. Two honesty signals that disagree are "
                        + "worse than one, because the agent has no way to choose")
                .containsEntry("state", "budget-partial");
    }

    @Test
    void truncationFromServerWorkDoesNotAdvertiseAPathCountCutoff() {
        var empty = result(List.of(), true, List.of("trace.search_budget_exhausted"));
        var nonEmpty = result(List.of(path()), true, List.of("trace.search_budget_exhausted"));
        for (var cut : List.of(empty, nonEmpty)) {
            @SuppressWarnings("unchecked")
            Map<String, Object> block = (Map<String, Object>) TraverseRenderer.toPayload(cut, null).get("completeness");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> bounds = (List<Map<String, Object>>) block.get("bounds");
            assertThat(bounds).singleElement().satisfies(bound ->
                    assertThat(bound).containsEntry("name", "traceNodeBudget").containsEntry("relaxable", false));
            assertThat(new TraverseRenderer(ResponseFormat.PLAIN).render(cut))
                    .contains("Search budget exhausted").doesNotContain("larger maxPaths");
        }
    }

    private static RetrievalService.TraversePath path() {
        return new RetrievalService.TraversePath(List.of("a:1", "a:2"), List.of("calls"), 1, 1.0);
    }

    private static RetrievalService.TraverseResult result(List<RetrievalService.TraversePath> paths,
            boolean truncated, List<String> diagnostics) {
        return result(paths, truncated, diagnostics, Set.of());
    }

    private static RetrievalService.TraverseResult result(List<RetrievalService.TraversePath> paths,
            boolean truncated, List<String> diagnostics, Set<String> linkTypeFilter) {
        return new RetrievalService.TraverseResult("FRESH", paths, truncated, diagnostics, null,
                Map.of(), Map.of(), linkTypeFilter);
    }

    private static EdgeTypeRegistry openRegistry() {
        return registry(new EdgeTypeDeclaration("calls", "calls", "EXACT", 1, false,
                NegativeClaimPosture.OPEN));
    }

    private static EdgeTypeRegistry closedRegistry() {
        return registry(
                new EdgeTypeDeclaration("declares", "declares", "EXACT", 1, false,
                        NegativeClaimPosture.CLOSED),
                new EdgeTypeDeclaration("calls", "calls", "EXACT", 1, false, NegativeClaimPosture.OPEN));
    }

    private static EdgeTypeRegistry registry(EdgeTypeDeclaration... declarations) {
        List<EdgeTypeDeclaration> list = List.of(declarations);
        List<String> linkTypes = list.stream().map(EdgeTypeDeclaration::name).toList();
        return EdgeTypeRegistry.build(List.of(new PluginDescriptor("fixture", "1", List.of(), List.of(),
                List.of(), linkTypes, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), list)), null);
    }
}
