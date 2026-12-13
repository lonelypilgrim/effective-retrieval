package io.effective.retrieval.core.runtime.schema;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 526 (FR-001, FR-002): resolution of the plugins' appendix-follow declarations. Only owned types are accepted,
 * a type the frozen appendix scope already follows is refused, the first owner in plugin-id order is recorded, and a
 * plugin that declares nothing changes nothing.
 */
class LinkTypeGroupRegistryAppendixFollowTest {

    /** A frozen appendix type (feature 371's baseline); never a plugin-declared follow. */
    private static final String FROZEN = "spring.endpoint.handled_by";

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

    private static LinkTypeSemanticContribution silent(String pluginId) {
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
        };
    }

    private static LinkTypeGroupRegistry.OwnershipOracle owners(Map<String, Set<String>> owned) {
        return LinkTypeGroupRegistry.OwnershipOracle.of(owned);
    }

    @Test
    void anOwnedDeclarationIsAcceptedWithItsPlugin() {
        LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(
                List.of(contribution("acme-xml", Set.of("acme.route.handled_by", "acme.route.handler_bean"))),
                owners(Map.of("acme-xml", Set.of("acme.route.handled_by", "acme.route.handler_bean"))));

        assertThat(registry.acceptedAppendixFollows()).containsExactly(
                Map.entry("acme.route.handled_by", "acme-xml"),
                Map.entry("acme.route.handler_bean", "acme-xml"));
        assertThat(registry.diagnostics()).isEmpty();
    }

    @Test
    void anUnownedDeclarationIsIgnoredWithItsDiagnostic() {
        LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(
                List.of(contribution("acme-xml", Set.of("acme.route.handled_by", "calls"))),
                owners(Map.of("acme-xml", Set.of("acme.route.handled_by"))));

        assertThat(registry.acceptedAppendixFollows()).containsExactly(Map.entry("acme.route.handled_by", "acme-xml"));
        assertThat(registry.diagnostics()).containsExactly("linktype.appendix.unowned: plugin 'acme-xml' declared an "
                + "appendix follow for link type 'calls' it does not own; ignored");
    }

    @Test
    void aTypeTheFrozenScopeAlreadyFollowsIsRefusedWithItsDiagnostic() {
        assertThat(RankingScopeBaseline.frozen().appendixScope()).contains(FROZEN);
        LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(
                List.of(contribution("spring-beans", Set.of(FROZEN))),
                owners(Map.of("spring-beans", Set.of(FROZEN))));

        assertThat(registry.acceptedAppendixFollows()).isEmpty();
        assertThat(registry.diagnostics()).containsExactly("linktype.appendix.baseline_collision: plugin "
                + "'spring-beans' declared an appendix follow for link type '" + FROZEN + "', which the frozen "
                + "appendix scope already follows; ignored");
    }

    @Test
    void twoOwnersRecordTheFirstByPluginIdWhateverTheInputOrder() {
        Map<String, Set<String>> owned = Map.of("a-plugin", Set.of("shared.link"), "b-plugin", Set.of("shared.link"));
        LinkTypeGroupRegistry forward = new LinkTypeGroupRegistry(List.of(
                contribution("a-plugin", Set.of("shared.link")), contribution("b-plugin", Set.of("shared.link"))),
                owners(owned));
        LinkTypeGroupRegistry reversed = new LinkTypeGroupRegistry(List.of(
                contribution("b-plugin", Set.of("shared.link")), contribution("a-plugin", Set.of("shared.link"))),
                owners(owned));

        assertThat(forward.acceptedAppendixFollows()).containsExactly(Map.entry("shared.link", "a-plugin"));
        assertThat(reversed.acceptedAppendixFollows()).containsExactly(Map.entry("shared.link", "a-plugin"));
        assertThat(forward.diagnostics()).isEmpty();
        assertThat(reversed.diagnostics()).isEmpty();
    }

    @Test
    void aPluginThatDeclaresNothingOrNullAddsNothing() {
        LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(
                List.of(silent("quiet"), contribution("nulls", null)),
                owners(Map.of("quiet", Set.of("q.link"), "nulls", Set.of("n.link"))));

        assertThat(registry.acceptedAppendixFollows()).isEmpty();
        assertThat(registry.diagnostics()).isEmpty();
    }
}
