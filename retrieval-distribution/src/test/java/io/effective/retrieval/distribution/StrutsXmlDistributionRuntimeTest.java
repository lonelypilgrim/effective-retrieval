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

class StrutsXmlDistributionRuntimeTest {
    @Test
    void distributionRuntimeDiscoversAndRunsStrutsXmlPlugin(@TempDir Path project) throws IOException {
        writeStrutsConfig(project, """
                <?xml version="1.0" encoding="UTF-8"?>
                <struts-config>
                    <action-mappings>
                        <action path="/customers" type="com.example.CustomerAction"/>
                    </action-mappings>
                </struts-config>
                """);
        RetrievalPlugin plugin = strutsPlugin();
        ExtractionContext context = extractionContext(project);

        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, context);

        assertThat(plugin.descriptor().id()).isEqualTo("struts-xml");
        assertThat(plugin.descriptor().artifactKinds()).containsExactly("struts.action", MigrationRiskFields.KIND);
        assertThat(plugin.descriptor().linkTypes())
                .containsExactly("bean.backs_action", "renders_template", MigrationRiskFields.HAS_RISK);
        assertThat(plugin.descriptor().diagnostics()).containsExactly(
                "struts-xml.no_roots_match",
                "struts-xml.malformed_settings",
                "struts-xml.unsafe_path",
                "struts-xml.defaults_displaced",
                "struts-xml.parse_failure",
                "struts-xml.misplaced_action",
                // Feature 060 C3: replaced struts-xml.unresolved_bean_target with
                // two namespaced bean.* codes (ambiguous WARN + unresolved INFO).
                "bean.backs_action_ambiguous",
                "bean.backs_action_unresolved",
                "struts-xml.file_too_large",
                // Feature 100 O-4/FR-019: pre-existing diagnostic now declared.
                "struts-xml.struts2_action_missing_required_attrs",
                // Feature 100 FR-013: unknown-key diagnostic.
                "struts-xml.unknown_setting");
        assertThat(artifacts).hasSize(2);
        Artifact action = only(artifacts, "struts.action");
        Artifact risk = only(artifacts, MigrationRiskFields.KIND);
        assertThat(action.fields()).containsEntry("path", "/customers");
        assertThat(risk.fields())
                .containsEntry(MigrationRiskFields.CATEGORY, MigrationRiskFields.CATEGORY_LEGACY_FRAMEWORK)
                .containsEntry(MigrationRiskFields.SOURCE_ARTIFACT_ID, action.id());
        assertThat(context.diagnostics()).isEmpty();
    }

    private RetrievalPlugin strutsPlugin() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(plugin -> plugin.descriptor().id().equals("struts-xml"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Struts XML plugin not found on distribution runtime classpath"));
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

    private void writeStrutsConfig(Path project, String xml) throws IOException {
        Path target = project.resolve("src/main/webapp/WEB-INF/struts-config.xml");
        Files.createDirectories(target.getParent());
        Files.writeString(target, xml);
    }
}
