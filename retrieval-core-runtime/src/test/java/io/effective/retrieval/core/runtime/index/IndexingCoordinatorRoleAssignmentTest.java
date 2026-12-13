package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IndexingCoordinatorRoleAssignmentTest {
    @TempDir
    Path projectRoot;

    @Test
    void roleAssignmentRunsAfterLinksAndBeforePersistenceAndManifest() {
        Artifact service = artifact("spring.bean:orderService", "spring.bean", "orderService");
        // 055 migration: InMemoryGraphSnapshot.Builder requires all link endpoints to be present
        // as artifacts. Add db.table:ORDERS so the builder can resolve the link's target handle.
        Artifact dbTable = artifact("db.table:ORDERS", "db.table", "ORDERS");
        Link link = link(service.id(), "db.table:ORDERS", "maps_to");
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, graphStore, new IndexingManifestStore(),
                List.of(plugin("spring-beans", List.of((root, context) -> List.of(service, dbTable)),
                        List.of(context -> List.of(link)),
                        List.of(classifier("spring-role", context -> {
                            if (RoleClassificationContext.LINK.equals(context.recordKind())) {
                                return RoleClassificationResult.role("spring-role", ArchitecturalRole.DATA_STORE);
                            }
                            return RoleClassificationResult.role("spring-role", ArchitecturalRole.SERVICE);
                        })))));

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(lucene.getById(service.id()).orElseThrow().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.SERVICE);
        GraphSnapshot snapshot = graphStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        // 055 migration: links().getFirst() → linksFrom(service.id()).iterator().next()
        assertThat(snapshot.linksFrom(service.id()).iterator().next().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.DATA_STORE);
        assertThat(manifest.diagnostics()).extracting(Diagnostic::code).doesNotContain("role.classification_unknown");
    }

    private RetrievalPlugin plugin(
            String id,
            List<ArtifactExtractor> artifactExtractors,
            List<LinkExtractor> linkExtractors,
            List<RoleClassifier> roleClassifiers
    ) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return artifactExtractors;
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return linkExtractors;
            }

            @Override
            public List<RoleClassifier> roleClassifiers() {
                return roleClassifiers;
            }
        };
    }

    private RoleClassifier classifier(
            String id,
            java.util.function.Function<RoleClassificationContext, RoleClassificationResult> function
    ) {
        return new RoleClassifier() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public List<String> supportedRoles() {
                return List.of();
            }

            @Override
            public RoleClassificationResult classify(RoleClassificationContext context) {
                return function.apply(context);
            }
        };
    }

    private Artifact artifact(String id, String kind, String name) {
        Evidence evidence = evidence("src/" + name + ".java");
        return new Artifact(id, kind, "orders", name, "com.example." + name, "summary " + name,
                name + " search", evidence.sourcePath() + ":L1-L2", Map.of(), "spring-beans",
                "fixture-generation", List.of(evidence));
    }

    private Link link(String source, String target, String type) {
        Evidence evidence = evidence("src/link.xml");
        return new Link(source + ":" + type + ":" + target, source, target, type, Confidence.EXACT,
                type, Map.of(), "spring-beans", "fixture-generation", List.of(evidence));
    }

    private Evidence evidence(String path) {
        return new Evidence("spring-beans", path, 1, 2, path, "fixture", Confidence.EXACT);
    }
}
