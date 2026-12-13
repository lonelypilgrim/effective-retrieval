package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Feature 511 (FR-004, plan gate r1): the {@code META-INF/retrieval-plugin.yml} manifest declares the same
 * id and version as the Java {@link PluginDescriptor}, so a version bump cannot land in one and not the other.
 * The upgrade test in {@code retrieval-tests} pins that the bump re-extracts an older index.
 */
class EntrypointXmlManifestParityTest {

    @Test
    void yamlManifestDeclaresTheDescriptorsIdAndVersion() throws IOException {
        PluginDescriptor descriptor = new EntrypointXmlRetrievalPlugin().descriptor();
        String yml;
        try (InputStream in = getClass().getResourceAsStream("/META-INF/retrieval-plugin.yml")) {
            assertThat(in).as("manifest present").isNotNull();
            yml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(yml.lines()).contains("id: " + descriptor.id(), "version: " + descriptor.version());
        assertThat(descriptor.version()).isEqualTo(EntrypointXmlRetrievalPlugin.VERSION).isEqualTo("0.2.1");
    }
}
