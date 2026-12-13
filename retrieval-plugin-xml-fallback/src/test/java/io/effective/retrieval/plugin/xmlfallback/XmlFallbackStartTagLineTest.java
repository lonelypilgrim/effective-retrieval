package io.effective.retrieval.plugin.xmlfallback;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 504: an element's evidence starts on its start tag's opening {@code <} line and ends
 * on its closing line (a self-closing element ends on its {@code />} line). Ids carry no line
 * and do not move; the served {@code :L} source location follows the corrected start (FR-005).
 */
class XmlFallbackStartTagLineTest {

    @TempDir
    Path root;

    @Test
    void multiLineStartTagsStartOnTheirOpeningLine() throws Exception {
        Path file = root.resolve("conf/acme.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                <settings>
                  <entry
                      key="timeout"
                      value="30"/>
                  <pool
                      size="4">
                    <name>acme</name>
                  </pool>
                  <flag key="debug" value="false"/>
                </settings>
                """, StandardCharsets.UTF_8);

        List<Artifact> artifacts = XmlFallbackTestSupport.extractAll(root,
                XmlFallbackTestSupport.profile(List.of("conf/acme.xml"))).artifacts();

        Map<String, String> actual = new LinkedHashMap<>();
        for (Artifact a : artifacts) {
            var e = a.evidence().getFirst();
            actual.put(a.id(), e.lineStart() + "," + e.lineEnd() + " " + e.precision() + " " + a.sourceLocation());
        }
        assertThat(actual).containsExactlyInAnyOrderEntriesOf(Map.of(
                "xml.element:conf/acme.xml#/settings/entry[1]", "2,4 EXACT_RANGE conf/acme.xml:L2",
                "xml.element:conf/acme.xml#/settings/pool[1]", "5,8 EXACT_RANGE conf/acme.xml:L5",
                "xml.element:conf/acme.xml#/settings/pool/name[1]", "7,7 EXACT_RANGE conf/acme.xml:L7",
                "xml.element:conf/acme.xml#/settings/flag[1]", "9,9 EXACT_RANGE conf/acme.xml:L9"));
    }
}
