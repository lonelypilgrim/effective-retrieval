package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.context.RelatedExpansionPolicy;
import io.effective.retrieval.core.runtime.context.RelatedIntent;
import io.effective.retrieval.core.runtime.schema.RankingScopeBaseline;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371, TQ-008(a) — the group→follow matrix, asserted NAME FOR NAME in both control states.
 *
 * <p>The pre-registered matrix (spec §"The group → follow matrix"):
 *
 * <table>
 *   <tr><th></th><th>appendix</th><th>packet</th></tr>
 *   <tr><td>control OFF (shipped default)</td><td>exactly the frozen 8</td><td>exactly the frozen 29</td></tr>
 *   <tr><td>control ON</td><td>frozen 8 ∪ followed-tier types</td><td>frozen 29 ∪ declared-without-explicit-weight</td></tr>
 * </table>
 *
 * <p><b>Why name-for-name and not a size check.</b> A size assertion passes when one type is swapped for
 * another, which is precisely the drift the frozen baseline exists to prevent.
 */
class SemanticGroupScopeMatrixTest {

    private static RetrievalControls off() {
        return RetrievalControls.defaults().withGraphExpand(true);
    }

    private static RetrievalControls on() {
        return RetrievalControls.defaults().withGraphExpand(true).withSemanticGroupExpand(true);
    }

    @Nested
    @DisplayName("control OFF — the shipped default")
    class Off {

        @Test
        @DisplayName("the appendix scope is EXACTLY the frozen eight, by name")
        void appendixScopeIsExactlyTheFrozenEight() {
            assertThat(GraphExpansionReranker.effectiveScope(off(), Set.of()))
                    .containsExactlyInAnyOrder(
                            "injects",
                            "calls",
                            "tests",
                            "entrypoint.annotated.handled_by",
                            "web.handled_by",
                            "spring.endpoint.handled_by",
                            "entrypoint.profile.service_route.invokes_service",
                            "bean.backs_action");
        }

        @Test
        @DisplayName("jaxrs.endpoint.handled_by is NOT in the frozen scope — it is followed only as a declaration")
        void jaxrsIsNotInTheFrozenScope() {
            // Feature 527: the shipped default DOES follow it now, through the jaxrs plugin's appendixFollows()
            // (pinned on the real classpath in SemanticGroupRealClasspathTest). This cell pins only that the frozen
            // scope itself, with no declared follow, does not hold it: 527 added no core or baseline entry.
            assertThat(GraphExpansionReranker.effectiveScope(off(), Set.of()))
                    .as("the frozen scope is unchanged; a plugin declaration is the only way in")
                    .doesNotContain("jaxrs.endpoint.handled_by");
        }

        @Test
        @DisplayName("the packet tables are exactly the frozen 26 and 13")
        void packetTablesAreTheFrozenTables() {
            RelatedExpansionPolicy policy = new RelatedExpansionPolicy();

            assertThat(policy.policy(RelatedIntent.UNDERSTAND))
                    .containsExactlyInAnyOrderEntriesOf(RankingScopeBaseline.frozen().packetUnderstand())
                    .hasSize(26);
            assertThat(policy.policy(RelatedIntent.MODIFY))
                    .containsExactlyInAnyOrderEntriesOf(RankingScopeBaseline.frozen().packetModify())
                    .hasSize(13);
        }

        @Test
        @DisplayName("insertion order survives the move to data — 'calls' is still first")
        void insertionOrderIsPreserved() {
            // RelatedExpansionPolicyTest pins this; restated here because the move from a
            // LinkedHashMap literal to a parsed resource is exactly where order gets lost, and the 173
            // hash-seed lesson is recorded in RelatedExpansionPolicy's own javadoc.
            RelatedExpansionPolicy policy = new RelatedExpansionPolicy();
            assertThat(policy.policy(RelatedIntent.UNDERSTAND).keySet().iterator().next())
                    .isEqualTo("calls");
        }
    }

    @Nested
    @DisplayName("control ON")
    class On {

        /** Stands in for what the real plugin classpath declares; see the seam's javadoc. */
        private static final Set<String> FIXTURE_TIER_SCOPE =
                Set.of("jaxrs.endpoint.handled_by", "maps_to", "table.read_by");

        @Test
        @DisplayName("the frozen eight are still all present — widening ADDS, it never replaces")
        void wideningIsAdditive() {
            assertThat(GraphExpansionReranker.effectiveScope(on(), Set.of(), FIXTURE_TIER_SCOPE))
                    .contains("injects", "calls", "tests", "entrypoint.annotated.handled_by",
                            "web.handled_by", "spring.endpoint.handled_by",
                            "entrypoint.profile.service_route.invokes_service", "bean.backs_action");
        }

        @Test
        @DisplayName("the tier scope is added when ON and ignored when OFF")
        void tierScopeIsGatedByTheControl() {
            assertThat(GraphExpansionReranker.effectiveScope(on(), Set.of(), FIXTURE_TIER_SCOPE))
                    .contains("jaxrs.endpoint.handled_by", "maps_to", "table.read_by");
            assertThat(GraphExpansionReranker.effectiveScope(off(), Set.of(), FIXTURE_TIER_SCOPE))
                    .as("supplying a tier scope must not widen anything while the control is off")
                    .doesNotContain("jaxrs.endpoint.handled_by", "maps_to", "table.read_by");
        }

        @Test
        @DisplayName("the pre-registered followed-tier set excludes CONFIG and WEAK")
        void followedTierSetIsPreRegistered() {
            assertThat(GraphExpansionReranker.FOLLOWED_TIERS)
                    .as("pre-registered in the spec and not re-chooseable after seeing results")
                    .containsExactlyInAnyOrder(
                            LinkTypeTier.STRUCTURAL_STRONG,
                            LinkTypeTier.STRUCTURAL_MEDIUM,
                            LinkTypeTier.CROSS_STACK,
                            LinkTypeTier.DATA_ACCESS,
                            LinkTypeTier.TEST)
                    .doesNotContain(LinkTypeTier.CONFIG, LinkTypeTier.WEAK);
        }

        @Test
        @DisplayName("the packet tables are UNCHANGED by the control — packet has no widening path")
        void thePacketConsumerIsUnaffectedByTheControl() {
            // The final diff review's Critical. assemble_related_context accepts no retrieval controls
            // at all (ROADMAP #119), so a packet widening path could never be reached in production.
            // The 3-arg API that existed here was removed; this cell pins that the packet consumer
            // answers identically whatever the control says, so a future reintroduction is caught.
            RelatedExpansionPolicy policy = new RelatedExpansionPolicy();

            assertThat(policy.weightBp(RelatedIntent.UNDERSTAND, "jaxrs.endpoint.handled_by"))
                    .as("declared CROSS_STACK on the real classpath, and still invisible to packets")
                    .isZero();
            assertThat(policy.policy(RelatedIntent.UNDERSTAND))
                    .containsExactlyInAnyOrderEntriesOf(RankingScopeBaseline.frozen().packetUnderstand());
        }
    }
}
