package io.effective.retrieval.tests;

import io.effective.retrieval.cluster.core.ClusteringLinkScope;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371 — pins the frozen clustering baseline against the <b>loaded</b> contributions.
 *
 * <p><b>Why this test exists, stated plainly because it is the third occurrence.</b> The frozen
 * baseline was generated three times by a regex over source, and three times the regex was wrong:
 * it matched string literals only, so declarations made through a <i>constant</i> were invisible.
 * {@code bean.backs_action} — declared as {@code BeanBacksActionLinkExtractor.LINK_TYPE} since
 * feature 060 — was silently dropped, which would have removed those edges from clustering and
 * broken SC-013 by the exact mechanism this feature exists to prevent.
 *
 * <p>The only ground truth is what {@code ServiceLoader} actually loads. This test reads that and
 * compares it to the committed file, so the file can never again be "derived" into disagreement with
 * the code.
 */
class LinkTypeSemanticContributionParityTest {

    /**
     * The seven plugins that contributed before feature 371. Clustering follows what <i>these</i>
     * declared, and nothing the feature added.
     */
    private static final Set<String> PRE_371_CONTRIBUTORS = Set.of(
            "java-source", "spring-beans", "mybatis", "freemarker",
            "javascript", "spring-security", "struts-xml");

    /**
     * Declarations feature 371 ADDED to those seven plugins. These must reach the shared registry —
     * that is the point of the feature — and must <b>not</b> reach clustering, whose inputs are
     * frozen. Listing them explicitly is what makes the subtraction below auditable rather than
     * a fudge factor.
     */
    private static final Set<String> ADDED_BY_371 = Set.of(
            "declares",                     // java-source
            "has_risk",                     // java-source
            "spring.endpoint.handled_by");  // spring-beans
    // NOT class.implements_statement: mybatis declared it BEFORE 371, through
    // ClassImplementsStatementLinkExtractor.LINK_TYPE rather than a string literal. Listing it here
    // was the same literal-only-scan error that left it out of the frozen clustering baseline, where
    // its absence broke ChainVerificationTest. It belongs in the frozen set, not in the additions.

    private static Map<String, LinkTypeTier> loadedTiersOfPre371Contributors() {
        Map<String, LinkTypeTier> loaded = new TreeMap<>();
        for (LinkTypeSemanticContribution contribution
                : ServiceLoader.load(LinkTypeSemanticContribution.class)) {
            if (PRE_371_CONTRIBUTORS.contains(contribution.pluginId())) {
                loaded.putAll(contribution.linkTypeTiers());
            }
        }
        return loaded;
    }

    @Test
    @DisplayName("the frozen clustering baseline is exactly what the seven pre-371 plugins declare, "
            + "minus what feature 371 added to them")
    void frozenClusteringBaselineMatchesTheLoadedContributions() {
        Map<String, LinkTypeTier> expected = new TreeMap<>(loadedTiersOfPre371Contributors());
        ADDED_BY_371.forEach(expected::remove);

        Map<String, LinkTypeTier> frozen = new TreeMap<>(ClusteringLinkScope.frozen().linkTypeTiers());

        // Exact map equality, not containsAll: a MISSING entry silently drops edges from clustering
        // and an EXTRA one silently adds them. Both directions matter, and the regex bug this test
        // was written for produced the missing direction.
        assertThat(frozen)
                .as("frozen clustering baseline vs the loaded pre-371 declarations")
                .isEqualTo(expected);
    }

    @Test
    @DisplayName("every declaration feature 371 added to a pre-371 plugin reaches the loaded set "
            + "but is absent from the frozen clustering baseline")
    void the371AdditionsReachTheRegistryAndNotClustering() {
        Map<String, LinkTypeTier> loaded = loadedTiersOfPre371Contributors();
        Map<String, LinkTypeTier> frozen = ClusteringLinkScope.frozen().linkTypeTiers();

        // Guards the subtraction above from becoming a way to hide a missing declaration: if one of
        // these were never declared at all, the first test would still pass.
        assertThat(loaded.keySet())
                .as("feature 371's additions must actually be declared")
                .containsAll(ADDED_BY_371);
        assertThat(frozen.keySet())
                .as("feature 371's additions must NOT change clustering")
                .doesNotContainAnyElementsOf(ADDED_BY_371);
    }

    @Test
    @DisplayName("the frozen baseline is non-empty and the loader refuses an empty scope")
    void aVacuousBaselineIsNotAPassingState() {
        // Without this, both tests above pass trivially if the resource ever loads empty — the
        // constant-true failure mode feature 360 shipped three of.
        Map<String, LinkTypeTier> frozen = ClusteringLinkScope.frozen().linkTypeTiers();
        assertThat(frozen).hasSizeGreaterThanOrEqualTo(12);
        assertThat(frozen).containsEntry("bean.backs_action", LinkTypeTier.STRUCTURAL_MEDIUM);
        assertThat(ClusteringLinkScope.frozen().artifactKindToPlugin()).hasSizeGreaterThanOrEqualTo(17);
    }

    @Test
    @DisplayName("no pre-371 contributor's artifact kinds were lost in the promotion")
    void frozenArtifactKindsMatchTheLoadedContributors() {
        Map<String, String> expected = new LinkedHashMap<>();
        for (LinkTypeSemanticContribution contribution
                : ServiceLoader.load(LinkTypeSemanticContribution.class)) {
            if (PRE_371_CONTRIBUTORS.contains(contribution.pluginId())) {
                contribution.ownedArtifactKinds()
                        .forEach(kind -> expected.putIfAbsent(kind, contribution.pluginId()));
            }
        }
        assertThat(ClusteringLinkScope.frozen().artifactKindToPlugin().keySet())
                .as("clustering's node filter must be exactly the pre-371 contributors' kinds — "
                        + "db.table arrives from two NEW contributors and must not leak in")
                .isEqualTo(expected.keySet());
    }
}
