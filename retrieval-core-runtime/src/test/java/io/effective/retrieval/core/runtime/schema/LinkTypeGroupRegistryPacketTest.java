package io.effective.retrieval.core.runtime.schema;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Direction;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Intent;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 501 (FR-002, FR-003, T009): ownership, agreement, conflict and order of packet-expansion declarations. */
public class LinkTypeGroupRegistryPacketTest {

    private static PacketExpansionDeclaration modifyIncoming(String type, int weight) {
        return new PacketExpansionDeclaration(type, Intent.MODIFY, Direction.INCOMING, weight);
    }

    private static LinkTypeSemanticContribution contribution(String pluginId,
                                                             List<PacketExpansionDeclaration> expansions) {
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
            public List<PacketExpansionDeclaration> packetExpansions() {
                return expansions;
            }
        };
    }

    private static LinkTypeGroupRegistry.OwnershipOracle owners(Map<String, Set<String>> owned) {
        return LinkTypeGroupRegistry.OwnershipOracle.of(owned);
    }

    private static List<String> accepted(LinkTypeGroupRegistry registry) {
        return registry.packetExpansions().stream().map(a -> a.declaration().linkType() + " "
                + a.declaration().intent() + " " + a.declaration().direction() + " "
                + a.declaration().weightBp() + " " + a.pluginId()).toList();
    }

    @Test
    void anUnownedDeclarationIsIgnoredWithItsDiagnostic() {
        LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(contribution("java-source",
                List.of(modifyIncoming("references_type", 7000), modifyIncoming("calls_sql", 6000)))),
                owners(Map.of("java-source", Set.of("references_type"))));

        assertThat(accepted(registry)).containsExactly("references_type MODIFY INCOMING 7000 java-source");
        assertThat(registry.diagnostics()).containsExactly("linktype.packet.unowned: plugin 'java-source' "
                + "declared packet expansion for link type 'calls_sql' it does not own; ignored");
    }

    @Test
    void twoOwnersWithIdenticalDeclarationsAgreeSilently() {
        LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(
                contribution("b-plugin", List.of(modifyIncoming("implements", 8000))),
                contribution("a-plugin", List.of(modifyIncoming("implements", 8000)))),
                owners(Map.of("a-plugin", Set.of("implements"), "b-plugin", Set.of("implements"))));

        assertThat(accepted(registry)).containsExactly("implements MODIFY INCOMING 8000 a-plugin");
        assertThat(registry.diagnostics()).isEmpty();
    }

    @Test
    void twoOwnersWithDifferentWeightsResolveByPluginIdWithItsDiagnostic() {
        LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(
                contribution("b-plugin", List.of(modifyIncoming("implements", 6000))),
                contribution("a-plugin", List.of(modifyIncoming("implements", 8000)))),
                owners(Map.of("a-plugin", Set.of("implements"), "b-plugin", Set.of("implements"))));

        assertThat(accepted(registry)).containsExactly("implements MODIFY INCOMING 8000 a-plugin");
        assertThat(registry.diagnostics()).containsExactly("linktype.packet.conflict: link type 'implements' "
                + "modify/incoming declared weight 8000 by 'a-plugin' and 6000 by 'b-plugin'; 'a-plugin' wins by "
                + "plugin-id order");
    }

    @Test
    void contributionOrderDoesNotChangeTheOutcome() {
        List<LinkTypeSemanticContribution> contributions = new ArrayList<>(List.of(
                contribution("b-plugin", List.of(modifyIncoming("implements", 6000), modifyIncoming("extends", 5000))),
                contribution("a-plugin", List.of(modifyIncoming("implements", 8000)))));
        LinkTypeGroupRegistry.OwnershipOracle oracle = owners(Map.of("a-plugin", Set.of("implements"),
                "b-plugin", Set.of("implements", "extends")));
        LinkTypeGroupRegistry forward = new LinkTypeGroupRegistry(contributions, oracle);
        Collections.reverse(contributions);
        LinkTypeGroupRegistry reversed = new LinkTypeGroupRegistry(contributions, oracle);

        assertThat(accepted(reversed)).isEqualTo(accepted(forward))
                .containsExactly("extends MODIFY INCOMING 5000 b-plugin", "implements MODIFY INCOMING 8000 a-plugin");
        assertThat(reversed.diagnostics()).isEqualTo(forward.diagnostics()).hasSize(1);
    }

    @Test
    void acceptedDeclarationsAreOrderedByTypeThenIntentThenDirection() {
        LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(contribution("java-source", List.of(
                modifyIncoming("references_type", 7000),
                new PacketExpansionDeclaration("extends", Intent.MODIFY, Direction.OUTGOING, 3000),
                modifyIncoming("extends", 8000),
                new PacketExpansionDeclaration("extends", Intent.UNDERSTAND, Direction.INCOMING, 2000),
                modifyIncoming("implements", 8000)))), LinkTypeGroupRegistry.OwnershipOracle.permissive());

        assertThat(accepted(registry)).containsExactly(
                "extends UNDERSTAND INCOMING 2000 java-source",
                "extends MODIFY OUTGOING 3000 java-source",
                "extends MODIFY INCOMING 8000 java-source",
                "implements MODIFY INCOMING 8000 java-source",
                "references_type MODIFY INCOMING 7000 java-source");
        assertThat(registry.diagnostics()).isEmpty();
    }

    @Test
    void withoutDeclarationsThereIsNothingAccepted() {
        assertThat(new LinkTypeGroupRegistry(List.of(contribution("p", List.of())),
                LinkTypeGroupRegistry.OwnershipOracle.permissive()).packetExpansions()).isEmpty();
    }

    /** A plugin that owns {@code owned_type} only; discovered through the ServiceLoader in the test below. */
    public static final class OwnerPlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("owner-plugin", "1", List.of(), List.of(), List.of(), List.of("owned_type"),
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                    List.of());
        }
    }

    /** Declares one owned and one unowned type; discovered through the ServiceLoader in the test below. */
    public static final class OwnerContribution implements LinkTypeSemanticContribution {
        @Override
        public String pluginId() {
            return "owner-plugin";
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
        public List<PacketExpansionDeclaration> packetExpansions() {
            return List.of(modifyIncoming("owned_type", 7000), modifyIncoming("someone_elses_type", 7000));
        }
    }

    @Test
    void fromServiceLoaderBuildsTheOwnershipOracleFromTheLoadedPlugins(@TempDir Path dir) throws Exception {
        Path services = Files.createDirectories(dir.resolve("META-INF/services"));
        Files.writeString(services.resolve(RetrievalPlugin.class.getName()), OwnerPlugin.class.getName() + "\n");
        Files.writeString(services.resolve(LinkTypeSemanticContribution.class.getName()),
                OwnerContribution.class.getName() + "\n");
        try (URLClassLoader loader = new URLClassLoader(new URL[] {dir.toUri().toURL()},
                LinkTypeGroupRegistryPacketTest.class.getClassLoader())) {
            LinkTypeGroupRegistry registry = LinkTypeGroupRegistry.fromServiceLoader(loader);

            assertThat(accepted(registry)).containsExactly("owned_type MODIFY INCOMING 7000 owner-plugin");
            assertThat(registry.diagnostics()).containsExactly("linktype.packet.unowned: plugin 'owner-plugin' "
                    + "declared packet expansion for link type 'someone_elses_type' it does not own; ignored");
        }
    }
}
