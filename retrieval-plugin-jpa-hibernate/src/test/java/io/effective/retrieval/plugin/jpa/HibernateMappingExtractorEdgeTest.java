package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class HibernateMappingExtractorEdgeTest {
    @Test
    void extractionOrderAndEvidenceAreStableAcrossRepeatedRuns(@TempDir Path project) throws Exception {
        write(project, "src/main/resources/b.hbm.xml", """
                <hibernate-mapping>
                  <class name="com.acme.BEntity" table="B_TABLE"/>
                </hibernate-mapping>
                """);
        write(project, "src/main/resources/a.hbm.xml", """
                <hibernate-mapping>
                  <class name="com.acme.AEntity" table="A_TABLE"/>
                </hibernate-mapping>
                """);

        HibernateMappingArtifactExtractor extractor = new HibernateMappingArtifactExtractor();
        List<String> first = artifactSummary(extractor.extractWithDiagnostics(project).artifacts());
        List<String> second = artifactSummary(extractor.extractWithDiagnostics(project).artifacts());

        assertThat(first).containsExactly(
                "jpa.entity:com.acme.AEntity:A_TABLE:src/main/resources/a.hbm.xml:L2-L2",
                "jpa.entity:com.acme.BEntity:B_TABLE:src/main/resources/b.hbm.xml:L2-L2");
        assertThat(second).containsExactlyElementsOf(first);
    }

    @Test
    void supportsReversedAttributesMultipleClassesAndSchemaCatalogDeferral(@TempDir Path project) throws Exception {
        write(project, "src/main/resources/orders.hbm.xml", """
                <hibernate-mapping>
                  <class table="ORDERS" schema="SALES" catalog="ERP" name="com.acme.Order"/>
                  <class table="CUSTOMERS" name="com.acme.Customer"/>
                </hibernate-mapping>
                """);

        HibernateMappingExtractionResult result = new HibernateMappingArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("jpa.entity:com.acme.Order", "jpa.entity:com.acme.Customer");
        assertThat(result.artifacts().getFirst().fields()).containsEntry("table", "ORDERS")
                .containsEntry("tableId", "db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERS")
                .containsEntry("schema", "SALES")
                .containsEntry("catalog", "ERP");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
    }

    @Test
    void skipsIncompleteClassesAndNonHibernateXmlWithoutArtifacts(@TempDir Path project) throws Exception {
        write(project, "src/main/resources/incomplete.hbm.xml", """
                <hibernate-mapping>
                  <class table="MISSING_NAME"/>
                  <class name="com.acme.MissingTable"/>
                </hibernate-mapping>
                """);
        write(project, "src/main/resources/plain.xml", """
                <hibernate-mapping>
                  <class name="com.acme.Ignored" table="IGNORED"/>
                </hibernate-mapping>
                """);

        HibernateMappingExtractionResult result = new HibernateMappingArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals(JpaExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE))
                .extracting(diagnostic -> diagnostic.details().get("missingAttributes") + ":"
                        + diagnostic.details().get("lineStart") + "-" + diagnostic.details().get("lineEnd"))
                .containsExactly("[name]:2-2", "[table]:3-3");
        assertThat(result.diagnostics())
                .filteredOn(diagnostic -> diagnostic.code().equals(JpaExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE))
                .extracting(diagnostic -> diagnostic.details().get("legacyCode"))
                .containsExactly("jpa.xml_missing_required_attribute", "jpa.xml_missing_required_attribute");
    }

    @Test
    void usesConfiguredResourceRootsOrFallbackWithExplicitDiagnostics(@TempDir Path project) throws Exception {
        write(project, "config/Order.hbm.xml", """
                <hibernate-mapping>
                  <class name="com.acme.Configured" table="CONFIGURED"/>
                </hibernate-mapping>
                """);
        write(project, "src/main/resources/Fallback.hbm.xml", """
                <hibernate-mapping>
                  <class name="com.acme.Fallback" table="FALLBACK"/>
                </hibernate-mapping>
                """);
        HibernateMappingArtifactExtractor extractor = new HibernateMappingArtifactExtractor();

        HibernateMappingExtractionResult configured = extractor.extractWithDiagnostics(project, profile(project, "config"));
        HibernateMappingExtractionResult fallback = extractor.extractWithDiagnostics(project);

        assertThat(configured.artifacts()).extracting(Artifact::id).containsExactly("jpa.entity:com.acme.Configured");
        assertThat(configured.diagnostics()).isEmpty();
        assertThat(fallback.artifacts()).extracting(Artifact::id).containsExactly("jpa.entity:com.acme.Fallback");
        assertThat(fallback.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
        assertThat(fallback.diagnostics().getFirst().details())
                .containsEntry("path", "src/main/resources")
                .containsEntry("rootKind", "resource.main")
                .containsEntry("configuredKey", "resources")
                .containsEntry("legacyCode", "jpa.source_root_fallback");
    }

    @Test
    void pluginRootsOverrideConfiguredResourceRoots(@TempDir Path project) throws Exception {
        write(project, "custom/hbm/Custom.hbm.xml", """
                <hibernate-mapping>
                  <class name="com.acme.CustomMapped" table="CUSTOM_MAPPED"/>
                </hibernate-mapping>
                """);
        write(project, "src/main/resources/Default.hbm.xml", """
                <hibernate-mapping>
                  <class name="com.acme.DefaultMapped" table="DEFAULT_MAPPED"/>
                </hibernate-mapping>
                """);
        ProjectProfile profile = new ProjectProfile("hibernate-plugin-roots", project, List.of(), List.of(),
                Map.of("jpa-hibernate", Map.of("roots", List.of("custom/hbm"))),
                List.of(), Map.of("resource.main", List.of("src/main/resources")),
                "hibernate-plugin-roots-generation");

        HibernateMappingExtractionResult result = new HibernateMappingArtifactExtractor()
                .extractWithDiagnostics(project, profile);

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("jpa.entity:com.acme.CustomMapped");
        assertThat(result.artifacts().getFirst().sourceLocation())
                .isEqualTo("custom/hbm/Custom.hbm.xml");
        assertThat(result.artifacts().getFirst().evidence().getFirst().sourcePath())
                .isEqualTo("custom/hbm/Custom.hbm.xml");
    }

    @Test
    void allMissingPluginRootsScanNoMappingsAndReportNoRootsMatch(@TempDir Path project) throws Exception {
        // A valid-but-missing override must not fall back to the configured resource roots: the
        // mapping below would be extracted by the legacy path and must stay invisible.
        write(project, "src/main/resources/Default.hbm.xml", """
                <hibernate-mapping>
                  <class name="com.acme.DefaultMapped" table="DEFAULT_MAPPED"/>
                </hibernate-mapping>
                """);
        ProjectProfile profile = new ProjectProfile("hibernate-missing-roots", project, List.of(), List.of(),
                Map.of("jpa-hibernate", Map.of("roots", List.of("missing/hbm"))),
                List.of(), Map.of("resource.main", List.of("src/main/resources")),
                "hibernate-missing-roots-generation");

        HibernateMappingExtractionResult result = new HibernateMappingArtifactExtractor()
                .extractWithDiagnostics(project, profile);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics())
                .filteredOn(d -> "jpa-hibernate.no_roots_match".equals(d.code()))
                .hasSize(1);
    }

    @Test
    void supportsStandardAndLegacyResourceRootKeys(@TempDir Path project) throws Exception {
        write(project, "custom/resources/Order.hbm.xml", """
                <hibernate-mapping>
                  <class name="com.acme.MainMapped" table="MAIN_MAPPED"/>
                </hibernate-mapping>
                """);
        write(project, "custom/test-resources/TestOrder.hbm.xml", """
                <hibernate-mapping>
                  <class name="com.acme.TestMapped" table="TEST_MAPPED"/>
                </hibernate-mapping>
                """);
        ProjectProfile profile = new ProjectProfile("hibernate-standard-roots", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(
                "resource.main", List.of("custom/resources"),
                "testResources", List.of("custom/test-resources")), "hibernate-standard-roots-generation");

        HibernateMappingExtractionResult result = new HibernateMappingArtifactExtractor()
                .extractWithDiagnostics(project, profile);

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id)
                .containsExactly("jpa.entity:com.acme.MainMapped", "jpa.entity:com.acme.TestMapped");
    }

    @Test
    void existingEmptyConfiguredResourceRootReturnsNoArtifactsAndNoDiagnostics(@TempDir Path project)
            throws Exception {
        Files.createDirectories(project.resolve("empty/resources"));

        HibernateMappingExtractionResult result = new HibernateMappingArtifactExtractor()
                .extractWithDiagnostics(project, profile(project, "empty/resources"));

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void reportsMalformedAndReadFailureFilesWhileContinuingWithValidFiles(@TempDir Path project) throws Exception {
        write(project, "src/main/resources/valid.hbm.xml", """
                <hibernate-mapping>
                  <class name="com.acme.Valid" table="VALID"/>
                </hibernate-mapping>
                """);
        write(project, "src/main/resources/broken.hbm.xml", """
                <hibernate-mapping>
                  <class name="com.acme.Broken" table="BROKEN">
                </hibernate-mapping>
                """);
        Files.createDirectories(project.resolve("src/main/resources/unreadable.hbm.xml"));

        HibernateMappingExtractionResult result = new HibernateMappingArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly("jpa.entity:com.acme.Valid");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(
                        JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                        JpaExtractionDiagnosticCodes.PARSE_FAILED,
                        JpaExtractionDiagnosticCodes.READ_FAILED);
        assertThat(result.diagnostics().get(1).sourceLocation()).isEqualTo("src/main/resources/broken.hbm.xml");
        assertThat(result.diagnostics().get(2).sourceLocation()).isEqualTo("src/main/resources/unreadable.hbm.xml");
        assertThat(result.diagnostics().get(1).details())
                .containsEntry("path", "src/main/resources/broken.hbm.xml")
                .containsEntry("rootKind", "resource.main")
                .containsEntry("legacyCode", "jpa.parse_failed");
        assertThat(result.diagnostics().get(2).details())
                .containsEntry("path", "src/main/resources/unreadable.hbm.xml")
                .containsEntry("rootKind", "resource.main")
                .containsEntry("legacyCode", "jpa.read_failed");
    }

    @Test
    void doesNotResolveExternalDtdResources(@TempDir Path project) throws Exception {
        write(project, "src/main/resources/xxe.hbm.xml", """
                <!DOCTYPE hibernate-mapping SYSTEM "file:///definitely/not/available.dtd">
                <hibernate-mapping>
                  <class name="com.acme.Safe" table="SAFE"/>
                </hibernate-mapping>
                """);

        HibernateMappingExtractionResult result = new HibernateMappingArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).singleElement().satisfies(artifact -> {
            assertThat(artifact.id()).isEqualTo("jpa.entity:com.acme.Safe");
            assertThat(artifact.kind()).isEqualTo("jpa.entity");
            assertThat(artifact.qualifiedName()).isEqualTo("com.acme.Safe");
            assertThat(artifact.fields()).containsEntry("table", "SAFE");
            assertThat(artifact.evidence().getFirst().sourcePath()).isEqualTo("src/main/resources/xxe.hbm.xml");
        });
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
    }

    private Path write(Path project, String relativePath, String xml) throws Exception {
        Path file = project.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, xml);
        return file;
    }

    private ProjectProfile profile(Path project, String resourceRoot) {
        return new ProjectProfile("hibernate-xml-test", project, List.of(), List.of(), Map.of(), List.of(),
                Map.of("resources", List.of(resourceRoot)), "hibernate-xml-test-generation");
    }

    private List<String> artifactSummary(List<Artifact> artifacts) {
        return artifacts.stream()
                .map(artifact -> {
                    var evidence = artifact.evidence().getFirst();
                    return artifact.id() + ":" + artifact.fields().get("table") + ":" + evidence.sourcePath()
                            + ":L" + evidence.lineStart() + "-L" + evidence.lineEnd();
                })
                .toList();
    }
}
