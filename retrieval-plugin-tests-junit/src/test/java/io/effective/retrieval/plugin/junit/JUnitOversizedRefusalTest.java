package io.effective.retrieval.plugin.junit;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.JavaParseSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (FR-010/FR-027) — the JUnit extractor and a size-refused test file.
 *
 * <p>JUnit is deliberately NOT needled: a JUnit 3 {@code TestCase} subclass and an inherited test
 * carry no in-file annotation, so a byte scan would silently drop them. It does, however, consume the
 * same parse seam, and it reports a failed parse as {@code "syntax error"}. A file the indexer
 * declined to read for size is not a syntax error, and saying so would tell an operator their test
 * sources are broken.
 */
class JUnitOversizedRefusalTest {

    @TempDir
    Path projectRoot;

    @Test
    void anOversizedTestFileIsSkippedWithoutBeingCalledASyntaxError() throws IOException {
        write("src/test/java/com/acme/HugeTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;

                class HugeTest {
                    @Test
                    void t() {
                    }
                }
                """ + "// " + "x".repeat(20_000));
        write("src/test/java/com/acme/SmallTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;

                class SmallTest {
                    @Test
                    void t() {
                    }
                }
                """);

        ProjectProfile profile = new ProjectProfile("t", projectRoot, List.of(), List.of(),
                Map.of(JavaParseSettings.KEY, Map.of(
                        "parseUncacheMinBytes", 2_048,
                        "parseMaxFileBytes", 4_096)),
                List.of(), Map.of(), "h");
        ExtractionContext context = new ExtractionContext(profile, query -> null);

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(projectRoot, context);

        assertThat(artifacts).extracting(Artifact::id)
                .as("the small test still indexes — a refusal skips one file, it does not stop the walk")
                .anyMatch(id -> id.contains("SmallTest"));
        assertThat(artifacts).extracting(Artifact::id)
                .as("and the refused file contributes nothing rather than contributing partially")
                .noneMatch(id -> id.contains("HugeTest"));
        assertThat(context.diagnostics())
                .extracting(Diagnostic::message)
                .as("no diagnostic may describe the refused test file as unparseable")
                .noneMatch(message -> String.valueOf(message).toLowerCase(Locale.ROOT)
                        .contains("syntax error"));
    }

    @Test
    void aGenuinelyBrokenTestFileIsStillReported() throws IOException {
        // Positive control for the negative above.
        write("src/test/java/com/acme/BrokenTest.java",
                "package com.acme;\nclass BrokenTest { this is not java }\n");
        ProjectProfile profile = new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "h");
        ExtractionContext context = new ExtractionContext(profile, query -> null);

        new JUnitTestArtifactExtractor().extract(projectRoot, context);

        assertThat(context.diagnostics())
                .extracting(Diagnostic::message)
                .anyMatch(message -> String.valueOf(message).toLowerCase(Locale.ROOT)
                        .contains("syntax error"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
