package io.effective.retrieval.plugin.ofbiz.testdef;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Feature 259 lane (b) — the {@code META-INF/retrieval-plugin.yml} manifest and the SPI service file stay in
 * sync with the Java {@link PluginDescriptor} (id, artifact kinds, link types, diagnostics), so the two
 * declarations of the same plugin cannot drift.
 */
class OfbizTestdefManifestParityTest {

    @Test
    void yamlManifestMatchesJavaDescriptor() throws IOException {
        String yml = read("/META-INF/retrieval-plugin.yml");
        PluginDescriptor descriptor = new OfbizTestdefRetrievalPlugin().descriptor();

        assertThat(yml).contains("id: " + descriptor.id());
        for (String kind : descriptor.artifactKinds()) {
            assertThat(yml).as("yml declares artifact kind %s", kind).contains(kind);
        }
        for (String type : descriptor.linkTypes()) {
            assertThat(yml).as("yml declares link type %s", type).contains(type);
        }
        for (String code : descriptor.diagnostics()) {
            assertThat(yml).as("yml declares diagnostic %s", code).contains(code);
        }
    }

    @Test
    void spiServiceFileNamesThePluginClass() throws IOException {
        String spi = read(
                "/META-INF/services/io.effective.retrieval.core.api.plugin.RetrievalPlugin");

        assertThat(spi.trim())
                .isEqualTo("io.effective.retrieval.plugin.ofbiz.testdef.OfbizTestdefRetrievalPlugin");
    }

    private static String read(String resource) throws IOException {
        try (InputStream in = OfbizTestdefManifestParityTest.class.getResourceAsStream(resource)) {
            assertThat(in).as("resource %s present", resource).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
