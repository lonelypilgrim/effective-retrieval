package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 100 US1 — jpa-hibernate filePatterns (D-2):
 * - HBM default *.hbm.xml matches Account.hbm.xml not Account.xml;
 * - HBM override;
 * - filePatterns: ["*.cfg.xml"] does NOT suppress *.java entity extraction (D-2).
 */
class JpaHibernateFilePatternsTest {

    private static final String HBM_CONTENT = """
            <?xml version="1.0"?>
            <!DOCTYPE hibernate-mapping PUBLIC
                "-//Hibernate/Hibernate Mapping DTD 3.0//EN"
                "http://www.hibernate.org/dtd/hibernate-mapping-3.0.dtd">
            <hibernate-mapping>
              <class name="com.example.Account" table="accounts"/>
            </hibernate-mapping>
            """;

    private static final String ENTITY_JAVA_CONTENT = """
            package com.example;
            import jakarta.persistence.Entity;
            import jakarta.persistence.Table;
            @Entity
            @Table(name = "orders")
            public class Order {}
            """;

    @TempDir
    Path projectRoot;

    private Path createFile(String relPath, String content) throws IOException {
        Path file = projectRoot.resolve(relPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    private ProjectProfile profileWithHbmFilePatterns(List<String> patterns) {
        Map<String, Object> pluginSettings = patterns == null
                ? Map.of()
                : Map.of("jpa-hibernate", Map.of("filePatterns", patterns));
        return new ProjectProfile("p", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "h");
    }

    private List<Artifact> extractHbm(ProjectProfile profile) {
        HibernateMappingArtifactExtractor extractor = new HibernateMappingArtifactExtractor();
        return extractor.extractWithDiagnostics(projectRoot, profile).artifacts();
    }

    private List<Diagnostic> extractHbmDiagnostics(ProjectProfile profile) {
        HibernateMappingArtifactExtractor extractor = new HibernateMappingArtifactExtractor();
        return extractor.extractWithDiagnostics(projectRoot, profile).diagnostics();
    }

    private List<Artifact> extractEntities(ProjectProfile profile) {
        JpaEntityExtractor extractor = new JpaEntityExtractor();
        return extractor.extractWithDiagnostics(projectRoot, profile).artifacts();
    }

    // HBM default: *.hbm.xml matches Account.hbm.xml

    @Test
    void defaultHbmPattern_accountHbmXmlIsMatched() throws IOException {
        createFile("src/main/resources/Account.hbm.xml", HBM_CONTENT);
        ProjectProfile profile = profileWithHbmFilePatterns(null);
        List<Artifact> artifacts = extractHbm(profile);
        assertThat(artifacts.stream().filter(a -> "jpa.entity".equals(a.kind()))).isNotEmpty();
    }

    @Test
    void defaultHbmPattern_accountXmlIsNOTMatched() throws IOException {
        // Account.xml (no .hbm in the middle) must NOT match the default *.hbm.xml pattern
        createFile("src/main/resources/Account.xml", HBM_CONTENT);
        ProjectProfile profile = profileWithHbmFilePatterns(null);
        List<Artifact> artifacts = extractHbm(profile);
        assertThat(artifacts.stream().filter(a -> "jpa.entity".equals(a.kind()))).isEmpty();
    }

    // HBM override

    @Test
    void override_customHbmPatternIsMatched() throws IOException {
        createFile("src/main/resources/Account.cfg.xml", HBM_CONTENT);
        ProjectProfile profile = profileWithHbmFilePatterns(List.of("*.cfg.xml"));
        List<Artifact> artifacts = extractHbm(profile);
        assertThat(artifacts.stream().filter(a -> "jpa.entity".equals(a.kind()))).isNotEmpty();
    }

    @Test
    void override_defaultHbmPatternNoLongerMatchedWhenOverrideSet() throws IOException {
        createFile("src/main/resources/Account.hbm.xml", HBM_CONTENT);
        ProjectProfile profile = profileWithHbmFilePatterns(List.of("*.cfg.xml"));
        List<Artifact> artifacts = extractHbm(profile);
        assertThat(artifacts.stream().filter(a -> "jpa.entity".equals(a.kind()))).isEmpty();
    }

    // D-2: filePatterns governs HBM walk ONLY; *.java entity extraction is NOT suppressed

    @Test
    void d2_settingCfgXmlFilePatternDoesNotSuppressJavaEntityExtraction() throws IOException {
        // The *.java entity walk must NOT be affected by filePatterns
        // When filePatterns=["*.cfg.xml"], the HBM walk uses *.cfg.xml but entity walk keeps *.java
        createFile("src/main/java/com/example/Order.java", ENTITY_JAVA_CONTENT);
        // No .cfg.xml file — HBM walk finds nothing, but entity extraction should still work
        ProjectProfile profile = profileWithHbmFilePatterns(List.of("*.cfg.xml"));
        List<Artifact> entityArtifacts = extractEntities(profile);
        // JPA entity extraction should work regardless of the HBM filePatterns setting
        assertThat(entityArtifacts.stream()
                .filter(a -> "jpa.entity".equals(a.kind())
                        || a.id().contains("Order"))).isNotEmpty();
    }

    @Test
    void d2_bothHbmAndEntityCanCoexist() throws IOException {
        createFile("src/main/resources/Account.hbm.xml", HBM_CONTENT);
        createFile("src/main/java/com/example/Order.java", ENTITY_JAVA_CONTENT);
        ProjectProfile profile = profileWithHbmFilePatterns(null);
        List<Artifact> hbmArtifacts = extractHbm(profile);
        List<Artifact> entityArtifacts = extractEntities(profile);
        // Both extraction paths yield results independently
        assertThat(hbmArtifacts.stream().filter(a -> "jpa.entity".equals(a.kind()))).isNotEmpty();
        assertThat(entityArtifacts).isNotEmpty();
    }

    // FR-020 (F-1): zero-match diagnostic for EXPLICITLY configured HBM filePatterns

    @Test
    void zeroMatch_explicitlyConfiguredHbmFilePatterns_emitsNoRootsMatchDiagnostic() throws IOException {
        // Root exists with a .hbm.xml file but the configured pattern is *.cfg.xml (won't match)
        createFile("src/main/resources/Account.hbm.xml", HBM_CONTENT);
        ProjectProfile profile = profileWithHbmFilePatterns(List.of("*.cfg.xml"));
        List<Diagnostic> diagnostics = extractHbmDiagnostics(profile);
        assertThat(diagnostics.stream()
                .filter(d -> "jpa-hibernate.no_roots_match".equals(d.code())))
                .as("expected jpa-hibernate.no_roots_match when configured filePatterns matches zero HBM files")
                .isNotEmpty();
        Diagnostic diag = diagnostics.stream()
                .filter(d -> "jpa-hibernate.no_roots_match".equals(d.code()))
                .findFirst().get();
        assertThat(diag.severity().name()).isEqualTo("WARN");
        assertThat(diag.details()).containsKey("configuredPatterns");
        assertThat(diag.details().get("key")).isEqualTo("pluginSettings.jpa-hibernate.filePatterns");
    }

    @Test
    void zeroMatch_defaultHbmFilePattern_emitsNoDiagnostic() throws IOException {
        // Root exists but no .hbm.xml file — only a plain .xml file; default pattern matching nothing is SILENT
        createFile("src/main/resources/Account.xml", HBM_CONTENT);
        // No filePatterns configured — default *.hbm.xml matching nothing must be SILENT
        ProjectProfile profile = profileWithHbmFilePatterns(null);
        List<Diagnostic> diagnostics = extractHbmDiagnostics(profile);
        assertThat(diagnostics.stream()
                .filter(d -> "jpa-hibernate.no_roots_match".equals(d.code())))
                .as("default filePatterns matching zero files must NOT emit no_roots_match")
                .isEmpty();
    }
}
