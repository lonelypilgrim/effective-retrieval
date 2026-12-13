package io.effective.retrieval.core.runtime.context;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371 — packet expansion still reads exactly the pre-371 tables, now loaded from committed data
 * instead of held as {@code LinkedHashMap} literals in this class.
 *
 * <p><b>This class deliberately has NO tier-driven widening, and the absence is the finding.</b> An
 * earlier revision added a three-argument {@code weightBp(intent, type, semanticGroupExpand)}. The final
 * diff review established that no production caller could pass {@code true}:
 * {@code assemble_related_context} accepts no retrieval controls at all, which is open ROADMAP row
 * {@code #119}. The API was therefore unreachable production code — the exact vacuity this feature was
 * built to oppose — and the census was reading it, so it would have reported packet expansion following
 * types production scores {@code 0}. Removed rather than left as decoration.
 *
 * <p>What remains to test is that moving the tables to a resource changed nothing.
 */
class RelatedExpansionPolicyFrozenTableTest {

    private final RelatedExpansionPolicy policy = new RelatedExpansionPolicy();

    @Test
    @DisplayName("the UNDERSTAND table is the pre-371 26 entries with their exact weights")
    void understandTableIsUnchanged() {
        assertThat(policy.policy(RelatedIntent.UNDERSTAND)).hasSize(26);
        assertThat(policy.weightBp(RelatedIntent.UNDERSTAND, "calls")).isEqualTo(9000);
        assertThat(policy.weightBp(RelatedIntent.UNDERSTAND, "declares")).isEqualTo(8000);
        assertThat(policy.weightBp(RelatedIntent.UNDERSTAND, "table.read_by")).isEqualTo(7000);
        assertThat(policy.weightBp(RelatedIntent.UNDERSTAND, "doc.references")).isEqualTo(4000);
    }

    @Test
    @DisplayName("the MODIFY table is the pre-371 13 entries with their exact weights")
    void modifyTableIsUnchanged() {
        assertThat(policy.policy(RelatedIntent.MODIFY)).hasSize(13);
        assertThat(policy.weightBp(RelatedIntent.MODIFY, "has_risk")).isEqualTo(7000);
        assertThat(policy.weightBp(RelatedIntent.MODIFY, "security.protects")).isEqualTo(7000);
    }

    @Test
    @DisplayName("intent still selects the table — the two are not blurred by the move to data")
    void intentSelectsTheTable() {
        assertThat(policy.follows(RelatedIntent.UNDERSTAND, "documents")).isTrue();
        assertThat(policy.follows(RelatedIntent.MODIFY, "documents")).isFalse();
        assertThat(policy.follows(RelatedIntent.MODIFY, "has_risk")).isTrue();
        assertThat(policy.follows(RelatedIntent.UNDERSTAND, "has_risk")).isFalse();
    }

    @Test
    @DisplayName("a type declared by a plugin but absent from the tables scores ZERO")
    void declaredButUntabledTypeScoresZero() {
        // jaxrs.endpoint.handled_by carries a CROSS_STACK declaration on the real classpath. Packet
        // expansion must still ignore it: only the graph appendix is wired for tier-driven widening.
        // If this ever returns non-zero, either the widening was reintroduced here or the frozen table
        // grew — both of which change the shipped default for a tool that cannot even request it.
        for (RelatedIntent intent : RelatedIntent.values()) {
            assertThat(policy.weightBp(intent, "jaxrs.endpoint.handled_by"))
                    .as("packet expansion has no widening path (ROADMAP #119)")
                    .isZero();
            assertThat(policy.follows(intent, "jaxrs.endpoint.handled_by")).isFalse();
        }
    }

    @Test
    @DisplayName("insertion order survives the move to a resource — 'calls' is still first")
    void insertionOrderSurvives() {
        assertThat(policy.policy(RelatedIntent.UNDERSTAND).keySet().iterator().next()).isEqualTo("calls");
        assertThat(policy.policy(RelatedIntent.MODIFY).keySet().iterator().next()).isEqualTo("calls");
    }

    @Test
    @DisplayName("per-kind caps are unchanged — they are artifact kinds, not link types")
    void perKindCapsAreUnchanged() {
        assertThat(policy.maxPerKind("java.method", RelatedIntent.UNDERSTAND)).isEqualTo(12);
        assertThat(policy.maxPerKind("db.table", RelatedIntent.UNDERSTAND)).isEqualTo(6);
        assertThat(policy.maxPerKind("unknown.kind", RelatedIntent.UNDERSTAND))
                .as("an unlisted kind takes the default cap, not zero")
                .isEqualTo(12);
    }

    @Test
    @DisplayName("MAX_DEPTH is still 2 — the bounded two-hop contract")
    void maxDepthIsUnchanged() {
        assertThat(RelatedExpansionPolicy.MAX_DEPTH).isEqualTo(2);
    }

    @Test
    @DisplayName("no widening overload exists on this class")
    void noWideningOverloadExists() {
        // A structural guard, not a behavioural one: reintroducing the 3-arg API is exactly how the
        // census would start over-claiming again, and a reviewer reading only the census would not see
        // it. Reflection is the only way to assert an absence.
        Set<String> signatures = java.util.Arrays.stream(RelatedExpansionPolicy.class.getDeclaredMethods())
                .map(m -> m.getName() + "/" + m.getParameterCount())
                .collect(java.util.stream.Collectors.toSet());

        assertThat(signatures)
                .as("packet widening must stay unreachable until ROADMAP #119 gives composite tools a "
                        + "way to carry retrieval controls")
                .doesNotContain("weightBp/3", "follows/3", "followedTypes/2");
    }
}
