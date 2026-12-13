package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RankedResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T032 (US1/US2, SC-001/003/005 — the flagship) — index a reactor3-shaped fixture through the REAL
 * {@link IndexingCoordinator} + ServiceLoader plugin set, then read the SERVED (post-round-trip) snapshot:
 * exactly 3 {@code build.maven.module} artifacts, the exact aggregates/parent_of/declares_dependency links,
 * the exact {@code modules} spine in {@code get_architecture}, and {@code search kind:build.maven.module}.
 */
class MavenModuleGraphRuntimeTest {

    @TempDir
    Path projectRoot;

    private List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
    }

    private void index() {
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins()).index(projectRoot);
    }

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void writeReactor() throws Exception {
        write("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example</artifactId>
                  <version>1.0</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>api</module>
                    <module>web</module>
                  </modules>
                </project>""");
        write("api/pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example-api</artifactId>
                  <version>1.0</version>
                </project>""");
        write("web/pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <parent>
                    <groupId>org.example</groupId>
                    <artifactId>example</artifactId>
                    <version>1.0</version>
                  </parent>
                  <artifactId>example-web</artifactId>
                  <dependencies>
                    <dependency>
                      <groupId>org.example</groupId>
                      <artifactId>example-api</artifactId>
                    </dependency>
                  </dependencies>
                </project>""");
    }

    @Test
    void indexesThreeModulesWithExactLinksAndSpineThroughTheServedPath() throws Exception {
        writeReactor();
        index();

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);

        // search by kind surfaces exactly the 3 modules (served, post-round-trip). The shared
        // groupId/artifactId token "example" matches every module's searchableText.
        List<RankedResult> modules = service.searchArtifacts("example", "build.maven.module", null,
                RetrievalControls.defaults());
        assertThat(modules).extracting(RankedResult::id).containsExactlyInAnyOrder(
                "build.maven.module:org.example:example",
                "build.maven.module:org.example:example-api",
                "build.maven.module:org.example:example-web");

        // The served web module carries its F1-resolved fields (post Lucene round-trip).
        var web = service.getArtifact("build.maven.module:org.example:example-web").orElseThrow();
        assertThat(web.fields().get("groupId")).isEqualTo("org.example");
        assertThat(web.fields().get("parentGa")).isEqualTo("org.example:example");
        assertThat(web.fields().get("reactorRoot")).isEqualTo(false);

        // get_architecture reports the exact modules spine.
        ArchitectureOverview overview = service.getArchitecture();
        assertThat(overview.modules().modules()).extracting(ArchitectureOverview.ModuleEntry::modulePath)
                .containsExactlyInAnyOrder("root", "api", "web");
        ArchitectureOverview.ModuleEntry apiEntry = overview.modules().modules().stream()
                .filter(e -> e.modulePath().equals("api")).findFirst().orElseThrow();
        assertThat(apiEntry.dependentCount()).isEqualTo(1); // web depends on api
        assertThat(overview.modules().edges()).extracting(ArchitectureOverview.ModuleEdge::from,
                        ArchitectureOverview.ModuleEdge::to)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(
                        "build.maven.module:org.example:example-web",
                        "build.maven.module:org.example:example-api"));
    }
}
