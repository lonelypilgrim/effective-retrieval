package io.effective.retrieval.core.runtime.schema;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TypeUseOwnershipTest {
    private static final Link LINK = new Link("id","x:a","x:b","mentions",Confidence.EXACT,
            "uses",Map.of(),"fixture","g",List.of(new Evidence("fixture","a",1,1,"","use",Confidence.EXACT)));

    static class Old implements LinkTypeSemanticContribution {
        public String pluginId() { return "fixture"; }
        public Set<String> ownedArtifactKinds() { return Set.of(); }
        public Map<String,LinkTypeTier> linkTypeTiers() { return Map.of(); }
    }

    static class Current extends Old {
        public boolean confirmsTypeUse(Link link) { return true; }
    }

    @Test
    void typeUseRequiresBothOwnershipAndPositiveConfirmationEvenWithoutATier() {
        var owned = LinkTypeGroupRegistry.OwnershipOracle.of(Map.of("fixture",Set.of("mentions")));
        var other = LinkTypeGroupRegistry.OwnershipOracle.of(Map.of("different",Set.of("mentions")));
        var registry = new LinkTypeGroupRegistry(List.of(new Current()),owned);
        assertThat(registry.declaringPlugin("mentions")).isEmpty();
        assertThat(registry.confirmsTypeUse(LINK)).isTrue();
        assertThat(new LinkTypeGroupRegistry(List.of(new Old()),owned).confirmsTypeUse(LINK)).isFalse();
        assertThat(new LinkTypeGroupRegistry(List.of(),owned).confirmsTypeUse(LINK)).isFalse();
        assertThat(new LinkTypeGroupRegistry(List.of(new Current()),other).confirmsTypeUse(LINK)).isFalse();
        var differentProducer = new Current() {
            @Override public String pluginId() { return "different"; }
        };
        assertThat(new LinkTypeGroupRegistry(List.of(differentProducer),other).confirmsTypeUse(LINK)).isFalse();
    }

    @Test
    void duplicateContributorsCannotSpeakForTheSameProducer() {
        var owned = LinkTypeGroupRegistry.OwnershipOracle.permissive();
        for (var providers : List.of(List.of(new Current(),new Old()),List.of(new Old(),new Current()),
                List.<Old>of(new Current(),new Current(),new Current()))) {
            var registry = new LinkTypeGroupRegistry(List.copyOf(providers),owned);
            assertThat(registry.confirmsTypeUse(LINK)).isFalse();
            assertThat(registry.diagnostics()).anyMatch(s -> s.contains("duplicate_plugin_id"));
        }
    }

    private static RetrievalPlugin plugin(String type) {
        return () -> new PluginDescriptor("fixture","1",List.of(),List.of(),List.of(),
                List.of(type),List.of(),List.of(),List.of(),List.of());
    }

    @Test
    void duplicateDescriptorsRemainMergedForTiersButCannotAuthorizeAUse() {
        var contribution = new Current() {
            @Override public Map<String,LinkTypeTier> linkTypeTiers() {
                return Map.of("mentions",LinkTypeTier.WEAK,"also",LinkTypeTier.WEAK);
            }
        };
        RetrievalPlugin a = plugin("mentions");
        RetrievalPlugin b = plugin("also");
        var one = LinkTypeGroupRegistry.ownership(List.of(a));
        assertThat(new LinkTypeGroupRegistry(List.of(contribution),one).confirmsTypeUse(LINK)).isTrue();
        for (var plugins : List.of(List.of(a,b),List.of(b,a),List.of(a,b,a))) {
            var registry = new LinkTypeGroupRegistry(List.of(contribution),LinkTypeGroupRegistry.ownership(plugins));
            assertThat(registry.tierOf("also")).contains(LinkTypeTier.WEAK);
            assertThat(registry.tierOf("mentions")).contains(LinkTypeTier.WEAK);
            assertThat(registry.confirmsTypeUse(LINK)).isFalse();
        }
    }
}
