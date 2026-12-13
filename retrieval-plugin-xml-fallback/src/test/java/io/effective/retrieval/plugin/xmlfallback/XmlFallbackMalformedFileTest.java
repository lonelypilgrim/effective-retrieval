package io.effective.retrieval.plugin.xmlfallback;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class XmlFallbackMalformedFileTest {
    @Test
    void parseErrorSkipsMalformedAndContinues(@TempDir Path projectRoot) throws Exception {
        XmlFallbackTestSupport.copyResource(projectRoot, "malformed.xml", "config/malformed.xml");
        XmlFallbackTestSupport.copyResource(projectRoot, "opencms-system.xml", "config/good.xml");
        var result = XmlFallbackTestSupport.extractAll(projectRoot,
                XmlFallbackTestSupport.profile(List.of("**/*.xml")));
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals("xml-fallback.parse_error"))
                .singleElement().satisfies(d ->
                        assertThat(d.details()).containsEntry("path", "config/malformed.xml"));
        assertThat(result.artifacts().stream().map(a -> a.fields().get("tag")))
                .contains("loginmanager");
        assertThat(result.artifacts()).noneMatch(a -> a.id().contains("malformed.xml"));
    }
}
