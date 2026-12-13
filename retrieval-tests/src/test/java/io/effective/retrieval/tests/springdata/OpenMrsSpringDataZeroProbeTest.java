package io.effective.retrieval.tests.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * T033 (US3, item 19 / SC-008) — assume-gated additive-ZERO probe over a REAL openmrs-core index (mirrors
 * {@code OpenMrsWebXmlProbeTest}): SKIPPED unless {@code er.openmrs.root} (default
 * {@code /home/maks/projects/openmrs-core}) exists AND has been indexed with a build that includes the
 * spring-data-jpa plugin. OpenMRS has 0 {@code org.springframework.data} references → the index MUST contain
 * exactly 0 {@code springdata.repository} artifacts ({@code testScope=false}) and 0 {@code springdata.*} links.
 * Aggregate-only evidence; no corpus source copied.
 */
class OpenMrsSpringDataZeroProbeTest {

    @Test
    void openMrsHasZeroSpringDataArtifactsAndLinks() throws Exception {
        Path root = Path.of(System.getProperty("er.openmrs.root", "/home/maks/projects/openmrs-core"));
        assumeTrue(Files.isDirectory(root), "OpenMRS source not present — skipping (manual corpus probe)");
        assumeTrue(Files.exists(IndexingCoordinator.graphSnapshotPath(root)),
                "OpenMRS not indexed — run `index` with a spring-data-jpa build first; skipping");

        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        List<Artifact> artifacts = new ArrayList<>();
        snapshot.artifacts().forEach(artifacts::add);

        long repositories = artifacts.stream()
                .filter(a -> "springdata.repository".equals(a.kind()))
                .filter(a -> !Boolean.TRUE.equals(a.fields().get("testScope")))
                .count();
        assertThat(repositories).isZero();

        List<Link> springDataLinks = new ArrayList<>();
        snapshot.linksUnboundedScan().forEach(l -> {
            if ("repository_for_entity".equals(l.type()) || "queries_entity".equals(l.type())) {
                springDataLinks.add(l);
            }
        });
        assertThat(springDataLinks).isEmpty();
    }
}
