package io.effective.retrieval.plugin.xmlfallback;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class XmlFallbackOverlappingGlobsTest {
    @Test
    void overlappingGlobsParseOnce(@TempDir Path projectRoot) throws Exception {
        XmlFallbackTestSupport.copyResource(projectRoot, "opencms-system.xml", "config/opencms-system.xml");
        var singleGlob = XmlFallbackTestSupport.extractAll(projectRoot,
                XmlFallbackTestSupport.profile(List.of("**/opencms-system.xml")));
        var overlapping = XmlFallbackTestSupport.extractAll(projectRoot,
                XmlFallbackTestSupport.profile(List.of("**/opencms-system.xml", "**/*.xml")));
        List<String> baselineIds = singleGlob.artifacts().stream()
                .map(Artifact::id)
                .sorted(Comparator.naturalOrder())
                .toList();
        List<String> overlappingIds = overlapping.artifacts().stream()
                .map(Artifact::id)
                .sorted(Comparator.naturalOrder())
                .toList();
        assertThat(overlappingIds).isEqualTo(baselineIds);
        assertThat(overlappingIds).isNotEmpty();
    }
}
