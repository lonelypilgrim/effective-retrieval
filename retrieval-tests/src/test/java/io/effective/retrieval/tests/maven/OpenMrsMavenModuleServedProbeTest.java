package io.effective.retrieval.tests.maven;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ModuleEntry;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Gate-3 finding A (SC-008, served surface) — assume-gated probe over the REAL stored openmrs-core index,
 * mirroring {@code OpenMrsSpringDataZeroProbeTest}'s stored-index reach. Unlike the raw-extractor probe
 * ({@code OpenMrsMavenModuleProbeTest}), this asserts the SERVED surface (post Lucene round-trip):
 * {@code get_architecture}'s {@code modules} spine + the O-6 no-leak invariant + existing sections sane.
 *
 * <p><b>Index-generation-aware:</b> the stored index predates the 155 jar, so it may carry ZERO
 * {@code build.maven.module} artifacts until {@code T046} re-indexes. When the served spine is empty the
 * O-6/sections invariants hold trivially and we record that {@code T046} (benchmark-harness re-index) is the
 * AUTHORITATIVE drift gate for the full 13/12/11/13 pins. When the spine is populated (post-re-index) we pin
 * the full served counts + O-6 no-leak.
 */
class OpenMrsMavenModuleServedProbeTest {

    private static final String KIND_MODULE = "build.maven.module";

    @Test
    void servedArchitectureSpineIsGenerationAwareAndO6NoLeakHolds() {
        Path root = Path.of(System.getProperty("er.openmrs.root", "/home/maks/projects/openmrs-core"));
        assumeTrue(Files.isDirectory(root), "OpenMRS source not present — skipping (manual corpus probe)");
        assumeTrue(Files.exists(IndexingCoordinator.graphSnapshotPath(root)),
                "OpenMRS not indexed — run `index` with a maven build first; skipping");

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(root);
        service.loadStoredIndex(root);

        ArchitectureOverview overview = service.getArchitecture();

        // Existing architecture sections present + sane regardless of generation (no NPE / null sections).
        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_OK);
        assertThat(overview.kinds()).isNotNull();
        assertThat(overview.roles()).isNotNull();
        assertThat(overview.clusters()).isNotNull();
        assertThat(overview.tests()).isNotNull();
        assertThat(overview.entrypoints()).isNotNull();
        assertThat(overview.uncertainty()).isNotNull();
        assertThat(overview.modules()).isNotNull();

        List<ModuleEntry> spine = overview.modules().modules();

        // O-6: no build.maven.module artifact's own group label inflates another module's artifactCount.
        // The spine's artifactCount EXCLUDES build.maven.module artifacts; assert no module's artifactCount
        // exceeds the total non-module artifact count (a leak would push a count above the real population).
        long nonModuleArtifacts = countServedNonModuleArtifacts(root);
        for (ModuleEntry e : spine) {
            assertThat(e.artifactCount())
                    .as("O-6: module %s artifactCount must not exceed the non-module population", e.modulePath())
                    .isLessThanOrEqualTo((int) Math.min(Integer.MAX_VALUE, nonModuleArtifacts));
        }

        if (spine.isEmpty()) {
            // Stale (pre-155-jar) index: the O-6/sections invariants hold trivially. T046 (re-index) is the
            // AUTHORITATIVE gate for the full 13/12/11/13 served pins — see ANALYSIS.md Gate 3 finding A.
            assertThat(overview.modules().edges()).isEmpty();
            return;
        }

        // Populated spine (post-re-index): the served surface MUST carry the exact nested-reactor pins.
        assertThat(spine).hasSize(13);
        assertThat(spine).extracting(ModuleEntry::modulePath).contains("root");
        // The bom module has no parent → reactorRoot=false, parentGa=null is its honest served shape.
        ModuleEntry bom = spine.stream()
                .filter(e -> e.artifactId().equals("openmrs-bom")).findFirst().orElseThrow();
        assertThat(bom.parentGa()).isNull();
        // Module edges are the deduped declares_dependency set (13 on this corpus).
        assertThat(overview.modules().edges()).hasSize(13);
    }

    private static long countServedNonModuleArtifacts(Path root) {
        var snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        long[] count = {0L};
        snapshot.artifacts().forEach(a -> {
            if (!KIND_MODULE.equals(a.kind())) {
                count[0]++;
            }
        });
        return count[0];
    }
}
