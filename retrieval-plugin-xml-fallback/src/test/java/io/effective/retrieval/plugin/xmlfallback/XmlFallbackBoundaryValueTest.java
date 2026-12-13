package io.effective.retrieval.plugin.xmlfallback;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
class XmlFallbackBoundaryValueTest {
    @Test
    void keeps2000Truncates2001(@TempDir Path projectRoot) throws Exception {
        XmlFallbackTestSupport.copyResource(projectRoot, "boundary-value.xml", "config/boundary-value.xml");
        var result = XmlFallbackTestSupport.extractAll(projectRoot,
                XmlFallbackTestSupport.profile(List.of("**/boundary-value.xml")));
        var exact = result.artifacts().stream().filter(a -> "exact".equals(a.fields().get("tag"))).findFirst().orElseThrow();
        var trunc = result.artifacts().stream().filter(a -> "trunc".equals(a.fields().get("tag"))).findFirst().orElseThrow();
        assertThat(exact.fields().get("text").toString()).hasSize(2000);
        assertThat(trunc.fields().get("text").toString()).hasSize(2000);
        assertThat(exact.searchableText()).hasSize(2000 + "exact ".length());
        assertThat(trunc.searchableText()).endsWith("y".repeat(2000));
    }
}
