package io.effective.retrieval.cli;

import io.effective.retrieval.cli.commands.SourceSearchCommand;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 105 US5: the source-search CLI command renders bounded path:line hits over the shared
 * SourceContentSearchService, states it is a subordinate lexical fallback, requires --project-root, and
 * surfaces the stable source.empty_query diagnostic.
 */
class SourceSearchCommandTest {
    @TempDir
    Path projectRoot;

    @Test
    void rendersBoundedHitsForALiteralMatch() throws IOException {
        write("src/main/webapp/banner.css", ".patient-banner { color: red; }");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        // 126: use --format plain for the human text rendering (default is now JSON)
        int code = run(new String[] {"source-search", "patient-banner", "--project-root", projectRoot.toString(),
                "--format", "plain"}, out, err);

        assertThat(code).isZero();
        String output = out.toString();
        assertThat(output).contains("src/main/webapp/banner.css:1");
        assertThat(output).contains(".patient-banner");
        assertThat(output).contains("subordinate to typed search");
    }

    @Test
    void missingProjectRootIsAUsageError() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int code = run(new String[] {"source-search", "anything"}, out, err);

        assertThat(code).isEqualTo(2);
        assertThat(err.toString()).contains("--project-root");
    }

    @Test
    void emptyQueryRendersTheStableDiagnostic() throws IOException {
        write("src/a.txt", "anything");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        // A quoted blank query is a present-but-blank positional arg.
        // 126: source.empty_query code appears in JSON diagnostics array as well as plain text
        int code = run(new String[] {"source-search", "   ", "--project-root", projectRoot.toString()}, out, err);

        assertThat(code).isZero();
        assertThat(out.toString()).contains("source.empty_query");
    }

    @Test
    void emptyQueryRendersItsRecommendedActionInPlainFormat() throws IOException {
        write("src/a.txt", "anything");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        // Feature 397 (FR-013, C14): the LIVE render of a SERVICE-EMITTED diagnostic, not a
        // synthetic one. Feature 317 put a remediation in `recommendedAction`; it reached
        // `--format json` and never the human surface, and this is the golden that proves it does
        // now. It is a separate test from the one above BECAUSE that one runs in the default JSON
        // format -- where the field was always present -- which is precisely the confusion this
        // renderer gap could hide behind.
        int code = run(new String[] {"source-search", "   ", "--project-root", projectRoot.toString(),
                "--format", "plain"}, out, err);

        assertThat(code).isZero();
        assertThat(out.toString()).contains(
                "  [WARN] source.empty_query: Source-content search requires a non-empty query.\n"
                        + "      -> Provide a non-empty literal substring to search for.\n");
    }

    @Test
    void honorsNarrowingAndBoundOptions() throws IOException {
        write("src/keep/A.css", "needle one");
        write("src/keep/B.java", "needle two");
        write("other/C.css", "needle three");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        // 126: use --format plain for the human text rendering
        int code = run(new String[] {"source-search", "needle", "--project-root", projectRoot.toString(),
                "--path-prefix", "src/keep/", "--extension", "css", "--max-results", "10",
                "--format", "plain"}, out, err);

        assertThat(code).isZero();
        String output = out.toString();
        assertThat(output).contains("src/keep/A.css:1");
        assertThat(output).doesNotContain("src/keep/B.java");
        assertThat(output).doesNotContain("other/C.css");
        assertThat(output).contains("1 match(es)");
    }

    @Test
    void rendersTotalAndMoreAvailableWhenCapped() throws IOException {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            body.append("needle ").append(i).append('\n');
        }
        write("src/big.txt", body.toString());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        // 126: use --format plain for the human text rendering
        int code = run(new String[] {"source-search", "needle", "--project-root", projectRoot.toString(),
                "--max-results", "3", "--format", "plain"}, out, err);

        assertThat(code).isZero();
        assertThat(out.toString()).contains("8 match(es), returned 3 (more available)");
    }

    @Test
    void missingQueryArgumentIsAUsageError() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int code = run(new String[] {"source-search", "--project-root", "/tmp"}, out, err);

        assertThat(code).isEqualTo(2);
        assertThat(err.toString()).contains("query");
    }

    @Test
    void rendersColumnAndSnippetContextForAMatch() throws IOException {
        write("src/ctx.css", ".header {}\n.patient-banner { color: red; }\n.footer {}");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        // 126: use --format plain for the human text rendering
        int code = run(new String[] {"source-search", "patient-banner", "--project-root", projectRoot.toString(),
                "--format", "plain"}, out, err);

        assertThat(code).isZero();
        String output = out.toString();
        assertThat(output).contains("src/ctx.css:2");
        assertThat(output).contains("(col 2)"); // ".patient-banner" → token at column 2
        assertThat(output).contains(".header {}");   // context line before
        assertThat(output).contains(".footer {}");   // context line after
    }

    @Test
    void usageBannerStatesSubordinateFallback() {
        assertThat(SourceSearchCommand.usageLine().toLowerCase()).contains("fallback");
        assertThat(SourceSearchCommand.usageLine().toLowerCase()).contains("subordinate");
    }

    private static int run(String[] args, ByteArrayOutputStream out, ByteArrayOutputStream err) {
        return JavaRetrievalCli.execute(args,
                RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault()),
                new PrintStream(out), new PrintStream(err));
    }

    private void write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
