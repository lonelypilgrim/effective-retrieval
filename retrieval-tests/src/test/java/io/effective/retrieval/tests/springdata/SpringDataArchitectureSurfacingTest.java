package io.effective.retrieval.tests.springdata;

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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T032 (US4, item 16 / SC-010) — {@code get_architecture} surfaces the fixture repositories via
 * {@code role.repository} (additive; no new tool/flag).
 */
class SpringDataArchitectureSurfacingTest {

    @TempDir
    Path projectRoot;

    @Test
    void getArchitectureSurfacesRepositoriesViaRoleRepository() throws Exception {
        writeFixture();
        index();

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);

        // The springdata.repository artifact carries role.repository on the served artifact.
        assertThat(roleOf(service, "springdata.repository:com.fixture.repo.QuoteRepository"))
                .isEqualTo("role.repository");

        ArchitectureOverview overview = service.getArchitecture();
        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_OK);
        // role.repository appears in the role histogram.
        assertThat(overview.roles().entries().stream()
                .map(io.effective.retrieval.core.api.model.cluster.KindCount::kind).toList())
                .contains("role.repository");
    }

    @Test
    void repositoryRoleIsDeterministicAcrossAReindex() throws Exception {
        writeFixture();
        index();
        RetrievalService first = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        first.loadStoredIndex(projectRoot);
        String role1 = roleOf(first, "springdata.repository:com.fixture.repo.QuoteRepository");

        index();
        RetrievalService second = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        second.loadStoredIndex(projectRoot);
        String role2 = roleOf(second, "springdata.repository:com.fixture.repo.QuoteRepository");

        assertThat(role2).isEqualTo(role1).isEqualTo("role.repository");
    }

    private static String roleOf(RetrievalService service, String artifactId) {
        return service.getArtifact(artifactId)
                .map(a -> String.valueOf(a.fields().getOrDefault("architecturalRole", "role.unknown")))
                .orElse("<absent>");
    }

    private void index() {
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins()).index(projectRoot);
    }

    private List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream().map(ServiceLoader.Provider::get).toList();
    }

    private void writeFixture() throws Exception {
        write("src/main/java/com/fixture/model/Quote.java",
                "package com.fixture.model;\n"
                        + "import jakarta.persistence.Entity;\n"
                        + "import jakarta.persistence.Table;\n"
                        + "@Entity @Table(name = \"quotes\")\n"
                        + "public class Quote { private Long id; }\n");
        write("src/main/java/com/fixture/repo/QuoteRepository.java",
                "package com.fixture.repo;\n"
                        + "import com.fixture.model.Quote;\n"
                        + "import org.springframework.data.jpa.repository.JpaRepository;\n"
                        + "public interface QuoteRepository extends JpaRepository<Quote, Long> {}\n");
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
