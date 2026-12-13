package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Feature 407 (FR-007, T014, US1-AS8): the registered {@code search_artifacts} handler renders each
 * call with THAT call's controls. The interleaving below — handle(A), handle(B), render(B), render(A) —
 * is exactly the one a shared "last parsed" field gets wrong: A renders with B's controls.
 */
class SearchArtifactsRegistrationTest {

    @Test
    @SuppressWarnings("unchecked")
    void aCallParkedInsideTheSearchRendersWithItsOwnControlsAfterAnotherCallCompletes() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Function<Map<String, Object>, Object> handler = SearchArtifactsRegistration.handler(
                new SearchArtifactsTool(new McpRetrievalFacade(new ParkingService(entered, release))));

        CompletableFuture<Object> callA = CompletableFuture.supplyAsync(() -> handler.apply(Map.of(
                "query", "order", "detailLevel", "full", "includeRankExplanation", true)));
        assertThat(entered.await(10, TimeUnit.SECONDS)).as("call A reached the search").isTrue();

        Map<String, Object> pageB = (Map<String, Object>) handler.apply(Map.of("query", "order"));
        Map<String, Object> rowB = firstRow(pageB);
        assertThat(rowB).doesNotContainKeys("rankExplanation", "explanation");

        release.countDown();
        Map<String, Object> rowA = firstRow((Map<String, Object>) callA.get(10, TimeUnit.SECONDS));
        assertThat(rowA)
                .as("call A must render with ITS detailLevel=full and includeRankExplanation=true, not "
                        + "with the controls of call B, which ran between A's handle and A's render")
                .containsKeys("rankExplanation", "explanation");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aParkedGroupedCallServesFilesAfterAFlatCallCompletes() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Function<Map<String, Object>, Object> handler = SearchArtifactsRegistration.handler(
                new SearchArtifactsTool(new McpRetrievalFacade(new ParkingService(entered, release))));

        CompletableFuture<Object> callA = CompletableFuture.supplyAsync(() -> handler.apply(Map.of(
                "query", "order", "detailLevel", "full", "groupBy", "file")));
        assertThat(entered.await(10, TimeUnit.SECONDS)).as("call A reached the search").isTrue();
        Map<String, Object> pageB = (Map<String, Object>) handler.apply(Map.of("query", "order"));
        assertThat(pageB).containsKey("data").doesNotContainKey("files");

        release.countDown();
        Map<String, Object> pageA = (Map<String, Object>) callA.get(10, TimeUnit.SECONDS);
        assertThat(pageA)
                .as("call A must render with ITS groupBy=file, not with call B's default")
                .containsKey("files").doesNotContainKey("data");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aMarkdownCallAndAJsonCallOnOneThreadKeepTheirOwnShapes() {
        Function<Map<String, Object>, Object> handler = handler();
        Map<String, Object> markdown = (Map<String, Object>) handler.apply(Map.of(
                "query", "order", "responseFormat", "markdown", "detailLevel", "full",
                "includeRankExplanation", true));
        assertThat(markdown).containsKey("rendered").doesNotContainKey("data");
        assertThat(firstRow((Map<String, Object>) handler.apply(Map.of("query", "order"))))
                .doesNotContainKeys("rankExplanation", "explanation");

        assertThat(firstRow((Map<String, Object>) handler.apply(Map.of(
                "query", "order", "detailLevel", "full", "includeRankExplanation", true))))
                .containsKeys("rankExplanation", "explanation");
        Map<String, Object> after = (Map<String, Object>) handler.apply(Map.of(
                "query", "order", "responseFormat", "markdown"));
        assertThat(after).containsEntry("responseFormat", "markdown");
        assertThat(firstRow((Map<String, Object>) handler.apply(Map.of("query", "order"))))
                .as("a call naming no control renders the defaults whatever ran before it")
                .doesNotContainKeys("rankExplanation", "explanation");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRejectedCallLeavesNothingBehind() {
        Function<Map<String, Object>, Object> handler = handler();
        assertThatThrownBy(() -> handler.apply(Map.of(
                "query", "order", "detailLevel", "full", "includeRankExplanation", true, "groupBy", "files")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("groupBy");
        assertThatThrownBy(() -> handler.apply(Map.of(
                "query", "order", "responseFormat", "markdown", "groupBy", "files")))
                .as("rejected on every responseFormat, not only JSON")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(firstRow((Map<String, Object>) handler.apply(Map.of("query", "order"))))
                .doesNotContainKeys("rankExplanation", "explanation");
    }

    @Test
    void registerPutsTheHandlerOnTheGateway() {
        McpToolGateway gateway = new McpToolGateway();
        SearchArtifactsRegistration.register(gateway,
                new SearchArtifactsTool(new McpRetrievalFacade(new ParkingService(null, null))));
        assertThat(gateway.invoke("search_artifacts", Map.of("query", "order"))).isInstanceOf(Map.class);
    }

    // ====== helpers ======

    private static Function<Map<String, Object>, Object> handler() {
        return SearchArtifactsRegistration.handler(
                new SearchArtifactsTool(new McpRetrievalFacade(new ParkingService(null, null))));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstRow(Map<String, Object> page) {
        return ((List<Map<String, Object>>) page.get("data")).get(0);
    }

    private static AgentNavigationResponse<RankedResult> response() {
        RankedResult r = new RankedResult("java.class:OrderService", "java.class:OrderService", "OrderService",
                "com.acme.OrderService", MatchPhase.EXACT, 1, 1.0, List.of("name"),
                "src/O.java", true, "Exact match", Confidence.EXACT, List.of("order"));
        return new AgentNavigationResponse<>("gen-407-carrier", List.of(r), "1 result(s)",
                List.of(r.artifactId()), false, 256, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(r)));
    }

    /** Parks the call whose controls ask for FULL until released; every other call returns at once. */
    private static final class ParkingService extends io.effective.retrieval.core.runtime.service.RetrievalService {
        private final CountDownLatch entered;
        private final CountDownLatch release;

        ParkingService(CountDownLatch entered, CountDownLatch release) {
            this.entered = entered;
            this.release = release;
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter,
                RetrievalControls controls, String cursor, boolean invalidTestScope,
                boolean invalidMinConfidence, boolean invalidPhase) {
            if (entered != null && controls.detailLevel() == DetailLevel.FULL) {
                entered.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("never released");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
            }
            return response();
        }
    }
}
