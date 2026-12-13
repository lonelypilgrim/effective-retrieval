package io.effective.retrieval.plugin.xmlfallback;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
class XmlFallbackMixedContentTest {
    @Test
    void parentDirectTextOnlyChildEmptyWrapperSkipped(@TempDir Path projectRoot) throws Exception {
        XmlFallbackTestSupport.copyResource(projectRoot, "mixed-content.xml", "config/mixed-content.xml");
        var result = XmlFallbackTestSupport.extractAll(projectRoot,
                XmlFallbackTestSupport.profile(List.of("**/mixed-content.xml")));
        var p = result.artifacts().stream().filter(a -> "p".equals(a.fields().get("tag"))).findFirst().orElseThrow();
        assertThat(p.fields()).containsEntry("text", "alphabeta");
        assertThat(result.artifacts()).noneMatch(a -> "b".equals(a.fields().get("tag")));
    }
}
