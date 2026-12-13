package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.IndexingAbort;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginRunStatus;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

final class MyBatisPublication420Fixture implements AutoCloseable {
    static final String ANALYSIS = "mybatis.analysis";
    static final String ABORT = "mybatis.sql_analysis_aborted";
    static final String XML_MAPPER = "src/main/resources/Orders.xml";
    static final String XML_PARTS = "src/main/resources/Parts.xml";
    static final String JAVA_MAPPER = "src/main/java/demo/JavaOrders.java";
    static final String JAVA_SQL = "src/main/java/demo/OrderSql.java";
    static final String XML_READ = "mybatis.statement:demo.Orders.find";
    static final String XML_WRITE = "mybatis.statement:demo.Orders.mark";
    static final String JAVA_WRITE = "mybatis.statement:demo.JavaOrders.mark";
    static final String OLD = table("OLD_ORDERS");
    static final String NEXT = table("NEW_ORDERS");
    static final String QUEUE = table("WORK_QUEUE");
    static final String AUDIT = table("AUDIT_LOG");

    final Path root;
    final LuceneArtifactSearch lucene;
    final GraphSnapshotStore graphs;
    final IndexingManifestStore manifests = new IndexingManifestStore();
    final RetrievalService service;
    final IndexingCoordinator coordinator;

    MyBatisPublication420Fixture(Path root, RetrievalPlugin myBatis, RetrievalPlugin... extra) {
        this(root, new LuceneArtifactSearch(), new GraphSnapshotStore(), myBatis, extra);
    }

    MyBatisPublication420Fixture(Path root, LuceneArtifactSearch lucene, GraphSnapshotStore graphs,
            RetrievalPlugin myBatis, RetrievalPlugin... extra) {
        this.root = root;
        this.lucene = lucene;
        this.graphs = graphs;
        List<RetrievalPlugin> plugins = new ArrayList<>(List.of(myBatis, new JavaSourceRetrievalPlugin()));
        plugins.addAll(List.of(extra));
        coordinator = new IndexingCoordinator(lucene, graphs, manifests, plugins);
        service = new RetrievalService(coordinator, lucene, new GraphTraversalService(), graphs, manifests, root);
    }

    static String table(String unquotedName) {
        return "db.table:catalog=@missing;schema=@missing;table=u:" + unquotedName;
    }

