package io.effective.retrieval.core.runtime.integration;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class MultiLayoutRootIndexingTest {
    @TempDir
    Path projectRoot;

    @Test
    void rootIndexingProducesGradleAndComponentArtifactsLinksAndOriginMetadata() throws Exception {
        write("settings.gradle", """
                include "gradle-service"
                """);
        write("gradle-service/src/main/java/GradleService.java", "class GradleService {}");
        write("framework/entity/src/main/java/EntityComponent.java", "class EntityComponent {}");
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), List.of(new RootAwarePlugin()));

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.artifactCount())
                .as("diagnostics=%s profileRoots=%s", manifest.diagnostics(), manifest.profileRoots())
                .isEqualTo(2);
        assertThat(manifest.kindCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("java.class", 2));
        assertThat(manifest.rootOriginCounts()).containsExactlyInAnyOrderEntriesOf(
                Map.of("gradle-inferred", 1, "component-inferred", 1));
        assertThat(manifest.profileRoots()).containsExactlyInAnyOrderEntriesOf(
                Map.of("java.source", List.of(
                        "framework/entity/src/main/java",
                        "gradle-service/src/main/java")));
        var snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .containsExactly(
                        "java.class:framework.entity.EntityComponent",
                        "java.class:gradle.service.GradleService");
        assertThat(snapshot.artifacts()).extracting(Artifact::sourceLocation)
                .containsExactly(
                        "framework/entity/src/main/java/EntityComponent.java:L1-L1",
                        "gradle-service/src/main/java/GradleService.java:L1-L1");
        // 055 migration: links() → linksUnboundedScan()
        assertThat(snapshot.linksUnboundedScan()).extracting(Link::id)
                .containsExactly("java.class:gradle.service.GradleService:calls:java.class:framework.entity.EntityComponent");
    }

    @Test
    void rootIndexingDeduplicatesGradleSymlinkAliasToComponentComponent() throws Exception {
        write("settings.gradle", """
                include "alias-entity"
                """);
        write("framework/entity/src/main/java/EntityComponent.java", "class EntityComponent {}");
        Files.createSymbolicLink(projectRoot.resolve("alias-entity"), projectRoot.resolve("framework/entity"));
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), List.of(new RootAwarePlugin()));

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(manifest.artifactCount())
                .as("diagnostics=%s profileRoots=%s", manifest.diagnostics(), manifest.profileRoots())
                .isEqualTo(1);
        assertThat(manifest.kindCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("java.class", 1));
        assertThat(manifest.rootOriginCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("component-inferred", 1));
        assertThat(manifest.profileRoots()).containsExactlyInAnyOrderEntriesOf(
                Map.of("java.source", List.of("framework/entity/src/main/java")));
        assertThat(manifest.diagnostics()).extracting(diagnostic -> diagnostic.details().get("reason"))
                .contains("duplicate_physical_root");
        assertThat(manifest.diagnostics()).extracting(diagnostic -> diagnostic.details().get("root"))
                .contains("alias-entity/src/main/java");
        var snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .containsExactly("java.class:framework.entity.EntityComponent");
        assertThat(snapshot.artifacts()).extracting(Artifact::sourceLocation)
                .containsExactly("framework/entity/src/main/java/EntityComponent.java:L1-L1");
    }

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static final class RootAwarePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("gradle-component-root-aware-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of("calls"), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> ProjectProfileRootResolver.resolve(context.projectProfile(),
                            ProjectProfileRootKinds.JAVA_SOURCE)
                    .stream()
                    .map(this::artifact)
                    .toList());
        }

        @Override
        public List<LinkExtractor> linkExtractors() {
            return List.of(context -> {
                assertThat(context.scope()).isEqualTo(LinkExtractionScope.PROJECT_WIDE);
                // Only emit the link when both endpoints were actually extracted.
                boolean sourcePresent = context.artifacts().stream()
                        .anyMatch(a -> a.id().equals("java.class:gradle.service.GradleService"));
                boolean targetPresent = context.artifacts().stream()
                        .anyMatch(a -> a.id().equals("java.class:framework.entity.EntityComponent"));
                return sourcePresent && targetPresent ? List.of(link()) : List.of();
            });
        }

        private Artifact artifact(ProjectProfileRootResolver.ResolvedRoot root) {
            String modulePath = root.path().substring(0, root.path().indexOf("/src/"));
            String id = "java.class:" + moduleId(modulePath) + "." + simpleName(modulePath);
            String sourcePath = root.path() + "/" + simpleName(modulePath) + ".java";
            Evidence evidence = new Evidence("gradle-component-root-aware-fixture", sourcePath, 1, 1,
                    "class " + simpleName(modulePath), "fixture", Confidence.EXACT);
            return new Artifact(id, "java.class", modulePath, simpleName(modulePath),
                    moduleId(modulePath) + "." + simpleName(modulePath), simpleName(modulePath),
                    simpleName(modulePath), sourcePath + ":L1-L1", Map.of(),
                    "gradle-component-root-aware-fixture", "fixture-generation", List.of(evidence));
        }

        private Link link() {
            Evidence evidence = new Evidence("gradle-component-root-aware-fixture",
                    "gradle-service/src/main/java/GradleService.java", 1, 1, "synthetic call", "fixture",
                    Confidence.EXACT);
            return new Link("java.class:gradle.service.GradleService:calls:java.class:framework.entity.EntityComponent",
                    "java.class:gradle.service.GradleService",
                    "java.class:framework.entity.EntityComponent",
                    "calls", Confidence.EXACT, "synthetic Gradle service calls component component", Map.of(),
                    "gradle-component-root-aware-fixture", "fixture-generation", List.of(evidence));
        }

        private String moduleId(String modulePath) {
            return modulePath.replace("-", ".").replace("/", ".");
        }

        private String simpleName(String modulePath) {
            return modulePath.startsWith("gradle-service") ? "GradleService" : "EntityComponent";
        }
    }
}
