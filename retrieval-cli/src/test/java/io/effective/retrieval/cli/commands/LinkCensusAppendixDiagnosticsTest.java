package io.effective.retrieval.cli.commands;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import io.effective.retrieval.core.runtime.linkcensus.LinkTypeUtilizationReadModel;
import io.effective.retrieval.core.runtime.linkcensus.LinkTypeUtilizationReport;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Feature 526 (FR-002, T006): the census prints the registry's appendix-follow lines; an accepted one prints none. */
class LinkCensusAppendixDiagnosticsTest {

    private static LinkTypeGroupRegistry registry(Set<String> follows) {
        LinkTypeSemanticContribution contribution = new LinkTypeSemanticContribution() {
            @Override
            public String pluginId() {
                return "acme-xml";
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
        return new LinkTypeGroupRegistry(List.of(contribution), LinkTypeGroupRegistry.OwnershipOracle.of(
                Map.of("acme-xml", Set.of("acme.route.handled_by", "spring.endpoint.handled_by"))));
    }

    private static String printed(LinkTypeGroupRegistry groups) {
        LinkTypeUtilizationReport report = new LinkTypeUtilizationReadModel(groups).census(
                Set.of("acme.route.handled_by"), Map.of("acme.route.handled_by", 4), Set.of(), Map.of(), false, "g1",
                RetrievalControls.defaults().withGraphExpand(true));
        String table = LinkCensusCommand.renderTable(LinkCensusCommand.payload(report, 1, Path.of("m.json"),
                Path.of("s.json"), LinkCensusCommand.diagnostics(groups)));
        int at = table.indexOf("\nlink-type group diagnostics");
        return at < 0 ? "" : table.substring(at);
    }

    @Test
    void theUnownedLineThenTheBaselineCollisionLine() {
        assertThat(printed(registry(Set.of("acme.route.handled_by", "acme.route.stray",
                "spring.endpoint.handled_by")))).isEqualTo("""

                link-type group diagnostics (2)
                  linktype.appendix.unowned: plugin 'acme-xml' declared an appendix follow for link type \
                'acme.route.stray' it does not own; ignored
                  linktype.appendix.baseline_collision: plugin 'acme-xml' declared an appendix follow for link type \
                'spring.endpoint.handled_by', which the frozen appendix scope already follows; ignored
                """);
    }

    @Test
    void anAcceptedFollowAloneRaisesNoLine() {
        assertThat(printed(registry(Set.of("acme.route.handled_by")))).isEmpty();
    }
}
