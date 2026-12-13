package io.effective.retrieval.core.runtime.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * T026 (US2, G10/D-1/SC-006) — on a graph with ZERO {@code build.maven.module} artifacts the {@code modules}
 * spine is PRESENT-BUT-EMPTY (empty lists, zero edges), deterministically serialized, and does NOT alter the
 * existing totals. Pins that a pom-less project's empty spine compares equal.
 */
class ArchitectureEmptySpineGoldenTest {

    private final ArchitectureReadModel model = new ArchitectureReadModel();

    @Test
    void zeroMavenModulesYieldAPresentButEmptySpine() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", ArchitecturalRole.SERVICE)
                .add("db.table:t", "db.table", "t", null)
                .link("java.class:A", "db.table:t", "maps_to")
                .buildNoUnboundedScan();
        ArchitectureOverview overview = model.overview(snapshot,
                ArchitectureFixtures.manifest(2, Map.of("java.class", 1, "db.table", 1), Map.of("root", 2)),
                null);

        assertThat(overview.modules()).isNotNull();
        assertThat(overview.modules().modules()).isEmpty();
        assertThat(overview.modules().edges()).isEmpty();
        assertThat(overview.modules().truncated()).isFalse();
        assertThat(overview.modules().omittedCount()).isZero();
        // The empty spine does not perturb the existing totals.
        assertThat(overview.totals().artifactCount()).isEqualTo(2L);
        assertThat(overview.totals().distinctKinds()).isEqualTo(2);
    }

    @Test
    void notIndexedEnvelopeAlsoCarriesAnEmptySpine() {
        ArchitectureOverview overview = model.overview(null, null, null);
        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_NOT_INDEXED);
        assertThat(overview.modules()).isNotNull();
        assertThat(overview.modules().modules()).isEmpty();
        assertThat(overview.modules().edges()).isEmpty();
    }

    @Test
    void emptySpineComparesEqualAcrossTwoComputations() {
        GraphSnapshot snapshot = ArchitectureFixtures.builder()
                .add("java.class:A", "java.class", "A", null)
                .buildNoUnboundedScan();
        ArchitectureOverview a = model.overview(snapshot,
                ArchitectureFixtures.manifest(1, Map.of("java.class", 1), Map.of("root", 1)), null);
        ArchitectureOverview b = model.overview(snapshot,
                ArchitectureFixtures.manifest(1, Map.of("java.class", 1), Map.of("root", 1)), null);
        assertThat(a.modules()).isEqualTo(b.modules());
    }
}
