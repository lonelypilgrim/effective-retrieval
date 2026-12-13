package io.effective.retrieval.plugin.security;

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
 * Feature 100 US1 — spring-security filePatterns:
 * default parity, CASE-INSENSITIVE (D-1), override + sibling negative.
 */
class SpringSecurityFilePatternsTest {

    private static final String SECURITY_XML_CONTENT = """
            <?xml version="1.0" encoding="UTF-8"?>
            <beans:beans xmlns:beans="http://www.springframework.org/schema/beans"
                xmlns:security="http://www.springframework.org/schema/security"
                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                xsi:schemaLocation="http://www.springframework.org/schema/security
                    http://www.springframework.org/schema/security/spring-security-3.1.xsd
                    http://www.springframework.org/schema/beans
                    http://www.springframework.org/schema/beans/spring-beans-3.1.xsd">
              <security:http>
                <security:intercept-url pattern="/admin/**" access="ROLE_ADMIN"/>
              </security:http>
            </beans:beans>
            """;

    @TempDir
    Path projectRoot;

    private Path createInRoot(String relPath, String content) throws IOException {
        Path file = projectRoot.resolve(relPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    private ProjectProfile profileWithFilePatterns(List<String> patterns) {
        Map<String, Object> pluginSettings = patterns == null
                ? Map.of()
                : Map.of("spring-security", Map.of("filePatterns", patterns));
        return new ProjectProfile("p", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "h");
    }

    private List<Artifact> extract(ProjectProfile profile) {
        SpringSecurityRuleExtractor extractor = new SpringSecurityRuleExtractor();
        List<Diagnostic> sink = new ArrayList<>();
        return extractor.extract(projectRoot, profile, sink::add);
    }

    private List<Diagnostic> extractDiagnostics(ProjectProfile profile) {
        SpringSecurityRuleExtractor extractor = new SpringSecurityRuleExtractor();
        List<Diagnostic> sink = new ArrayList<>();
        extractor.extract(projectRoot, profile, sink::add);
        return sink;
    }

    // Default parity: applicationContext-security*.xml is matched

    @Test
    void defaultParity_conventionalNameIsMatched() throws IOException {
        createInRoot("src/main/resources/applicationContext-security.xml", SECURITY_XML_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Artifact> artifacts = extract(profile);
        assertThat(artifacts.stream().filter(a -> "security.rule".equals(a.kind()))).isNotEmpty();
    }

    @Test
    void defaultParity_applicationContextSecurityWebXmlIsMatched() throws IOException {
        createInRoot("src/main/resources/applicationContext-security-web.xml", SECURITY_XML_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Artifact> artifacts = extract(profile);
        assertThat(artifacts.stream().filter(a -> "security.rule".equals(a.kind()))).isNotEmpty();
    }

    // D-1: CASE-INSENSITIVE

    @Test
    void caseInsensitiveMatch_allCapsIsMatched() throws IOException {
        createInRoot("src/main/resources/APPLICATIONCONTEXT-SECURITY-WEB.XML", SECURITY_XML_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Artifact> artifacts = extract(profile);
        assertThat(artifacts.stream().filter(a -> "security.rule".equals(a.kind()))).isNotEmpty();
    }

    @Test
    void caseInsensitiveMatch_mixedCaseIsMatched() throws IOException {
        createInRoot("src/main/resources/ApplicationContext-Security.xml", SECURITY_XML_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Artifact> artifacts = extract(profile);
        assertThat(artifacts.stream().filter(a -> "security.rule".equals(a.kind()))).isNotEmpty();
    }

    // Override replaces default

    @Test
    void override_nonConventionalNameIsMatched() throws IOException {
        createInRoot("src/main/resources/security-context.xml", SECURITY_XML_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(List.of("security-context*.xml"));
        List<Artifact> artifacts = extract(profile);
        assertThat(artifacts.stream().filter(a -> "security.rule".equals(a.kind()))).isNotEmpty();
    }

    @Test
    void override_conventionalNameNoLongerMatchedWhenOverrideSet() throws IOException {
        createInRoot("src/main/resources/applicationContext-security.xml", SECURITY_XML_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(List.of("security-context*.xml"));
        List<Artifact> artifacts = extract(profile);
        // The conventional name does not match the override pattern
        assertThat(artifacts.stream().filter(a -> "security.rule".equals(a.kind()))).isEmpty();
    }

    // Negative control: sibling file not matched

    @Test
    void negativeControl_siblingApplicationContextXmlNotMatched() throws IOException {
        createInRoot("src/main/resources/applicationContext.xml", SECURITY_XML_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Artifact> artifacts = extract(profile);
        // applicationContext.xml does not match applicationContext-security*.xml
        assertThat(artifacts.stream().filter(a -> "security.rule".equals(a.kind()))).isEmpty();
    }

    // FR-020 (F-1): zero-match diagnostic for EXPLICITLY configured filePatterns

    @Test
    void zeroMatch_explicitlyConfiguredFilePatterns_emitsNoRootsMatchDiagnostic() throws IOException {
        // Root exists with a conventional security XML but the configured pattern doesn't match it
        createInRoot("src/main/resources/applicationContext-security.xml", SECURITY_XML_CONTENT);
        // Configured: "nonexistent*.xml" — won't match applicationContext-security.xml
        ProjectProfile profile = profileWithFilePatterns(List.of("nonexistent*.xml"));
        List<Diagnostic> diagnostics = extractDiagnostics(profile);
        assertThat(diagnostics.stream()
                .filter(d -> "spring-security.no_roots_match".equals(d.code())))
                .as("expected spring-security.no_roots_match when configured filePatterns matches zero files")
                .isNotEmpty();
        Diagnostic diag = diagnostics.stream()
                .filter(d -> "spring-security.no_roots_match".equals(d.code()))
                .findFirst().get();
        assertThat(diag.severity().name()).isEqualTo("WARN");
        assertThat(diag.details()).containsKey("configuredPatterns");
        assertThat(diag.details().get("key")).isEqualTo("pluginSettings.spring-security.filePatterns");
    }

    @Test
    void zeroMatch_defaultFilePatterns_emitsNoDiagnostic() throws IOException {
        // Root exists but no applicationContext-security*.xml present — only a plain xml
        createInRoot("src/main/resources/applicationContext.xml", SECURITY_XML_CONTENT);
        // No filePatterns configured — default pattern matching nothing must be SILENT
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Diagnostic> diagnostics = extractDiagnostics(profile);
        assertThat(diagnostics.stream()
                .filter(d -> "spring-security.no_roots_match".equals(d.code())))
                .as("default filePatterns matching zero files must NOT emit no_roots_match")
                .isEmpty();
    }
}
