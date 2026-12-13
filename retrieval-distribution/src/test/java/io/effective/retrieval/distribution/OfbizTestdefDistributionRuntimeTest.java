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

/**
 * Feature 259 lane (b) — the packaged distribution loads the ofbiz-testdef plugin via ServiceLoader and
 * extracts a golden testdef corpus end-to-end. The corpus is written INLINE into the {@code @TempDir}
 * project root (mirroring {@link OfbizEntityDistributionRuntimeTest}).
 */
class OfbizTestdefDistributionRuntimeTest {
    @Test
    void distributionRuntimeDiscoversAndRunsOfbizTestdefPlugin(@TempDir Path project) throws IOException {
        writeTestdef(project, """
                <?xml version="1.0" encoding="UTF-8"?>
                <test-suite suite-name="basetests">
                    <junit-test-suite class-name="org.apache.ofbiz.base.test.BaseUnitTests"/>
                </test-suite>
                """);
        RetrievalPlugin plugin = ofbizTestdefPlugin();
        ExtractionContext context = extractionContext(project);

        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, context);

        assertThat(plugin.descriptor().id()).isEqualTo("ofbiz-testdef");
        assertThat(plugin.descriptor().artifactKinds())
                .containsExactly("test.suite.junit", "test.junit.method");
        assertThat(plugin.descriptor().linkTypes()).containsExactly("tests");
        assertThat(plugin.descriptor().linkTypes()).doesNotContain("reads", "writes");
        assertThat(plugin.descriptor().diagnostics()).containsExactly(
                "tests.production_target_unresolved",
                "ofbiz.testdef.external_class",
                "tests.recall_incomplete",
                "ofbiz.testdef.xml_parse_failure");

        assertThat(artifacts).extracting(Artifact::id).contains(
                "test.junit.method:org.apache.ofbiz.base.test.BaseUnitTests#ofbizTestdefSuite");
    }

    private RetrievalPlugin ofbizTestdefPlugin() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(plugin -> plugin.descriptor().id().equals("ofbiz-testdef"))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "ofbiz-testdef plugin not found on distribution runtime classpath"));
    }

    private ExtractionContext extractionContext(Path project) {
        return new ExtractionContext(profile(project), query -> {
            throw new AssertionError("Artifact lookup was not expected");
        });
    }

    private ProjectProfile profile(Path project) {
        return new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(), Map.of(),
                "test");
    }

    private void writeTestdef(Path project, String xml) throws IOException {
        Path target = project.resolve("framework/base/testdef/basetests.xml");
        Files.createDirectories(target.getParent());
        Files.writeString(target, xml);
    }
}
