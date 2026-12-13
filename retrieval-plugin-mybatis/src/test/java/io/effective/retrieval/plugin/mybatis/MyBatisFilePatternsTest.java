package io.effective.retrieval.plugin.mybatis;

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
 * Feature 100 US1 — mybatis filePatterns:
 * default *.xml parity; widen *.xml ⇒ mapper/DOCTYPE sniff still gates (no false artifacts).
 */
class MyBatisFilePatternsTest {

    private static final String MAPPER_XML = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
            <mapper namespace="com.example.AccountMapper">
              <select id="findById" resultType="com.example.Account">
                SELECT * FROM accounts WHERE id = #{id}
              </select>
            </mapper>
            """;

    private static final String NON_MAPPER_XML = """
            <?xml version="1.0" encoding="UTF-8"?>
            <beans xmlns="http://www.springframework.org/schema/beans">
              <bean id="myBean" class="com.example.MyBean"/>
            </beans>
            """;

    @TempDir
    Path projectRoot;

    private Path createFile(String relPath, String content) throws IOException {
        Path file = projectRoot.resolve(relPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    private ProjectProfile profileWithFilePatterns(List<String> patterns) {
        Map<String, Object> pluginSettings = patterns == null
                ? Map.of()
                : Map.of("mybatis", Map.of("filePatterns", patterns));
        return new ProjectProfile("p", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "h");
    }

    private List<Artifact> extract(ProjectProfile profile) {
        MyBatisStatementExtractor extractor = new MyBatisStatementExtractor();
        return extractor.extract(projectRoot, profile);
    }

    private List<Diagnostic> extractDiagnostics(ProjectProfile profile) {
        MyBatisStatementExtractor extractor = new MyBatisStatementExtractor();
        List<Diagnostic> sink = new ArrayList<>();
        extractor.diagnostics(projectRoot, profile, sink::add, rel -> true);
        return sink;
    }

    /** Collects diagnostics emitted via the extract() diagnosticSink (includes FR-020 zero-match). */
    private List<Diagnostic> extractArtifactDiagnostics(ProjectProfile profile) {
        MyBatisStatementExtractor extractor = new MyBatisStatementExtractor();
        List<Diagnostic> sink = new ArrayList<>();
        extractor.extract(projectRoot, profile, sink::add, rel -> true);
        return sink;
    }

    // Default parity: *.xml with mapper sniff

    @Test
    void defaultParity_mapperXmlIsMatched() throws IOException {
        createFile("src/main/resources/AccountMapper.xml", MAPPER_XML);
        List<Artifact> artifacts = extract(profileWithFilePatterns(null));
        assertThat(artifacts.stream().filter(a -> "mybatis.statement".equals(a.kind()))).isNotEmpty();
    }

    // Content-sniff still gates (FR-003): non-mapper XML is NOT extracted

    @Test
    void contentSniffGates_nonMapperXmlNotExtracted() throws IOException {
        createFile("src/main/resources/beans.xml", NON_MAPPER_XML);
        List<Artifact> artifacts = extract(profileWithFilePatterns(null));
        // Beans XML passes the *.xml name gate but fails the mapper/DOCTYPE sniff
        assertThat(artifacts.stream().filter(a -> "mybatis.statement".equals(a.kind()))).isEmpty();
    }

    @Test
    void bothMapperAndNonMapperXml_onlyMapperExtracted() throws IOException {
        createFile("src/main/resources/AccountMapper.xml", MAPPER_XML);
        createFile("src/main/resources/beans.xml", NON_MAPPER_XML);
        List<Artifact> artifacts = extract(profileWithFilePatterns(null));
        // Only the mapper artifacts should be returned
        long statementCount = artifacts.stream()
                .filter(a -> "mybatis.statement".equals(a.kind())).count();
        assertThat(statementCount).isEqualTo(1L); // one SELECT in AccountMapper.xml
    }

    // F-4: malformed filePatterns (blank entry) emits mybatis.malformed_settings WARN

    @Test
    void malformedFilePatterns_blankEntry_emitsMalformedSettingsDiagnostic() throws IOException {
        createFile("src/main/resources/AccountMapper.xml", MAPPER_XML);
        // filePatterns with a blank entry is malformed — whole override rejected, diagnostic emitted
        ProjectProfile profile = profileWithFilePatterns(List.of(""));
        List<Diagnostic> diagnostics = extractDiagnostics(profile);
        assertThat(diagnostics.stream()
                .filter(d -> "mybatis.malformed_settings".equals(d.code())))
                .as("expected mybatis.malformed_settings diagnostic for blank filePattern entry")
                .isNotEmpty();
        Diagnostic diag = diagnostics.stream()
                .filter(d -> "mybatis.malformed_settings".equals(d.code()))
                .findFirst().get();
        assertThat(diag.severity().name()).isEqualTo("WARN");
        assertThat(diag.producer()).isEqualTo("mybatis");
    }

    // FR-020 (F-1): zero-match diagnostic for EXPLICITLY configured filePatterns

    @Test
    void zeroMatch_explicitlyConfiguredFilePatterns_emitsNoRootsMatchDiagnostic() throws IOException {
        // Root exists with a .xml mapper file but the configured pattern is *.json (won't match)
        createFile("src/main/resources/AccountMapper.xml", MAPPER_XML);
        ProjectProfile profile = profileWithFilePatterns(List.of("*.json"));
        List<Diagnostic> diagnostics = extractArtifactDiagnostics(profile);
        assertThat(diagnostics.stream()
                .filter(d -> "mybatis.no_roots_match".equals(d.code())))
                .as("expected mybatis.no_roots_match when configured filePatterns matches zero files")
                .isNotEmpty();
        Diagnostic diag = diagnostics.stream()
                .filter(d -> "mybatis.no_roots_match".equals(d.code()))
                .findFirst().get();
        assertThat(diag.severity().name()).isEqualTo("WARN");
        assertThat(diag.details()).containsKey("configuredPatterns");
        assertThat(diag.details().get("key")).isEqualTo("pluginSettings.mybatis.filePatterns");
    }

    @Test
    void zeroMatch_defaultFilePattern_emitsNoDiagnostic() throws IOException {
        // Root exists but no XML file present — only a .json file; default *.xml matching nothing is SILENT
        createFile("src/main/resources/data.json", "{}");
        // No filePatterns configured — default *.xml matching nothing must be SILENT
        ProjectProfile profile = profileWithFilePatterns(null);
        List<Diagnostic> diagnostics = extractArtifactDiagnostics(profile);
        assertThat(diagnostics.stream()
                .filter(d -> "mybatis.no_roots_match".equals(d.code())))
                .as("default filePatterns matching zero files must NOT emit no_roots_match")
                .isEmpty();
    }
}
