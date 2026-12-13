package io.effective.retrieval.core.runtime.integration;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.KindCount;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 229 US1 (T009/T010) — the kind histogram over the FULL pre-pagination impacted set:
 * exact ordered counts (count DESC, kind ASC), single-kind degenerate case, and the multi-page
 * full-set invariant (sum == pageInfo.total; identical histogram across pages).
 */
class ImpactKindHistogramServiceTest {

    @TempDir
    Path projectRoot;

    @Test
    void mixedKindImpactedSetYieldsExactOrderedHistogram() {
        // hop 1: 3 config.property, 2 java.method, 1 db.table — all direct callers of the origin.
        RetrievalService service = ImpactKindFixture.origin()
                .caller("config.property:fixture.cfgA", "config.property")
                .caller("config.property:fixture.cfgB", "config.property")
                .caller("config.property:fixture.cfgC", "config.property")
                .caller("java.method:fixture.MethodA", "java.method")
                .caller("java.method:fixture.MethodB", "java.method")
                .caller("db.table:fixture.table_x", "db.table")
                .index(projectRoot);

        ImpactResult result = service.impact(ImpactKindFixture.ORIGIN_ID);

        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.CURRENT);
        assertThat(result.impactedKindHistogram()).containsExactly(
                new KindCount("config.property", 3),
                new KindCount("java.method", 2),
                new KindCount("db.table", 1));
        int sum = result.impactedKindHistogram().stream().mapToInt(KindCount::count).sum();
        assertThat(sum).isEqualTo(result.pageInfo().total());
    }

    @Test
    void singleKindImpactedSetYieldsOneEntryWhoseCountEqualsTheSetSize() {
        RetrievalService service = ImpactKindFixture.origin()
                .caller("java.method:fixture.MethodA", "java.method")
                .caller("java.method:fixture.MethodB", "java.method")
                .caller("java.method:fixture.MethodC", "java.method")
                .index(projectRoot);

        ImpactResult result = service.impact(ImpactKindFixture.ORIGIN_ID);

        assertThat(result.impacted()).hasSize(3);
        assertThat(result.impactedKindHistogram()).containsExactly(new KindCount("java.method", 3));
    }

    @Test
    void histogramReflectsFullSetAndIsIdenticalAcrossPages() {
        // 5 java.method + 2 config.property callers, paged at maxResults=3 → 3-item page-1, full histogram.
        ImpactKindFixture fixture = ImpactKindFixture.origin();
        for (int i = 0; i < 5; i++) {
            fixture.caller("java.method:fixture.M" + i, "java.method");
        }
        fixture.caller("config.property:fixture.cfgA", "config.property")
                .caller("config.property:fixture.cfgB", "config.property");
        RetrievalService service = fixture.index(projectRoot);

        RetrievalControls pageControls = pageOfThree();
        ImpactResult page1 = service.impact(new ImpactQuery(ImpactKindFixture.ORIGIN_ID, pageControls, null));

        assertThat(page1.impacted()).hasSize(3);
        assertThat(page1.pageInfo().total()).isEqualTo(7);
        assertThat(page1.pageInfo().hasMore()).isTrue();
        assertThat(page1.impactedKindHistogram()).containsExactly(
                new KindCount("java.method", 5),
                new KindCount("config.property", 2));
        int sum = page1.impactedKindHistogram().stream().mapToInt(KindCount::count).sum();
        assertThat(sum).isEqualTo(page1.pageInfo().total());

        // Resume the cursor → the histogram is the SAME full-set breakdown, not re-scoped to the page.
        ImpactResult page2 = service.impact(new ImpactQuery(ImpactKindFixture.ORIGIN_ID, pageControls,
                page1.continuation().cursor()));
        assertThat(page2.impactedKindHistogram()).isEqualTo(page1.impactedKindHistogram());
    }

    private static RetrievalControls pageOfThree() {
        RetrievalControls defaults = RetrievalControls.defaults();
        return new RetrievalControls(defaults.minScore(), 3, defaults.maxResponseSize(), defaults.maxHops(),
                defaults.maxDepth(), defaults.bm25MaxCandidates(), defaults.includeLowConfidence(),
                Set.of(), Set.of());
    }
}
