package io.effective.retrieval.plugin.liquibase;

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
 * Feature 100 US1 — liquibase filePatterns:
 * - default *.xml parity;
 * - widened *.xml ⇒ databaseChangeLog sniff still gates (no false artifacts, FR-003);
 * - filePatterns narrows ENTRY-POINT discovery only (I-6, changeSetAccept untouched).
 */
class LiquibaseFilePatternsTest {

    private static final String CHANGELOG_XML = """
            <?xml version="1.0" encoding="UTF-8"?>
            <databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                    http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-3.8.xsd">
              <changeSet id="1" author="test">
                <createTable tableName="accounts">
                  <column name="id" type="int"/>
                </createTable>
              </changeSet>
            </databaseChangeLog>
            """;

    private static final String NON_CHANGELOG_XML = """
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
                : Map.of("liquibase", Map.of("filePatterns", patterns));
        return new ProjectProfile("p", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "h");
    }

    private LiquibaseArtifactExtractor.Result extract(ProjectProfile profile) {
        LiquibaseArtifactExtractor extractor = new LiquibaseArtifactExtractor();
        LiquibaseConfig config = LiquibaseConfig.fromSettings(
                profile.pluginSettings() == null ? Map.of() : profile.pluginSettings());
        // Use a simple accept predicate — file patterns are tested via the discovery walk
        return extractor.extract(projectRoot, config, rel -> true, List.of(projectRoot));
    }

    // Default parity: *.xml is matched (with databaseChangeLog sniff)

    @Test
    void defaultParity_changelogXmlIsMatched() throws IOException {
        createFile("changelog.xml", CHANGELOG_XML);
        ProjectProfile profile = profileWithFilePatterns(null);
        LiquibaseArtifactExtractor.Result result = extract(profile);
        assertThat(result.artifacts().stream()
                .filter(a -> "liquibase.changeset".equals(a.kind()))).isNotEmpty();
    }

    // Content-sniff still gates (FR-003): non-changelog XML is NOT extracted

    @Test
    void contentSniffGates_nonChangelogXmlNotExtracted() throws IOException {
        createFile("beans.xml", NON_CHANGELOG_XML);
        ProjectProfile profile = profileWithFilePatterns(null);
        LiquibaseArtifactExtractor.Result result = extract(profile);
        // The databaseChangeLog sniff must prevent false artifacts from non-changelog XML
        assertThat(result.artifacts().stream()
                .filter(a -> "liquibase.changeset".equals(a.kind()))).isEmpty();
    }

    // Even when *.xml is the pattern, non-changelog XML is not extracted
    // (filePatterns only controls the name gate; content sniff still applies)

    @Test
    void widePatternStillAppliesContentSniff() throws IOException {
        createFile("config.xml", NON_CHANGELOG_XML);
        createFile("db/changelog.xml", CHANGELOG_XML);
        ProjectProfile profile = profileWithFilePatterns(null);
        LiquibaseArtifactExtractor.Result result = extract(profile);
        // changelog.xml passes both name gate and content sniff
        // config.xml passes name gate but fails content sniff (no databaseChangeLog)
        long changesetCount = result.artifacts().stream()
                .filter(a -> "liquibase.changeset".equals(a.kind())).count();
        assertThat(changesetCount).isEqualTo(1L);
    }

    // FR-020 (F-1): zero-match diagnostic for EXPLICITLY configured filePatterns

    @Test
    void zeroMatch_explicitlyConfiguredFilePatterns_emitsNoRootsMatchDiagnostic() throws IOException {
        // Root exists with a changelog XML but the configured pattern is *.lbq (won't match)
        createFile("db/changelog.xml", CHANGELOG_XML);
        ProjectProfile profile = profileWithFilePatterns(List.of("*.lbq"));
        LiquibaseArtifactExtractor.Result result = extract(profile);
        assertThat(result.diagnostics().stream()
                .filter(d -> "liquibase.no_roots_match".equals(d.code())))
                .as("expected liquibase.no_roots_match when configured filePatterns matches zero files")
                .isNotEmpty();
        Diagnostic diag = result.diagnostics().stream()
                .filter(d -> "liquibase.no_roots_match".equals(d.code()))
                .findFirst().get();
        assertThat(diag.severity().name()).isEqualTo("WARN");
        assertThat(diag.details()).containsKey("configuredPatterns");
        assertThat(diag.details().get("key")).isEqualTo("pluginSettings.liquibase.filePatterns");
    }

    @Test
    void zeroMatch_defaultFilePattern_emitsNoDiagnostic() throws IOException {
        // Root exists but no XML file — only a .json file; default *.xml matching nothing is SILENT
        createFile("db/data.json", "{}");
        // No filePatterns configured — default *.xml matching nothing must be SILENT
        ProjectProfile profile = profileWithFilePatterns(null);
        LiquibaseArtifactExtractor.Result result = extract(profile);
        assertThat(result.diagnostics().stream()
                .filter(d -> "liquibase.no_roots_match".equals(d.code())))
                .as("default filePatterns matching zero files must NOT emit no_roots_match")
                .isEmpty();
    }
}
