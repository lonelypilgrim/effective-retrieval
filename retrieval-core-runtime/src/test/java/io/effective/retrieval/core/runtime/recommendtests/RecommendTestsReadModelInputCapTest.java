package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T029 (US5, gate-2 O3, FR-002/FR-013) — the {@code artifactIds} input contract: empty/blank →
 * {@code validation.empty_artifact_ids}; >50 after dedup → {@code validation.too_many_artifacts} (distinct
 * from per-artifact gaps and from {@code not_indexed}); duplicate ids deduped deterministically.
 */
class RecommendTestsReadModelInputCapTest {

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();

    private static GraphSnapshot graph() {
        return RecommendTestsFixtures.builder().method("java.method:org.x.Svc#m()", "m").build();
    }

    @Test
    void emptyOrBlankArtifactIdsIsValidationError() {
        assertThat(model.recommend(graph(), List.of(), true, 50).status())
                .isEqualTo("validation.empty_artifact_ids");
        assertThat(model.recommend(graph(), null, true, 50).status())
                .isEqualTo("validation.empty_artifact_ids");
        assertThat(model.recommend(graph(), List.of("   ", ""), true, 50).status())
                .isEqualTo("validation.empty_artifact_ids");
    }

    @Test
    void overFiftyAfterDedupIsTooManyArtifactsNotNotIndexedNotGap() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            ids.add("java.method:org.x.C#m" + i + "()");
        }
        RecommendTestsResult r = model.recommend(graph(), ids, true, 50);
        assertThat(r.status()).isEqualTo("validation.too_many_artifacts");
        assertThat(r.recoveryHint()).contains("50");
        assertThat(r.coverageGaps()).isEmpty(); // a request-shape error, NOT per-artifact gaps.
    }

    @Test
    void exactlyFiftyIsAccepted() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            ids.add("java.method:org.x.C#m" + i + "()");
        }
        assertThat(model.recommend(graph(), ids, true, 50).ok()).isTrue();
    }

    @Test
    void duplicateInputIdsAreDedupedNoDoubleCount() {
        // 60 ids but only 3 distinct → under the cap after dedup → ok.
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            ids.add("java.method:org.x.Svc#m()");
            ids.add(" java.method:org.x.Svc#m() "); // trimmed dup
            ids.add("java.method:org.x.Svc#n()");
        }
        RecommendTestsResult r = model.recommend(graph(), ids, true, 50);
        assertThat(r.ok()).isTrue();
        assertThat(r.changeSet()).containsExactly("java.method:org.x.Svc#m()", "java.method:org.x.Svc#n()");
    }
}
