package io.effective.retrieval.core.runtime.linkcensus;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Feature 526 (FR-005, T006): the census reports a plugin-declared appendix follow under {@code graph-appendix} and
 * names its plugin; a refused declaration (unowned, or already in the frozen scope) adds nothing beyond what the
 * frozen scope already says.
 */
class LinkTypeUtilizationAppendixFollowTest {

    private static final String ACCEPTED = "acme.route.handled_by";
    private static final String UNOWNED = "acme.route.stray";
    private static final String FROZEN = "spring.endpoint.handled_by";
    private static final Set<String> REGISTRY = Set.of(ACCEPTED, UNOWNED, FROZEN, "references_type");

    private static LinkTypeSemanticContribution contribution(String pluginId, Set<String> follows) {
        return new LinkTypeSemanticContribution() {
            @Override
            public String pluginId() {
                return pluginId;
            }

            @Override
            public Map<String, LinkTypeTier> linkTypeTiers() {
                return Map.of();
            }

            @Override
            public Set<String> ownedArtifactKinds() {
                return Set.of();
            }

            @Override
            public Set<String> appendixFollows() {
                return follows;
            }
        };
    }

    private static LinkTypeGroupRegistry registry(Set<String> follows) {
        return new LinkTypeGroupRegistry(List.of(contribution("acme-xml", follows)),
                LinkTypeGroupRegistry.OwnershipOracle.of(Map.of("acme-xml", Set.of(ACCEPTED, FROZEN))));
    }

    private static Map<String, List<String>> followedBy(LinkTypeGroupRegistry groups, RetrievalControls controls) {
        LinkTypeUtilizationReport report = new LinkTypeUtilizationReadModel(groups).census(REGISTRY, Map.of(),
                Set.of(), Map.of(), false, "g1", controls);
        Map<String, List<String>> rows = new TreeMap<>();
        report.rows().forEach(row -> rows.put(row.linkType(), row.followedBy()));
        return rows;
    }

    @Test
    void anAcceptedFollowIsFollowedByTheAppendixAndNamesItsPlugin() {
        Map<String, List<String>> rows = followedBy(registry(Set.of(ACCEPTED, UNOWNED, FROZEN)),
                RetrievalControls.defaults().withGraphExpand(true));

        assertThat(rows.get(ACCEPTED)).containsExactly("graph-appendix", "graph-appendix:acme-xml");
        assertThat(rows.get(UNOWNED)).isEmpty();
        assertThat(rows.get(FROZEN)).containsExactly("graph-appendix", "packet-understand");
        assertThat(rows.get("references_type")).isEmpty();
    }

    @Test
    void withGraphExpandOffTheAcceptedFollowIsNotFollowed() {
        Map<String, List<String>> rows = followedBy(registry(Set.of(ACCEPTED)),
                RetrievalControls.defaults().withGraphExpand(false));

        assertThat(rows.get(ACCEPTED)).isEmpty();
    }

    @Test
    void withoutADeclarationTheTypeIsNotFollowed() {
        Map<String, List<String>> rows = followedBy(registry(Set.of()),
                RetrievalControls.defaults().withGraphExpand(true));

        assertThat(rows.get(ACCEPTED)).isEmpty();
        assertThat(rows.get(FROZEN)).containsExactly("graph-appendix", "packet-understand");
    }
}
