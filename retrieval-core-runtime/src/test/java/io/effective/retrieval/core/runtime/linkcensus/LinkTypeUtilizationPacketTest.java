package io.effective.retrieval.core.runtime.linkcensus;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Direction;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Intent;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 501 (FR-007, T013): the census names every accepted packet declaration in {@code followedBy}, and only
 * accepted ones. The baseline rows are pinned to the strings master's census printed for the same input.
 */
class LinkTypeUtilizationPacketTest {

    private static final Set<String> REGISTRY = Set.of("references_type", "declares", "calls", "tests", "extends");
    private static final Map<String, Integer> MANIFEST = Map.of("references_type", 40, "declares", 30, "calls", 20);

    /** Master's rows for {@link #REGISTRY} and {@link #MANIFEST}, captured before the census edit. */
    private static final Map<String, String> MASTER_ROWS = Map.of(
            "calls", "LinkTypeUtilizationRow[linkType=calls, sources=[REGISTRY, MANIFEST], producedCount=20, "
                    + "survivingCount=-1, survivingState=NOT_COUNTED, tier=null, declaringPlugin=null, "
                    + "followedBy=[graph-appendix, packet-understand, packet-modify]]",
            "declares", "LinkTypeUtilizationRow[linkType=declares, sources=[REGISTRY, MANIFEST], producedCount=30, "
                    + "survivingCount=-1, survivingState=NOT_COUNTED, tier=null, declaringPlugin=null, "
                    + "followedBy=[packet-understand, packet-modify]]",
            "extends", "LinkTypeUtilizationRow[linkType=extends, sources=[REGISTRY], producedCount=-1, "
                    + "survivingCount=-1, survivingState=NOT_COUNTED, tier=null, declaringPlugin=null, followedBy=[]]",
            "references_type", "LinkTypeUtilizationRow[linkType=references_type, sources=[REGISTRY, MANIFEST], "
                    + "producedCount=40, survivingCount=-1, survivingState=NOT_COUNTED, tier=null, "
                    + "declaringPlugin=null, followedBy=[]]",
            "tests", "LinkTypeUtilizationRow[linkType=tests, sources=[REGISTRY], producedCount=-1, survivingCount=-1, "
                    + "survivingState=NOT_COUNTED, tier=null, declaringPlugin=null, "
                    + "followedBy=[graph-appendix, packet-understand, packet-modify]]");

    static LinkTypeSemanticContribution contribution(String pluginId, List<PacketExpansionDeclaration> expansions) {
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

    /**
     * One accepted declaration ({@code references_type}), one unowned ({@code extends}) and one baseline collision
     * ({@code declares}).
     */
    static LinkTypeGroupRegistry mixedRegistry() {
        return new LinkTypeGroupRegistry(List.of(contribution("java-source", List.of(
                new PacketExpansionDeclaration("references_type", Intent.MODIFY, Direction.INCOMING, 7000),
                new PacketExpansionDeclaration("extends", Intent.MODIFY, Direction.INCOMING, 8000),
                new PacketExpansionDeclaration("declares", Intent.MODIFY, Direction.INCOMING, 9500)))),
                LinkTypeGroupRegistry.OwnershipOracle.of(Map.of("java-source", Set.of("references_type", "declares"))));
    }

    private static Map<String, String> rows(LinkTypeGroupRegistry groups) {
        LinkTypeUtilizationReport report = new LinkTypeUtilizationReadModel(groups).census(REGISTRY, MANIFEST,
                Set.of(), Map.of(), false, "g1", RetrievalControls.defaults().withGraphExpand(true));
        Map<String, String> rows = new java.util.TreeMap<>();
        report.rows().forEach(row -> rows.put(row.linkType(), row.toString()));
        return rows;
    }

    @Test
    void anAcceptedDeclarationIsNamedAfterTheExistingValuesAndRejectedOnesAreNot() {
        Map<String, String> expected = new java.util.TreeMap<>(MASTER_ROWS);
        expected.put("references_type", MASTER_ROWS.get("references_type")
                .replace("followedBy=[]", "followedBy=[packet-modify:incoming:java-source]"));

        assertThat(rows(mixedRegistry())).containsExactlyEntriesOf(expected);
    }

    @Test
    void withoutDeclarationsEveryRowIsMasters() {
        assertThat(rows(new LinkTypeGroupRegistry(List.of(contribution("java-source", List.of())),
                LinkTypeGroupRegistry.OwnershipOracle.permissive())))
                .containsExactlyEntriesOf(new java.util.TreeMap<>(MASTER_ROWS));
    }

    @Test
    void aNonModifyOrOutgoingDeclarationIsNamedWithItsOwnIntentAndDirection() {
        LinkTypeGroupRegistry groups = new LinkTypeGroupRegistry(List.of(contribution("p", List.of(
                new PacketExpansionDeclaration("extends", Intent.UNDERSTAND, Direction.OUTGOING, 5000),
                new PacketExpansionDeclaration("extends", Intent.MODIFY, Direction.INCOMING, 8000)))),
                LinkTypeGroupRegistry.OwnershipOracle.permissive());

        assertThat(rows(groups).get("extends")).isEqualTo(MASTER_ROWS.get("extends").replace("followedBy=[]",
                "followedBy=[packet-understand:outgoing:p, packet-modify:incoming:p]"));
    }
}
