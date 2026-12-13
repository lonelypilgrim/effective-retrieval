package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (T043, FR-014(a)) — the oracle that decides whether the 64–128 KiB band ships.
 *
 * <p>In that band the parser is configured without comment attribution. It is NOT configured without
 * the language-level post-processor: the source branch did that too, and the first final review
 * proved it changes {@code var} typing and therefore {@code calls} edges. This test's arms reflect
 * what actually ships.
 *
 * <p><b>What had to be established first.</b> An earlier revision of this feature's spec claimed the
 * omission loses Javadoc facts. Measured and retracted: nothing in production reads AST comments
 * (see {@code AstCommentConsumerGuardTest}). The risk that survives measurement is different and
 * sharper — comment attribution changes what the parser hangs off a node, and if a node's REPORTED
 * RANGE moves when comments are detached, every evidence line number in that band moves with it.
 * That is what this test measures, and the band is enabled only because this passes.
 *
 * <p>This is a different property from {@code LexerStateReleaserTest}'s range comparison, which
 * contrasts release against no-release. Using that test as this oracle would have shipped the band
 * on evidence about an unrelated change — the pre-implementation gate caught exactly that.
 */
class CommentAttributionRangeTest {

    private static final String COMMENT_RICH = """
            package p;

            // `var` is here deliberately. The first final review found that stripping the
            // language-level processor in this band turned a `var` local into a ClassOrInterfaceType
            // named "var" — a silent calls-edge change — and THIS fixture could not see it because it
            // contained no `var`. It does now, so the band's configuration is compared on a file that
            // exercises the construct that broke.

            import java.util.List;

            /**
             * Type Javadoc, attached to the type when attribution is on and orphaned when it is off.
             *
             * @param <T> a type parameter, so the Javadoc has structure
             */
            @Deprecated
            public class Rich<T extends Comparable<T>> {

                // a line comment before a field
                private final List<T> values; // and a trailing one

                /* a block comment before a constructor */
                public Rich(List<T> values) {
                    this.values = values;
                }

                /**
                 * Method Javadoc.
                 */
                public T max() {
                    // a comment inside a body
                    var snapshot = values;
                    return snapshot.stream()
                            /* inside an expression */
                            .max(Comparable::compareTo)
                            .orElseThrow();
                }

                static final class Nested {
                    /** Javadoc on a nested member. */
                    void inner() {
                    }
                    // a trailing comment at the end of a type
                }
                // a comment at the very end of the file
            }
            """;

    @Test
    void nodeRangesAreIdenticalWithAndWithoutCommentAttribution(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Rich.java");
        Files.writeString(file, COMMENT_RICH);

        Map<String, String> attributed = ranges(parse(file, true));
        Map<String, String> detached = ranges(parse(file, false));

        assertThat(attributed).as("sanity: the reference parse produced ranges").isNotEmpty();
        assertThat(detached)
                .as("every node's range with comment attribution and the language-level processor "
                        + "REMOVED, compared to a fully configured parse. If this ever fails, the "
                        + "band does not ship: the alternative is evidence line numbers that move "
                        + "for files between the uncache threshold and the parse cap (FR-014).")
                .containsExactlyInAnyOrderEntriesOf(attributed);
    }

    @Test
    void detachingCommentsIsWhatMakesTheComparisonMeaningful(@TempDir Path dir) throws IOException {
        // Guards the test itself: if both arms produced the same node set, the comparison above would
        // be trivially true and would keep passing after the band's configuration stopped differing.
        Path file = dir.resolve("Rich.java");
        Files.writeString(file, COMMENT_RICH);

        assertThat(parse(file, true).getAllComments())
                .as("the attributed arm really does carry comments")
                .isNotEmpty();
        assertThat(parse(file, false).getAllComments())
                .as("and the detached arm really does not — otherwise the two arms are the same parse")
                .isEmpty();
    }

    private static CompilationUnit parse(Path file, boolean attributeComments) throws IOException {
        ParserConfiguration configuration = new ParserConfiguration().setLanguageLevel(LanguageLevel.JAVA_21);
        if (!attributeComments) {
            // Exactly the band's shipped configuration: comments off, every processor retained.
            configuration.setAttributeComments(false);
        }
        return new JavaParser(configuration).parse(file).getResult().orElseThrow();
    }

    /**
     * Ranges of every NON-COMMENT node, keyed by ordinal among non-comment nodes plus class name.
     *
     * <p>Comment nodes are excluded deliberately, and the reason is the finding this test produced.
     * A first draft keyed by raw walk ordinal and failed — but the difference was not a moved range.
     * The attributed walk visits 74 nodes and the detached one 71, the three extra being
     * {@code LineComment} nodes attached as children; every non-comment node had an IDENTICAL range
     * and was simply shifted three positions in the key space. Comments carry no extracted fact (see
     * {@code AstCommentConsumerGuardTest}), so their presence is the intended difference between the
     * two arms, and comparing them would make the test assert that the band does nothing.
     */
    private static Map<String, String> ranges(CompilationUnit unit) {
        Map<String, String> ranges = new LinkedHashMap<>();
        int[] index = {0};
        unit.walk(node -> {
            if (node instanceof com.github.javaparser.ast.comments.Comment) {
                return;
            }
            ranges.put((index[0]++) + ":" + node.getClass().getSimpleName(),
                    node.getRange().map(Object::toString).orElse("<none>"));
        });
        return ranges;
    }
}
