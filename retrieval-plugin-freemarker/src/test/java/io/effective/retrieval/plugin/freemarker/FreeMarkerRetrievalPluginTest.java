package io.effective.retrieval.plugin.freemarker;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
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

class FreeMarkerRetrievalPluginTest {

    @TempDir
    Path projectRoot;

    @Test
    void pluginDescriptorIdIsFreemarker() {
        assertThat(new FreeMarkerRetrievalPlugin().descriptor().id()).isEqualTo("freemarker");
    }

    @Test
    void pluginDescriptorVersionIsZeroPointTwoPointZero() {
        assertThat(new FreeMarkerRetrievalPlugin().descriptor().version()).isEqualTo("0.2.0");
    }

    @Test
    void pluginDescriptorRegistersFtlTemplateAsOnlyArtifactKind() {
        assertThat(new FreeMarkerRetrievalPlugin().descriptor().artifactKinds())
                .containsExactly("ftl.template");
    }

    @Test
    void pluginDescriptorRegistersTemplateReverseLinksIncludingLoadsJs() {
        // Feature 049 D11: freemarker owns template.referenced_by (reverse of
        // 044's renders_template). D13 follow-up (bundled with 045): freemarker
        // also owns template.loads_js (template → js.file).
        assertThat(new FreeMarkerRetrievalPlugin().descriptor().linkTypes())
                .containsExactly("template.referenced_by", "template.loads_js");
    }

    @Test
    void pluginDescriptorDeclaresDiagnosticCodesInOrder() {
        assertThat(new FreeMarkerRetrievalPlugin().descriptor().diagnostics())
                .containsExactly(
                        "freemarker.no_roots_match",
                        "freemarker.malformed_settings",
                        "freemarker.unsafe_path",
                        "freemarker.defaults_displaced",
                        "freemarker.parse_failure",
                        "freemarker.empty_template",
                        "freemarker.file_too_large",
                        // Feature 100 FR-013: redundant-setting and unknown-key diagnostics.
                        "freemarker.redundant_setting",
                        "freemarker.unknown_setting");
    }

    @Test
    void pluginExposesOneArtifactExtractorAndOneReverseLinkExtractor() {
        // Feature 049: linkExtractors() is no longer empty — freemarker now emits
        // template.referenced_by reverse links.
        FreeMarkerRetrievalPlugin plugin = new FreeMarkerRetrievalPlugin();
        assertThat(plugin.artifactExtractors()).hasSize(1);
        assertThat(plugin.linkExtractors()).hasSize(1);
    }

    @Test
    void serviceLoaderDiscoversTheFreeMarkerPlugin() {
        boolean found = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .anyMatch(p -> p.descriptor().id().equals("freemarker"));
        assertThat(found).isTrue();
    }

    @Test
    void artifactExtractorEmitsArtifactsThroughExtractionContext() throws IOException {
        writeTemplate("webapp/WEB-INF/templates/hello.ftl", "<#macro x>");
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        ExtractionContext context = new ExtractionContext(profile, query -> {
            throw new AssertionError("Artifact lookup was not expected");
        });
        FreeMarkerRetrievalPlugin plugin = new FreeMarkerRetrievalPlugin();

        List<Artifact> artifacts = plugin.artifactExtractors().get(0).extract(projectRoot, context);

        assertThat(artifacts).hasSize(1);
        assertThat(artifacts.get(0).kind()).isEqualTo("ftl.template");
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void pluginDescriptorHasNoPluginDependencies() {
        assertThat(new FreeMarkerRetrievalPlugin().descriptor().required()).isEmpty();
        assertThat(new FreeMarkerRetrievalPlugin().descriptor().optional()).isEmpty();
    }

    private void writeTemplate(String relativePath, String content) throws IOException {
        Path p = projectRoot.resolve(relativePath);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }
}
