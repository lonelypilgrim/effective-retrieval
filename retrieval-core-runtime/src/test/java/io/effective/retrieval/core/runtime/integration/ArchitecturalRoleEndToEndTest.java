package io.effective.retrieval.core.runtime.integration;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RoleClassificationDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArchitecturalRoleEndToEndTest {
    @TempDir
    Path projectRoot;

    @Test
    void indexingAssignsRepresentativeRolesAndPreservesGraphReachability() {
        Artifact javaUnknown = artifact("java.class:OrderService", "java.class", "java-source");
        Artifact springService = artifact("spring.bean:orderService", "spring.bean", "spring-beans");
        Artifact jpaEntity = artifact("jpa.entity:Order", "jpa.entity", "jpa-hibernate");
        // 055 migration: InMemoryGraphSnapshot.Builder requires all link endpoints to be present
        // as artifacts. Add db.table:ORDERS so the builder can resolve the link's target handle.
        Artifact dbTable = artifact("db.table:ORDERS", "db.table", "jpa-hibernate");
        Link mapsTo = link("jpa.entity:Order:maps_to:db.table:ORDERS", jpaEntity.id(), "db.table:ORDERS",
                "jpa-hibernate");
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, graphStore, new IndexingManifestStore(),
                List.of(
                        plugin("java-source", List.of((root, context) -> List.of(javaUnknown)), List.of(),
                                List.of(classifier("java-role", context -> RoleClassificationResult.noRole("java-role")))),
                        plugin("spring-beans", List.of((root, context) -> List.of(springService)), List.of(),
                                List.of(classifier("spring-role", context -> RoleClassificationResult.role("spring-role",
                                        ArchitecturalRole.SERVICE)))),
                        plugin("jpa-hibernate", List.of((root, context) -> List.of(jpaEntity, dbTable)),
                                List.of(context -> List.of(mapsTo)),
                                List.of(classifier("jpa-role", context -> RoleClassificationResult.role("jpa-role",
                                        ArchitecturalRole.DATA_STORE))))));

        IndexingManifest manifest = coordinator.index(projectRoot);

        assertThat(lucene.getById(javaUnknown.id()).orElseThrow().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.UNKNOWN);
        assertThat(lucene.getById(springService.id()).orElseThrow().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.SERVICE);
        assertThat(lucene.getById(jpaEntity.id()).orElseThrow().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.DATA_STORE);
        GraphSnapshot snapshot = graphStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        // 055 migration: forwardAdjacency() → neighborsOut(id); links().getFirst() → linksFrom(id).iterator()
        assertThat(snapshot.neighborsOut(jpaEntity.id())).containsExactly("db.table:ORDERS");
        assertThat(snapshot.linksFrom(jpaEntity.id()).iterator().next().fields())
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.DATA_STORE);
        // Feature 157 (FR-010): a first index has no fact cache → full rebuild via the named
        // index.incremental_fallback INFO, emitted before role assignment.
        assertThat(manifest.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("profile.source_root_fallback",
                        io.effective.retrieval.core.api.model.IndexDiagnosticCodes.INCREMENTAL_FALLBACK,
                        RoleClassificationDiagnosticCodes.UNKNOWN);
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

    private Artifact artifact(String id, String kind, String producer) {
        Evidence evidence = new Evidence(producer, "src/Order.java", 1, 2, id, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", id.substring(id.indexOf(':') + 1), id, "summary",
                id, "src/Order.java", Map.of(), producer, "gen-1", List.of(evidence));
    }

    private Link link(String id, String sourceId, String targetId, String producer) {
        Evidence evidence = new Evidence(producer, "src/Order.java", 1, 2, id, "fixture", Confidence.EXACT);
        return new Link(id, sourceId, targetId, "maps_to", Confidence.EXACT, "maps to table", Map.of(),
                producer, "gen-1", List.of(evidence));
    }
}
