package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseResult;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MigrationRiskGraphContractTest {

    private static final String SOURCE_ID = ArtifactIds.javaClass("com.acme.LegacyService");
    private static final String RISK_ID = ArtifactIds.migrationRisk(
            MigrationRiskFields.CATEGORY_DEPRECATED_API,
            SOURCE_ID,
            "java.deprecated-declaration");

    @TempDir
    Path projectRoot;

    private RetrievalService service;
    private GraphSnapshotStore graphStore;

    @BeforeEach
    void indexFixture() throws IOException {
        write("src/main/java/com/acme/LegacyService.java", """
                package com.acme;

                @Deprecated
                public class LegacyService {
                }
                """);
        graphStore = new GraphSnapshotStore();
        service = serviceWith(new JavaSourceRetrievalPlugin());
        service.indexProject(projectRoot);
    }

    private RetrievalService serviceWith(JavaSourceRetrievalPlugin plugin) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        return new RetrievalService(
                new IndexingCoordinator(search, graphStore, manifestStore, List.of(plugin)),
                search,
                new GraphTraversalService(),
                graphStore,
                manifestStore,
                projectRoot)
                .withStructureService(new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader()));
    }

    @Test
    void searchArtifactsFindsMigrationRiskByKindAndCategoryTerms() {
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "Deprecated DEPRECATED_API",
                MigrationRiskFields.KIND,
                null,
                RetrievalControls.defaults());

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .contains(RISK_ID);
        assertThat(response.diagnostics()).doesNotContain("retrieval.over_constrained");
    }

    @Test
    void searchArtifactsKindFilterDoesNotReturnTheRiskSourceArtifact() {
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "LegacyService Deprecated",
                MigrationRiskFields.KIND,
                null,
                RetrievalControls.defaults());

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .contains(RISK_ID)
                .doesNotContain(SOURCE_ID);
    }

    @Test
    void traverseFindsHasRiskPathFromSourceArtifactToRiskArtifact() {
        TraverseResult result = service.traverse(new TraverseQuery(
                SOURCE_ID,
                RISK_ID,
                1,
                3,
                Set.of(MigrationRiskFields.HAS_RISK),
                TraverseDirection.FORWARD));

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.paths()).singleElement().satisfies(path -> {
            assertThat(path.artifactIds()).containsExactly(SOURCE_ID, RISK_ID);
            assertThat(path.linkTypes()).containsExactly(MigrationRiskFields.HAS_RISK);
            assertThat(path.hopCount()).isEqualTo(1);
        });
    }

    @Test
    void traverseDoesNotInventReverseHasRiskPathFromRiskArtifactToSourceArtifact() {
        TraverseResult result = service.traverse(new TraverseQuery(
                RISK_ID,
                SOURCE_ID,
                1,
                3,
                Set.of(MigrationRiskFields.HAS_RISK),
                TraverseDirection.FORWARD));

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.paths()).isEmpty();
    }

    @Test
    void describeArtifactStructureSurfacesHasRiskAsGenericRelationship() {
        ArtifactStructure structure = service.describeStructure(
                StructureRequest.of(SOURCE_ID).withIncludeRelationships(true));

        assertThat(structure.relationships())
                .extracting(StructureRelationship::type, StructureRelationship::neighborId)
                .contains(Tuple.tuple(MigrationRiskFields.HAS_RISK, RISK_ID));
    }

    @Test
    void riskIdsAndLinksAreDeterministicAndSimpleNamesInDifferentPathsDoNotCollide()
            throws IOException {
        write("src/main/java/com/other/LegacyService.java", """
                package com.other;

                @Deprecated
                public class LegacyService {
                }
                """);
        service.indexProject(projectRoot);

        String otherSourceId = ArtifactIds.javaClass("com.other.LegacyService");
        String otherRiskId = ArtifactIds.migrationRisk(
                MigrationRiskFields.CATEGORY_DEPRECATED_API,
                otherSourceId,
                "java.deprecated-declaration");
        assertThat(otherRiskId).isNotEqualTo(RISK_ID);

        GraphSnapshot snapshot = snapshot();
        assertThat(snapshot.artifact(RISK_ID)).isPresent();
        assertThat(snapshot.artifact(otherRiskId)).isPresent();
        assertThat(linksFrom(snapshot, SOURCE_ID, MigrationRiskFields.HAS_RISK))
                .extracting(Link::targetId)
                .containsExactly(RISK_ID);
        assertThat(linksFrom(snapshot, otherSourceId, MigrationRiskFields.HAS_RISK))
                .extracting(Link::targetId)
                .containsExactly(otherRiskId);

        service.indexProject(projectRoot);
        GraphSnapshot reindexed = snapshot();
        assertThat(reindexed.artifact(RISK_ID)).isPresent();
        assertThat(reindexed.artifact(otherRiskId)).isPresent();
        assertThat(linksFrom(reindexed, SOURCE_ID, MigrationRiskFields.HAS_RISK))
                .extracting(Link::targetId)
                .containsExactly(RISK_ID);
        assertThat(linksFrom(reindexed, otherSourceId, MigrationRiskFields.HAS_RISK))
                .extracting(Link::targetId)
                .containsExactly(otherRiskId);
    }

    @Test
    void editingAnAnnotationRebindsUnchangedDeclarationsInGraphAndSearch() throws IOException {
        String annotation = "src/main/java/com/acme/Deprecated.java";
        String placeholder = "package com.acme; class Placeholder {}";
        write(annotation, placeholder);
        write("src/main/java/com/acme/OtherLegacy.java", """
                package com.acme;
                @Deprecated public class OtherLegacy {}
                """);
        service.indexProject(projectRoot);
        assertThat(riskSourceIds(snapshot()))
                .containsExactlyInAnyOrder(SOURCE_ID, "java.class:com.acme.OtherLegacy");

        write(annotation, """
                package com.acme;
                public @interface Deprecated {}
                """);
        assertThat(service.indexProject(projectRoot).diagnostics()).anySatisfy(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("index.incremental_fallback");
            assertThat(diagnostic.details()).containsEntry("reason", "artifact_rebind");
        });

        GraphSnapshot withCustomAnnotation = snapshot();
        assertThat(riskSourceIds(withCustomAnnotation)).isEmpty();
        assertThat(linksFrom(withCustomAnnotation, SOURCE_ID, MigrationRiskFields.HAS_RISK)).isEmpty();
        assertThat(service.searchArtifactsForAgent("LegacyService Deprecated",
                MigrationRiskFields.KIND, null, RetrievalControls.defaults()).data()).isEmpty();

        write(annotation, placeholder);
        service.indexProject(projectRoot);

        GraphSnapshot withJdkAnnotation = snapshot();
        assertThat(riskSourceIds(withJdkAnnotation))
                .containsExactlyInAnyOrder(SOURCE_ID, "java.class:com.acme.OtherLegacy");
        assertThat(linksFrom(withJdkAnnotation, SOURCE_ID, MigrationRiskFields.HAS_RISK))
                .extracting(Link::targetId).containsExactly(RISK_ID);
        assertThat(service.searchArtifactsForAgent("LegacyService Deprecated",
                MigrationRiskFields.KIND, null, RetrievalControls.defaults()).data())
                .extracting(RankedResult::artifactId).contains(RISK_ID);
    }

    @Test
    void upgradingJavaBindingRefreshesAnUnchangedAttestedGeneration() throws IOException {
        Artifact oldRisk = snapshot().artifact(RISK_ID).orElseThrow();
        write("src/main/java/com/acme/Deprecated.java", """
                package com.acme;
                @interface Deprecated {}
                """);
        RetrievalService legacy = serviceWith(new JavaSourceRetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                PluginDescriptor d = super.descriptor();
                return new PluginDescriptor(d.id(), "0.1.0", d.required(), d.optional(),
                        d.artifactKinds(), d.linkTypes(), d.diagnostics(), d.integrations(),
                        d.tools(), d.documentation(), d.surfaces(), d.workflows(), d.playbooks(),
                        d.capabilities(), d.configSchema(), d.edgeTypeDeclarations(), d.structuralAttributes());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                ArtifactExtractor current = super.artifactExtractors().getFirst();
                return List.of((root, context) -> {
                    List<Artifact> artifacts = new ArrayList<>(current.extract(root, context));
                    artifacts.add(oldRisk);
                    return artifacts;
                });
            }
        });
        String legacyGeneration = legacy.indexProject(projectRoot).graphGenerationId();
        assertThat(riskSourceIds(snapshot())).containsExactly(SOURCE_ID);
        assertThat(legacy.indexProject(projectRoot).graphGenerationId()).isEqualTo(legacyGeneration);

        RetrievalService upgraded = serviceWith(new JavaSourceRetrievalPlugin());
        String upgradedGeneration = upgraded.indexProject(projectRoot).graphGenerationId();
        assertThat(upgradedGeneration).isNotEqualTo(legacyGeneration);
        assertThat(riskSourceIds(snapshot())).isEmpty();
        assertThat(linksFrom(snapshot(), SOURCE_ID, MigrationRiskFields.HAS_RISK)).isEmpty();
        assertThat(upgraded.searchArtifactsForAgent("LegacyService Deprecated",
                MigrationRiskFields.KIND, null, RetrievalControls.defaults()).data()).isEmpty();
        assertThat(upgraded.indexProject(projectRoot).graphGenerationId()).isEqualTo(upgradedGeneration);
    }

    @Test
    void riskFreeFixturesEmitNoMigrationRiskArtifactsOrLinks() throws IOException {
        write("src/main/java/com/acme/NoRisk.java", """
                package com.acme;

                public class NoRisk {
                    String text = "deprecated";
                    void deprecatedNameOnly() {}
                }
                """);
        write("src/main/java/com/custom/CustomDeprecatedUse.java", """
                package com.custom;

                @com.custom.Deprecated
                public class CustomDeprecatedUse {
                }

                @interface Deprecated {
                }
                """);
        service.indexProject(projectRoot);

        GraphSnapshot snapshot = snapshot();
        String noRiskId = ArtifactIds.javaClass("com.acme.NoRisk");
        String customRiskSourceId = ArtifactIds.javaClass("com.custom.CustomDeprecatedUse");
        assertThat(riskSourceIds(snapshot)).doesNotContain(noRiskId, customRiskSourceId);
        assertThat(linksFrom(snapshot, noRiskId, MigrationRiskFields.HAS_RISK)).isEmpty();
        assertThat(linksFrom(snapshot, customRiskSourceId, MigrationRiskFields.HAS_RISK)).isEmpty();
    }

    private GraphSnapshot snapshot() {
        return graphStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    private static List<String> riskSourceIds(GraphSnapshot snapshot) {
        List<String> sourceIds = new java.util.ArrayList<>();
        for (Artifact artifact : snapshot.artifacts()) {
            if (MigrationRiskFields.KIND.equals(artifact.kind())) {
                sourceIds.add((String) artifact.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID));
            }
        }
        return sourceIds;
    }

    private static List<Link> linksFrom(GraphSnapshot snapshot, String sourceId, String linkType) {
        List<Link> links = new java.util.ArrayList<>();
        for (Link link : snapshot.linksFrom(sourceId)) {
            if (linkType.equals(link.type())) {
                links.add(link);
            }
        }
        return links;
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
