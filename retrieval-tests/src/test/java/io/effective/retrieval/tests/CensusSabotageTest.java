package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.linkcensus.LinkTypeUtilizationReadModel;
import io.effective.retrieval.core.runtime.linkcensus.LinkTypeUtilizationReport;
import io.effective.retrieval.core.runtime.linkcensus.LinkTypeUtilizationRow;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;
import io.effective.retrieval.core.runtime.schema.RankingScopeBaseline;
import io.effective.retrieval.core.runtime.service.search.GraphExpansionReranker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371, TQ-006 / SC-009 — the census's sabotage leg, on the REAL plugin classpath.
 *
 * <p>It lives here rather than beside the read model because {@code retrieval-core-runtime} cannot see
 * plugin modules: its {@code ServiceLoader} finds nothing, the appendix scope is empty, and flipping the
 * control moves no column at all. A sabotage cell there would assert against an inert consumer and pass
 * for entirely the wrong reason — which is what the final diff review found in its first version.
 *
 * <p>The mutation is the <b>control state</b>, which is the only lever that legitimately changes what a
 * scope consumer follows. If the census were reading a private copy of the group→follow matrix instead
 * of the consumers themselves, none of these assertions would move.
 *
 * <p>The probe type is {@code jaxrs.endpoint.mounted_under}: a followed tier (STRUCTURAL_MEDIUM), in no frozen table,
 * and declared by no plugin's {@code appendixFollows()}. Until feature 527 it was {@code jaxrs.endpoint.handled_by};
 * 527 declares that one, so the appendix follows it whenever {@code graphExpand} is on and the control no longer moves
 * its column.
 */
class CensusSabotageTest {

    private static final String PROBE = "jaxrs.endpoint.mounted_under";

    private static LinkTypeUtilizationReadModel readModel() {
        return new LinkTypeUtilizationReadModel(
                LinkTypeGroupRegistry.fromServiceLoader(Thread.currentThread().getContextClassLoader()));
    }

    private static LinkTypeUtilizationReport census(boolean semanticGroupExpand) {
        RetrievalControls controls = RetrievalControls.defaults()
                .withGraphExpand(true)
                .withSemanticGroupExpand(semanticGroupExpand);
        return readModel().census(
                Set.of(PROBE, "calls"),
                // manual.curated arrives from the MANIFEST, not the registry: manual.* types are
                // first-class to query_graph and declared by no plugin, so the registry is precisely
                // where they never appear. Passing it as a registry type would have made the
                // undeclared assertion below pass for the wrong reason.
                Map.of(PROBE, 963, "manual.curated", 4),
                Set.of(),
                Map.of(),
                false,
                "generation-fixture",
                controls);
    }

    private static LinkTypeUtilizationRow row(LinkTypeUtilizationReport report, String type) {
        return report.rows().stream()
                .filter(r -> r.linkType().equals(type))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no census row for " + type));
    }

    @Test
    @DisplayName("flipping the control moves the APPENDIX column by name — the consumed column is live")
    void theControlMovesTheAppendixColumn() {
        // The probe's preconditions, asserted so a future declaration fails here by name rather than as a column
        // that silently stopped moving (feature 527 hit exactly that with jaxrs.endpoint.handled_by).
        LinkTypeGroupRegistry registry =
                LinkTypeGroupRegistry.fromServiceLoader(Thread.currentThread().getContextClassLoader());
        assertThat(registry.acceptedAppendixFollows()).as("no plugin may declare the probe").doesNotContainKey(PROBE);
        assertThat(GraphExpansionReranker.FOLLOWED_TIERS).contains(registry.tierOf(PROBE).orElseThrow());
        assertThat(RankingScopeBaseline.frozen().appendixScope()).doesNotContain(PROBE);

        assertThat(row(census(false), PROBE).followedBy())
                .as("963 edges, and no scope consumer follows them on the shipped default")
                .isEmpty();

        assertThat(row(census(true), PROBE).followedBy())
                .as("asserted BY NAME, not merely non-empty: a census reading a copy of the matrix "
                        + "rather than GraphExpansionReranker would not move at all")
                .contains("graph-appendix");
    }

    @Test
    @DisplayName("the orphan headline falls when the control is on, and rises back when it is off")
    void theHeadlineRespondsInBothDirections() {
        long off = census(false).orphanCount();
        long on = census(true).orphanCount();

        assertThat(on)
                .as("the widening must reduce the orphan count or the census is not measuring it")
                .isLessThan(off);
        assertThat(census(false).orphanCount())
                .as("and it must come back — a one-way change would suggest cached state")
                .isEqualTo(off);
    }

    @Test
    @DisplayName("the PACKET columns do NOT move — packet has no widening path (ROADMAP #119)")
    void thePacketColumnsDoNotMove() {
        // The final diff review's Critical, pinned. assemble_related_context accepts no retrieval
        // controls, so a packet widening path is unreachable in production. An earlier revision of the
        // census asked a widening overload and would have reported packet-understand for a type
        // production scores 0 — the exact silent lie this instrument exists to catch.
        for (String type : Set.of(PROBE, "manual.curated")) {
            assertThat(row(census(true), type).followedBy())
                    .as("%s must never be reported as followed by packet expansion", type)
                    .doesNotContain("packet-understand", "packet-modify");
        }
    }

    @Test
    @DisplayName("a frozen-table type reports both packet columns in EITHER state")
    void frozenTypesReportPacketColumnsRegardless() {
        // Pairs with the cell above: asserting only "packet never appears" would also pass if the
        // packet columns were broken and never appeared for anything.
        for (boolean on : new boolean[] {false, true}) {
            assertThat(row(census(on), "calls").followedBy())
                    .as("calls is in both frozen packet tables and the frozen appendix scope")
                    .contains("graph-appendix", "packet-understand", "packet-modify");
        }
    }

    @Test
    @DisplayName("manual.* is carried and marked undeclared — FR-014a on the real registry")
    void manualTypesAreCarriedAsUndeclared() {
        LinkTypeUtilizationRow manual = row(census(false), "manual.curated");

        assertThat(manual.undeclared())
                .as("manual.* types are first-class to query_graph and declared by no plugin")
                .isTrue();
        assertThat(manual.tier()).isNull();
        assertThat(manual.followedBy()).isEmpty();
    }
}
