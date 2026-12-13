package io.effective.retrieval.plugin.xmlfallback;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
class XmlFallbackNamespaceCdataTest {
    @Test
    void recordsLocalNamesAndCapturesCdata(@TempDir Path projectRoot) throws Exception {
        XmlFallbackTestSupport.copyResource(projectRoot, "namespaced.xml", "config/namespaced.xml");
        XmlFallbackTestSupport.copyResource(projectRoot, "cdata.xml", "config/cdata.xml");
        var result = XmlFallbackTestSupport.extractAll(projectRoot,
                XmlFallbackTestSupport.profile(List.of("**/namespaced.xml", "**/cdata.xml")));
        var child = result.artifacts().stream().filter(a -> "child".equals(a.fields().get("tag"))).findFirst().orElseThrow();
        assertThat(child.fields().get("attributeNames")).isEqualTo(List.of("id"));
        assertThat(child.fields().get("attributes")).isEqualTo(java.util.Map.of("id", "abc"));
        var message = result.artifacts().stream().filter(a -> "message".equals(a.fields().get("tag"))).findFirst().orElseThrow();
        assertThat(message.fields()).containsEntry("text", "cdata-value");
    }
}
