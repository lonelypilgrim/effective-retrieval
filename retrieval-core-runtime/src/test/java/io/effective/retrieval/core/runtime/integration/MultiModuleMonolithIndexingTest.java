package io.effective.retrieval.core.runtime.integration;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingContractAssertions;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.MonolithFixtureBuilder;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class MultiModuleMonolithIndexingTest {
    @TempDir
    Path projectRoot;

    @Test
    void parentRootIndexingProducesExpectedModuleArtifactsLinksAndRootMetadata() throws Exception {
        MonolithFixtureBuilder.at(projectRoot)
                .mainJava("orders", "OrderService.java", "class OrderService {}")
                .mainJava("billing", "BillingService.java", "class BillingService {}")
                .build();
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(new RootAwareFixturePlugin()));

        IndexingManifest manifest = coordinator.index(projectRoot);

        IndexingContractAssertions.assertManifestCounts(manifest, 2, Map.of("java.class", 2));
        assertThat(manifest.rootOriginCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("maven-inferred", 2));
        IndexingContractAssertions.assertGenerationCoherence(projectRoot, manifest);
        assertThat(new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)).linksUnboundedScan())
                .extracting(Link::id)
                .containsExactly("java.class:billing.BillingService:calls:java.class:orders.OrderService");
    }

    @Test
    void parentRootAndDirectModuleIndexingProduceMatchingRepresentativeModuleArtifacts() throws Exception {
        MonolithFixtureBuilder fixture = MonolithFixtureBuilder.at(projectRoot)
                .mainJava("orders", "OrderService.java", "class OrderService {}")
                .mainJava("billing", "BillingService.java", "class BillingService {}");
        fixture.build();

        IndexingCoordinator parentCoordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), List.of(new RootAwareFixturePlugin()));
        IndexingCoordinator moduleCoordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), List.of(new RootAwareFixturePlugin()));

        parentCoordinator.index(projectRoot);
        moduleCoordinator.index(fixture.moduleRoot("orders"));

        List<String> parentOrderArtifacts = StreamSupport.stream(new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot))
                .artifacts().spliterator(), false)
                .map(Artifact::id)
                .filter(id -> id.contains("orders."))
                .toList();
        List<String> directOrderArtifacts = StreamSupport.stream(new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(fixture.moduleRoot("orders")))
                .artifacts().spliterator(), false)
                .map(Artifact::id)
                .toList();

        assertThat(directOrderArtifacts).containsExactlyElementsOf(parentOrderArtifacts);
    }

    @Test
    void parentRootIndexingIncludesNestedAggregatorModuleArtifacts() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("fixture-aggregator"));
        write(projectRoot.resolve("fixture-aggregator/pom.xml"), pom("fixture-domain"));
        write(projectRoot.resolve("fixture-aggregator/fixture-domain/pom.xml"), pom());
        write(projectRoot.resolve("fixture-aggregator/fixture-domain/src/main/java/FixtureDomainService.java"),
                "class FixtureDomainService {}");
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(new RootAwareFixturePlugin()));

        IndexingManifest manifest = coordinator.index(projectRoot);

        IndexingContractAssertions.assertManifestCounts(manifest, 1, Map.of("java.class", 1));
        assertThat(manifest.profileRoots()).containsEntry("java.source",
                List.of("fixture-aggregator/fixture-domain/src/main/java"));
        assertThat(new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)).artifacts())
                .extracting(Artifact::id)
                .containsExactly("java.class:fixtureaggregator.fixturedomain.FixtureDomainService");
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private String pom(String... modules) {
        StringBuilder xml = new StringBuilder("""
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                """);
        for (String module : modules) {
            xml.append("    <module>").append(module).append("</module>\n");
        }
        xml.append("""
                  </modules>
                </project>
                """);
        return xml.toString();
    }

    private static final class RootAwareFixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("root-aware-fixture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of("calls"), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> ProjectProfileRootResolver.resolve(context.projectProfile(),
                            io.effective.retrieval.core.api.model.ProjectProfileRootKinds.JAVA_SOURCE)
                    .stream()
                    .map(resolvedRoot -> artifact(root, resolvedRoot.path()))
                    .toList());
        }

        @Override
        public List<LinkExtractor> linkExtractors() {
            return List.of(context -> {
                assertThat(context.scope()).isEqualTo(LinkExtractionScope.PROJECT_WIDE);
                // Only emit the link when both endpoints were actually extracted.
                boolean sourcePresent = context.artifacts().stream()
                        .anyMatch(a -> a.id().equals("java.class:billing.BillingService"));
                boolean targetPresent = context.artifacts().stream()
                        .anyMatch(a -> a.id().equals("java.class:orders.OrderService"));
                return sourcePresent && targetPresent ? List.of(link()) : List.of();
            });
        }

        private Artifact artifact(Path projectRoot, String sourceRoot) {
            String module = sourceRoot.startsWith("src/")
                    ? projectRoot.getFileName().toString()
                    : sourceRoot.substring(0, sourceRoot.indexOf("/src/"));
            String moduleId = module.replace("/", ".").replace("-", "");
            String simpleName = "billing".equals(module)
                    ? "BillingService"
                    : module.endsWith("fixture-domain") ? "FixtureDomainService" : "OrderService";
            String id = "java.class:" + moduleId + "." + simpleName;
            Evidence evidence = new Evidence("root-aware-fixture", sourceRoot + "/" + simpleName + ".java",
                    1, 1, "class " + simpleName, "fixture", Confidence.EXACT);
            return new Artifact(id, "java.class", module, simpleName, moduleId + "." + simpleName, simpleName,
                    simpleName, evidence.sourcePath() + ":L1-L1", Map.of(), "root-aware-fixture",
                    "fixture-generation", List.of(evidence));
        }

        private Link link() {
            Evidence evidence = new Evidence("root-aware-fixture", "billing/src/main/java/BillingService.java",
                    1, 1, "call", "fixture", Confidence.EXACT);
            return new Link("java.class:billing.BillingService:calls:java.class:orders.OrderService",
                    "java.class:billing.BillingService", "java.class:orders.OrderService", "calls",
                    Confidence.EXACT, "billing calls orders", Map.of(), "root-aware-fixture",
                    "fixture-generation", List.of(evidence));
        }
    }
}
