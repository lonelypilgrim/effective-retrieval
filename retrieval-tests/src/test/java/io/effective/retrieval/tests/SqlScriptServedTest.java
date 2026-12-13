package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ContentMatchRole;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 509 (SC-001, TQ-001): the synthetic {@code 509/scripts} project indexed by the REAL coordinator
 * and the ServiceLoader plugin set. The search goes through Lucene (the source of searchable text and
 * content tokens); the graph facts come from the persisted snapshot.
 */
class SqlScriptServedTest {

    private static final RetrievalControls CONTROLS = RetrievalControls.defaults();
    private static final String V2 = "sql.script:db/V2__orders.sql";
    private static final String V3 = "sql.script:db/V3__stock.sql";
    private static final String V6 = "sql.script:db/V6__same_file.sql";
    private static final String ORDER = "db.table:catalog=@missing;schema=@missing;table=u:ACME_ORDER";

    @TempDir
    Path projectRoot;

    private LuceneArtifactSearch lucene;
    private GraphSnapshot snapshot;
    private List<RetrievalPlugin> plugins;

    @BeforeEach
    void index() throws IOException, URISyntaxException {
        Path source = Path.of(SqlScriptServedTest.class.getResource("/509/scripts").toURI());
        try (Stream<Path> walk = Files.walk(source)) {
            for (Path path : walk.toList()) {
                Path dest = projectRoot.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(dest);
                } else {
                    Files.copy(path, dest);
                }
            }
        }
        plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        lucene = new LuceneArtifactSearch();
        new IndexingCoordinator(lucene, new GraphSnapshotStore(), new IndexingManifestStore(), plugins)
                .index(projectRoot);
        snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    @Test
    void anIndexNameFindsTheScriptThatDefinesIt() {
        List<RankedResult> results = lucene.search("IDX_ACME_ORDER_DATE", null, null, CONTROLS);

        assertThat(results).isNotEmpty();
        RankedResult first = results.get(0);
        assertThat(first.id()).isEqualTo(V2);
        assertThat(first.kind()).isEqualTo("sql.script");
        assertThat(first.matchPhase()).isEqualTo(MatchPhase.CONTENT);
        assertThat(first.contentMatch().role()).isEqualTo(ContentMatchRole.DEFINES);
        // The match reports the normalised (lower-cased) token.
        assertThat(first.contentMatch().matchedTable()).isEqualTo("idx_acme_order_date");
    }

    @Test
    void aTableNameServesTheTableFirstAndTheScriptsThatChangeItAfter() {
        List<RankedResult> results = lucene.search("ACME_ORDER", null, null, CONTROLS);

        assertThat(results.get(0).id()).isEqualTo(ORDER);
        List<RankedResult> scripts = results.stream().filter(r -> "sql.script".equals(r.kind())).toList();
        assertThat(scripts).extracting(RankedResult::id).containsExactlyInAnyOrder(V2, V6);
        assertThat(scripts).allSatisfy(r -> {
            assertThat(r.matchPhase()).isEqualTo(MatchPhase.CONTENT);
            assertThat(r.contentMatch().role()).isEqualTo(ContentMatchRole.REFERENCES);
            assertThat(r.rank()).isGreaterThan(1);
        });
    }

    @Test
    void theSnapshotHoldsExactlyTheResolvableScriptLinks() {
        Set<String> scriptLinks = links()
                .filter(l -> l.type().startsWith("script."))
                .map(l -> l.sourceId() + " " + l.type() + " " + table(l.targetId()))
                .collect(Collectors.toCollection(java.util.TreeSet::new));

        // ACME_LEGACY (declared nowhere) and the unqualified ACME_INVOICE (declared as PUBLIC.ACME_INVOICE)
        // have no link; none was emitted and dropped, because the set is exact.
        assertThat(scriptLinks).containsExactly(
                V2 + " script.references_table ACME_ORDER",
                V2 + " script.references_table ACME_ORDER_LINE",
                V2 + " script.references_table ACME_STOCK",
                V2 + " script.references_table ACME_STOCK_DELTA",
                V2 + " script.references_table AUDIT_LOG",
                V3 + " script.references_table ACME_STOCK",
                V3 + " script.references_table ACME_STOCK_DELTA",
                V6 + " script.creates_table ACME_SHIPMENT",
                V6 + " script.references_table ACME_ORDER");
    }

    /**
     * The served walk (final diff gate, Opus r1): the real {@code traverse}, reverse from the table with the
     * default link filter, so a walker-side exclusion of {@code script.*} (tier, walk policy, scope) fails here.
     */
    @Test
    void aWalkInboundFromTheTableReachesEveryScriptThatChangesIt() {
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
        service.loadStoredIndex(projectRoot);

        TraverseResult walk = service.traverse(new TraverseQuery(ORDER, null, 1, 50, Set.of(),
                TraverseDirection.REVERSE));

        Set<String> scripts = walk.paths().stream()
                .filter(p -> p.linkTypes().stream().allMatch(t -> t.startsWith("script.")))
                .flatMap(p -> p.artifactIds().stream())
                .filter(id -> id.startsWith("sql.script:"))
                .collect(Collectors.toSet());
        assertThat(scripts).containsExactlyInAnyOrder(V2, V6);
        assertThat(walk.paths()).filteredOn(p -> p.artifactIds().contains(V2)).singleElement()
                .satisfies(p -> assertThat(p.linkTypes()).containsExactly("script.references_table"));
    }

    /** No script link was emitted and then dropped by the snapshot as dangling: emitted equals stored. */
    @Test
    void everyEmittedScriptLinkIsStored() {
        IndexingManifest manifest = new IndexingManifestStore().load(IndexingCoordinator.manifestPath(projectRoot))
                .orElseThrow();
        PluginStatus sqlSchema = manifest.pluginStatuses().stream()
                .filter(st -> st.pluginId().equals("sql-schema")).findFirst().orElseThrow();

        assertThat(sqlSchema.linkCount()).isPositive()
                .isEqualTo((int) links().filter(l -> l.producer().equals("sql-schema")).count());
    }

    @Test
    void theSnapshotKeepsTheScriptsFieldRecord() {
        Artifact script = artifact(V6);

        assertThat(script.kind()).isEqualTo("sql.script");
        assertThat(script.fields().get("createsTables")).isEqualTo(List.of("ACME_SHIPMENT"));
        assertThat(script.fields().get("statementCounts"))
                .isEqualTo(java.util.Map.of("create_table", 1, "alter_table", 10, "create_index", 1));
        assertThat(script.evidence()).singleElement().satisfies(e -> {
            assertThat(e.sourcePath()).isEqualTo("db/V6__same_file.sql");
            assertThat(e.lineStart()).isEqualTo(1);
            assertThat(e.lineEnd()).isEqualTo(12);
        });
    }

    private Artifact artifact(String id) {
        return java.util.stream.StreamSupport.stream(snapshot.artifacts().spliterator(), false).filter(a -> a.id().equals(id)).findFirst().orElse(null);
    }

    private Stream<Link> links() {
        return java.util.stream.StreamSupport.stream(snapshot.linksUnboundedScan().spliterator(), false);
    }

    private static String table(String id) {
        return id.substring(id.lastIndexOf("table=u:") + "table=u:".length());
    }
}
