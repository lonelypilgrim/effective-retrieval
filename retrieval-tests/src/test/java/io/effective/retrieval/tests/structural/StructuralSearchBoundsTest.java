package io.effective.retrieval.tests.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 272 (T037, US3 floor) — the engine-layer bounds: {@code maxResults} truncation +
 * {@code omittedCount} + a resumable cursor that deterministically retrieves the remaining rows; and
 * {@code maxResponseSize} byte truncation independent of {@code maxResults}. Asserted on the service
 * envelope before the MCP/CLI surface (Increment 3) wraps it.
 */
class StructuralSearchBoundsTest {

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void index() throws IOException {
        // 12 properties under one prefix -> a deterministic ordered set to paginate.
        StringBuilder props = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            props.append(String.format("app.k%02d=v%d%n", i, i));
        }
        StructuralSearchFixture.write(projectRoot, "src/main/resources/app.properties", props.toString());
        service = StructuralSearchFixture.indexAndServe(projectRoot);
    }

    private AgentNavigationResponse<RankedResult> page(int maxResults, String cursor) {
        return service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "config.property"), new Leaf("key", "app.*"))),
                maxResults, cursor));
    }

    @Test
    void maxResultsTruncatesWithOmittedCountTruncationAndCursor() {
        AgentNavigationResponse<RankedResult> first = page(5, null);
        assertThat(first.data()).hasSize(5);
        assertThat(first.pageInfo().total()).isEqualTo(12);
        assertThat(first.pageInfo().hasMore()).isTrue();
        assertThat(first.pageInfo().omittedCount()).isEqualTo(7);
        assertThat(first.pageInfo().cursor()).isNotBlank();
    }

    @Test
    void cursorRetrievesRemainingRowsDeterministicallyAcrossPagesWithNoGapOrOverlap() {
        List<String> all = new ArrayList<>();
        String cursor = null;
        for (int guard = 0; guard < 10; guard++) {
            AgentNavigationResponse<RankedResult> page = page(5, cursor);
            page.data().forEach(r -> all.add(r.artifactId()));
            cursor = page.pageInfo().cursor();
            if (!page.pageInfo().hasMore()) {
                break;
            }
        }
        // Exactly the 12 keys in qualifiedName/name/id order, no duplicates, no gaps.
        assertThat(all).hasSize(12).doesNotHaveDuplicates();
        assertThat(all).containsExactly(
                "config.property:app.k00", "config.property:app.k01", "config.property:app.k02",
                "config.property:app.k03", "config.property:app.k04", "config.property:app.k05",
                "config.property:app.k06", "config.property:app.k07", "config.property:app.k08",
                "config.property:app.k09", "config.property:app.k10", "config.property:app.k11");
    }

    @Test
    void maxResponseSizeTruncatesAtItemBoundaryIndependentOfMaxResults() {
        // A tiny byte cap forces truncation BELOW maxResults; the response reports its own truncation.
        AgentNavigationResponse<RankedResult> response = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "config.property"), new Leaf("key", "app.*"))),
                12, StructuralSearchRequest.DEFAULT_MAX_RESPONSE_SIZE, null,
                io.effective.retrieval.core.api.model.DetailLevel.STANDARD, "json"));
        // (sanity) at the default byte cap, all 12 fit -> not truncated.
        assertThat(response.truncated()).isFalse();

        AgentNavigationResponse<RankedResult> tiny = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "config.property"), new Leaf("key", "app.*"))),
                12, 1024, null, io.effective.retrieval.core.api.model.DetailLevel.STANDARD, "json"));
        assertThat(tiny.truncated()).isTrue();
        assertThat(tiny.data().size()).isLessThan(12);
        // The omitted remainder is exposed for resumption.
        assertThat(tiny.pageInfo().omittedCount()).isGreaterThan(0);
    }
}
