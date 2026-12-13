package io.effective.retrieval.plugin.xmlfallback;

import static org.assertj.core.api.Assertions.assertThat;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class XmlFallbackFieldLayoutMintingTest {
    @Test
    void mintsLoginmanagerWithExactFieldLayout(@TempDir Path projectRoot) throws Exception {
        XmlFallbackTestSupport.copyResource(projectRoot, "opencms-system.xml", "config/opencms-system.xml");
        var result = XmlFallbackTestSupport.extractAll(projectRoot,
                XmlFallbackTestSupport.profile(List.of("**/opencms-system.xml")));
        Artifact login = result.artifacts().stream()
                .filter(a -> "loginmanager".equals(a.fields().get("tag")))
                .findFirst().orElseThrow();
        assertThat(login.kind()).isEqualTo("xml.element");
        assertThat(login.fields()).containsEntry("tag", "loginmanager");
        assertThat(login.fields().get("attributeNames")).isEqualTo(List.of("class"));
        assertThat(login.fields().get("attributes")).isEqualTo(Map.of("class", "org.opencms.Foo"));
        assertThat(login.fields()).containsEntry("text", "value");
        assertThat(login.fields().get("path").toString()).endsWith("/loginmanager");
        assertThat(login.id()).isEqualTo(
                "xml.element:config/opencms-system.xml#/opencms/system/loginmanager[1]");
        assertThat(login.searchableText()).contains("loginmanager", "class", "org.opencms.Foo", "value");
        assertThat(login.evidence()).singleElement().satisfies(ev -> {
            assertThat(ev.lineStart()).isEqualTo(9);
            assertThat(ev.confidence()).isEqualTo(Confidence.HEURISTIC);
            assertThat(ev.producer()).isEqualTo("xml-fallback");
        });
    }
}
