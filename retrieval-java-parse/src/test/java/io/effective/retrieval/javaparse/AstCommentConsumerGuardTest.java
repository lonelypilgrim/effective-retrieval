package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (T044, FR-014(b)) — nothing in production reads AST comments, which is why detaching
 * them in the 64–128 KiB band costs no extracted fact.
 *
 * <p><b>This is a retraction turned into a guard.</b> An earlier revision of this feature's spec
 * asserted that the band silently loses Javadoc facts, because ER does serve Javadoc. Measured: the
 * Javadoc plugin parses generated HTML with Jsoup, and no production source anywhere reads
 * JavaParser's comment APIs. The claim was wrong and was retracted — but "true today" is not a
 * property a feature can rely on, so it is pinned here. A future extractor that starts reading AST
 * comments would under-extract in the band, and it will fail this test instead of shipping.
 *
 * <p>The parse seam itself is exempt: {@link LexerStateReleaser} calls {@code getAllComments()}
 * precisely to drop the token state comments pin, which is the opposite of consuming them.
 */
class AstCommentConsumerGuardTest {

    /**
     * JavaParser APIs that read comment CONTENT or structure from a parsed unit.
     *
     * <p>Deliberately specific. A first draft matched the bare type names {@code LineComment} and
     * {@code BlockComment} and reported {@code GradleProjectRootDetector.stripLineComment} — a
     * raw-text helper for build files that has nothing to do with JavaParser. A guard that cries
     * wolf gets deleted, so the patterns are either call sites ({@code .getX(}) or the AST comment
     * PACKAGE, both of which require the parser to be involved.
     */
    private static final List<String> COMMENT_APIS = List.of(
            ".getJavadoc(", ".getComment(", ".getAllComments(", ".getOrphanComments(",
            ".getAllContainedComments(", "com.github.javaparser.ast.comments");

    /** The one file allowed to touch them, and why. */
    private static final String RELEASER = "LexerStateReleaser.java";

    @Test
    void noProductionSourceConsumesAstComments(@TempDir Path unused) throws IOException {
        Path repositoryRoot = Path.of("..").toRealPath();
        List<String> offenders = new ArrayList<>();
        int scanned = 0;

        try (Stream<Path> modules = Files.list(repositoryRoot)) {
            for (Path module : modules.filter(Files::isDirectory).toList()) {
                Path main = module.resolve("src/main/java");
                if (!Files.isDirectory(main)) {
                    continue;
                }
                try (Stream<Path> sources = Files.walk(main)) {
                    for (Path source : sources.filter(p -> p.toString().endsWith(".java")).toList()) {
                        scanned++;
                        if (source.getFileName().toString().equals(RELEASER)) {
                            continue;
                        }
                        String text = Files.readString(source);
                        for (String api : COMMENT_APIS) {
                            if (text.contains(api)) {
                                offenders.add(repositoryRoot.relativize(source) + " uses " + api);
                            }
                        }
                    }
                }
            }
        }

        assertThat(scanned)
                .as("the scan must have read the production tree. `Path.of(\"..\")` resolves relative to "
                        + "the working directory, so if that ever changes this walk finds no "
                        + "src/main/java at all and the negative below passes having examined nothing")
                .isGreaterThan(500);
        assertThat(offenders)
                .as("production code reading JavaParser AST comments. Feature 347 detaches comments "
                        + "for files in the 64-128 KiB band on the grounds that NOTHING consumes "
                        + "them; a new consumer makes that false and would silently under-extract in "
                        + "that band. Either drop the band's comment omission (JavaParserBackend) or "
                        + "exclude the new consumer's files from it — do not delete this test.")
                .isEmpty();
    }

    @Test
    void theGuardWouldNoticeAConsumer(@TempDir Path dir) throws IOException {
        // The assertion above is a negative over a tree that currently contains nothing, so on its own
        // it cannot distinguish "no consumers" from "scan is broken". This runs the same matching over
        // a synthetic source that DOES consume comments.
        Path source = dir.resolve("Consumer.java");
        Files.writeString(source, """
                package p;
                class Consumer {
                    void read(com.github.javaparser.ast.body.MethodDeclaration method) {
                        method.getJavadoc().ifPresent(System.out::println);
                    }

                    void alsoRead(com.github.javaparser.ast.comments.Comment comment) {
                        System.out.println(comment.getContent());
                    }
                }
                """);
        String text = Files.readString(source);
        assertThat(COMMENT_APIS.stream().anyMatch(text::contains))
                .as("the matcher recognises a real comment consumer, so the negative above is live")
                .isTrue();
    }
}