    static void write(Path root, String path, String content) throws IOException {
        Path target = root.resolve(path);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content);
    }

    static void xmlInputs(Path root, String target) throws IOException {
        write(root, XML_MAPPER, """
                <mapper namespace="demo.Orders">
                  <select id="find">
                    SELECT * FROM <include refid="demo.Parts.target"/> JOIN audit_log a ON a.id = 1
                  </select>
                  <update id="mark">
                    UPDATE <include refid="demo.Parts.target"/>
                    SET state = (SELECT MAX(state) FROM work_queue)
                  </update>
                </mapper>
                """);
        xmlTarget(root, target);
    }

    static void xmlTarget(Path root, String target) throws IOException {
        write(root, XML_PARTS, """
                <mapper namespace="demo.Parts">
                  <sql id="target">%s</sql>
                </mapper>
                """.formatted(target));
    }

    static void javaInputs(Path root, String target) throws IOException {
        write(root, JAVA_MAPPER, """
                package demo;
                import org.apache.ibatis.annotations.Update;
                interface JavaOrders {
                    @Update(OrderSql.UPDATE)
                    int mark();
                }
                """);
        javaTarget(root, target);
    }

    static void javaTarget(Path root, String target) throws IOException {
        write(root, JAVA_SQL, """
                package demo;
                interface OrderSql {
                    String UPDATE = "UPDATE %s SET state = (SELECT MAX(state) FROM work_queue)";
                }
                """.formatted(target));
    }

    static IndexingAbort abort(String statement, String input, String reason) {
        return new IndexingAbort(new Diagnostic(ABORT, DiagnosticSeverity.ERROR,
                "Controlled analysis interruption.", List.of(statement), input, List.of(),
                "Retry indexing.", "fixture", "mybatis",
                Map.of("reason", reason, "sourcePath", input)));
    }

    static void assertAbort(RetrievalStatus status, String generation, String statement, String input, String reason) {
        assertFailedOnPrior(status, generation);
        assertThat(status.diagnostics()).filteredOn(d -> d.code().equals(ABORT))
                .singleElement().satisfies(d -> {
                    assertThat(d.severity()).isEqualTo(DiagnosticSeverity.ERROR);
                    assertThat(d.producer()).isEqualTo("mybatis");
                    assertThat(d.affectedArtifactIds()).containsExactly(statement);
                    assertThat(d.sourceLocation()).isEqualTo(input);
                    assertThat(d.details()).isEqualTo(Map.of("reason", reason, "sourcePath", input));
                });
        assertThat(status.diagnostics()).extracting(Diagnostic::code).doesNotContain(
                "index.extractor_failed", "index.artifact_extraction_incomplete",
                "index.artifact_extraction_refused", "index.link_extraction_refused",
                "index.shrink_refused", "index.publication_incomplete");
    }

    static void assertFailedOnPrior(RetrievalStatus status, String generation) {
        assertThat(status.freshness()).isEqualTo("FAILED");
        assertThat(status.artifactGenerationId()).isEqualTo(generation);
        assertThat(status.graphGenerationId()).isEqualTo(generation);
    }

    IndexingManifest publish() {
        var result = coordinator.index(root);
        assertComplete(result.generationId());
        assertThat(result.pluginStatuses()).filteredOn(s -> s.pluginId().equals("mybatis"))
                .singleElement().satisfies(s -> assertThat(s.runStatus()).isEqualTo(PluginRunStatus.COMPLETED));
        assertThat(result.diagnostics()).extracting(Diagnostic::code).doesNotContain(
                ABORT, "index.artifact_extraction_refused", "index.link_extraction_refused",
                "index.shrink_refused", "index.publication_incomplete");
        return result;
    }

    void assertComplete(String generation) {
        assertThat(manifest().generationId()).isEqualTo(generation);
        assertThat(lucene.currentGenerationId()).contains(generation);
        assertThat(LuceneArtifactSearch.liveCommitGeneration(workspace())).contains(generation);
        assertThat(graph().artifactGenerationId()).isEqualTo(generation);
        assertThat(graph().graphGenerationId()).isEqualTo(generation);
        assertThat(cache().header().ownerGenerationId()).isEqualTo(generation);
        var receipt = GenerationPublication.inspect(root);
        assertThat(receipt.generation()).isEqualTo(generation);
        assertThat(receipt.incomplete()).isFalse();
        assertThat(receipt.reusable()).isTrue();
        assertThat(receipt.checking()).isFalse();
    }

    void assertRetained(Stores before) throws IOException {
        assertThat(Files.readAllBytes(IndexingCoordinator.manifestPath(root))).isEqualTo(before.manifest());
        assertThat(Files.readAllBytes(IndexingCoordinator.graphSnapshotPath(root))).isEqualTo(before.graph());
        assertThat(Files.readAllBytes(FileFactCache.cachePath(workspace()))).isEqualTo(before.cache());
        assertThat(lucene.currentGenerationId()).contains(before.generation());
        assertThat(LuceneArtifactSearch.liveCommitGeneration(workspace())).contains(before.generation());
        var state = GenerationPublication.inspect(root);
        assertThat(state.generation()).isEqualTo(before.generation());
        assertThat(state.servingEpoch()).isEqualTo(before.servingEpoch());
        assertThat(state.incomplete()).isFalse();
        assertThat(state.checking()).isTrue();
        assertThat(state.reusable()).isFalse();
        assertThat(state.attributionEligible()).isTrue();
    }

    void assertNoEdit(List<String> statementIds, Set<String> tableIds) {
        var prior = manifest();
        var before = observe(statementIds, tableIds);
        var cachedFingerprints = cache().committedContentFingerprints();
        var result = publish();

        // Project-input producers are rerun even with unchanged sources.
        assertThat(result.artifactCount()).isEqualTo(prior.artifactCount());
        assertThat(result.linkTypeCounts()).isEqualTo(prior.linkTypeCounts());
        assertThat(observe(statementIds, tableIds)).isEqualTo(before);
        assertThat(cache().committedContentFingerprints()).isEqualTo(cachedFingerprints);
    }

    void assertExactHits(Set<String> hits, Set<String> misses) {
        for (String id : hits) {
            assertThat(lucene.getById(id)).as("warm Lucene %s", id).map(Artifact::id).contains(id);
            assertThat(service.getArtifact(id)).as("guarded get %s", id).map(Artifact::id).contains(id);
        }
        for (String id : misses) {
            assertThat(lucene.getById(id)).as("warm Lucene %s", id).isEmpty();
            assertThat(service.getArtifact(id)).as("guarded get %s", id).isEmpty();
        }
    }

    void assertColdHits(String generation, Set<String> hits, Set<String> misses) {
        var cold = new LuceneArtifactSearch();
        try {
            cold.load(workspace());
            assertThat(cold.currentGenerationId()).contains(generation);
            hits.forEach(id -> assertThat(cold.getById(id)).as("cold Lucene %s", id).map(Artifact::id).contains(id));
            misses.forEach(id -> assertThat(cold.getById(id)).as("cold Lucene %s", id).isEmpty());
        } finally {
            cold.close();
        }
    }

    void assertJavaFacts(String current, String absent, String name) {
        var snapshot = graph();
        var statement = snapshot.artifact(JAVA_WRITE).orElseThrow();
        assertThat(statement.fields()).containsEntry("tables", List.of(name, "work_queue"));
        assertThat(statement.evidence()).extracting(Evidence::sourcePath).containsExactly(JAVA_MAPPER);
        assertThat(snapshot.linksFrom(JAVA_WRITE)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("writes", current, Confidence.INFERRED),
                        tuple("reads", QUEUE, Confidence.INFERRED));
        assertThat(snapshot.linksFrom(JAVA_WRITE)).allSatisfy(link ->
                assertThat(link.evidence()).extracting(Evidence::sourcePath).containsExactly(JAVA_SQL));
        assertThat(snapshot.artifact(absent)).isEmpty();
        assertExactHits(Set.of(JAVA_WRITE, current, QUEUE), Set.of(absent));
    }

    void assertXmlFacts(String current, String absent, String name) {
        var snapshot = graph();
        assertThat(snapshot.artifact(XML_READ).orElseThrow().fields())
                .containsEntry("tables", List.of("audit_log", name));
        assertThat(snapshot.artifact(XML_WRITE).orElseThrow().fields())
                .containsEntry("tables", List.of(name, "work_queue"));
        assertThat(snapshot.linksFrom(XML_READ)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("reads", current, Confidence.INFERRED),
                        tuple("reads", AUDIT, Confidence.INFERRED));
        assertThat(snapshot.linksFrom(XML_WRITE)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("writes", current, Confidence.INFERRED),
                        tuple("reads", QUEUE, Confidence.INFERRED));
        for (String statement : List.of(XML_READ, XML_WRITE)) {
            assertThat(snapshot.linksFrom(statement)).filteredOn(link -> link.targetId().equals(current))
                    .singleElement().satisfies(link -> assertThat(link.evidence())
                            .extracting(Evidence::sourcePath, Evidence::lineStart, Evidence::lineEnd)
                            .containsExactly(tuple(XML_PARTS, 2, 2)));
        }
        assertThat(snapshot.artifact(absent)).isEmpty();
        assertExactHits(Set.of(XML_READ, XML_WRITE, current, AUDIT, QUEUE), Set.of(absent));
    }

    void assertFreshParity(Path oracle, List<String> statements, Set<String> tableIds, String... paths)
            throws IOException {
        for (String path : paths) {
            Path target = oracle.resolve(path);
            Files.createDirectories(target.getParent());
            Files.copy(root.resolve(path), target);
        }
        try (var fresh = new MyBatisPublication420Fixture(oracle, new MyBatisRetrievalPlugin())) {
            var manifest = fresh.publish();
            assertThat(manifest.generationId()).isNotEqualTo(manifest().generationId());
            assertThat(observe(statements, tableIds)).isEqualTo(fresh.observe(statements, tableIds));
        }
    }

    Facts observe(List<String> statements, Set<String> tableIds) {
        var snapshot = graph();
        Map<String, Map<String, LinkFact>> links = statements.stream().collect(Collectors.toMap(id -> id,
                id -> StreamSupport.stream(snapshot.linksFrom(id).spliterator(), false)
                        .map(LinkFact::from).collect(Collectors.toMap(LinkFact::id, Function.identity()))));
        var ids = new java.util.LinkedHashSet<>(tableIds);
        ids.addAll(statements);
        return new Facts(links,
                ids.stream().collect(Collectors.toMap(id -> id,
                        id -> snapshot.artifact(id).map(ArtifactFact::from))),
                ids.stream().collect(Collectors.toMap(id -> id,
                        id -> lucene.getById(id).map(ArtifactFact::from))));
    }

    Stores stores() throws IOException {
        return new Stores(manifest().generationId(), GenerationPublication.inspect(root).servingEpoch(),
                Files.readAllBytes(IndexingCoordinator.manifestPath(root)),
                Files.readAllBytes(IndexingCoordinator.graphSnapshotPath(root)),
                Files.readAllBytes(FileFactCache.cachePath(workspace())));
    }

    IndexingManifest manifest() {
        return manifests.load(IndexingCoordinator.manifestPath(root)).orElseThrow();
    }

    GraphSnapshot graph() {
        return graphs.load(IndexingCoordinator.graphSnapshotPath(root));
    }

    Path workspace() {
        return IndexingCoordinator.workspacePath(root);
    }

    FileFactCache.CacheContents cache() {
        return FileFactCache.load(workspace()).orElseThrow();
    }

    @Override
    public void close() {
        lucene.close();
    }

    record Stores(String generation, String servingEpoch, byte[] manifest, byte[] graph, byte[] cache) {}

    record Facts(Map<String, Map<String, LinkFact>> links, Map<String, Optional<ArtifactFact>> graph,
                 Map<String, Optional<ArtifactFact>> exact) {}

    record LinkFact(String id, String source, String target, String direction, Confidence confidence,
                    String producer, Map<String, Object> fields, List<Evidence> evidence) {
        static LinkFact from(Link link) {
            return new LinkFact(link.id(), link.sourceId(), link.targetId(), link.type(), link.confidence(),
                    link.producer(), link.fields(), link.evidence());
        }
    }

    record ArtifactFact(String id, String producer, Map<String, Object> fields, List<Evidence> evidence) {
        static ArtifactFact from(Artifact artifact) {
            return new ArtifactFact(artifact.id(), artifact.producer(), artifact.fields(), artifact.evidence());
        }
    }

    /** Hooks run after real plugin work, before the coordinator can stage any of its facts. */
    static final class FaultPlugin extends MyBatisRetrievalPlugin {
        Consumer<List<Artifact>> afterArtifacts = artifacts -> {};
        Consumer<List<Link>> afterLinks = links -> {};
        Consumer<Set<String>> afterRebinding = withdrawn -> {};
        int artifactRuns;
        int linkRuns;

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            var real = super.artifactExtractors().getFirst();
            return List.of((root, context) -> {
                var artifacts = real.extract(root, context);
                artifactRuns++;
                afterArtifacts.accept(artifacts);
                return artifacts;
            });
        }

        @Override
        public Set<String> reboundArtifactIds(List<Artifact> artifacts, RebindingContext context) {
            var withdrawn = super.reboundArtifactIds(artifacts, context);
            afterRebinding.accept(withdrawn);
            return withdrawn;
        }

        @Override
        public List<LinkExtractor> linkExtractors() {
            var real = super.linkExtractors();
            return List.of(context -> {
                var links = real.getFirst().extract(context);
                linkRuns++;
                afterLinks.accept(links);
                return links;
            }, real.getLast());
        }
    }
}
