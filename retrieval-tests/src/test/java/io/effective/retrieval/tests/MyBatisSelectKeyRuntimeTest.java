package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.ManifestFreshnessProbe;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.effective.retrieval.tests.MyBatisPublication420Fixture.ANALYSIS;
import static io.effective.retrieval.tests.MyBatisPublication420Fixture.assertAbort;
import static io.effective.retrieval.tests.MyBatisPublication420Fixture.abort;
import static io.effective.retrieval.tests.MyBatisPublication420Fixture.table;
import static io.effective.retrieval.tests.MyBatisPublication420Fixture.write;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisSelectKeyRuntimeTest {
    private static final String XML = "src/main/resources/Orders.xml";
    private static final String FRAGMENT = "src/main/resources/Keys.xml";
    private static final String MAPPER = "src/main/java/demo/Orders.java";
    private static final String SQL = "src/main/java/demo/KeySql.java";
    private static final String SELECTOR = "src/main/java/demo/KeyDb.java";
    private static final String PROFILE = "retrieval-profile.yml";
    private static final String SCHEMA = "db/schema.sql";
    private static final String OWNER = "mybatis.statement:demo.Orders.create";
    private static final String MAPPER_ID = "mybatis.mapper:demo.Orders";
    private static final String SYNTHETIC = OWNER + "!selectKey";
    private static final String ORDERS = table("ORDERS");
    private static final String OLD_KEY = table("OLD_KEYS");
    private static final String NEW_KEY = table("NEW_KEYS");
    private static final Set<String> TABLES = Set.of(ORDERS, OLD_KEY, NEW_KEY);

    @TempDir Path project;
    @TempDir Path oracle;

    @Test
    void xmlKeyIncludeEditRetainsServingFactsWhenLinkAnalysisAborts() throws Exception {
        write(project, XML, """
                <mapper namespace="demo.Orders">
                  <insert id="create">
                    <selectKey order="BEFORE" keyProperty="id" resultType="long">
                      SELECT next_id FROM <include refid="demo.Keys.source"/>
                    </selectKey>
                    INSERT INTO orders (id) VALUES (#{id})
                  </insert>
                </mapper>
                """);
        writeKeyFragment("old_keys");
        var fault = new MyBatisPublication420Fixture.FaultPlugin();
        try (var index = new MyBatisPublication420Fixture(project, fault)) {
            var initial = index.publish();
            assertFacts(index, OLD_KEY, NEW_KEY, FRAGMENT, 2, "BEFORE", XML);
            var prior = index.stores();
            var priorFacts = index.observe(List.of(OWNER), TABLES);
            var unchangedMapper = Files.readAllBytes(project.resolve(XML));
            writeKeyFragment("new_keys");
            fault.afterLinks = links -> {
                assertThat(links).filteredOn(link -> link.sourceId().equals(OWNER))
                        .extracting(Link::type, Link::targetId)
                        .containsExactlyInAnyOrder(tuple("reads", NEW_KEY), tuple("writes", ORDERS));
                throw abort(OWNER, FRAGMENT, "cancelled");
            };

            var failed = index.service.indexProject(project);

            assertAbort(failed, initial.generationId(), OWNER, FRAGMENT, "cancelled");
            index.assertRetained(prior);
            assertThat(index.observe(List.of(OWNER), TABLES)).isEqualTo(priorFacts);
            index.assertColdHits(initial.generationId(), Set.of(OWNER, ORDERS, OLD_KEY), Set.of(NEW_KEY, SYNTHETIC));
            assertFacts(index, OLD_KEY, NEW_KEY, FRAGMENT, 2, "BEFORE", XML);

            fault.afterLinks = links -> {};
            var refreshed = index.publish();

            assertThat(refreshed.generationId()).isNotEqualTo(initial.generationId());
            assertThat(Files.readAllBytes(project.resolve(XML))).isEqualTo(unchangedMapper);
            assertFacts(index, NEW_KEY, OLD_KEY, FRAGMENT, 2, "BEFORE", XML);
            index.assertColdHits(refreshed.generationId(), Set.of(OWNER, ORDERS, NEW_KEY), Set.of(OLD_KEY, SYNTHETIC));
            index.assertFreshParity(oracle, List.of(OWNER), TABLES, XML, FRAGMENT);
        }
    }

    @Test
    void annotationKeySqlConstantEditWithdrawsOnlyTheOldKeyTable() throws Exception {
        write(project, MAPPER, """
                package demo;
                import org.apache.ibatis.annotations.Insert;
                import org.apache.ibatis.annotations.SelectKey;
                interface Orders {
                    @Insert("INSERT INTO orders (id) VALUES (#{id})")
                    @SelectKey(statement = KeySql.READ, keyProperty = "id", before = true, resultType = Long.class)
                    int create();
                }
                """);
        writeKeySql("old_keys");
        try (var index = new MyBatisPublication420Fixture(project, new MyBatisRetrievalPlugin())) {
            var prior = index.publish();
            var writeBefore = assertFacts(index, OLD_KEY, NEW_KEY, SQL, 3, "BEFORE", MAPPER);
            var beforeMapper = Files.readAllBytes(project.resolve(MAPPER));
            var oldSourceHash = index.cache().entries().get(SQL).contentHash();
            writeKeySql("new_keys");

            var refreshed = index.publish();

            assertThat(refreshed.generationId()).isNotEqualTo(prior.generationId());
            assertThat(Files.readAllBytes(project.resolve(MAPPER))).isEqualTo(beforeMapper);
            assertThat(index.cache().entries().get(SQL).contentHash()).isNotEqualTo(oldSourceHash);
            assertThat(index.cache().committedContentFingerprints()).containsKeys(OWNER, ORDERS, NEW_KEY)
                    .doesNotContainKey(OLD_KEY);
            var writeAfter = assertFacts(index, NEW_KEY, OLD_KEY, SQL, 3, "BEFORE", MAPPER);
            assertThat(writeAfter.id()).isEqualTo(writeBefore.id());
            assertThat(writeAfter.evidence()).isEqualTo(writeBefore.evidence());
            assertThat(writeAfter.fields()).isEqualTo(writeBefore.fields());
            index.assertFreshParity(oracle, List.of(OWNER), TABLES, MAPPER, SQL);
            index.assertNoEdit(List.of(OWNER), TABLES);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void externalKeySelectorCanWithdrawEitherTheNamedOrDefaultDependency(boolean initiallyNamed) throws Exception {
        write(project, MAPPER, """
                package demo;
                import org.apache.ibatis.annotations.Insert;
                import org.apache.ibatis.annotations.SelectKey;
                interface Orders {
                    @Insert("INSERT INTO orders (id) VALUES (#{id})")
                    @SelectKey(statement = "SELECT next_id FROM old_keys", keyProperty = "id",
                               before = true, resultType = Long.class, databaseId = KeyDb.ID)
                    @SelectKey(statement = "SELECT next_id FROM new_keys", keyProperty = "id",
                               before = false, resultType = Long.class)
                    int create();
                }
                """);
        writeProfile("reporting");
        writeSelector(initiallyNamed ? "reporting" : "archive");
        try (var index = new MyBatisPublication420Fixture(project, new MyBatisRetrievalPlugin())) {
            var prior = index.publish();
            var before = index.cache().entries().get(SELECTOR).contentHash();
            var keyBefore = initiallyNamed ? OLD_KEY : NEW_KEY;
            var keyAfter = initiallyNamed ? NEW_KEY : OLD_KEY;
            assertFacts(index, keyBefore, keyAfter, MAPPER, initiallyNamed ? 6 : 8,
                    initiallyNamed ? "BEFORE" : "AFTER", MAPPER);
            assertSelectorWitness(index, keyBefore);
            var mapperBytes = Files.readAllBytes(project.resolve(MAPPER));
            var profileBytes = Files.readAllBytes(project.resolve(PROFILE));

            writeSelector(initiallyNamed ? "archive" : "reporting");
            var refreshed = index.publish();

            assertThat(refreshed.generationId()).isNotEqualTo(prior.generationId());
            assertThat(Files.readAllBytes(project.resolve(MAPPER))).isEqualTo(mapperBytes);
            assertThat(Files.readAllBytes(project.resolve(PROFILE))).isEqualTo(profileBytes);
            assertThat(index.cache().entries().get(SELECTOR).contentHash()).isNotEqualTo(before);
            assertThat(refreshed.diagnostics()).anySatisfy(d -> {
                assertThat(d.code()).isEqualTo("index.incremental_fallback");
                assertThat(d.details()).containsEntry("reason", "artifact_rebind");
            });
            assertFacts(index, keyAfter, keyBefore, MAPPER, initiallyNamed ? 8 : 6,
                    initiallyNamed ? "AFTER" : "BEFORE", MAPPER);
            assertSelectorWitness(index, keyAfter);
            assertThat(index.graph().linksTo(keyBefore)).isEmpty();
            index.assertFreshParity(oracle, List.of(OWNER), TABLES, MAPPER, SELECTOR, PROFILE);
        }
    }

    @Test
    void profileOnlyDatabaseChangeReplacesTheWinningKeyAndKeepsTheWrite() throws Exception {
        write(project, XML, """
                <mapper namespace="demo.Orders">
                  <insert id="create">
                    <selectKey keyProperty="id" resultType="long" order="BEFORE" databaseId="reporting">SELECT next_id FROM old_keys</selectKey>
                    <selectKey keyProperty="id" resultType="long">SELECT next_id FROM new_keys</selectKey>
                    INSERT INTO orders (id) VALUES (#{id})
                  </insert>
                </mapper>
                """);
        writeProfile("reporting");
        try (var index = new MyBatisPublication420Fixture(project, new MyBatisRetrievalPlugin())) {
            var prior = index.publish();
            var writeBefore = assertFacts(index, OLD_KEY, NEW_KEY, XML, 3, "BEFORE", XML);
            var oldProfileHash = index.cache().header().profileInputHash();
            var mapperHash = index.cache().entries().get(XML).contentHash();
            var mapperBytes = Files.readAllBytes(project.resolve(XML));

            writeProfile("archive");
            var refreshed = index.publish();

            assertThat(refreshed.generationId()).isNotEqualTo(prior.generationId());
            assertThat(index.cache().header().profileInputHash()).isNotEqualTo(oldProfileHash);
            assertThat(refreshed.diagnostics()).anySatisfy(d -> {
                assertThat(d.code()).isEqualTo("index.incremental_fallback");
                assertThat(d.details()).containsEntry("reason", "profile_input_changed");
            });
            assertThat(index.cache().entries().get(XML).contentHash()).isEqualTo(mapperHash);
            assertThat(Files.readAllBytes(project.resolve(XML))).isEqualTo(mapperBytes);
            assertThat(assertFacts(index, NEW_KEY, OLD_KEY, XML, 4, "AFTER", XML).id()).isEqualTo(writeBefore.id());
            index.assertColdHits(refreshed.generationId(), Set.of(OWNER, ORDERS, NEW_KEY), Set.of(OLD_KEY, SYNTHETIC));
            index.assertFreshParity(oracle, List.of(OWNER), TABLES, XML, PROFILE);
        }
    }

    @Test
    void ordinaryRefusalPreservesKeyAndRetryWithdrawsOnlyMyBatisEvidenceFromDdlTable() throws Exception {
        write(project, XML, """
                <mapper namespace="demo.Orders">
                  <insert id="create">
                    <selectKey keyProperty="id" resultType="long">
                      SELECT next_id FROM <include refid="demo.Keys.source"/>
                    </selectKey>
                    INSERT INTO orders (id) VALUES (#{id})
                  </insert>
                </mapper>
                """);
        write(project, SCHEMA, "CREATE TABLE old_keys (next_id BIGINT);");
        writeKeyFragment("old_keys");
        var fault = new MyBatisPublication420Fixture.FaultPlugin();
        try (var index = new MyBatisPublication420Fixture(project, fault, new SqlSchemaRetrievalPlugin())) {
            String prior = index.publish().generationId();
            assertFacts(index, OLD_KEY, NEW_KEY, FRAGMENT, 2, "AFTER", XML);
            assertThat(index.graph().artifact(OLD_KEY).orElseThrow().evidence()).extracting(Evidence::sourcePath)
                    .containsExactlyInAnyOrder(FRAGMENT, SCHEMA);
            var before = index.stores();
            var facts = index.observe(List.of(OWNER), TABLES);
            var ddlHash = index.cache().entries().get(SCHEMA).contentHash();
            writeKeyFragment("new_keys");
            fault.afterArtifacts = artifacts -> {
                assertThat(artifacts).extracting(Artifact::id).contains(NEW_KEY).doesNotContain(OLD_KEY);
                throw new IllegalStateException("controlled MyBatis extraction refusal");
            };

            var failed = index.service.indexProject(project);

            MyBatisPublication420Fixture.assertFailedOnPrior(failed, prior);
            assertThat(failed.diagnostics()).filteredOn(d -> d.code().equals("index.artifact_extraction_refused"))
                    .singleElement().satisfies(d -> assertThat(d.details()).isEqualTo(
                            Map.of("priorGenerationId", prior, "pluginId", "mybatis")));
            assertThat(failed.diagnostics()).extracting(Diagnostic::code).doesNotContain(
                    "index.shrink_refused", "index.artifact_extraction_incomplete", "mybatis.sql_analysis_aborted");
            index.assertRetained(before);
            assertThat(index.observe(List.of(OWNER), TABLES)).isEqualTo(facts);
            index.assertExactHits(Set.of(OWNER, ORDERS, OLD_KEY), Set.of(NEW_KEY, SYNTHETIC));

            fault.afterArtifacts = artifacts -> {};
            var refreshed = index.publish();

            assertThat(refreshed.generationId()).isNotEqualTo(prior);
            assertThat(index.cache().entries().get(SCHEMA).contentHash()).isEqualTo(ddlHash);
            assertThat(index.graph().linksFrom(OWNER)).extracting(Link::targetId, Link::type)
                    .containsExactlyInAnyOrder(tuple(ORDERS, "writes"), tuple(NEW_KEY, "reads"));
            assertThat(index.graph().linksTo(OLD_KEY)).extracting(Link::sourceId).doesNotContain(OWNER);
            assertThat(index.graph().artifact(OLD_KEY).orElseThrow().evidence())
                    .extracting(Evidence::producer, Evidence::sourcePath).containsExactly(tuple("sql-schema", SCHEMA));
            assertThat(index.lucene.getById(OLD_KEY).orElseThrow().evidence())
                    .extracting(Evidence::sourcePath).containsExactly(SCHEMA);
            index.assertExactHits(Set.of(OWNER, ORDERS, OLD_KEY, NEW_KEY), Set.of(SYNTHETIC));

            for (String path : List.of(XML, FRAGMENT, SCHEMA)) {
                write(oracle, path, Files.readString(project.resolve(path)));
            }
            try (var fresh = new MyBatisPublication420Fixture(oracle, new MyBatisRetrievalPlugin(),
                    new SqlSchemaRetrievalPlugin())) {
                fresh.publish();
                assertThat(index.observe(List.of(OWNER), TABLES)).isEqualTo(fresh.observe(List.of(OWNER), TABLES));
            }
        }
    }

    @Test
    void priorAnalyzerVersionCannotReuseItsAttestedMainOnlyGeneration() throws Exception {
        write(project, XML, """
                <mapper namespace="demo.Orders">
                  <insert id="create">
                    <selectKey keyProperty="id" resultType="long">SELECT next_id FROM old_keys</selectKey>
                    INSERT INTO orders (id) VALUES (#{id})
                  </insert>
                </mapper>
                """);
        var bytes = Files.readAllBytes(project.resolve(XML));
        var legacy = new PreviousAnalyzer();
        var current = new MyBatisRetrievalPlugin();
        var priorProbe = probe(legacy);
        var currentProbe = probe(current);
        String priorGeneration;
        try (var old = new MyBatisPublication420Fixture(project, legacy)) {
            var prior = old.publish();
            priorGeneration = prior.generationId();
            assertThat(prior.pluginStatuses()).filteredOn(status -> status.pluginId().equals("mybatis"))
                    .extracting(PluginStatus::version).containsExactly("0.2.1");
            assertThat(GenerationPublication.inspect(project).reusable()).isTrue();
            assertThat(priorProbe.eligibleReuseGeneration(project)).contains(priorGeneration);
            assertThat(old.graph().linksFrom(OWNER)).extracting(Link::type, Link::targetId)
                    .containsExactly(tuple("writes", ORDERS));
            assertThat(old.graph().artifact(MAPPER_ID).orElseThrow().fields())
                    .containsEntry("tables", List.of("orders"));
            old.assertExactHits(Set.of(OWNER, ORDERS), Set.of(OLD_KEY, NEW_KEY, SYNTHETIC));
            assertThat(currentProbe.eligibleReuseGeneration(project)).as("current analyzer cannot reuse 0.2.1")
                    .isEmpty();
        }

        try (var next = new MyBatisPublication420Fixture(project, current)) {
            var refreshed = next.publish();

            assertThat(refreshed.generationId()).isNotEqualTo(priorGeneration);
            assertThat(refreshed.pluginStatuses()).filteredOn(status -> status.pluginId().equals("mybatis"))
                    .extracting(PluginStatus::version).containsExactly(current.descriptor().version());
            assertThat(currentProbe.eligibleReuseGeneration(project)).contains(refreshed.generationId());
            assertThat(priorProbe.eligibleReuseGeneration(project)).isEmpty();
            assertThat(Files.readAllBytes(project.resolve(XML))).isEqualTo(bytes);
            assertThat(refreshed.diagnostics()).extracting(Diagnostic::code).doesNotContain("index.incremental_noop");
            assertFacts(next, OLD_KEY, NEW_KEY, XML, 3, "AFTER", XML);
            assertThat(next.graph().artifact(MAPPER_ID).orElseThrow().fields())
                    .containsEntry("tables", List.of("old_keys", "orders"));
            next.assertFreshParity(oracle, List.of(OWNER), TABLES, XML);
        }
    }

    private static Link assertFacts(MyBatisPublication420Fixture index, String key, String absent, String keySource,
            int keyLine, String order, String mainSource) {
        var graph = index.graph();
        assertThat(graph.artifacts()).filteredOn(a -> a.kind().equals("mybatis.statement"))
                .extracting(Artifact::id).containsExactly(OWNER);
        var statement = graph.artifact(OWNER).orElseThrow();
        assertThat(statement.evidence()).extracting(Evidence::sourcePath).containsExactly(mainSource);
        assertThat(((Map<?, ?>) statement.fields().get(ANALYSIS)).get("coverage")).isEqualTo("COMPLETE");
        assertThat(graph.linksFrom(OWNER)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactlyInAnyOrder(tuple("writes", ORDERS, Confidence.INFERRED),
                        tuple("reads", key, Confidence.INFERRED));
        assertThat(graph.artifact(absent)).isEmpty();
        assertThat(graph.artifact(SYNTHETIC)).isEmpty();
        index.assertExactHits(Set.of(OWNER, ORDERS, key), Set.of(absent, SYNTHETIC));

        var read = findLink(graph, key);
        assertThat(read.evidence()).extracting(Evidence::sourcePath, Evidence::lineStart, Evidence::lineEnd,
                        Evidence::confidence)
                .containsExactly(tuple(keySource, keyLine, keyLine, Confidence.INFERRED));
        var support = (List<?>) ((Map<?, ?>) read.fields().get(ANALYSIS)).get("support");
        assertThat(support).singleElement().satisfies(value ->
                assertThat(((Map<?, ?>) value).get("keyOrder")).isEqualTo(order));
        var write = findLink(graph, ORDERS);
        assertThat(write.evidence()).extracting(Evidence::sourcePath).containsExactly(mainSource);
        var writeSupport = (List<?>) ((Map<?, ?>) write.fields().get(ANALYSIS)).get("support");
        assertThat(writeSupport).singleElement().satisfies(value ->
                assertThat(((Map<?, ?>) value).containsKey("keyOrder")).isFalse());
        return write;
    }

    private static Link findLink(GraphSnapshot graph, String target) {
        return StreamSupport.stream(graph.linksFrom(OWNER).spliterator(), false)
                .filter(link -> link.targetId().equals(target)).findFirst().orElseThrow();
    }

    private static void assertSelectorWitness(MyBatisPublication420Fixture index, String target) {
        var metadata = (Map<?, ?>) findLink(index.graph(), target).fields().get(ANALYSIS);
        assertThat(metadata.get("sourceInputs")).isEqualTo(List.of(SELECTOR));
    }

    private static ManifestFreshnessProbe probe(RetrievalPlugin plugin) {
        return RetrievalRuntimeFactory.withPlugins(List.of(plugin, new JavaSourceRetrievalPlugin()))
                .indexFreshnessProbe();
    }

    private void writeKeyFragment(String tableName) throws IOException {
        write(project, FRAGMENT, """
                <mapper namespace="demo.Keys">
                  <sql id="source">%s</sql>
                </mapper>
                """.formatted(tableName));
    }

    private void writeKeySql(String tableName) throws IOException {
        write(project, SQL, """
                package demo;
                interface KeySql {
                    String READ = "SELECT next_id FROM %s";
                }
                """.formatted(tableName));
    }

    private void writeSelector(String selector) throws IOException {
        write(project, SELECTOR, """
                package demo;
                interface KeyDb { String ID = "%s"; }
                """.formatted(selector));
    }

    private void writeProfile(String selector) throws IOException {
        write(project, PROFILE, """
                pluginSettings:
                  mybatis:
                    databaseId: %s
                """.formatted(selector));
    }

    /** Seed the prior main-only index on the same mapper bytes. */
    private static final class PreviousAnalyzer extends MyBatisRetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            var d = super.descriptor();
            return new PluginDescriptor(d.id(), "0.2.1", d.required(), d.optional(), d.artifactKinds(), d.linkTypes(),
                    d.diagnostics(), d.integrations(), d.tools(), d.documentation(), d.surfaces(), d.workflows(),
                    d.playbooks(), d.capabilities(), d.configSchema(), d.edgeTypeDeclarations(),
                    d.structuralAttributes());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            var delegate = super.artifactExtractors().getFirst();
            return List.of((root, context) -> delegate.extract(root, context).stream()
                    .filter(a -> !a.id().equals(OLD_KEY)).map(PreviousAnalyzer::mainOnly).toList());
        }

        @Override
        public List<LinkExtractor> linkExtractors() {
            var delegates = super.linkExtractors();
            return List.of(context -> delegates.getFirst().extract(context).stream()
                    .filter(link -> !link.targetId().equals(OLD_KEY)).toList(), delegates.getLast());
        }

        private static Artifact mainOnly(Artifact a) {
            if (!Set.of(OWNER, MAPPER_ID).contains(a.id())) {
                return a;
            }
            var fields = new LinkedHashMap<>(a.fields());
            fields.put("tables", List.of("orders"));
            if (a.id().equals(OWNER)) {
                var analysis = new LinkedHashMap<Object, Object>((Map<?, ?>) fields.get(ANALYSIS));
                var dependencies = (List<?>) analysis.get("dependencies");
                analysis.put("dependencies", dependencies.stream()
                        .filter(entry -> !OLD_KEY.equals(((Map<?, ?>) entry).get("targetId"))).toList());
                fields.put(ANALYSIS, analysis);
            }
            return new Artifact(a.id(), a.kind(), a.module(), a.name(), a.qualifiedName(), a.summary(),
                    a.searchableText(), a.sourceLocation(), fields, a.producer(), a.generationId(), a.evidence());
        }
    }
}
