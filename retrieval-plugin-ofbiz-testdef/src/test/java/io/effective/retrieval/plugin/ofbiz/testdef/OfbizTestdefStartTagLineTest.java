package io.effective.retrieval.plugin.ofbiz.testdef;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 504 (T011): a {@code <junit-test-suite>} start tag is cited {@code [<, tag end]}
 * ({@code EXACT_RANGE} when they differ, {@code EXACT_LINE} when equal) on both the suite carrier
 * and the {@code test.junit.method} source; the suite id keeps the tag-end line (FR-006). A file
 * whose DTD declares a markup entity keeps the merge base's lines (FR-010), including the
 * coordinate-collision shape.
 */
class OfbizTestdefStartTagLineTest {

    private static final String PLAIN = "applications/acme/testdef/acmetests.xml";
    private static final String GHOST = "applications/acme/testdef/ghosttests.xml";

    @TempDir
    Path project;

    @Test
    void multiLineSuiteReferencesAreCitedAsARangeAndIdsKeepTheTagEndLine() throws Exception {
        write(PLAIN, """
                <?xml version="1.0" encoding="UTF-8"?>
                <test-suite suite-name="acmetests">
                  <test-case case-name="orders">
                    <junit-test-suite
                        class-name="com.acme.OrderTests"/>
                  </test-case>
                  <test-case case-name="ping">
                    <junit-test-suite class-name="com.acme.PingTests"/>
                  </test-case>
                </test-suite>
                """);

        assertThat(cites(extract())).containsExactlyInAnyOrderEntriesOf(Map.of(
                "test.suite.junit:com.acme.OrderTests@" + PLAIN + ":5", PLAIN + " [4,5] EXACT_RANGE",
                "test.junit.method:com.acme.OrderTests#ofbizTestdefSuite", PLAIN + " [4,5] EXACT_RANGE",
                "test.suite.junit:com.acme.PingTests@" + PLAIN + ":8", PLAIN + " [8,8] EXACT_LINE",
                "test.junit.method:com.acme.PingTests#ofbizTestdefSuite", PLAIN + " [8,8] EXACT_LINE"));
    }

    @Test
    void aMarkupEntityFileKeepsTheMergeBaseLines() throws Exception {
        // The PI's '>' lands where the entity-born element's reported column maps (spec gate r3).
        write(GHOST, "<?p abcdefghijklmnopqrstuvwxyz0123456789?>\n"
                + "<!DOCTYPE test-suite [<!ENTITY e \"<junit-test-suite class-name='com.acme.GhostTests'/>\">]>\n"
                + "<test-suite suite-name=\"ghost\">&e;\n"
                + "  <junit-test-suite\n"
                + "      class-name=\"com.acme.ClockTests\"/>\n"
                + "</test-suite>\n");

        assertThat(cites(extract())).containsExactlyInAnyOrderEntriesOf(Map.of(
                "test.suite.junit:com.acme.GhostTests@" + GHOST + ":1", GHOST + " [1,1] EXACT_LINE",
                "test.junit.method:com.acme.GhostTests#ofbizTestdefSuite", GHOST + " [1,1] EXACT_LINE",
                "test.suite.junit:com.acme.ClockTests@" + GHOST + ":5", GHOST + " [5,5] EXACT_LINE",
                "test.junit.method:com.acme.ClockTests#ofbizTestdefSuite", GHOST + " [5,5] EXACT_LINE"));
    }

    private List<Artifact> extract() {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        return new OfbizTestdefArtifactExtractor().extract(project, new ExtractionContext(profile, query -> {
            throw new AssertionError("Artifact lookup not expected");
        }));
    }

    private static Map<String, String> cites(List<Artifact> artifacts) {
        Map<String, String> cites = new LinkedHashMap<>();
        for (Artifact a : artifacts) {
            var e = a.evidence().getFirst();
            cites.put(a.id(), e.sourcePath() + " [" + e.lineStart() + "," + e.lineEnd() + "] " + e.precision());
        }
        return cites;
    }

    private void write(String relative, String content) throws Exception {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
