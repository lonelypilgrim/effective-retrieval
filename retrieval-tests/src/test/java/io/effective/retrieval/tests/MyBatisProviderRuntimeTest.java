package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import io.effective.retrieval.core.runtime.index.ChangeDetector;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.GenerationShrinkGuard;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginRunStatus;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import io.effective.retrieval.tests.MyBatisPublication420Fixture.ArtifactFact;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static io.effective.retrieval.tests.MyBatisPublication420Fixture.ANALYSIS;
import static io.effective.retrieval.tests.MyBatisPublication420Fixture.assertFailedOnPrior;
import static io.effective.retrieval.tests.MyBatisPublication420Fixture.table;
import static io.effective.retrieval.tests.MyBatisPublication420Fixture.write;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisProviderRuntimeTest {
    private static final String MAPPER = "src/main/java/demo/Orders.java";
    private static final String PROVIDER = "src/main/java/demo/OrderProvider.java";
    private static final String SQL = "src/main/java/demo/SqlText.java";
    private static final String SELECTOR = "src/main/java/demo/ProviderMethod.java";
    private static final String SCOPE = "src/main/java/demo/Scope.java";
    private static final String FAMILY_A = "src/main/java/demo/FamilyA.java";
    private static final String FAMILY_B = "src/main/java/demo/FamilyB.java";
    private static final String DUPLICATE = "src/main/java/duplicate/OrderProvider.java";
    private static final String PROFILE = "retrieval-profile.yml";
    private static final String STATEMENT = "mybatis.statement:demo.Orders.find";
    private static final String PROVIDER_CLASS = "java.class:demo.OrderProvider";
    private static final String OLD = table("OLD_ORDERS");
    private static final String NEXT = table("NEW_ORDERS");
    private static final List<String> STATEMENTS = List.of(STATEMENT);
    private static final Set<String> TABLES = Set.of(OLD, NEXT);

    @TempDir Path project;
    @TempDir Path oracle;

    @Test
    void providerBodyOnlyEditRebindsExternalSqlWithoutEditingTheEvidenceFile() throws Exception {
        writeMapper("\"find\"");
        writeProvider("SqlText.PREVIOUS");
        writeSql("old_orders", "new_orders");
        try (var index = new MyBatisPublication420Fixture(project, new MyBatisRetrievalPlugin())) {
            var prior = index.publish();
            assertCompleteRead(index, OLD, NEXT, "old_orders", "find", SQL, 3, PROVIDER);
            var mapperBytes = Files.readAllBytes(project.resolve(MAPPER));
            var sqlBytes = Files.readAllBytes(project.resolve(SQL));
            var providerHash = index.cache().entries().get(PROVIDER).contentHash();

            writeProvider("SqlText.CURRENT");
            var refreshed = index.publish();

            assertThat(refreshed.generationId()).isNotEqualTo(prior.generationId());
            assertThat(Files.readAllBytes(project.resolve(MAPPER))).isEqualTo(mapperBytes);
            assertThat(Files.readAllBytes(project.resolve(SQL))).isEqualTo(sqlBytes);
            assertThat(index.cache().entries().get(PROVIDER).contentHash()).isNotEqualTo(providerHash);
            assertFallbackReason(refreshed, "artifact_rebind");
            assertCompleteRead(index, NEXT, OLD, "new_orders", "find", SQL, 4, PROVIDER);
            index.assertColdHits(refreshed.generationId(), Set.of(STATEMENT, NEXT), Set.of(OLD));
            index.assertFreshParity(oracle, STATEMENTS, TABLES, MAPPER, PROVIDER, SQL);
        }
    }

    @Test
    void verifiedProviderBodyEditPublishesTheLossOfTheOnlyTable() throws Exception {
        writeMapper("\"find\"");
        writeProvider("SqlText.PREVIOUS");
        writeSql("old_orders", "new_orders");
        try (var index = new MyBatisOnlyIndex(project)) {
            var prior = index.coordinator.index(project);
            assertThat(prior.artifactCount()).isEqualTo(2);
            assertThat(prior.kindCounts()).isEqualTo(Map.of("mybatis.statement", 1, "db.table", 1));
            assertThat(index.graph().linksFrom(STATEMENT)).singleElement().satisfies(link -> {
                assertThat(link.targetId()).isEqualTo(OLD);
                assertThat(link.type()).isEqualTo("reads");
                assertThat(link.evidence()).extracting(Evidence::sourcePath).containsExactly(SQL);
            });
            assertThat(index.graph().artifact(OLD).orElseThrow().sourceLocation()).isEqualTo(SQL);
            index.assertExact(Set.of(STATEMENT, OLD), Set.of(NEXT), prior.generationId());
            var priorCache = FileFactCache.load(index.workspace()).orElseThrow();
            assertThat(priorCache.entries().get(PROVIDER).artifactIds()).isEmpty();
            assertThat(priorCache.entries().get(SQL).artifactIds()).containsExactly(OLD);

            writeProvider("\"SELECT 1\"");
            var changes = ChangeDetector.detect(project, FileSelector.acceptAll(), path -> false, priorCache.entries());
            assertThat(changes.modified()).containsExactly(PROVIDER);
            assertThat(changes.unchanged()).containsExactlyInAnyOrder(MAPPER, SQL);
            assertThat(changes.added()).isEmpty();
            assertThat(changes.deleted()).isEmpty();
            var refreshed = index.coordinator.index(project);

            assertThat(refreshed.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain("index.shrink_refused", "mybatis.dynamic_sql_unresolved");
            assertThat(refreshed.generationId()).isNotEqualTo(prior.generationId());
            assertThat(refreshed.artifactCount()).isEqualTo(1);
            assertThat(refreshed.kindCounts()).isEqualTo(Map.of("mybatis.statement", 1));
            assertFallbackReason(refreshed, "no_skip_benefit");
            assertThat(GenerationPublication.inspect(project).reusable()).isTrue();
            var graph = index.graph();
            var statement = graph.artifact(STATEMENT).orElseThrow();
            assertThat(graph.artifacts()).extracting(Artifact::id).containsExactly(STATEMENT);
            assertThat(graph.linkCount()).isZero();
            assertThat(statement.fields()).containsEntry("sql", "SELECT 1").containsEntry("tables", List.of());
            assertThat(analysis(statement)).containsEntry("coverage", "COMPLETE")
                    .containsEntry("reasonCodes", List.of()).containsEntry("dependencies", List.of());
            var exact = index.assertExact(Set.of(STATEMENT), TABLES, refreshed.generationId());

            for (String path : List.of(MAPPER, PROVIDER, SQL)) {
                write(oracle, path, Files.readString(project.resolve(path)));
            }
            try (var fresh = new MyBatisOnlyIndex(oracle)) {
                var candidate = fresh.coordinator.index(oracle);
                assertThat(candidate.kindCounts()).isEqualTo(refreshed.kindCounts());
                assertThat(fresh.graph().artifacts()).extracting(ArtifactFact::from).containsExactly(ArtifactFact.from(statement));
                assertThat(fresh.graph().linkCount()).isZero();
                var freshExact = fresh.assertExact(Set.of(STATEMENT), TABLES, candidate.generationId());
                assertThat(ArtifactFact.from(exact.get(STATEMENT))).isEqualTo(ArtifactFact.from(freshExact.get(STATEMENT)));
            }
        }
    }

    @Test
    void externalSqlConstantEditWithdrawsOnlyThePreviousProviderTable() throws Exception {
        writeMapper("\"find\"");
        writeProvider("SqlText.PREVIOUS");
        writeSql("old_orders", "unused_orders");
        try (var index = new MyBatisPublication420Fixture(project, new MyBatisRetrievalPlugin())) {
            var prior = index.publish();
            assertCompleteRead(index, OLD, NEXT, "old_orders", "find", SQL, 3, PROVIDER);
            var mapperHash = index.cache().entries().get(MAPPER).contentHash();
            var providerHash = index.cache().entries().get(PROVIDER).contentHash();
            var sqlHash = index.cache().entries().get(SQL).contentHash();

            writeSql("new_orders", "unused_orders");
            var refreshed = index.publish();

            assertThat(refreshed.generationId()).isNotEqualTo(prior.generationId());
            assertThat(index.cache().entries().get(MAPPER).contentHash()).isEqualTo(mapperHash);
            assertThat(index.cache().entries().get(PROVIDER).contentHash()).isEqualTo(providerHash);
            assertThat(index.cache().entries().get(SQL).contentHash()).isNotEqualTo(sqlHash);
            assertThat(index.cache().committedContentFingerprints()).containsKeys(STATEMENT, NEXT)
                    .doesNotContainKey(OLD);
            assertCompleteRead(index, NEXT, OLD, "new_orders", "find", SQL, 3, PROVIDER);
            index.assertFreshParity(oracle, STATEMENTS, TABLES, MAPPER, PROVIDER, SQL);
            index.assertNoEdit(STATEMENTS, TABLES);
        }
    }

    @Test
    void externalMethodSelectorRetargetsWithoutChangingEitherSqlBody() throws Exception {
        writeMapper("ProviderMethod.NAME");
        writeProvider("SqlText.PREVIOUS");
        writeSql("old_orders", "new_orders");
        writeSelector("find");
        try (var index = new MyBatisPublication420Fixture(project, new MyBatisRetrievalPlugin())) {
            var prior = index.publish();
            assertCompleteRead(index, OLD, NEXT, "old_orders", "find", SQL, 3, PROVIDER, SELECTOR);
            var mapperHash = index.cache().entries().get(MAPPER).contentHash();
            var providerHash = index.cache().entries().get(PROVIDER).contentHash();
            var sqlHash = index.cache().entries().get(SQL).contentHash();

            writeSelector("alternate");
            var refreshed = index.publish();

            assertThat(refreshed.generationId()).isNotEqualTo(prior.generationId());
            assertThat(index.cache().entries().get(MAPPER).contentHash()).isEqualTo(mapperHash);
            assertThat(index.cache().entries().get(PROVIDER).contentHash()).isEqualTo(providerHash);
            assertThat(index.cache().entries().get(SQL).contentHash()).isEqualTo(sqlHash);
            assertFallbackReason(refreshed, "artifact_rebind");
            assertCompleteRead(index, NEXT, OLD, "new_orders", "alternate", SQL, 4, PROVIDER, SELECTOR);
            index.assertColdHits(refreshed.generationId(), Set.of(STATEMENT, NEXT), Set.of(OLD));
            index.assertFreshParity(oracle, STATEMENTS, TABLES, MAPPER, PROVIDER, SQL, SELECTOR);
        }
    }

    @Test
    void inheritedProviderTypeRetargetsWhenOnlyItsIntermediateScopeChanges() throws Exception {
        write(project, MAPPER, """
                package demo;
                import org.apache.ibatis.annotations.SelectProvider;
                interface Orders extends Scope {
                    @SelectProvider(type = Sql.class, method = "find")
                    int find();
                }
                """);
        writeProviderFamily(FAMILY_A, "FamilyA", "PREVIOUS");
        writeProviderFamily(FAMILY_B, "FamilyB", "CURRENT");
        write(project, SCOPE, "package demo; interface Scope extends FamilyA {}");
        writeSql("old_orders", "new_orders");
        try (var index = new MyBatisPublication420Fixture(project, new MyBatisRetrievalPlugin())) {
            var prior = index.publish();
            assertCompleteRead(index, OLD, NEXT, "old_orders", "find", SQL, 3, FAMILY_A, SCOPE);
            assertThat(analysis(index.graph().artifact(STATEMENT).orElseThrow()))
                    .containsEntry("providerType", "demo.FamilyA.Sql");
            var entries = index.cache().entries();

            write(project, SCOPE, "package demo; interface Scope extends FamilyB {}");
            var changes = ChangeDetector.detect(project, FileSelector.acceptAll(), path -> false, entries);
            assertThat(changes.modified()).containsExactly(SCOPE);
            assertThat(changes.unchanged()).contains(MAPPER, FAMILY_A, FAMILY_B, SQL);
            var refreshed = index.publish();

            assertThat(refreshed.generationId()).isNotEqualTo(prior.generationId());
            assertFallbackReason(refreshed, "artifact_rebind");
            assertCompleteRead(index, NEXT, OLD, "new_orders", "find", SQL, 4, FAMILY_B, SCOPE);
            assertThat(analysis(index.graph().artifact(STATEMENT).orElseThrow()))
                    .containsEntry("providerType", "demo.FamilyB.Sql");
            index.assertFreshParity(oracle, STATEMENTS, TABLES, MAPPER, SCOPE, FAMILY_A, FAMILY_B, SQL);
        }
    }

    @Test
    void explicitMyBatisScopeExclusionPublishesTheLossAndPreservesJavaSource() throws Exception {
        writeMapper("\"find\"");
        writeProvider("SqlText.PREVIOUS");
        writeSql("old_orders", "new_orders");
        try (var index = new MyBatisPublication420Fixture(project, new MyBatisRetrievalPlugin())) {
            var prior = index.publish();
            assertCompleteRead(index, OLD, NEXT, "old_orders", "find", SQL, 3, PROVIDER);
            var javaFact = index.observe(List.of(PROVIDER_CLASS), Set.of());
            index.assertExactHits(Set.of(PROVIDER_CLASS), Set.of());
            var providerHash = index.cache().entries().get(PROVIDER).contentHash();
            var oldProfileHash = index.cache().header().profileInputHash();

            write(project, PROFILE, """
                    pluginSettings:
                      mybatis:
                        exclude: ["%s"]
                    """.formatted(PROVIDER));
            var refreshed = index.publish();

            assertThat(refreshed.generationId()).isNotEqualTo(prior.generationId());
            assertThat(refreshed.artifactCount()).isEqualTo(prior.artifactCount() - 1);
            assertThat(index.cache().entries().get(PROVIDER).contentHash()).isEqualTo(providerHash);
            assertThat(index.cache().header().profileInputHash()).isNotEqualTo(oldProfileHash);
            assertFallbackReason(refreshed, "profile_input_changed");
            assertThat(refreshed.diagnostics()).filteredOn(d -> d.code().equals("profile.plugin_files_excluded"))
                    .singleElement().satisfies(d -> assertThat(d.details()).containsEntry("pluginId", "mybatis"));
            assertUnresolved(index.graph(), refreshed);
            assertThat(index.observe(List.of(PROVIDER_CLASS), Set.of())).isEqualTo(javaFact);
            index.assertExactHits(Set.of(STATEMENT, PROVIDER_CLASS), TABLES);
            index.assertColdHits(refreshed.generationId(), Set.of(STATEMENT, PROVIDER_CLASS), TABLES);
            index.assertFreshParity(oracle, List.of(STATEMENT, PROVIDER_CLASS), TABLES,
                    MAPPER, PROVIDER, SQL, PROFILE);
        }
    }

    @ParameterizedTest
    @EnumSource(UnprovedChange.class)
    void unresolvedProviderEditRetainsThePriorGenerationWhenTheOnlyLostTableHasNoAttribution(
            UnprovedChange edit) throws Exception {
        writeMapper("\"find\"");
        writeProvider("SqlText.PREVIOUS");
        writeSql("old_orders", "new_orders");
        try (var index = new MyBatisOnlyIndex(project)) {
            var prior = index.coordinator.index(project);
            assertThat(prior.kindCounts()).isEqualTo(Map.of("mybatis.statement", 1, "db.table", 1));
            assertThat(prior.pluginStatuses()).extracting(PluginStatus::pluginId, PluginStatus::runStatus)
                    .containsExactly(tuple("mybatis", PluginRunStatus.COMPLETED));
            assertCompleteRead(index.graph(), OLD, NEXT, "old_orders", "find", SQL, 3, PROVIDER);
            var priorExact = index.assertExact(Set.of(STATEMENT, OLD), Set.of(NEXT), prior.generationId());
            var priorCache = FileFactCache.load(index.workspace()).orElseThrow();
            assertThat(priorCache.entries().get(PROVIDER).artifactIds()).isEmpty();
            assertThat(priorCache.entries().get(SQL).artifactIds()).containsExactly(OLD);
            var priorManifestBytes = Files.readAllBytes(IndexingCoordinator.manifestPath(project));
            var priorGraphBytes = Files.readAllBytes(IndexingCoordinator.graphSnapshotPath(project));
            var priorCacheBytes = Files.readAllBytes(FileFactCache.cachePath(index.workspace()));
            var priorReceipt = GenerationPublication.inspect(project);

            edit.apply(project);
            var changes = ChangeDetector.detect(project, FileSelector.acceptAll(), path -> false, priorCache.entries());
            assertThat(changes.added()).containsExactlyElementsOf(edit.added);
            assertThat(changes.modified()).containsExactlyElementsOf(edit.modified);
            assertThat(changes.deleted()).containsExactlyElementsOf(edit.deleted);
            assertThat(changes.unchanged()).contains(MAPPER, SQL);
            var failed = index.service.indexProject(project);

            assertFailedOnPrior(failed, prior.generationId());
            assertThat(failed.diagnostics()).filteredOn(d -> d.code().equals("index.shrink_refused"))
                    .singleElement().satisfies(diagnostic -> {
                        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.ERROR);
                        assertThat(diagnostic.details()).isEqualTo(Map.of("priorGenerationId", prior.generationId(),
                                "priorArtifactCount", 2, "newArtifactCount", 1, "unaccounted", 1));
                    });
            assertThat(failed.diagnostics()).extracting(Diagnostic::code).doesNotContain(
                    "index.artifact_extraction_refused", "index.link_extraction_refused", "mybatis.sql_analysis_aborted");
            assertThat(Files.readAllBytes(IndexingCoordinator.manifestPath(project))).isEqualTo(priorManifestBytes);
            assertThat(Files.readAllBytes(IndexingCoordinator.graphSnapshotPath(project))).isEqualTo(priorGraphBytes);
            assertThat(Files.readAllBytes(FileFactCache.cachePath(index.workspace()))).isEqualTo(priorCacheBytes);
            var retainedReceipt = GenerationPublication.inspect(project);
            assertThat(retainedReceipt.generation()).isEqualTo(prior.generationId());
            assertThat(retainedReceipt.servingEpoch()).isEqualTo(priorReceipt.servingEpoch());
            assertThat(retainedReceipt.attributionEligible()).isTrue();
            assertThat(retainedReceipt.incomplete()).isFalse();
            assertCompleteRead(index.graph(), OLD, NEXT, "old_orders", "find", SQL, 3, PROVIDER);
            assertThat(index.assertExact(Set.of(STATEMENT, OLD), Set.of(NEXT), prior.generationId()))
                    .isEqualTo(priorExact);

            for (String path : List.of(MAPPER, PROVIDER, SQL, DUPLICATE)) {
                if (Files.exists(project.resolve(path))) {
                    write(oracle, path, Files.readString(project.resolve(path)));
                }
            }
            try (var fresh = new MyBatisOnlyIndex(oracle)) {
                var candidate = fresh.coordinator.index(oracle);
                assertThat(candidate.kindCounts()).isEqualTo(Map.of("mybatis.statement", 1));
                assertThat(candidate.pluginStatuses()).extracting(PluginStatus::pluginId, PluginStatus::runStatus)
                        .containsExactly(tuple("mybatis", PluginRunStatus.COMPLETED));
                assertThat(GenerationPublication.inspect(oracle).reusable()).isTrue();
                assertUnresolved(fresh.graph(), candidate);
                fresh.assertExact(Set.of(STATEMENT), TABLES, candidate.generationId());
                assertThat(new GenerationShrinkGuard().assess(prior, candidate.artifactCount(), changes,
                        priorCache.entries(), candidate.pluginStatuses(), false, false))
                        .isEqualTo(new GenerationShrinkGuard.ShrinkAssessment(1, 0, 1, List.of(), true));
            }
        }
    }

    @Test
    void attestedPreviousAnalyzerVersionCannotReuseProviderOpaqueGeneration() throws Exception {
        writeMapper("\"find\"");
        writeProvider("SqlText.PREVIOUS");
        writeSql("old_orders", "new_orders");
        var oldPlugin = new PreviousProviderAnalyzer();
        var currentPlugin = new MyBatisRetrievalPlugin();
        var oldProbe = RetrievalRuntimeFactory.withPlugins(List.of(oldPlugin, new JavaSourceRetrievalPlugin()))
                .indexFreshnessProbe();
        var currentProbe = RetrievalRuntimeFactory.withPlugins(List.of(currentPlugin, new JavaSourceRetrievalPlugin()))
                .indexFreshnessProbe();
        String priorGeneration;
        Map<String, String> sourceHashes;
        try (var old = new MyBatisPublication420Fixture(project, oldPlugin)) {
            var prior = old.publish();
            priorGeneration = prior.generationId();
            assertThat(prior.pluginStatuses()).filteredOn(s -> s.pluginId().equals("mybatis"))
                    .extracting(PluginStatus::version).containsExactly("0.2.2");
            assertUnresolved(old.graph(), prior);
            assertThat(analysis(old.graph().artifact(STATEMENT).orElseThrow()))
                    .containsEntry("providerType", "demo.OrderProvider").containsEntry("providerMethod", "find");
            old.assertExactHits(Set.of(STATEMENT), TABLES);
            sourceHashes = sourceHashes(old);
            assertThat(GenerationPublication.inspect(project).reusable()).isTrue();
            assertThat(oldProbe.eligibleReuseGeneration(project)).contains(priorGeneration);
            assertThat(currentProbe.eligibleReuseGeneration(project)).as("current analyzer cannot reuse 0.2.2").isEmpty();
        }

        try (var index = new MyBatisPublication420Fixture(project, currentPlugin)) {
            var refreshed = index.publish();

            assertThat(refreshed.generationId()).isNotEqualTo(priorGeneration);
            assertThat(refreshed.pluginStatuses()).filteredOn(s -> s.pluginId().equals("mybatis"))
                    .extracting(PluginStatus::version).containsExactly(currentPlugin.descriptor().version());
            assertThat(sourceHashes(index)).isEqualTo(sourceHashes);
            assertThat(currentProbe.eligibleReuseGeneration(project)).contains(refreshed.generationId());
            assertThat(oldProbe.eligibleReuseGeneration(project)).isEmpty();
            assertThat(refreshed.diagnostics()).extracting(Diagnostic::code).doesNotContain("index.incremental_noop");
            assertCompleteRead(index, OLD, NEXT, "old_orders", "find", SQL, 3, PROVIDER);
            index.assertColdHits(refreshed.generationId(), Set.of(STATEMENT, OLD), Set.of(NEXT));
            index.assertFreshParity(oracle, STATEMENTS, TABLES, MAPPER, PROVIDER, SQL);
        }
    }

    private static Map<String, String> sourceHashes(MyBatisPublication420Fixture index) {
        var entries = index.cache().entries();
        return Map.of(MAPPER, entries.get(MAPPER).contentHash(), PROVIDER, entries.get(PROVIDER).contentHash(),
                SQL, entries.get(SQL).contentHash());
    }

    private static void assertFallbackReason(IndexingManifest manifest, String reason) {
        assertThat(manifest.diagnostics()).filteredOn(d -> d.code().equals("index.incremental_fallback"))
                .singleElement().satisfies(d -> assertThat(d.details()).containsEntry("reason", reason));
    }

    private static void assertUnresolved(GraphSnapshot graph, IndexingManifest manifest) {
        var statement = graph.artifact(STATEMENT).orElseThrow();
        assertThat(statement.fields()).containsEntry("tables", List.of());
        assertThat(analysis(statement)).containsEntry("coverage", "INCOMPLETE")
                .containsEntry("reasonCodes", List.of("provider_sql_unresolved"))
                .containsEntry("dependencies", List.of());
        assertThat(graph.linksFrom(STATEMENT)).isEmpty();
        assertThat(graph.artifact(OLD)).isEmpty();
        assertThat(graph.artifact(NEXT)).isEmpty();
        assertThat(manifest.diagnostics()).filteredOn(d -> d.code().equals("mybatis.dynamic_sql_unresolved"))
                .singleElement().satisfies(diagnostic -> {
                    assertThat(diagnostic.affectedArtifactIds()).containsExactly(STATEMENT);
                    assertThat(diagnostic.sourceLocation()).isEqualTo(MAPPER);
                    assertThat(diagnostic.details()).containsEntry("reason", "provider_sql_unresolved")
                            .containsEntry("targetEmitted", false);
                });
    }

    private static void assertCompleteRead(MyBatisPublication420Fixture index, String target, String absent,
            String tableName, String method, String evidencePath, int evidenceLine, String... bindingPaths) {
        assertCompleteRead(index.graph(), target, absent, tableName, method, evidencePath, evidenceLine, bindingPaths);
        index.assertExactHits(Set.of(STATEMENT, target), Set.of(absent));
    }

    private static void assertCompleteRead(GraphSnapshot graph, String target, String absent,
            String tableName, String method, String evidencePath, int evidenceLine, String... bindingPaths) {
        var statement = graph.artifact(STATEMENT).orElseThrow();
        assertThat(statement.fields()).containsEntry("tables", List.of(tableName));
        assertThat(statement.evidence()).extracting(Evidence::sourcePath).containsExactly(MAPPER);
        assertThat(analysis(statement)).containsEntry("coverage", "COMPLETE")
                .containsEntry("reasonCodes", List.of()).containsEntry("providerMethod", method);
        assertThat(graph.linksFrom(STATEMENT)).singleElement().satisfies(link -> {
            assertThat(List.of(link.type(), link.targetId(), link.confidence()))
                    .containsExactly("reads", target, Confidence.INFERRED);
            assertThat(link.evidence()).extracting(Evidence::sourcePath, Evidence::lineStart, Evidence::lineEnd,
                    Evidence::confidence).containsExactly(tuple(evidencePath, evidenceLine, evidenceLine, Confidence.INFERRED));
            var dependency = (Map<?, ?>) link.fields().get(ANALYSIS);
            var sourceInputs = ((List<?>) dependency.get("sourceInputs")).stream().map(String.class::cast).toList();
            assertThat(sourceInputs).contains(bindingPaths);
        });
        assertThat(graph.linksTo(target)).extracting(Link::sourceId).containsExactly(STATEMENT);
        var table = graph.artifact(target).orElseThrow();
        assertThat(table.evidence()).extracting(Evidence::producer, Evidence::sourcePath, Evidence::lineStart,
                Evidence::lineEnd, Evidence::confidence)
                .containsExactly(tuple("mybatis", evidencePath, evidenceLine, evidenceLine, Confidence.INFERRED));
        assertThat(graph.artifact(absent)).isEmpty();
        assertThat(graph.linksTo(absent)).isEmpty();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> analysis(Artifact statement) {
        return (Map<String, Object>) statement.fields().get(ANALYSIS);
    }

    private void writeMapper(String method) throws IOException {
        write(project, MAPPER, """
                package demo;
                import org.apache.ibatis.annotations.SelectProvider;
                interface Orders {
                    @SelectProvider(type = demo.OrderProvider.class, method = %s)
                    int find();
                }
                """.formatted(method));
    }

    private void writeProvider(String expression) throws IOException {
        write(project, PROVIDER, """
                package demo;
                public class OrderProvider {
                    public static String find() { return %s; }
                    public static String alternate() { return SqlText.CURRENT; }
                }
                """.formatted(expression));
    }

    private void writeSql(String previous, String current) throws IOException {
        write(project, SQL, """
                package demo;
                interface SqlText {
                    String PREVIOUS = "SELECT id FROM %s";
                    String CURRENT = "SELECT id FROM %s";
                }
                """.formatted(previous, current));
    }

    private void writeSelector(String method) throws IOException {
        write(project, SELECTOR, """
                package demo;
                interface ProviderMethod { String NAME = "%s"; }
                """.formatted(method));
    }

    private void writeProviderFamily(String path, String family, String field) throws IOException {
        write(project, path, """
                package demo;
                public interface %s {
                    class Sql {
                        public static String find() { return SqlText.%s; }
                    }
                }
                """.formatted(family, field));
    }

    private enum UnprovedChange {
        DELETION(Set.of(), Set.of(), Set.of(PROVIDER)),
        OVERLOAD(Set.of(), Set.of(PROVIDER), Set.of()),
        DUPLICATE_FQN(Set.of(DUPLICATE), Set.of(), Set.of());

        private final Set<String> added;
        private final Set<String> modified;
        private final Set<String> deleted;

        UnprovedChange(Set<String> added, Set<String> modified, Set<String> deleted) {
            this.added = added;
            this.modified = modified;
            this.deleted = deleted;
        }

        private void apply(Path project) throws IOException {
            switch (this) {
                case DELETION -> Files.delete(project.resolve(PROVIDER));
                case OVERLOAD -> write(project, PROVIDER, """
                        package demo;
                        public class OrderProvider {
                            public static String find() { return SqlText.PREVIOUS; }
                            public static String find(int ignored) { return SqlText.CURRENT; }
                        }
                        """);
                case DUPLICATE_FQN -> write(project, DUPLICATE, Files.readString(project.resolve(PROVIDER)));
            }
        }
    }

    private static final class MyBatisOnlyIndex implements AutoCloseable {
        private final Path root;
        private final LuceneArtifactSearch search = new LuceneArtifactSearch();
        private final GraphSnapshotStore snapshots = new GraphSnapshotStore();
        private final IndexingCoordinator coordinator;
        private final RetrievalService service;

        private MyBatisOnlyIndex(Path root) {
            this.root = root;
            var manifests = new IndexingManifestStore();
            coordinator = new IndexingCoordinator(search, snapshots, manifests, List.of(new MyBatisRetrievalPlugin()));
            service = new RetrievalService(coordinator, search, new GraphTraversalService(), snapshots, manifests, root);
        }

        private Path workspace() {
            return IndexingCoordinator.workspacePath(root);
        }

        private GraphSnapshot graph() {
            return snapshots.load(IndexingCoordinator.graphSnapshotPath(root));
        }

        private Map<String, Artifact> assertExact(Set<String> present, Set<String> missing, String generation) {
            Map<String, Artifact> documents = new LinkedHashMap<>();
            var cold = new LuceneArtifactSearch();
            try {
                cold.load(workspace());
                assertThat(search.currentGenerationId()).contains(generation);
                assertThat(cold.currentGenerationId()).contains(generation);
                for (String id : present) {
                    var warm = search.getById(id).orElseThrow();
                    assertThat(warm.id()).isEqualTo(id);
                    assertThat(cold.getById(id)).contains(warm);
                    documents.put(id, warm);
                }
                for (String id : missing) {
                    assertThat(search.getById(id)).isEmpty();
                    assertThat(cold.getById(id)).isEmpty();
                }
            } finally {
                cold.close();
            }
            return documents;
        }

        @Override
        public void close() {
            search.close();
        }
    }

    /** Seed 0.2.2's opaque provider outcome while attesting against the unchanged inputs. */
    private static final class PreviousProviderAnalyzer extends MyBatisRetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            var d = super.descriptor();
            return new PluginDescriptor(d.id(), "0.2.2", d.required(), d.optional(), d.artifactKinds(), d.linkTypes(),
                    d.diagnostics(), d.integrations(), d.tools(), d.documentation(), d.surfaces(), d.workflows(),
                    d.playbooks(), d.capabilities(), d.configSchema(), d.edgeTypeDeclarations(), d.structuralAttributes());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            var delegate = super.artifactExtractors().getFirst();
            return List.of((root, context) -> {
                context.setPluginFileSelector(FileSelector.of(List.of(), List.of(PROVIDER)));
                return delegate.extract(root, context);
            });
        }
    }
}
