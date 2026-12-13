package io.effective.retrieval.core.runtime.integration;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 229 US1 (T011, AC4) — empty/honest-zero/not-indexed impact paths emit NO histogram
 * ({@code impactedKindHistogram() == null}), preserving byte-parity. Cycle path: histogram present
 * iff the impacted set is non-empty, diagnostic unchanged.
 */
class ImpactKindHistogramEmptyPathTest {

    @TempDir
    Path projectRoot;

    @Test
    void notIndexedOriginEmitsNoHistogram() {
        RetrievalService bare = new RetrievalService();
        ImpactResult result = bare.impact("java.class:fixture.Anything");

        assertThat(result.freshnessState()).isEqualTo(GenerationFreshnessState.NOT_INDEXED);
        assertThat(result.impacted()).isEmpty();
        assertThat(result.impactedKindHistogram()).isNull();
    }

    @Test
    void honestZeroResolvedOriginWithNoDependentsEmitsNoHistogram() {
        // A resolved origin with no callers → honest-zero diagnostic, empty impacted, null histogram.
        RetrievalService service = ImpactKindFixture.origin().index(projectRoot);

        ImpactResult result = service.impact(ImpactKindFixture.ORIGIN_ID);

        assertThat(result.impacted()).isEmpty();
        assertThat(result.diagnostics()).extracting(d -> d.code()).contains("impact.no_dependents");
        assertThat(result.impactedKindHistogram()).isNull();
    }

    @Test
    void artifactNotFoundOriginEmitsNoHistogram() {
        RetrievalService service = ImpactKindFixture.origin()
                .caller("java.method:fixture.MethodA", "java.method")
                .index(projectRoot);

        ImpactResult result = service.impact("java.class:fixture.DoesNotExist");

        assertThat(result.impacted()).isEmpty();
        assertThat(result.impactedKindHistogram()).isNull();
    }

    @Test
    void nonEmptyResolvedOriginEmitsHistogram() {
        // The positive control: the same fixture shape WITH a caller DOES emit a histogram.
        RetrievalService service = ImpactKindFixture.origin()
                .caller("java.method:fixture.MethodA", "java.method")
                .index(projectRoot);

        ImpactResult result = service.impact(ImpactKindFixture.ORIGIN_ID);

        assertThat(result.impacted()).isNotEmpty();
        assertThat(result.impactedKindHistogram()).isNotNull();
    }
}
