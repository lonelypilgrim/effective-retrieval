package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 152 — the tool handle maps wire input → service args: camelCase + snake_case aliases for artifactIds
 * / includeExtended / maxTestsPerTier / projectRoot; defaults (includeExtended=true, maxTestsPerTier=0); a
 * single-string artifactIds is accepted; a missing facade throws.
 */
class RecommendTestsToolHandleTest {

    /** A recording facade capturing the resolved arguments. */
    private static final class RecordingFacade extends McpRetrievalFacade {
        List<String> ids;
        boolean includeExtended;
        int maxTestsPerTier;
        Path projectRoot;

        RecordingFacade() {
            super(new RetrievalService());
        }

        @Override
        public RecommendTestsResult recommendTests(List<String> artifactIds, boolean includeExtended,
                                                   int maxTestsPerTier) {
            this.ids = artifactIds;
            this.includeExtended = includeExtended;
            this.maxTestsPerTier = maxTestsPerTier;
            this.projectRoot = null;
            return ok();
        }

        @Override
        public RecommendTestsResult recommendTests(List<String> artifactIds, boolean includeExtended,
                                                   int maxTestsPerTier, Path projectRoot) {
            this.ids = artifactIds;
            this.includeExtended = includeExtended;
            this.maxTestsPerTier = maxTestsPerTier;
            this.projectRoot = projectRoot;
            return ok();
        }

        private static RecommendTestsResult ok() {
            return new RecommendTestsResult(RecommendTestsResult.STATUS_OK, null, List.of(), List.of(),
                    List.of(), List.of(), Map.of(), 0, Map.of(), false, 0, false, 0, null,
                    RecommendTestsResult.CAVEAT, "g", "g");
        }
    }

    @Test
    void mapsCamelCaseInput() {
        RecordingFacade facade = new RecordingFacade();
        new RecommendTestsTool(facade).handle(Map.of(
                "artifactIds", List.of("java.method:org.x.A#m()", "java.method:org.x.B#m()"),
                "includeExtended", false, "maxTestsPerTier", 10));
        assertThat(facade.ids).containsExactly("java.method:org.x.A#m()", "java.method:org.x.B#m()");
        assertThat(facade.includeExtended).isFalse();
        assertThat(facade.maxTestsPerTier).isEqualTo(10);
        assertThat(facade.projectRoot).isNull();
    }

    @Test
    void mapsCamelCaseCanonicalAndProjectRoot() {
        // Feature 176 (FR-013): canonical camelCase only; snake_case aliases removed.
        RecordingFacade facade = new RecordingFacade();
        new RecommendTestsTool(facade).handle(Map.of(
                "artifactIds", List.of("java.method:org.x.A#m()"),
                "includeExtended", false, "maxTestsPerTier", 7,
                "projectRoot", "/tmp/proj"));
        assertThat(facade.ids).containsExactly("java.method:org.x.A#m()");
        assertThat(facade.includeExtended).isFalse();
        assertThat(facade.maxTestsPerTier).isEqualTo(7);
        assertThat(facade.projectRoot).isEqualTo(Path.of("/tmp/proj"));
    }

    @Test
    void snakeCaseAliasesAreNoLongerHonored() {
        // Feature 176 (FR-014): former snake keys ignored → defaults apply, projectRoot unset.
        RecordingFacade facade = new RecordingFacade();
        new RecommendTestsTool(facade).handle(Map.of(
                "artifactIds", List.of("java.method:org.x.A#m()"),
                "include_extended", false, "max_tests_per_tier", 7,
                "project_root", "/tmp/proj"));
        assertThat(facade.includeExtended).isTrue();       // default, snake ignored
        assertThat(facade.maxTestsPerTier).isEqualTo(0);   // default, snake ignored
        assertThat(facade.projectRoot).isNull();           // snake ignored
    }

    @Test
    void defaultsIncludeExtendedTrueAndCapZeroAndSingleStringId() {
        RecordingFacade facade = new RecordingFacade();
        new RecommendTestsTool(facade).handle(Map.of("artifactIds", "java.method:org.x.A#m()"));
        assertThat(facade.ids).containsExactly("java.method:org.x.A#m()");
        assertThat(facade.includeExtended).isTrue();
        assertThat(facade.maxTestsPerTier).isZero();
    }

    @Test
    void missingFacadeThrows() {
        assertThatThrownBy(() -> new RecommendTestsTool().handle(Map.of()))
                .isInstanceOf(IllegalStateException.class);
    }
}
