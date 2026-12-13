package io.effective.retrieval.plugin.xmlfallback;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
class XmlFallbackEmptyWrapperSkipTest {
    @Test
    void pureWrappersMintNothing(@TempDir Path projectRoot) throws Exception {
        XmlFallbackTestSupport.copyResource(projectRoot, "empty-wrappers.xml", "config/empty-wrappers.xml");
        var result = XmlFallbackTestSupport.extractAll(projectRoot,
                XmlFallbackTestSupport.profile(List.of("**/empty-wrappers.xml")));
        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).noneMatch(d -> d.code().equals("xml-fallback.element_cap"));
    }
}
