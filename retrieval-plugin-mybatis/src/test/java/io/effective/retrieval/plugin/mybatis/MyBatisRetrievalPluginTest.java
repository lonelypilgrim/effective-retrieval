package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisRetrievalPluginTest {
    @Test
    void descriptorAdvertisesOnlyImplementedRuntimeBehavior() {
        RetrievalPlugin plugin = myBatisPlugin();

        PluginDescriptor descriptor = plugin.descriptor();

        assertThat(descriptor.id()).isEqualTo("mybatis");
        // Feature 247: db.table is now produced by this plugin (the persistence sink).
        assertThat(descriptor.artifactKinds())
                .containsExactly("mybatis.statement", "mybatis.mapper", "db.table");
        // Feature 060 C4: class.implements_statement bridges java.class(DAO) →
        // mybatis.statement; closes the previously-missing chain hop.
        assertThat(descriptor.linkTypes())
                .containsExactly("reads", "writes", "class.implements_statement");
        assertThat(descriptor.diagnostics()).containsExactly(
                "mybatis.dynamic_sql_unresolved",
                "mybatis.xml_parse_failure",
                "mybatis.sql_fallback",
                "mybatis.source_unresolved",
                "mybatis.sql_analysis_aborted",
                "mybatis.class_unresolved",
                // Feature 100 FR-013: unknown-key diagnostic.
                "mybatis.unknown_setting",
                // Feature 100 FR-020: configured filePatterns matched zero files.
                "mybatis.no_roots_match");
        // Whole-project input bindings make per-file artifact replay unsafe.
        assertThat(descriptor.capabilities()).containsExactlyInAnyOrder("mybatis.mapper-model",
                io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PROJECT_INPUTS);
        assertThat(plugin.artifactExtractors()).hasSize(1);
        // Two link extractors now: the existing statement→table emitter and the
        // new java.class→statement bridge (Feature 060 C4).
        assertThat(plugin.linkExtractors()).hasSize(2);
        assertThat(plugin.roleClassifiers()).isEmpty();
    }

    @Test
    void serviceLoaderDiscoversMyBatisProviderExactlyOnce() {
        assertThat(myBatisProviders()).containsExactly("io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin");
    }

    @Test
    void extractsArtifactsAndLinksThroughPluginPath(@TempDir Path project) throws IOException {
        writeMapper(project, """
                <mapper namespace="OrderMapper">
                  <select id="selectOrder">
                    SELECT * FROM SALES.ORDERS WHERE ID = #{id}
                  </select>
                  <update id="updateOrder">
                    UPDATE SALES.ORDERS SET STATUS = #{status}
                  </update>
                </mapper>
                """);
        RetrievalPlugin plugin = myBatisPlugin();
        ArtifactExtractor artifactExtractor = plugin.artifactExtractors().getFirst();
        LinkExtractor linkExtractor = plugin.linkExtractors().getFirst();

        ExtractionContext firstContext = extractionContext(project);
        List<Artifact> firstArtifacts = artifactExtractor.extract(project, firstContext);
        List<Artifact> secondArtifacts = artifactExtractor.extract(project, extractionContext(project));
        LinkContext linkContext = linkContext(project, firstArtifacts);
        linkContext.setParseRunState(firstContext.parseRunState());
        List<Link> links = linkExtractor.extract(linkContext);

        // Feature 247: the artifact phase now also mints the db.table sink node for SALES.ORDERS.
        assertThat(firstArtifacts).extracting(Artifact::id).containsExactly(
                "mybatis.statement:OrderMapper.selectOrder",
                "mybatis.statement:OrderMapper.updateOrder",
                "mybatis.mapper:OrderMapper",
                "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
        assertThat(firstArtifacts).extracting(Artifact::id)
                .containsExactlyElementsOf(secondArtifacts.stream().map(Artifact::id).toList());
        Artifact selectOrder = artifact(firstArtifacts, "mybatis.statement:OrderMapper.selectOrder");
        Artifact updateOrder = artifact(firstArtifacts, "mybatis.statement:OrderMapper.updateOrder");
        assertStatementEvidence(selectOrder, 2, 4);
        assertStatementEvidence(updateOrder, 5, 7);
        assertThat(selectOrder.fields())
                .containsEntry("namespace", "OrderMapper")
                .containsEntry("statementId", "selectOrder")
                .containsEntry("statementKind", "select");
        assertThat(links).extracting(link -> link.sourceId() + ":" + link.type() + ":" + link.targetId())
                .containsExactlyInAnyOrder(
                        "mybatis.statement:OrderMapper.selectOrder:reads:"
                                + "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS",
                        "mybatis.statement:OrderMapper.updateOrder:writes:"
                                + "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS");
        assertThat(links).extracting(Link::type).doesNotContain("invokes");
        assertThat(links).allSatisfy(link -> {
            assertThat(link.producer()).isEqualTo("mybatis");
            assertThat(link.evidence()).singleElement().satisfies(evidence ->
                    assertThat(evidence.sourcePath()).isEqualTo("src/main/resources/mappers/OrderMapper.xml"));
        });
        assertThat(linkContext.diagnostics()).isEmpty();
    }

    @Test
    void emitsExistingDiagnosticsThroughPluginContexts(@TempDir Path project) throws IOException {
        writeMapper(project, """
                <!DOCTYPE mapper [
                  <!ENTITY xxe SYSTEM "file:///etc/passwd">
                ]>
                <mapper namespace="UnsafeMapper">
                  <select id="unsafe">SELECT * FROM &xxe;</select>
                </mapper>
                """);
        RetrievalPlugin plugin = myBatisPlugin();
        ExtractionContext extractionContext = extractionContext(project);

        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, extractionContext);

        assertThat(artifacts).isEmpty();
        assertThat(extractionContext.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("mybatis.xml_parse_failure");
            assertThat(diagnostic.producer()).isEqualTo("mybatis");
            assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/resources/mappers/OrderMapper.xml");
            assertThat(diagnostic.details()).containsEntry("reason", "unsafe_doctype")
                    .containsEntry("targetEmitted", false);
        });

        Path dynamicProject = Files.createTempDirectory(project, "dynamic");
        writeMapper(dynamicProject, """
                <mapper namespace="OrderMapper">
                  <select id="selectDynamic">
                    SELECT * FROM ${tenantTable}
                  </select>
                </mapper>
                """);
        ExtractionContext dynamicContext = extractionContext(dynamicProject);
        List<Artifact> dynamicArtifacts = plugin.artifactExtractors().getFirst()
                .extract(dynamicProject, dynamicContext);
        LinkContext linkContext = linkContext(dynamicProject, dynamicArtifacts);
        linkContext.setParseRunState(dynamicContext.parseRunState());

        assertThat(plugin.linkExtractors().getFirst().extract(linkContext)).isEmpty();
        assertThat(dynamicContext.diagnostics()).filteredOn(d -> d.code().equals("mybatis.dynamic_sql_unresolved"))
                .singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("mybatis.dynamic_sql_unresolved");
            assertThat(diagnostic.producer()).isEqualTo("mybatis");
            assertThat(diagnostic.details()).containsEntry("reason", "unknown_substitution")
                    .containsEntry("targetEmitted", false);
        });
    }

    @Test
    void noMapperProjectProducesEmptyOutputAndNoMyBatisDiagnostics(@TempDir Path project) {
        RetrievalPlugin plugin = myBatisPlugin();
        ExtractionContext extractionContext = extractionContext(project);

        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, extractionContext);
        LinkContext linkContext = linkContext(project, artifacts);
        linkContext.setParseRunState(extractionContext.parseRunState());
        List<Link> links = plugin.linkExtractors().getFirst().extract(linkContext);

        assertThat(artifacts).isEmpty();
        assertThat(links).isEmpty();
        assertThat(extractionContext.diagnostics()).isEmpty();
        assertThat(linkContext.diagnostics()).isEmpty();
    }

    private RetrievalPlugin myBatisPlugin() {
        return ServiceLoader.load(RetrievalPlugin.class)
                .stream()
                .map(ServiceLoader.Provider::get)
                .filter(plugin -> plugin.descriptor().id().equals("mybatis"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("MyBatis RetrievalPlugin provider was not discovered"));
    }

    private List<String> myBatisProviders() {
        return ServiceLoader.load(RetrievalPlugin.class)
                .stream()
                .map(ServiceLoader.Provider::type)
                .map(Class::getName)
                .filter(name -> name.contains(".mybatis."))
                .toList();
    }

    private ExtractionContext extractionContext(Path project) {
        return new ExtractionContext(profile(project), lookupNotExpected());
    }

    private LinkContext linkContext(Path project, List<Artifact> artifacts) {
        return new LinkContext(profile(project), lookupNotExpected(), artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    private ProjectProfile profile(Path project) {
        return new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(), Map.of(), "test");
    }

    private ArtifactLookup lookupNotExpected() {
        return query -> {
            throw new AssertionError("Artifact lookup was not expected for MyBatis plugin tests");
        };
    }

    private Artifact artifact(List<Artifact> artifacts, String id) {
        return artifacts.stream()
                .filter(artifact -> artifact.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing artifact " + id));
    }

    private void assertStatementEvidence(Artifact artifact, int lineStart, int lineEnd) {
        assertThat(artifact.kind()).isEqualTo("mybatis.statement");
        assertThat(artifact.producer()).isEqualTo("mybatis");
        assertThat(artifact.sourceLocation()).isEqualTo("src/main/resources/mappers/OrderMapper.xml");
        assertThat(artifact.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("mybatis");
            assertThat(evidence.sourcePath()).isEqualTo("src/main/resources/mappers/OrderMapper.xml");
            assertThat(evidence.lineStart()).isEqualTo(lineStart);
            assertThat(evidence.lineEnd()).isEqualTo(lineEnd);
            assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        });
    }

    private Path writeMapper(Path project, String xml) throws IOException {
        Path mapper = project.resolve("src/main/resources/mappers/OrderMapper.xml");
        Files.createDirectories(mapper.getParent());
        Files.writeString(mapper, xml);
        return mapper;
    }
}
