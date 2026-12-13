package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.tests.MyBatisPublication420Fixture.table;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisAnnotationScriptRuntimeTest {
    private static final String RESOURCE = "/mybatis/annotation-script-428/";
    private static final String MAPPER = "src/main/java/demo/Orders.java";
    private static final String PROVIDER = "src/main/java/demo/Scripts.java";
    private static final String CHOOSE = "mybatis.statement:demo.Orders.choose";
    private static final String TRIM = "mybatis.statement:demo.Orders.trim";
    private static final String REJECTED = "mybatis.statement:demo.Orders.rejected";
    private static final String CONTROL = "mybatis.statement:demo.Orders.control";
    private static final String WRONG = table("WRONG_ORDERS");
    private static final String REAL = table("REAL_ORDERS");
    private static final String OLD_TRIM = table("TRIMMED_ORDERS");
    private static final String QUALIFIED = "db.table:catalog=@missing;schema=u:AUDIT;table=u:TRIMMED_ORDERS";
    private static final String LEAK = table("LEAKED_WRITE");
    private static final String KEY = table("KEY_TABLE");
    private static final String KEPT = table("KEPT_TABLE");
    private static final List<String> STATEMENTS = List.of(CHOOSE, TRIM, REJECTED, CONTROL);
    private static final Set<String> OLD_TABLES = Set.of(WRONG, OLD_TRIM, LEAK, KEY, KEPT);
    private static final Set<String> CURRENT_TABLES = Set.of(REAL, QUALIFIED, KEY, KEPT);
    private static final Set<String> PHANTOMS = Set.of(WRONG, OLD_TRIM, LEAK);
    private static final Set<String> ALL_TABLES = Set.of(WRONG, REAL, OLD_TRIM, QUALIFIED, LEAK, KEY, KEPT);

    @TempDir Path root;
    @TempDir Path fresh;

    @Test
    void capturedPriorEdgesAreWithdrawnWithoutSourceChangesAndBothReadersAgree() throws Exception {
        PreviousAnalyzer priorPlugin = inputs(false);
        String generation;
        Map<String, String> hashes;
        Map<String, String> decoded;
        try (var prior = new MyBatisPublication420Fixture(root, priorPlugin)) {
            var initial = prior.publish();
            generation = initial.generationId();
            assertThat(initial.pluginStatuses()).filteredOn(s -> s.pluginId().equals("mybatis"))
                    .extracting(PluginStatus::version).containsExactly("0.2.3");
            assertOldRoles(prior.graph());
            assertThat(GenerationPublication.inspect(root).reusable()).isTrue();
            assertThat(probe(priorPlugin, root)).contains(generation);
            prior.assertColdHits(generation, OLD_TABLES, Set.of(REAL, QUALIFIED));
            hashes = hashes(prior);
            decoded = decoded(prior.graph());
        }
        var plugin = new MyBatisRetrievalPlugin();
        assertThat(probe(plugin, root)).isEmpty();

        try (var index = new MyBatisPublication420Fixture(root, plugin)) {
            index.lucene.load(index.workspace());
            index.assertExactHits(OLD_TABLES, Set.of(REAL, QUALIFIED));

            var refreshed = index.coordinator.index(root);

            assertThat(refreshed.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain("index.shrink_refused", "index.incremental_noop");
            index.assertComplete(refreshed.generationId());

            assertThat(refreshed.generationId()).isNotEqualTo(generation);
            assertThat(probe(plugin, root)).contains(refreshed.generationId());
            assertThat(hashes(index)).isEqualTo(hashes);
            assertThat(decoded(index.graph())).isEqualTo(decoded);
            assertNewRoles(index.graph());
            index.assertColdHits(refreshed.generationId(), CURRENT_TABLES, PHANTOMS);
            index.assertFreshParity(fresh, STATEMENTS, ALL_TABLES, MAPPER, PROVIDER);
            index.assertNoEdit(STATEMENTS, ALL_TABLES);
        }
    }

    @Test
    void advancedVersionWithoutWithdrawalProofStillRefusesShrinkAtomically() throws Exception {
        var plugin = new MyBatisRetrievalPlugin() {
            @Override
            public Set<String> reboundArtifactIds(List<Artifact> artifacts, RebindingContext context) {
                return Set.of();
            }
        };
        assertRefused(inputs(false), plugin, false);
    }

    @Test
    void realProofRefusesAnUnexplainedLossAndKeepsThePriorEdgeAndDocument() throws Exception {
        var plugin = new MyBatisRetrievalPlugin();
        assertRefused(inputs(true), plugin, true);
    }

    private void assertRefused(PreviousAnalyzer priorPlugin, MyBatisRetrievalPlugin plugin, boolean unexplained)
            throws Exception {
        String generation;
        Map<String, String> sources;
        try (var prior = new MyBatisPublication420Fixture(root, priorPlugin)) {
            generation = prior.publish().generationId();
            assertRefusalBaseline(prior.graph(), unexplained);
            if (unexplained) {
                assertSameCompleteSourceBeforeRefusal(prior.graph());
            }
            sources = hashes(prior);
        }
        assertThat(probe(plugin, root)).isEmpty();

        try (var index = new MyBatisPublication420Fixture(root, plugin)) {
            index.lucene.load(index.workspace());
            var prior = index.stores();

            var refused = index.coordinator.index(root);

            assertThat(refused.generationId()).isEqualTo(generation);
            assertThat(refused.diagnostics()).extracting(Diagnostic::code)
                    .contains("index.shrink_refused").doesNotContain("index.incremental_noop");
            index.assertRetained(prior);
            assertThat(hashes(index)).isEqualTo(sources);
            index.assertColdHits(generation, unexplained ? Set.of(WRONG, KEPT) : OLD_TABLES,
                    Set.of(REAL, QUALIFIED));
            assertRefusalBaseline(index.graph(), unexplained);
        }
    }

    private void assertSameCompleteSourceBeforeRefusal(GraphSnapshot prior) throws Exception {
        for (String source : List.of(MAPPER, PROVIDER)) {
            Path target = fresh.resolve(source);
            Files.createDirectories(target.getParent());
            Files.copy(root.resolve(source), target);
        }
        try (var clean = new MyBatisPublication420Fixture(fresh, new MyBatisRetrievalPlugin())) {
            clean.publish();
            GraphSnapshot current = clean.graph();
            var priorFields = (Map<?, ?>) prior.artifact(CHOOSE).orElseThrow().fields().get("mybatis.analysis");
            var currentFields = (Map<?, ?>) current.artifact(CHOOSE).orElseThrow().fields().get("mybatis.analysis");

            assertThat(currentFields.get("origins")).isEqualTo(priorFields.get("origins"));
            assertThat(currentFields.get("coverage")).isEqualTo("COMPLETE");
            assertThat(decodedScript(current, CHOOSE)).isEqualTo(decodedScript(prior, CHOOSE));
            assertThat(links(current, CHOOSE)).extracting(Link::type, Link::targetId)
                    .containsExactly(tuple("reads", KEPT));
            clean.assertExactHits(Set.of(KEPT), Set.of(WRONG));
        }
    }

    private static void assertRefusalBaseline(GraphSnapshot graph, boolean unexplained) {
        if (unexplained) {
            assertThat(links(graph, CHOOSE)).extracting(Link::type, Link::targetId)
                    .containsExactly(tuple("reads", WRONG));
            assertThat(links(graph, CONTROL)).extracting(Link::type, Link::targetId)
                    .containsExactly(tuple("reads", KEPT));
            assertThat(decodedScript(graph, CHOOSE)).isEqualTo("<script>SELECT id FROM kept_table</script>");
        } else {
            assertOldRoles(graph);
        }
    }

    private PreviousAnalyzer inputs(boolean unexplained) throws Exception {
        for (String source : List.of(MAPPER, PROVIDER)) {
            Path file = root.resolve(source);
            Files.createDirectories(file.getParent());
            try (var stream = Objects.requireNonNull(getClass().getResourceAsStream(
                    RESOURCE + Path.of(source).getFileName() + ".fixture"))) {
                Files.copy(stream, file);
            }
        }
        Path capture = Path.of(Objects.requireNonNull(getClass().getResource(RESOURCE + "captured-0.2.3.json")).toURI());
        var graph = new GraphSnapshotStore().load(capture);
        assertOldRoles(graph);
        String plainScript = null;
        if (unexplained) {
            // Seed an old wrong role whose unchanged source has no qualifying dialect correction.
            String original = decoded(graph).get(CHOOSE);
            plainScript = "<script>SELECT id FROM kept_table</script>";
            Path mapper = root.resolve(MAPPER);
            String source = Files.readString(mapper);
            assertThat(source).contains(original);
            int providerStart = source.indexOf("@SelectProvider");
            int controlStart = source.indexOf("@Select(\"SELECT id FROM kept_table\")");
            assertThat(providerStart).isPositive().isLessThan(controlStart);
            String omittedMethods = source.substring(providerStart, controlStart);
            // Keep line evidence stable while making the unexplained removal the only count delta.
            Files.writeString(mapper, source.replace(omittedMethods, omittedMethods.replaceAll("[^\n]", ""))
                    .replace(original, plainScript));
        }
        return new PreviousAnalyzer(graph, plainScript);
    }

    private static void assertOldRoles(GraphSnapshot graph) {
        assertThat(links(graph, CHOOSE)).extracting(Link::type, Link::targetId).containsExactly(tuple("reads", WRONG));
        assertThat(links(graph, TRIM)).extracting(Link::type, Link::targetId).containsExactly(tuple("reads", OLD_TRIM));
        assertThat(links(graph, REJECTED)).extracting(Link::type, Link::targetId)
                .containsExactlyInAnyOrder(tuple("writes", LEAK), tuple("reads", KEY));
        assertThat(links(graph, CONTROL)).extracting(Link::type, Link::targetId).containsExactly(tuple("reads", KEPT));
        for (String id : List.of(CHOOSE, TRIM, REJECTED)) {
            var artifact = graph.artifact(id).orElseThrow();
            assertThat(artifact.fields()).containsEntry("mybatis.declaringPath", MAPPER);
            assertThat((String) artifact.fields().get("sql")).startsWith("<script>").endsWith("</script>");
            var analysis = (Map<?, ?>) artifact.fields().get("mybatis.analysis");
            assertThat((List<?>) analysis.get("origins")).singleElement().satisfies(origin ->
                    assertThat(((Map<?, ?>) origin).get("path")).isEqualTo(MAPPER));
        }
        for (String target : PHANTOMS) {
            var link = STATEMENTS.stream().flatMap(id -> links(graph, id).stream())
                    .filter(candidate -> candidate.targetId().equals(target)).findFirst().orElseThrow();
            var analysis = (Map<?, ?>) link.fields().get("mybatis.analysis");
            assertThat(analysis.get("omittedSupportCount")).isEqualTo(0);
            assertThat((List<?>) analysis.get("support")).singleElement().satisfies(sample -> {
                var support = (Map<?, ?>) sample;
                assertThat(support.get("provenance")).isEqualTo("JSQLPARSER");
                assertThat(support.containsKey("keyOrder")).isFalse();
            });
        }
    }

    private static void assertNewRoles(GraphSnapshot graph) {
        assertThat(links(graph, CHOOSE)).extracting(Link::type, Link::targetId).containsExactly(tuple("reads", REAL));
        assertThat(links(graph, TRIM)).extracting(Link::type, Link::targetId).containsExactly(tuple("reads", QUALIFIED));
        assertThat(links(graph, CONTROL)).extracting(Link::type, Link::targetId).containsExactly(tuple("reads", KEPT));
        assertThat(links(graph, REJECTED)).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.targetId()).isEqualTo(KEY);
            var analysis = (Map<?, ?>) link.fields().get("mybatis.analysis");
            assertThat((List<?>) analysis.get("support")).singleElement().satisfies(sample ->
                    assertThat(((Map<?, ?>) sample).get("keyOrder")).isEqualTo("BEFORE"));
        });
        var rejected = graph.artifact(REJECTED).orElseThrow();
        var analysis = (Map<?, ?>) rejected.fields().get("mybatis.analysis");
        assertThat(analysis.get("coverage")).isEqualTo("INCOMPLETE");
        assertThat(analysis.get("reasonCodes")).isEqualTo(List.of("unsafe_annotation_script"));
        PHANTOMS.forEach(id -> assertThat(graph.artifact(id)).isEmpty());
        CURRENT_TABLES.forEach(id -> assertThat(graph.artifact(id)).isPresent());
    }

    private static List<Link> links(GraphSnapshot graph, String id) {
        return StreamSupport.stream(graph.linksFrom(id).spliterator(), false)
                .filter(link -> link.producer().equals("mybatis") && Set.of("reads", "writes").contains(link.type()))
                .toList();
    }

    private static java.util.Optional<String> probe(MyBatisRetrievalPlugin plugin, Path root) {
        return RetrievalRuntimeFactory.withPlugins(List.of(plugin, new JavaSourceRetrievalPlugin()))
                .indexFreshnessProbe().eligibleReuseGeneration(root);
    }

    private static Map<String, String> hashes(MyBatisPublication420Fixture index) {
        var entries = index.cache().entries();
        return Map.of(MAPPER, entries.get(MAPPER).contentHash(), PROVIDER, entries.get(PROVIDER).contentHash());
    }

    private static Map<String, String> decoded(GraphSnapshot graph) {
        Map<String, String> sql = new LinkedHashMap<>();
        STATEMENTS.forEach(id -> sql.put(id, decodedScript(graph, id)));
        return sql;
    }

    private static String decodedScript(GraphSnapshot graph, String id) {
        return (String) graph.artifact(id).orElseThrow().fields().get("sql");
    }

    private static final class PreviousAnalyzer extends MyBatisRetrievalPlugin {
        private final List<Artifact> capturedArtifacts;
        private final List<Link> capturedLinks;

        PreviousAnalyzer(GraphSnapshot capture, String plainScript) {
            Set<String> isolated = Set.of(CHOOSE, CONTROL, WRONG, KEPT);
            capturedArtifacts = StreamSupport.stream(capture.artifacts().spliterator(), false)
                    .filter(artifact -> plainScript == null || isolated.contains(artifact.id()))
                    .map(artifact -> plainScript != null && CHOOSE.equals(artifact.id())
                            ? withScript(artifact, plainScript) : artifact)
                    .toList();
            capturedLinks = STATEMENTS.stream().filter(id -> plainScript == null || isolated.contains(id))
                    .flatMap(id -> links(capture, id).stream()).toList();
        }

        private static Artifact withScript(Artifact artifact, String script) {
            var fields = new LinkedHashMap<>(artifact.fields());
            fields.put("sql", script);
            return new Artifact(artifact.id(), artifact.kind(), artifact.module(), artifact.name(),
                    artifact.qualifiedName(), artifact.summary(), script, artifact.sourceLocation(), fields,
                    artifact.producer(), artifact.generationId(), artifact.evidence());
        }

        @Override
        public PluginDescriptor descriptor() {
            var d = super.descriptor();
            return new PluginDescriptor(d.id(), "0.2.3", d.required(), d.optional(), d.artifactKinds(), d.linkTypes(),
                    d.diagnostics(), d.integrations(), d.tools(), d.documentation(), d.surfaces(), d.workflows(),
                    d.playbooks(), d.capabilities(), d.configSchema(), d.edgeTypeDeclarations(), d.structuralAttributes());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((project, context) -> capturedArtifacts);
        }

        @Override
        public List<LinkExtractor> linkExtractors() {
            return List.of(context -> capturedLinks);
        }
    }
}
