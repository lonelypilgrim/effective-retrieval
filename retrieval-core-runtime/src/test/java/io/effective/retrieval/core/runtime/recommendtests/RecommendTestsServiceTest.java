package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 152 T033 (X, FR-018) — the shared service resolves graphStore → snapshot → read model; an
 * unresolvable snapshot/project returns {@code recommend_tests.not_indexed}; never throws.
 */
class RecommendTestsServiceTest {

    private final RecommendTestsService service = new RecommendTestsService();

    @Test
    void nullProjectRootIsNotIndexed() {
        RecommendTestsResult r = service.recommend(null, List.of("java.method:org.x.Svc#m()"), true, 50,
                new GraphSnapshotStore());
        assertThat(r.status()).isEqualTo("recommend_tests.not_indexed");
    }

    @Test
    void missingSnapshotForRealRootIsNotIndexed(@org.junit.jupiter.api.io.TempDir Path root) {
        RecommendTestsResult r = service.recommend(root, List.of("java.method:org.x.Svc#m()"), true, 50,
                new GraphSnapshotStore());
        assertThat(r.status()).isEqualTo("recommend_tests.not_indexed");
    }

    @Test
    void nullGraphStoreIsNotIndexed(@org.junit.jupiter.api.io.TempDir Path root) {
        RecommendTestsResult r = service.recommend(root, List.of("java.method:org.x.Svc#m()"), true, 50, null);
        assertThat(r.status()).isEqualTo("recommend_tests.not_indexed");
    }
}
