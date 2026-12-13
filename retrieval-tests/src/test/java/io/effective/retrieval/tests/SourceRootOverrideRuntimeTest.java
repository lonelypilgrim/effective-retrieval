package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 098 (SC-002 / FR-005 / FR-006) — a per-kind {@code sourceRoots} override reaches the
 * java-source plugin: Java under a non-standard directory is indexed when the profile names
 * {@code java.source}, the conventional {@code src/main/java} is NOT used for that kind, an
 * unspecified kind (resources) still works, and the overridden root reports {@code origin="profile"}.
 */
class SourceRootOverrideRuntimeTest {

    @TempDir
    Path projectRoot;

    @Test
    void perKindJavaSourceOverrideIndexesFromTheCustomPathOnly() throws IOException {
        // Java lives under a non-standard dir; a decoy under the conventional root must be ignored
        // once java.source is overridden (per-kind replace, not merge).
        write("backend/src/main/java/com/acme/CustomService.java",
                "package com.acme;\npublic class CustomService {\n  public void run() {}\n}\n");
        write("src/main/java/com/acme/ConventionalDecoy.java",
                "package com.acme;\npublic class ConventionalDecoy {\n  public void run() {}\n}\n");
        // An unspecified kind (resources) is still picked up by the properties plugin's defaults.
        write("src/main/resources/keep.properties", "keep.timeout=30\n");
        write("retrieval-profile.yml", "sourceRoots:\n  java.source: [ backend/src/main/java ]\n");

        IndexingManifest manifest = indexManifest();
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        // The overridden path is used...
        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .anyMatch(id -> id.contains("com.acme.CustomService"));
        // ...and the conventional src/main/java is NOT (java.source was replaced, not merged).
        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .noneMatch(id -> id.contains("com.acme.ConventionalDecoy"));
        // The unspecified kind still auto-detected / indexed.
        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .anyMatch(id -> id.contains("keep.timeout"));

        // FR-006: the resolved root for java.source is the override and reports origin="profile".
        assertThat(manifest.profileRoots()).containsEntry("java.source", List.of("backend/src/main/java"));
        assertThat(manifest.rootOriginCounts()).containsKey("profile");
        assertThat(manifest.diagnostics()).extracting(d -> d.code())
                .contains("profile.source_root_overridden");
    }

    private IndexingManifest indexManifest() {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
