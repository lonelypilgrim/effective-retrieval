package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 158 (SC-005, the two-hat co-presence edge case) — a SINGLE method wearing BOTH hats
 * (a Spring endpoint annotation {@code @GetMapping}/{@code @RequestMapping} on a {@code @RestController}
 * method AND {@code @Scheduled}) is indexed through the REAL {@link IndexingCoordinator} + the full
 * ServiceLoader plugin set (spring-beans + scheduling both on the test classpath). It MUST yield TWO
 * DISTINCT artifacts — {@code spring.endpoint:<FQCN>#<sig>} and {@code scheduling.scheduled_method:<FQCN>#<sig>}
 * — that the coordinator does NOT dedup/merge (distinct ids), each independently carrying
 * {@code architecturalRole=role.entry}, and BOTH appearing in the role-fed entrypoints anchor list.
 */
class SchedulingTwoHatCoPresenceRuntimeTest {

    @TempDir
    Path projectRoot;

    // The single two-hat method's shared FQCN#signature; both plugins use the identical id tail format.
    private static final String FQCN_SIG = "com.acme.SweepController#sweep()";
    private static final String SPRING_ENDPOINT_ID = "spring.endpoint:" + FQCN_SIG;
    private static final String SCHEDULED_METHOD_ID = "scheduling.scheduled_method:" + FQCN_SIG;

    private List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
    }

    private void writeFixture() throws Exception {
        // ONE method, BOTH hats: a @RestController @GetMapping handler that is ALSO @Scheduled.
        Path file = projectRoot.resolve("src/main/java/com/acme/SweepController.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file,
                "package com.acme;\n"
                        + "import org.springframework.web.bind.annotation.RestController;\n"
                        + "import org.springframework.web.bind.annotation.GetMapping;\n"
                        + "import org.springframework.scheduling.annotation.Scheduled;\n"
                        + "@RestController\npublic class SweepController {\n"
                        + "  @GetMapping(\"/sweep\")\n"
                        + "  @Scheduled(cron = \"0 0 2 * * *\")\n"
                        + "  public String sweep() { return \"\"; }\n"
                        + "}\n");
    }

    @Test
    void oneMethodWearingBothHatsYieldsTwoDistinctEntrypointArtifacts() throws Exception {
        writeFixture();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins()).index(projectRoot);

        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        // TWO distinct artifacts, NOT merged by the coordinator dedup (distinct ids, distinct kinds).
        Artifact endpoint = snapshot.artifact(SPRING_ENDPOINT_ID).orElseThrow();
        Artifact scheduled = snapshot.artifact(SCHEDULED_METHOD_ID).orElseThrow();
        assertThat(endpoint.id()).isNotEqualTo(scheduled.id());
        assertThat(endpoint.kind()).isEqualTo("spring.endpoint");
        assertThat(scheduled.kind()).isEqualTo("scheduling.scheduled_method");

        // BOTH independently carry architecturalRole = role.entry.
        assertThat(endpoint.fields()).containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);
        assertThat(scheduled.fields()).containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);

        // BOTH ride the role-fed entrypoints anchor list of the REAL get_architecture read model.
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);
        ArchitectureOverview overview = service.getArchitecture();
        List<String> entrypointIds = overview.entrypoints().anchors().stream()
                .map(ArchitectureOverview.ArchitectureAnchor::id).toList();
        assertThat(entrypointIds).contains(SPRING_ENDPOINT_ID, SCHEDULED_METHOD_ID);

        // And the scheduled hat ALSO surfaces in the dedicated Scheduled Entrypoints section.
        assertThat(overview.scheduledEntrypoints().entries())
                .extracting(ArchitectureOverview.ScheduledEntry::id)
                .contains(SCHEDULED_METHOD_ID);
    }
}
