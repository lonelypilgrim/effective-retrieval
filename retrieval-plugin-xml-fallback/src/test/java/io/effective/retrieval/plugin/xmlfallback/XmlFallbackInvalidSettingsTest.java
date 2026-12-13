package io.effective.retrieval.plugin.xmlfallback;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
class XmlFallbackInvalidSettingsTest {
    @Test
    void degradesWithOneMalformedSettingsWarnPerKey(@TempDir Path projectRoot) throws Exception {
        XmlFallbackTestSupport.copyResource(projectRoot, "secret-bearing.xml", "config/secret-bearing.xml");
        var result = XmlFallbackTestSupport.extractAll(projectRoot, XmlFallbackTestSupport.profileWithSettings(Map.of(
                "files", List.of(123, "", "**/secret-bearing.xml"),
                "maxElementsPerFile", "nope",
                "redactKeyPatterns", List.of("(bad"))));
        long malformed = result.diagnostics().stream()
                .filter(d -> d.code().equals("xml-fallback.malformed_settings")).count();
        assertThat(malformed).isEqualTo(3);
        assertThat(result.artifacts()).isNotEmpty();
        assertThat(result.artifacts().stream().anyMatch(a -> a.searchableText().contains("[REDACTED]"))).isTrue();
    }

    @Test
    void fullyMalformedBlockMintsNothing(@TempDir Path projectRoot) throws Exception {
        var result = XmlFallbackTestSupport.extractAll(projectRoot, new io.effective.retrieval.core.api.model.ProjectProfile(
                "test", projectRoot, List.of(), List.of(), Map.of("xml-fallback", "bad"), List.of(), Map.of(), "h"));
        assertThat(result.artifacts()).isEmpty();
    }
}
