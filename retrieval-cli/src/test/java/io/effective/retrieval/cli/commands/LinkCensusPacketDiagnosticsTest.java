package io.effective.retrieval.cli.commands;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Direction;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Intent;
import io.effective.retrieval.core.runtime.linkcensus.LinkTypeUtilizationReadModel;
import io.effective.retrieval.core.runtime.linkcensus.LinkTypeUtilizationReport;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Feature 501 (FR-003, T013): the census prints the policy's packet lines after the registry's. */
class LinkCensusPacketDiagnosticsTest {

    private static LinkTypeGroupRegistry registry(List<PacketExpansionDeclaration> expansions) {
        LinkTypeSemanticContribution contribution = new LinkTypeSemanticContribution() {
            @Override
            public String pluginId() {
                return "java-source";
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
        return new LinkTypeGroupRegistry(List.of(contribution),
                LinkTypeGroupRegistry.OwnershipOracle.of(Map.of("java-source", Set.of("references_type", "declares"))));
    }

    private static String printed(LinkTypeGroupRegistry groups) {
        LinkTypeUtilizationReport report = new LinkTypeUtilizationReadModel(groups).census(Set.of("references_type"),
                Map.of("references_type", 4), Set.of(), Map.of(), false, "g1",
                RetrievalControls.defaults().withGraphExpand(true));
        String table = LinkCensusCommand.renderTable(LinkCensusCommand.payload(report, 1, Path.of("m.json"),
                Path.of("s.json"), LinkCensusCommand.diagnostics(groups)));
        int at = table.indexOf("\nlink-type group diagnostics");
        return at < 0 ? "" : table.substring(at);
    }

    @Test
    void theRegistrysUnownedLineThenThePolicysBaselineCollisionLine() {
        LinkTypeGroupRegistry groups = registry(List.of(
                new PacketExpansionDeclaration("references_type", Intent.MODIFY, Direction.INCOMING, 7000),
                new PacketExpansionDeclaration("extends", Intent.MODIFY, Direction.INCOMING, 8000),
                new PacketExpansionDeclaration("declares", Intent.MODIFY, Direction.INCOMING, 9500)));

        assertThat(printed(groups)).isEqualTo("""

                link-type group diagnostics (2)
                  linktype.packet.unowned: plugin 'java-source' declared packet expansion for link type 'extends' \
                it does not own; ignored
                  linktype.packet.baseline_collision: plugin 'java-source' declared packet expansion for link type \
                'declares', which the frozen baseline already follows; ignored
                """);
    }

    @Test
    void anAcceptedDeclarationAloneRaisesNoLine() {
        assertThat(printed(registry(List.of(
                new PacketExpansionDeclaration("references_type", Intent.MODIFY, Direction.INCOMING, 7000)))))
                .isEmpty();
    }
}
