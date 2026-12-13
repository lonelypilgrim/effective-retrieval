package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * T001 (SC-011, research R1) — assert the committed real-JDK fixture HTML is genuinely
 * {@code javadoc}-generated (the JDK-25 generator marker) and that the regen script + README record
 * the exact invocation + pinned JDK major. Catches a stale hand-edit (the 149 lesson).
 */
class JavadocFixtureProvenanceTest {

    private static final Path FIXTURE = Path.of(
            "src/test/resources/fixtures/javadoc-matrix");

    @Test
    void generatedHtmlCarriesTheJdk25GeneratorMarker() throws Exception {
        Path apiHtml = FIXTURE.resolve("apidocs/org/example/matrix/Api.html");
        assertThat(Files.exists(apiHtml)).as("matrix apidocs were generated").isTrue();

        String html = Files.readString(apiHtml);
        // The real javadoc tool emits <meta name="generator" content="javadoc/...">; a hand-edit drops it.
        assertThat(html).contains("<meta name=\"generator\" content=\"javadoc/");
        // JDK-25-generated pages embed external links to the JDK 25 API docs — a coarse JDK-major guard.
        assertThat(html).contains("docs.oracle.com/en/java/javase/25/docs/api");
    }

    @Test
    void everyGeneratedClassPageCarriesTheGeneratorMarker() throws Exception {
        Path apidocs = FIXTURE.resolve("apidocs/org/example/matrix");
        try (Stream<Path> pages = Files.list(apidocs)) {
            List<Path> typePages = pages
                    .filter(p -> p.getFileName().toString().endsWith(".html"))
                    .filter(p -> !p.getFileName().toString().startsWith("package-"))
                    .toList();
            assertThat(typePages).isNotEmpty();
            for (Path page : typePages) {
                assertThat(Files.readString(page))
                        .as("generator marker in " + page)
                        .contains("<meta name=\"generator\" content=\"javadoc/");
            }
        }
    }

    @Test
    void regenScriptAndReadmeRecordTheInvocationAndPinnedJdkMajor() throws Exception {
        String regen = Files.readString(FIXTURE.resolve("REGENERATE.sh"));
        assertThat(regen).contains("javadoc");
        assertThat(regen).contains("-sourcepath");
        assertThat(regen).contains("PINNED JDK MAJOR: 25");

        String readme = Files.readString(FIXTURE.resolve("README.md"));
        assertThat(readme).contains("Pinned JDK major: 25");
    }
}
