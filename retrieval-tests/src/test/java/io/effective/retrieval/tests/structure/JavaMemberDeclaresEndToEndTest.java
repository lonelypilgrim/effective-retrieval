package io.effective.retrieval.tests.structure;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 075 — end-to-end proof that a Java class's members are navigable from the class: indexing
 * through the real ServiceLoader plugin set emits {@code declares} links (class→member), which both
 * persist in the graph snapshot and surface in {@code describe_artifact_structure} relationships.
 * (Traverse-over-declares is covered by {@code RetrievalServiceTraverseTest} + the snapshot assertion
 * here, since traverse follows any persisted link.)
 */
class JavaMemberDeclaresEndToEndTest {

    @TempDir
    Path projectRoot;

    private static final String CLASS_ID = "java.class:com.acme.Repo";
    private static final String METHOD_ID = "java.method:com.acme.Repo#load()";
    private static final String FIELD_ID = "java.field:com.acme.Repo#name";

    private GraphSnapshot index() throws IOException {
        write("src/main/java/com/acme/Repo.java",
                "package com.acme;\npublic class Repo {\n"
                        + "    private String name;\n"
                        + "    public String load() { return name; }\n}\n");
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        new IndexingCoordinator(new LuceneArtifactSearch(), graphStore, new IndexingManifestStore(), plugins)
                .index(projectRoot);
        return graphStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    @Test
    void graphHasDeclaresLinksFromClassToItsMembers() throws IOException {
        GraphSnapshot snapshot = index();

        assertThat(snapshot.linksFrom(CLASS_ID))
                .extracting(Link::type, Link::targetId)
                .contains(Tuple.tuple("declares", METHOD_ID), Tuple.tuple("declares", FIELD_ID));
    }

    @Test
    void describeRelationshipsSurfaceTheDeclaredMembers() throws IOException {
        GraphSnapshot snapshot = index();
        ArtifactStructureService structure =
                new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());

        ArtifactStructure result = structure.describe(snapshot,
                StructureRequest.of(CLASS_ID).withIncludeRelationships(true), List.of());

        assertThat(result.relationships())
                .extracting(StructureRelationship::type, StructureRelationship::neighborId)
                .contains(Tuple.tuple("declares", METHOD_ID), Tuple.tuple("declares", FIELD_ID));
        // The declaration section reports the exact member counts (1 method, 1 field).
        assertThat(result.sections()).anySatisfy(section ->
                assertThat(section.items()).anySatisfy(item -> {
                    assertThat(item.label()).isEqualTo("methodCount");
                    assertThat(item.value()).isEqualTo("1");
                }));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
