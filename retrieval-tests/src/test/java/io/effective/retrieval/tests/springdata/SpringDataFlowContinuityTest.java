package io.effective.retrieval.tests.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.FlowDataStore;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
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
 * T030 (US1, SC-005 — the flagship probe) — the persistence chain is continuous through the REAL served
 * {@code explain_flow} packet: a service {@code java.method} calling a repository ABSTRACT method reaches a
 * {@code db.table} via {@code calls → queries_entity → maps_to}. The fixture has NO project-local repository
 * impl (real Spring Data shape, I-2), so the {@code calls} edge lands on the interface method.
 */
class SpringDataFlowContinuityTest {

    @TempDir
    Path projectRoot;

    @Test
    void serviceMethodReachesDbTableThroughTheQueriesEntityMiddleHop() throws Exception {
        writeFixture();
        index();

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);

        FlowExplanationResult flow = service.explainFlow(new FlowExplanationQuery(
                "java.method:com.fixture.svc.QuoteService#popular()"));

        List<String> reachedArtifacts = flow.steps().stream().map(FlowStep::artifactId).toList();
        // The springdata.repository middle hop entity + the queries_entity link are present.
        assertThat(reachedArtifacts).contains(
                "java.method:com.fixture.repo.QuoteRepository#findByShowId(Long)",
                "jpa.entity:com.fixture.model.Quote");
        // Finding 5: the queries_entity hop's SOURCE is the repo abstract method and its TARGET is the
        // entity (chain ordering, not mere membership) — the middle hop is wired the right direction.
        assertThat(flow.steps()).anyMatch(s -> "queries_entity".equals(s.linkType())
                && "java.method:com.fixture.repo.QuoteRepository#findByShowId(Long)".equals(s.sourceArtifactId())
                && "jpa.entity:com.fixture.model.Quote".equals(s.artifactId()));

        // Finding 5: the flagship assertion — the flow reaches the EXACT quotes db.table id end-to-end
        // (jpa-hibernate mints a qualified, uppercased table id: catalog/schema @missing + table=u:QUOTES).
        List<String> dataStores = flow.dataStoresReached().stream().map(FlowDataStore::artifactId).toList();
        assertThat(dataStores).contains("db.table:catalog=@missing;schema=@missing;table=u:QUOTES");
    }

    @Test
    void searchSurfacesTheRepositoryByOpenNamespacedKindFilter() throws Exception {
        writeFixture();
        index();
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);

        List<RankedResult> results = service.searchArtifacts("Quote", "springdata.repository", null,
                RetrievalControls.defaults());
        assertThat(results).extracting(RankedResult::artifactId)
                .contains("springdata.repository:com.fixture.repo.QuoteRepository");
    }

    @Test
    void theRepositoryArtifactCarriesTheExactEntityAndMarkerFieldsOnTheServedArtifact() throws Exception {
        writeFixture();
        index();
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);

        Artifact repository = service.getArtifact("springdata.repository:com.fixture.repo.QuoteRepository")
                .orElseThrow();
        assertThat(repository.fields().get("entityType"))
                .as("springdata fields must survive the Lucene served round-trip; served fields = %s",
                        repository.fields())
                .isEqualTo("com.fixture.model.Quote");
        assertThat(repository.fields().get("markerType"))
                .isEqualTo("org.springframework.data.jpa.repository.JpaRepository");
        assertThat(repository.fields().get("testScope")).isEqualTo(false);
        assertThat(repository.fields().get("architecturalRole")).isEqualTo("role.repository");
    }

    private void index() {
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins()).index(projectRoot);
    }

    private List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream().map(ServiceLoader.Provider::get).toList();
    }

    private void writeFixture() throws Exception {
        // @Entity @Table entity → jpa.entity + maps_to db.table.
        write("src/main/java/com/fixture/model/Quote.java",
                "package com.fixture.model;\n"
                        + "import jakarta.persistence.Entity;\n"
                        + "import jakarta.persistence.Table;\n"
                        + "@Entity @Table(name = \"quotes\")\n"
                        + "public class Quote { private Long id; }\n");
        // Repository interface (NO project-local impl — real Spring Data shape, I-2).
        write("src/main/java/com/fixture/repo/QuoteRepository.java",
                "package com.fixture.repo;\n"
                        + "import com.fixture.model.Quote;\n"
                        + "import java.util.List;\n"
                        + "import org.springframework.data.jpa.repository.JpaRepository;\n"
                        + "public interface QuoteRepository extends JpaRepository<Quote, Long> {\n"
                        + "  List<Quote> findByShowId(Long showId);\n"
                        + "}\n");
        // Service calling the repository's abstract method.
        write("src/main/java/com/fixture/svc/QuoteService.java",
                "package com.fixture.svc;\n"
                        + "import com.fixture.repo.QuoteRepository;\n"
                        + "import com.fixture.model.Quote;\n"
                        + "import java.util.List;\n"
                        + "public class QuoteService {\n"
                        + "  private final QuoteRepository repository;\n"
                        + "  public QuoteService(QuoteRepository repository) { this.repository = repository; }\n"
                        + "  public List<Quote> popular() { return repository.findByShowId(1L); }\n"
                        + "}\n");
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
