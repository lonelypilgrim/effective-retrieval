package io.effective.retrieval.core.runtime.linkcensus;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371 — the census report's published contract: the headline counts, and the guarantee that
 * each is checkable against the rows it was computed from.
 *
 * <p>Every count this repository publishes must carry its population; a bare number is a contract
 * violation. These cells assert the counts and the rows agree, so a headline can never drift away from
 * the evidence beneath it.
 */
class CensusReportContractTest {

    private static LinkTypeUtilizationReadModel model(Map<String, LinkTypeTier> declared) {
        return new LinkTypeUtilizationReadModel(new LinkTypeGroupRegistry(
                List.of(new LinkTypeSemanticContribution() {
                    @Override
                    public String pluginId() {
                        return "fixture";
                    }

                    @Override
                    public Map<String, LinkTypeTier> linkTypeTiers() {
                        return declared;
                    }

                    @Override
                    public Set<String> ownedArtifactKinds() {
                        return Set.of();
                    }
                }),
                LinkTypeGroupRegistry.OwnershipOracle.permissive()));
    }

    private static RetrievalControls off() {
        return RetrievalControls.defaults().withGraphExpand(true);
    }

    @Test
    @DisplayName("orphanCount equals the number of rows that report themselves orphaned")
    void orphanCountAgreesWithItsRows() {
        LinkTypeUtilizationReport report = model(Map.of("a", LinkTypeTier.WEAK, "b", LinkTypeTier.WEAK))
                .census(Set.of("a", "b", "calls"), Map.of(), Set.of(), Map.of(), false, "gen", off());

        long fromRows = report.rows().stream().filter(LinkTypeUtilizationRow::orphaned).count();
        assertThat(report.orphanCount())
                .as("a headline that cannot be recomputed from the rows beneath it is unfalsifiable")
                .isEqualTo(fromRows)
                .isEqualTo(2);
        assertThat(report.rows()).hasSize(3);
    }

    @Test
    @DisplayName("declaredTierCount equals the rows carrying a tier — the SC-001 population")
    void declaredTierCountAgreesWithItsRows() {
        LinkTypeUtilizationReport report = model(Map.of("declared", LinkTypeTier.CROSS_STACK))
                .census(Set.of("declared", "undeclared"), Map.of(), Set.of(), Map.of(), false, "gen", off());

        assertThat(report.declaredTierCount()).isEqualTo(1);
        assertThat(report.rows().stream().filter(r -> r.tier() != null).count())
                .isEqualTo(report.declaredTierCount());
    }

    @Test
    @DisplayName("declaredButUnproduced separates 'nobody emitted it' from 'nobody declared it'")
    void declaredButUnproducedIsItsOwnQuestion() {
        LinkTypeUtilizationReport report = model(Map.of("declared_but_silent", LinkTypeTier.CROSS_STACK))
                .census(Set.of("declared_but_silent"), Map.of("declared_but_silent", 0),
                        Set.of(), Map.of(), false, "gen", off());

        LinkTypeUtilizationRow row = report.rows().getFirst();
        assertThat(row.declaredButUnproduced())
                .as("a plugin said what this edge means and the corpus has none of it — a useful, "
                        + "different fact from an edge nobody has described")
                .isTrue();
        assertThat(row.undeclared()).isFalse();
    }

    @Test
    @DisplayName("an empty census is empty, not a zero-filled report")
    void emptyCensusIsHonestlyEmpty() {
        LinkTypeUtilizationReport report =
                model(Map.of()).census(Set.of(), Map.of(), Set.of(), Map.of(), false, "gen", off());

        assertThat(report.rows()).isEmpty();
        assertThat(report.orphanCount()).isZero();
        assertThat(report.declaredTierCount()).isZero();
        assertThat(report.generationId()).isEqualTo("gen");
    }

    @Test
    @DisplayName("rows are an immutable copy — a caller cannot edit a published census")
    void rowsAreImmutable() {
        LinkTypeUtilizationReport report =
                model(Map.of()).census(Set.of("a"), Map.of(), Set.of(), Map.of(), false, "gen", off());

        assertThat(report.rows()).isUnmodifiable();
    }

    @Test
    @DisplayName("the schema id is versioned, and its value is pinned")
    void schemaIsPinned() {
        // The house rule from moat_reachability_census.py: a schema bump is MANDATORY when a field's
        // definition changes, so a reader diffing two censuses under one id cannot mistake a
        // redefinition for a measurement. Pinning the string makes the bump a reviewed diff.
        assertThat(LinkTypeUtilizationReadModel.SCHEMA).isEqualTo("er.link-type-utilization/1");
        assertThat(model(Map.of()).census(Set.of(), Map.of(), Set.of(), Map.of(), false, "g", off())
                .schema()).isEqualTo(LinkTypeUtilizationReadModel.SCHEMA);
    }

    @Test
    @DisplayName("the same type appearing in several sources yields ONE row naming all of them")
    void multiSourceTypesAreNotDuplicated() {
        LinkTypeUtilizationReport report = model(Map.of("everywhere", LinkTypeTier.DATA_ACCESS))
                .census(Set.of("everywhere"), Map.of("everywhere", 42), Set.of("everywhere"),
                        Map.of("everywhere", 40), false, "gen", off());

        assertThat(report.rows()).hasSize(1);
        LinkTypeUtilizationRow row = report.rows().getFirst();
        assertThat(row.sources())
                .as("a row names every source it was seen in, so producerInactive is derived from "
                        + "observation rather than asserted")
                .contains(LinkTypeUtilizationRow.Source.REGISTRY,
                        LinkTypeUtilizationRow.Source.MANIFEST,
                        LinkTypeUtilizationRow.Source.INACTIVE_PLUGIN);
        assertThat(row.producerInactive())
                .as("present in the live registry, so NOT inactive despite the inactive-source hit")
                .isFalse();
    }

    @Test
    @DisplayName("a type in the registry and the snapshot is not marked SNAPSHOT_ONLY")
    void snapshotOnlyMeansOnlyTheSnapshot() {
        LinkTypeUtilizationReport report = model(Map.of())
                .census(Set.of("known"), Map.of(), Set.of(), Map.of("known", 5, "mystery", 3),
                        false, "gen", off());

        assertThat(report.rows().stream()
                .filter(r -> r.linkType().equals("known"))
                .findFirst().orElseThrow().sources())
                .doesNotContain(LinkTypeUtilizationRow.Source.SNAPSHOT_ONLY);
        assertThat(report.rows().stream()
                .filter(r -> r.linkType().equals("mystery"))
                .findFirst().orElseThrow().sources())
                .contains(LinkTypeUtilizationRow.Source.SNAPSHOT_ONLY);
    }
}
