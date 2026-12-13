package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Files;
import java.nio.file.Path;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JpaHibernateRetrievalPluginTest {
    @Test
    void descriptorAndLifecycleExposeJpaArtifactAndLinkExtraction() {
        JpaHibernateRetrievalPlugin plugin = new JpaHibernateRetrievalPlugin();

        assertThat(plugin.descriptor().id()).isEqualTo("jpa-hibernate");
        assertThat(plugin.descriptor().artifactKinds()).containsExactly("jpa.entity", "db.table");
        // Feature 202: references_entity (java.class -> jpa.entity) is the additive incoming usage edge.
        assertThat(plugin.descriptor().linkTypes()).containsExactly("maps_to", "references_entity");
        assertThat(plugin.descriptor().diagnostics()).containsExactly(
                JpaExtractionDiagnosticCodes.TABLE_QUALIFIER_DIVERGENCE,
                JpaExtractionDiagnosticCodes.PARSE_FAILED,
                JpaExtractionDiagnosticCodes.READ_FAILED,
                JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                JpaExtractionDiagnosticCodes.ANNOTATION_UNSUPPORTED,
                JpaExtractionDiagnosticCodes.ANNOTATION_UNVERIFIED,
                JpaExtractionDiagnosticCodes.RELATIONSHIP_UNRESOLVED,
                JpaExtractionDiagnosticCodes.SCHEMA_QUALIFIED_TABLE_DEFERRED,
                JpaExtractionDiagnosticCodes.EVIDENCE_MISSING,
                JpaExtractionDiagnosticCodes.EVIDENCE_REDUCED_PRECISION,
                JpaExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE,
                JpaExtractionDiagnosticCodes.ATTRIBUTE_UNRESOLVED,
                "jpa-hibernate.malformed_settings",
                "jpa-hibernate.no_roots_match",
                "jpa-hibernate.unsafe_path",
                // Feature 100 FR-013: unknown-key diagnostic.
                "jpa-hibernate.unknown_setting",
                // Feature 122 (D8): persistence-API version-axis diagnostic codes.
                JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_AMBIGUOUS,
                JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_UNKNOWN,
                JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_CONFLICT
        );
        assertThat(plugin.artifactExtractors()).hasSize(2);
        // Feature 202: two link extractors now — the maps_to extractor and the references_entity extractor.
        assertThat(plugin.linkExtractors()).hasSize(2);
        assertThat(plugin.linkExtractors().get(0)).isInstanceOf(JpaEntityToTableLinkExtractor.class);
        assertThat(plugin.linkExtractors().get(1)).isInstanceOf(JpaEntityUsageLinkExtractor.class);
        assertThat(plugin.roleClassifiers()).singleElement().isInstanceOf(JpaArchitecturalRoleClassifier.class);
    }

    @Test
    void serviceLoaderDiscoversJpaHibernateRetrievalPlugin() {
        assertThat(ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(provider -> provider.type().getName())
                .toList())
                .contains("io.effective.retrieval.plugin.jpa.JpaHibernateRetrievalPlugin");
    }

    @Test
    void hibernateXmlExtractorEmitsDiagnosticsIntoExtractionContext(@TempDir Path project) throws Exception {
        Path resources = project.resolve("src/main/resources");
        Files.createDirectories(resources);
        Files.writeString(resources.resolve("valid.hbm.xml"), """
                <hibernate-mapping>
                  <class name="com.acme.Valid" table="VALID"/>
                </hibernate-mapping>
                """);
        Files.writeString(resources.resolve("broken.hbm.xml"), """
                <hibernate-mapping>
                  <class name="com.acme.Broken" table="BROKEN">
                </hibernate-mapping>
                """);
        Files.writeString(resources.resolve("missing.hbm.xml"), """
                <hibernate-mapping>
                  <class name="com.acme.MissingTable"/>
                </hibernate-mapping>
                """);
        JpaHibernateRetrievalPlugin plugin = new JpaHibernateRetrievalPlugin();
        ProjectProfile profile = new ProjectProfile("jpa-plugin-test", project, List.of(), List.of(), Map.of(),
                List.of(), Map.of("resources", List.of("src/main/resources")), "jpa-plugin-generation");
        ExtractionContext context = new ExtractionContext(profile, query -> null);

        List<Artifact> artifacts = plugin.artifactExtractors().get(1).extract(project, context);

        // Feature 102: the plugin now also materializes a db.table from the HBM table= mapping.
        assertThat(artifacts).extracting(Artifact::id).containsExactly("jpa.entity:com.acme.Valid",
                "db.table:catalog=@missing;schema=@missing;table=u:VALID");
        // Feature 122: the HBM-derived jpa.entity carries no persistence namespace → one unknown INFO.
        assertThat(context.diagnostics()).extracting(diagnostic -> diagnostic.code() + ":" + diagnostic.sourceLocation())
                .containsExactly(
                        "io.parse_failure:src/main/resources/broken.hbm.xml",
                        "xml.missing_required_attribute:src/main/resources/missing.hbm.xml",
                        "jpa-hibernate.framework_version_unknown:src/main/resources/valid.hbm.xml");
        assertThat(context.diagnostics().getFirst()).satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(JpaExtractionDiagnosticCodes.PARSE_FAILED);
            assertThat(diagnostic.producer()).isEqualTo("jpa-hibernate");
            assertThat(diagnostic.generationId()).isEqualTo("jpa-plugin-generation");
            assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/resources/broken.hbm.xml");
            assertThat(diagnostic.recommendedAction()).isEqualTo("Fix XML syntax or exclude this Hibernate mapping file.");
        });
        assertThat(context.diagnostics().get(1).details()).containsEntry("missingAttributes", List.of("table"));
    }
}
