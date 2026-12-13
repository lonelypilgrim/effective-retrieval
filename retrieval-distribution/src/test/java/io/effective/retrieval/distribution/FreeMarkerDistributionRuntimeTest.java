package io.effective.retrieval.distribution;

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

class FreeMarkerDistributionRuntimeTest {
    @Test
    void distributionRuntimeDiscoversAndRunsFreeMarkerPlugin(@TempDir Path project) throws IOException {
        writeTemplate(project, "webapp/WEB-INF/templates/hello.ftl",
                "<#macro greet>${user.name}</#macro>");
        RetrievalPlugin plugin = freeMarkerPlugin();
        ExtractionContext context = extractionContext(project);

        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, context);

        assertThat(plugin.descriptor().id()).isEqualTo("freemarker");
        assertThat(plugin.descriptor().artifactKinds()).containsExactly("ftl.template");
        assertThat(plugin.descriptor().diagnostics()).containsExactlyInAnyOrder(
                "freemarker.no_roots_match",
                "freemarker.malformed_settings",
                "freemarker.unsafe_path",
                "freemarker.defaults_displaced",
                "freemarker.parse_failure",
                "freemarker.empty_template",
                "freemarker.file_too_large",
                // Feature 100 FR-013: unknown-key and redundant-setting diagnostics.
                "freemarker.redundant_setting",
                "freemarker.unknown_setting");
        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("ftl.template:webapp/WEB-INF/templates/hello.ftl");
        assertThat(context.diagnostics()).isEmpty();
    }

    private RetrievalPlugin freeMarkerPlugin() {
        return ServiceLoader.load(RetrievalPlugin.class)
                .stream()
                .map(ServiceLoader.Provider::get)
                .filter(plugin -> plugin.descriptor().id().equals("freemarker"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("FreeMarker plugin not found on distribution runtime classpath"));
    }

    private ExtractionContext extractionContext(Path project) {
        return new ExtractionContext(profile(project), query -> {
            throw new AssertionError("Artifact lookup was not expected");
        });
    }

    private ProjectProfile profile(Path project) {
        return new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(), Map.of(), "test");
    }

    private void writeTemplate(Path project, String relativePath, String content) throws IOException {
        Path target = project.resolve(relativePath);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content);
    }
}
