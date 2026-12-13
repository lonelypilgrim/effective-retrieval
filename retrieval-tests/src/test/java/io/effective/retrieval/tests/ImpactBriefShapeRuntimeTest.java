package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 512 (T015, SC-002) — the brief's service / DAO / implementation / mapper shape, read the right way.
 *
 * <p>The brief expected {@code impact(InventoryService)} to list the DAO, its implementation and the mapper. That
 * inverts impact's direction: impact answers "what depends on this", and nothing here depends on the service. The
 * service <em>uses</em> the other three. This test pins the correct readings instead:
 * <ul>
 *   <li>{@code impact(service)} lists none of the three, and still says where the service is;</li>
 *   <li>{@code impact(dao)} reaches the service and the implementation;</li>
 *   <li>{@code impact(statement)} reaches the DAO interface and the service;</li>
 *   <li>the brief's "what does the service touch" question is {@code traverse} with {@code direction=both}, which
 *       reaches all three.</li>
 * </ul>
 * Indexing goes through the real shipped plugin set, and the anti-vacuity clamps check the links the readings
 * depend on are in the graph before any reading is asserted.
 */
class ImpactBriefShapeRuntimeTest {

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void indexAndServe() throws Exception {
        InventoryFixture.write(projectRoot);
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(), new IndexingManifestStore(),
                plugins).index(projectRoot);
        service = RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
        service.loadStoredIndex(projectRoot);
    }

    @Test
    void theGraphCarriesTheLinksTheReadingsDependOn() {
        var snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        assertThat(snapshot.linksFrom(InventoryFixture.DAO)).extracting(Link::targetId)
                .as("the mapper namespace binds the DAO interface to its statement")
                .contains(InventoryFixture.STATEMENT);
        assertThat(snapshot.linksFrom(InventoryFixture.IMPL)).extracting(Link::targetId)
                .contains(InventoryFixture.DAO);
        assertThat(snapshot.linksFrom(InventoryFixture.SERVICE_METHOD)).extracting(Link::targetId)
                .contains("java.method:com.acme.inventory.InventoryDao#reserve(String)");
    }

    @Test
    void impactOfTheServiceListsNoneOfTheThreeAndSaysWhereTheServiceIs() {
        ImpactResult result = service.impact(InventoryFixture.SERVICE);

        assertReallyIndexed(result);
        assertThat(ids(result)).doesNotContain(InventoryFixture.DAO, InventoryFixture.IMPL, InventoryFixture.STATEMENT);
        assertThat(ids(result)).noneMatch(id -> id.startsWith("mybatis.") || id.contains("InventoryDao"));
        assertThat(result.originLocation()).isNotNull();
        assertThat(result.originLocation().path()).isEqualTo(InventoryFixture.SERVICE_PATH);
    }

    @Test
    void impactOfTheDaoReachesTheServiceAndTheImplementation() {
        ImpactResult result = service.impact(InventoryFixture.DAO);

        assertReallyIndexed(result);
        assertThat(ids(result)).contains(InventoryFixture.IMPL);
        assertThat(ids(result)).anyMatch(id -> id.equals(InventoryFixture.SERVICE)
                || id.equals(InventoryFixture.SERVICE_METHOD));
        assertThat(result.originLocation().path()).isEqualTo(InventoryFixture.DAO_PATH);
    }

    @Test
    void impactOfTheMapperStatementReachesTheDaoInterfaceAndTheService() {
        ImpactResult result = service.impact(InventoryFixture.STATEMENT);

        assertReallyIndexed(result);
        assertThat(ids(result)).contains(InventoryFixture.DAO);
        assertThat(ids(result)).anyMatch(id -> id.equals(InventoryFixture.SERVICE)
                || id.equals(InventoryFixture.SERVICE_METHOD));
        assertThat(result.originLocation().path()).isEqualTo(InventoryFixture.MAPPER_PATH);
    }

    @Test
    void traverseFromTheServiceInBothDirectionsReachesAllThree() {
        for (String target : List.of(InventoryFixture.DAO, InventoryFixture.IMPL, InventoryFixture.STATEMENT)) {
            TraverseResult both = service.traverse(new TraverseQuery(InventoryFixture.SERVICE, target, 6, 20,
                    Set.of(), TraverseDirection.BOTH));
            assertThat(both.paths()).as("service -> %s, direction=both", target).isNotEmpty();
            assertThat(both.paths()).allSatisfy(p -> assertThat(p.artifactIds()).endsWith(target));
        }
    }

    private static List<String> ids(ImpactResult result) {
        return result.impacted().stream().map(ImpactHop::artifactId).toList();
    }

    private static void assertReallyIndexed(ImpactResult result) {
        assertThat(result.freshnessState()).isNotEqualTo(GenerationFreshnessState.NOT_INDEXED);
        assertThat(result.diagnostics()).extracting(Diagnostic::code).doesNotContain("impact.artifact_not_found");
    }
}
