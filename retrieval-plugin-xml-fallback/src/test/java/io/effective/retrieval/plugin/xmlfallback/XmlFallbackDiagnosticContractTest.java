package io.effective.retrieval.plugin.xmlfallback;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class XmlFallbackDiagnosticContractTest {

    @Test
    void parseErrorDetailShape(@TempDir Path projectRoot) throws Exception {
        XmlFallbackTestSupport.copyResource(projectRoot, "malformed.xml", "config/malformed.xml");
        var result = XmlFallbackTestSupport.extractAll(projectRoot,
                XmlFallbackTestSupport.profile(List.of("**/malformed.xml")));
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("xml-fallback.parse_error"))
                .singleElement().satisfies(d -> assertThat(d.details()).containsKey("path"));
    }

    @Test
    void fileTooLargeDetailShape(@TempDir Path projectRoot) throws Exception {
        Path huge = projectRoot.resolve("config/huge.xml");
        Files.createDirectories(huge.getParent());
        Files.write(huge, ("<?xml version=\"1.0\"?><root>" + "x".repeat(11 * 1024 * 1024) + "</root>").getBytes());
        var result = XmlFallbackTestSupport.extractAll(projectRoot,
                XmlFallbackTestSupport.profile(List.of("**/huge.xml")));
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("xml-fallback.file_too_large"))
                .singleElement().satisfies(d ->
                        assertThat(d.details()).containsKeys("path", "observedSize", "cap"));
    }

    @Test
    void elementCapDetailShape(@TempDir Path projectRoot) throws Exception {
        XmlFallbackTestSupport.copyResource(projectRoot, "over-cap.xml", "config/over-cap.xml");
        var result = XmlFallbackTestSupport.extractAll(projectRoot, XmlFallbackTestSupport.profileWithSettings(
                Map.of("files", List.of("**/over-cap.xml"), "maxElementsPerFile", 2)));
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("xml-fallback.element_cap"))
                .singleElement().satisfies(d -> assertThat(d.details())
                        .containsEntry("minted", 2)
                        .containsEntry("cap", 2)
                        .containsKey("path"));
    }

    @Test
    void malformedSettingsDetailShape(@TempDir Path projectRoot) throws Exception {
        var result = XmlFallbackTestSupport.extractAll(projectRoot, XmlFallbackTestSupport.profileWithSettings(
                Map.of("files", List.of(123))));
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("xml-fallback.malformed_settings"))
                .singleElement().satisfies(d -> assertThat(d.details()).containsKey("key"));
    }
}
