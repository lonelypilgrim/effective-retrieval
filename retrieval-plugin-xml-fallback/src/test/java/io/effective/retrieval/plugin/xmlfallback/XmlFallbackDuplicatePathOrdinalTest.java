package io.effective.retrieval.plugin.xmlfallback;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
class XmlFallbackDuplicatePathOrdinalTest {
    @Test
    void skippedWrapperAdvancesOrdinal(@TempDir Path projectRoot) throws Exception {
        XmlFallbackTestSupport.copyResource(projectRoot, "duplicate-path-ordinal.xml", "config/duplicate-path-ordinal.xml");
        var result = XmlFallbackTestSupport.extractAll(projectRoot,
                XmlFallbackTestSupport.profile(List.of("**/duplicate-path-ordinal.xml")));
        assertThat(result.artifacts()).extracting(a -> a.id()).containsExactlyInAnyOrder(
                "xml.element:config/duplicate-path-ordinal.xml#/root/x[1]",
                "xml.element:config/duplicate-path-ordinal.xml#/root/x[3]");
    }
}
