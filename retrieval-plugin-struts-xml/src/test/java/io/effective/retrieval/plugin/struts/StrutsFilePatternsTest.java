package io.effective.retrieval.plugin.struts;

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
 * Feature 100 US1 — struts-xml filePatterns:
 * (a) default parity (no filePatterns ⇒ struts.xml + struts-*.xml, NOT struts2.xml);
 * (b) CASE-INSENSITIVE default match Struts.xml / STRUTS-CONFIG.XML (D-1);
 * (c) override actions*.xml indexes actions.xml, default no longer applied;
 * (d) sibling notes.xml NOT extracted;
 * (e) zero-match aggregate diagnostic (FR-020).
 */
class StrutsFilePatternsTest {

    private static final String STRUTS1_CONTENT = """
            <?xml version="1.0"?>
            <!DOCTYPE struts-config PUBLIC "-//Apache Software Foundation//DTD Struts Configuration 1.3//EN"
                "http://struts.apache.org/dtds/struts-config_1_3.dtd">
            <struts-config>
              <action-mappings>
                <action path="/login" type="com.example.LoginAction"/>
              </action-mappings>
            </struts-config>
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
                : Map.of("struts-xml", Map.of("filePatterns", patterns));
        return new ProjectProfile("p", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "h");
    }

    private List<Artifact> extract(ProjectProfile profile) {
        StrutsActionExtractor extractor = new StrutsActionExtractor();
        List<Diagnostic> sink = new ArrayList<>();
        return extractor.extract(projectRoot, profile, sink::add);
    }

    private List<Diagnostic> extractDiagnostics(ProjectProfile profile) {
        StrutsActionExtractor extractor = new StrutsActionExtractor();
        List<Diagnostic> sink = new ArrayList<>();
        extractor.extract(projectRoot, profile, sink::add);
        return sink;
    }

    // (a) Default parity: no filePatterns ⇒ struts.xml + struts-*.xml matched

    @Test
    void defaultParity_strutsXmlIsMatched() throws IOException {
        createInRoot("src/main/webapp/WEB-INF/struts.xml", STRUTS1_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Artifact> artifacts = extract(profile);
        assertThat(artifacts).isNotEmpty();
        // F-7: exact sourceLocation check
        assertThat(artifacts.stream().filter(a -> "struts.action".equals(a.kind())
                && a.sourceLocation().contains("struts.xml"))).isNotEmpty();
    }

    @Test
    void defaultParity_strutsHyphenConfigXmlIsMatched() throws IOException {
        createInRoot("src/main/webapp/WEB-INF/struts-config.xml", STRUTS1_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Artifact> artifacts = extract(profile);
        // F-7: exact sourceLocation check
        assertThat(artifacts.stream().filter(a -> "struts.action".equals(a.kind())
                && a.sourceLocation().contains("struts-config.xml"))).isNotEmpty();
    }

    @Test
    void defaultParity_struts2XmlIsNOTMatched() throws IOException {
        // The default must NOT match struts2.xml (regex→glob: struts.xml + struts-*.xml only)
        createInRoot("src/main/webapp/WEB-INF/struts2.xml", STRUTS1_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Artifact> artifacts = extract(profile);
        assertThat(artifacts.stream().filter(a -> "struts.action".equals(a.kind()))).isEmpty();
    }

    // (b) D-1: CASE-INSENSITIVE default match

    @Test
    void caseInsensitiveMatch_StrutsXmlUpperFirst() throws IOException {
        createInRoot("src/main/webapp/WEB-INF/Struts.xml", STRUTS1_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Artifact> artifacts = extract(profile);
        // F-7: exact sourceLocation check — Struts.xml (upper-first) must appear in sourceLocation
        assertThat(artifacts.stream().filter(a -> "struts.action".equals(a.kind())
                && a.sourceLocation().contains("Struts.xml"))).isNotEmpty();
    }

    @Test
    void caseInsensitiveMatch_STRUTSCONFIG_XML_AllCaps() throws IOException {
        createInRoot("src/main/webapp/WEB-INF/STRUTS-CONFIG.XML", STRUTS1_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Artifact> artifacts = extract(profile);
        // F-7: exact sourceLocation check — STRUTS-CONFIG.XML (all caps) must appear in sourceLocation
        assertThat(artifacts.stream().filter(a -> "struts.action".equals(a.kind())
                && a.sourceLocation().contains("STRUTS-CONFIG.XML"))).isNotEmpty();
    }

    // (c) Override: actions*.xml replaces default; default no longer applied

    @Test
    void overrideActionsXml_indexesActionsFile() throws IOException {
        createInRoot("src/main/webapp/WEB-INF/actions.xml", STRUTS1_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(List.of("actions*.xml"));
        List<Artifact> artifacts = extract(profile);
        // F-7: exact sourceLocation check — actions.xml must be the source
        assertThat(artifacts.stream().filter(a -> "struts.action".equals(a.kind())
                && a.sourceLocation().contains("actions.xml"))).isNotEmpty();
    }

    @Test
    void overrideActionsXml_defaultNolongerMatches() throws IOException {
        // With override, struts.xml should NOT be matched
        createInRoot("src/main/webapp/WEB-INF/struts.xml", STRUTS1_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(List.of("actions*.xml"));
        List<Artifact> artifacts = extract(profile);
        // F-7: struts.xml must not appear as sourceLocation
        assertThat(artifacts.stream().filter(a -> "struts.action".equals(a.kind()))).isEmpty();
    }

    // (e) FR-020 (F-1): zero-match aggregate diagnostic for EXPLICITLY configured filePatterns

    @Test
    void zeroMatch_explicitlyConfiguredFilePatterns_emitsNoRootsMatchDiagnostic() throws IOException {
        // Root exists with struts.xml but the configured pattern doesn't match it
        createInRoot("src/main/webapp/WEB-INF/struts.xml", STRUTS1_CONTENT);
        // Configured: "nonexistent*.xml" — won't match struts.xml
        ProjectProfile profile = profileWithFilePatterns(List.of("nonexistent*.xml"));
        List<Diagnostic> diagnostics = extractDiagnostics(profile);
        assertThat(diagnostics.stream()
                .filter(d -> "struts-xml.no_roots_match".equals(d.code())))
                .as("expected struts-xml.no_roots_match when configured filePatterns matches zero files")
                .isNotEmpty();
        Diagnostic diag = diagnostics.stream()
                .filter(d -> "struts-xml.no_roots_match".equals(d.code()))
                .findFirst().get();
        assertThat(diag.severity().name()).isEqualTo("WARN");
        assertThat(diag.details()).containsKey("configuredPatterns");
        assertThat(diag.details().get("key")).isEqualTo("pluginSettings.struts-xml.filePatterns");
    }

    @Test
    void zeroMatch_defaultFilePatterns_emitsNoDiagnostic() throws IOException {
        // Root exists but no struts.xml or struts-*.xml file is present (different filename)
        createInRoot("src/main/webapp/WEB-INF/actions.xml", STRUTS1_CONTENT);
        // No filePatterns configured — default pattern "struts.xml"/"struts-*.xml" matches nothing
        // DEFAULT pattern matching nothing must emit NO diagnostic (framework absence, not operator trap)
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Diagnostic> diagnostics = extractDiagnostics(profile);
        assertThat(diagnostics.stream()
                .filter(d -> "struts-xml.no_roots_match".equals(d.code())))
                .as("default filePatterns matching zero files must NOT emit no_roots_match")
                .isEmpty();
    }

    // (d) Negative control: sibling notes.xml NOT extracted

    @Test
    void negativeControl_notesXmlNotExtracted() throws IOException {
        createInRoot("src/main/webapp/WEB-INF/notes.xml", STRUTS1_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Artifact> artifacts = extract(profile);
        assertThat(artifacts.stream().filter(a -> "struts.action".equals(a.kind()))).isEmpty();
    }

    @Test
    void negativeControl_overrideNotesXmlNotMatchedByDefault() throws IOException {
        createInRoot("src/main/webapp/WEB-INF/notes.xml", STRUTS1_CONTENT);
        createInRoot("src/main/webapp/WEB-INF/actions.xml", STRUTS1_CONTENT);
        ProjectProfile profile = profileWithFilePatterns(List.of("actions*.xml"));
        List<Artifact> artifacts = extract(profile);
        // Only actions.xml should be found; notes.xml is not matched by actions*.xml
        long actionCount = artifacts.stream().filter(a -> "struts.action".equals(a.kind())).count();
        // actions.xml has one action, notes.xml should not be extracted
        assertThat(actionCount).isEqualTo(1L);
    }
}
