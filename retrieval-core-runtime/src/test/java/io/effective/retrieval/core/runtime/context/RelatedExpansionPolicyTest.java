package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 180 (FR-017/FR-018) — the intent link policy data table: per-intent followed edge types + weights,
 * deterministic per-kind caps, and the registry validation surface.
 */
class RelatedExpansionPolicyTest {

    private final RelatedExpansionPolicy policy = new RelatedExpansionPolicy();

    @Test
    void understandFollowsDocAndPersistenceEdges() {
        assertThat(policy.follows(RelatedIntent.UNDERSTAND, "documents")).isTrue();
        assertThat(policy.follows(RelatedIntent.UNDERSTAND, "table.read_by")).isTrue();
        assertThat(policy.follows(RelatedIntent.UNDERSTAND, "calls")).isTrue();
        // maven build edges + same_method_as are NOT followed for understand.
        assertThat(policy.follows(RelatedIntent.UNDERSTAND, "same_method_as")).isFalse();
        assertThat(policy.follows(RelatedIntent.UNDERSTAND, "declares_dependency")).isFalse();
    }

    @Test
    void modifyFollowsRiskAndSiblingEdgesButNotDocEdges() {
        assertThat(policy.follows(RelatedIntent.MODIFY, "has_risk")).isTrue();
        assertThat(policy.follows(RelatedIntent.MODIFY, "same_method_as")).isTrue();
        assertThat(policy.follows(RelatedIntent.MODIFY, "security.protects")).isTrue();
        // doc edges are deprioritized (not followed) for modify.
        assertThat(policy.follows(RelatedIntent.MODIFY, "documents")).isFalse();
        assertThat(policy.follows(RelatedIntent.MODIFY, "doc.references")).isFalse();
    }

    @Test
    void weightBpIsZeroForAnUnfollowedEdge() {
        assertThat(policy.weightBp(RelatedIntent.MODIFY, "documents")).isZero();
        assertThat(policy.weightBp(RelatedIntent.UNDERSTAND, "calls")).isGreaterThan(0);
    }

    @Test
    void maxDepthIsTwo() {
        assertThat(RelatedExpansionPolicy.MAX_DEPTH).isEqualTo(2);
    }

    @Test
    void perKindCapsAreDeterministic() {
        assertThat(policy.maxPerKind("java.method", RelatedIntent.UNDERSTAND)).isEqualTo(12);
        assertThat(policy.maxPerKind("db.table", RelatedIntent.UNDERSTAND)).isEqualTo(6);
        // an unconfigured kind gets the default cap.
        assertThat(policy.maxPerKind("some.unknown.kind", RelatedIntent.UNDERSTAND)).isGreaterThan(0);
    }

    @Test
    void policyTablesAreInsertionOrdered() {
        // first key for understand is the highest-signal `calls`.
        assertThat(policy.policy(RelatedIntent.UNDERSTAND).keySet().iterator().next()).isEqualTo("calls");
        assertThat(policy.policy(RelatedIntent.MODIFY).keySet().iterator().next()).isEqualTo("calls");
    }
}
