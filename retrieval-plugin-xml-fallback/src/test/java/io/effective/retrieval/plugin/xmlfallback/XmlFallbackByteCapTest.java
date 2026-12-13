package io.effective.retrieval.plugin.xmlfallback;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class XmlFallbackByteCapTest {
    @Test
    void skipsOversizedFile(@TempDir Path projectRoot) throws Exception {
        Path huge = projectRoot.resolve("config/huge.xml");
        Files.createDirectories(huge.getParent());
        byte[] payload = ("<?xml version=\"1.0\"?><root>" + "x".repeat(11 * 1024 * 1024) + "</root>").getBytes();
        Files.write(huge, payload);
        long expectedSize = Files.size(huge);
        var result = XmlFallbackTestSupport.extractAll(projectRoot,
                XmlFallbackTestSupport.profile(List.of("**/huge.xml")));
        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("xml-fallback.file_too_large"))
                .singleElement().satisfies(d -> {
                    assertThat(d.details()).containsEntry("path", "config/huge.xml");
                    assertThat(d.details()).containsEntry("cap", 10L * 1024L * 1024L);
                    assertThat(d.details()).containsEntry("observedSize", expectedSize);
                });
    }
}
