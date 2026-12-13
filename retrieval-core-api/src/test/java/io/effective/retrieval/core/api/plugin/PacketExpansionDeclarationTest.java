package io.effective.retrieval.core.api.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Direction;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Intent;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Feature 501 (T004): the declaration's validation, and the SPI's empty default. */
class PacketExpansionDeclarationTest {

    @Test
    void aValidDeclarationKeepsEveryComponent() {
        PacketExpansionDeclaration declaration =
                new PacketExpansionDeclaration("references_type", Intent.MODIFY, Direction.INCOMING, 7000);

        assertThat(declaration.linkType()).isEqualTo("references_type");
        assertThat(declaration.intent()).isEqualTo(Intent.MODIFY);
        assertThat(declaration.direction()).isEqualTo(Direction.INCOMING);
        assertThat(declaration.weightBp()).isEqualTo(7000);
        assertThat(new PacketExpansionDeclaration("x", Intent.UNDERSTAND, Direction.OUTGOING, 1).weightBp()).isEqualTo(1);
        assertThat(new PacketExpansionDeclaration("x", Intent.UNDERSTAND, Direction.OUTGOING, 10_000).weightBp())
                .isEqualTo(10_000);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 10_001, Integer.MIN_VALUE})
    void aWeightOutsideOneToTenThousandIsRefused(int weightBp) {
        assertThatThrownBy(() -> new PacketExpansionDeclaration("calls", Intent.MODIFY, Direction.INCOMING, weightBp))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("packet expansion weightBp must be 1..10000; observed: " + weightBp);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void aBlankLinkTypeIsRefused(String linkType) {
        assertThatThrownBy(() -> new PacketExpansionDeclaration(linkType, Intent.MODIFY, Direction.INCOMING, 7000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("packet expansion linkType must be non-blank");
    }

    @Test
    void aNullLinkTypeOrEnumIsRefused() {
        assertThatThrownBy(() -> new PacketExpansionDeclaration(null, Intent.MODIFY, Direction.INCOMING, 7000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("packet expansion linkType must be non-blank");
        assertThatThrownBy(() -> new PacketExpansionDeclaration("calls", null, Direction.INCOMING, 7000))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("packet expansion intent must be set");
        assertThatThrownBy(() -> new PacketExpansionDeclaration("calls", Intent.MODIFY, null, 7000))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("packet expansion direction must be set");
    }

    @Test
    void aContributionThatDeclaresNothingDeclaresNoPacketExpansion() {
        LinkTypeSemanticContribution contribution = new LinkTypeSemanticContribution() {
            @Override public String pluginId() { return "fixture"; }
            @Override public Map<String, LinkTypeTier> linkTypeTiers() { return Map.of(); }
            @Override public Set<String> ownedArtifactKinds() { return Set.of(); }
        };

        assertThat(contribution.packetExpansions()).isEmpty();
    }
}
