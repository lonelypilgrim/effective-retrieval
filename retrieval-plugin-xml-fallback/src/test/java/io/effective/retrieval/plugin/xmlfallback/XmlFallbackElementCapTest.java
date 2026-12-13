package io.effective.retrieval.plugin.xmlfallback;
import static org.assertj.core.api.Assertions.assertThat;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
class XmlFallbackElementCapTest {
    @Test
    void earlyAbortsAtCap(@TempDir Path projectRoot) throws Exception {
        XmlFallbackTestSupport.copyResource(projectRoot, "over-cap.xml", "config/over-cap.xml");
        var result = XmlFallbackTestSupport.extractAll(projectRoot, XmlFallbackTestSupport.profileWithSettings(
                Map.of("files", List.of("**/over-cap.xml"), "maxElementsPerFile", 5)));
        assertThat(result.artifacts()).hasSize(5);
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("xml-fallback.element_cap"))
                .singleElement().satisfies(d -> {
                    assertThat(d.details()).containsEntry("path", "config/over-cap.xml");
                    assertThat(d.details()).containsEntry("minted", 5);
                    assertThat(d.details()).containsEntry("cap", 5);
                });
    }
}
