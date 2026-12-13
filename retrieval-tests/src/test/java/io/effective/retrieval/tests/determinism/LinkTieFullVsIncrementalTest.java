package io.effective.retrieval.tests.determinism;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 462 (ROADMAP #68, User Story 1): a full index and an incremental index of the same content
 * must produce the same merged snapshot links, evidence compared IN ORDER, generationId excluded.
 *
 * <p>The fixture reproduces the OpenMRS defect: one property key in three locale files configures the
 * same class, so three {@code configures} links tie on all six canonical-order keys while carrying
 * different evidence. Editing the middle locale file makes the incremental union deliver those three
 * links in a different order from a full run; before the canonical order was made total, the merged
 * survivor's evidence list followed that arrival order.
 */
class LinkTieFullVsIncrementalTest {

    private static final class CapturingStore extends GraphSnapshotStore {
        private final List<GraphSnapshot> built = new ArrayList<>();

        @Override
        public GraphSnapshot build(String artifactGenerationId, String generationId,
                Collection<Artifact> artifacts, Collection<Link> links) {
            GraphSnapshot snapshot = super.build(artifactGenerationId, generationId, artifacts, links);
            built.add(snapshot);
            return snapshot;
        }

        GraphSnapshot last() {
            assertThat(built).as("a snapshot was built").isNotEmpty();
            return built.get(built.size() - 1);
        }
    }

    private static List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream().map(ServiceLoader.Provider::get).toList();
    }

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    static void seed(Path root) throws IOException {
        write(root, "pom.xml", "<project><modelVersion>4.0.0</modelVersion><groupId>ex</groupId>"
                + "<artifactId>tie</artifactId><version>1</version></project>\n");
        write(root, "src/main/java/com/example/tie/Cohort.java",
                "package com.example.tie;\n\npublic class Cohort {\n    String name;\n}\n");
        write(root, "src/main/resources/messages.properties", "Cohort.name=Name\nCohort.size=Size\n");
        write(root, "src/main/resources/messages_fr.properties", "Cohort.name=Nom\nCohort.size=Taille\n");
        write(root, "src/main/resources/messages_it.properties", "Cohort.name=Nome\nCohort.size=Misura\n");
    }

    private static final String EDITED = "src/main/resources/messages_fr.properties";

    /** Merged links keyed by the snapshot dedup key, generationId masked, evidence kept in order. */
    private static Map<String, Link> mergedLinks(GraphSnapshot snapshot) {
        Map<String, Link> out = new TreeMap<>();
        snapshot.linksUnboundedScan().forEach(l -> out.put(l.sourceId() + "|" + l.type() + "|" + l.targetId(),
                new Link(l.id(), l.sourceId(), l.targetId(), l.type(), l.confidence(), l.reason(), l.fields(),
                        l.producer(), "<generation-excluded>", l.evidence())));
        return out;
    }

    @Test
    void incrementalMergedLinksEqualFullRebuildWithEvidenceInOrder(@TempDir Path a, @TempDir Path b)
            throws IOException {
        seed(a);
        CapturingStore incrementalStore = new CapturingStore();
        IndexingCoordinator incremental = new IndexingCoordinator(new LuceneArtifactSearch(), incrementalStore,
                new IndexingManifestStore(), plugins());
        incremental.index(a);
        Files.writeString(a.resolve(EDITED), Files.readString(a.resolve(EDITED)) + "\n");
        IndexingManifest second = incremental.index(a);
        assertThat(IncrementalOracleHarness.runType(second))
                .as("the second run must take the incremental path, or the comparison proves nothing")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);

        seed(b);
        Files.writeString(b.resolve(EDITED), Files.readString(b.resolve(EDITED)) + "\n");
        CapturingStore fullStore = new CapturingStore();
        new IndexingCoordinator(new LuceneArtifactSearch(), fullStore, new IndexingManifestStore(), plugins())
                .index(b);

        Map<String, Link> full = mergedLinks(fullStore.last());
        Map<String, Link> inc = mergedLinks(incrementalStore.last());
        List<Link> configures = full.values().stream().filter(l -> l.type().equals("configures")).toList();
        assertThat(configures).as("the fixture must produce the multi-evidence configures ties").isNotEmpty();
        assertThat(configures).allSatisfy(l -> assertThat(l.evidence()).hasSizeGreaterThanOrEqualTo(3));
        assertThat(inc).isEqualTo(full);
    }
}
