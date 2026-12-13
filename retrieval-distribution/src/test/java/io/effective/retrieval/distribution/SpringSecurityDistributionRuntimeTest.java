package io.effective.retrieval.distribution;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpringSecurityDistributionRuntimeTest {
    @Test
    void distributionRuntimeDiscoversAndRunsSpringSecurityPlugin(@TempDir Path project) throws IOException {
        writeSecurityXml(project, """
                <?xml version="1.0" encoding="UTF-8"?>
                <http xmlns="http://www.springframework.org/schema/security">
                    <intercept-url pattern="/admin/**" access="hasRole('ADMIN')"/>
                </http>
                """);
        RetrievalPlugin plugin = securityPlugin();
        ExtractionContext context = extractionContext(project);

        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, context);

        assertThat(plugin.descriptor().id()).isEqualTo("spring-security");
        assertThat(plugin.descriptor().artifactKinds()).containsExactly("security.rule", MigrationRiskFields.KIND);
        assertThat(plugin.descriptor().linkTypes()).containsExactly("security.protects", MigrationRiskFields.HAS_RISK);
        assertThat(plugin.descriptor().diagnostics()).containsExactly(
                "spring-security.no_roots_match",
                "spring-security.malformed_settings",
                "spring-security.unsafe_path",
                "spring-security.defaults_displaced",
                "spring-security.parse_failure",
                "spring-security.misplaced_intercept_url",
                "spring-security.file_too_large",
                // Feature 100 FR-013: unknown-key diagnostic.
                "spring-security.unknown_setting");
        assertThat(artifacts).hasSize(2);
        Artifact rule = only(artifacts, "security.rule");
        Artifact risk = only(artifacts, MigrationRiskFields.KIND);
        assertThat(rule.fields()).containsEntry("pattern", "/admin/**");
        assertThat(risk.fields())
                .containsEntry(MigrationRiskFields.CATEGORY, MigrationRiskFields.CATEGORY_SECURITY_RULE)
                .containsEntry(MigrationRiskFields.SOURCE_ARTIFACT_ID, rule.id());
        assertThat(context.diagnostics()).isEmpty();
    }

    private RetrievalPlugin securityPlugin() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(plugin -> plugin.descriptor().id().equals("spring-security"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Spring Security plugin not found on distribution runtime classpath"));
    }

    private ExtractionContext extractionContext(Path project) {
        return new ExtractionContext(profile(project), query -> {
            throw new AssertionError("Artifact lookup was not expected");
        });
    }

    private ProjectProfile profile(Path project) {
        return new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(), Map.of(), "test");
    }

    private static Artifact only(List<Artifact> artifacts, String kind) {
        List<Artifact> matches = artifacts.stream()
                .filter(artifact -> kind.equals(artifact.kind()))
                .toList();
        assertThat(matches).hasSize(1);
        return matches.getFirst();
    }

    private void writeSecurityXml(Path project, String xml) throws IOException {
        Path target = project.resolve("src/main/resources/applicationContext-security.xml");
        Files.createDirectories(target.getParent());
        Files.writeString(target, xml);
    }
}
