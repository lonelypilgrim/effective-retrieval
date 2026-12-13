package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.comments.Comment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Post-parse token release must keep evidence ranges and must not leave a TokenRange on comments
 * (those pin the whole JavaToken chain). Disabling storeTokens at parse time is the rejected
 * alternative: it yields empty ranges.
 */
class LexerStateReleaserTest {

    /**
     * Feature 347 (T028) — the assertion the branch's own suite did not make.
     *
     * <p>The tests below check that ranges are <em>present</em> and positive after the release. That
     * is weaker than the requirement: FR-005 says releasing token state must not move a single line,
     * and "present and greater than zero" would still pass if every range shifted by one. This
     * compares, node for node, against a parse that never ran the releaser — which is the only form
     * of the claim that can fail.
     */
    @Test
    void everyNodeRangeIsIdenticalToAParseThatNeverRanTheReleaser(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Rich.java");
        Files.writeString(file, """
                package p;

                import java.util.List;

                /**
                 * Type-level Javadoc, which is attached to the type and whose own token range pins
                 * the whole JavaToken chain if it is not released.
                 */
                @Deprecated
                public class Rich<T extends Comparable<T>> {

                    // a line comment between members
                    private final List<T> values;

                    /* a block comment */
                    public Rich(List<T> values) {
                        this.values = values;
                    }

                    /** Javadoc on a method with a lambda and a nested type reference. */
                    public T max() {
                        return values.stream().max(Comparable::compareTo).orElseThrow();
                    }

                    static final class Nested {
                        void inner() {
                            // trailing comment
                        }
                    }
                }
                """);

        Map<String, String> withoutReleaser = rangesOf(rawParse(file));
        Map<String, String> withReleaser = rangesOf(
                new JavaParserBackend().parse(file, LanguageLevel.JAVA_21).compilationUnit().orElseThrow());

        assertThat(withoutReleaser)
                .as("sanity: the reference parse produced ranges to compare against")
                .isNotEmpty();
        assertThat(withReleaser)
                .as("every node's range after the release, keyed by node class + index, compared to "
                        + "the same parse without the release (FR-005)")
                .containsExactlyInAnyOrderEntriesOf(withoutReleaser);
    }

    /** Parses with tokens stored and NO release — the reference behaviour. */
    private static CompilationUnit rawParse(Path file) throws IOException {
        com.github.javaparser.ParserConfiguration configuration =
                new com.github.javaparser.ParserConfiguration().setLanguageLevel(LanguageLevel.JAVA_21);
        return new com.github.javaparser.JavaParser(configuration).parse(file).getResult().orElseThrow();
    }

    /**
     * Node ranges keyed by a positional identity that is independent of token state: walk order plus
     * node class. Comments are included explicitly because {@code walk} does not visit them and they
     * are the whole reason the releaser exists.
     */
    private static Map<String, String> rangesOf(CompilationUnit unit) {
        Map<String, String> ranges = new LinkedHashMap<>();
        int[] index = {0};
        unit.walk(node -> ranges.put(
                (index[0]++) + ":" + node.getClass().getSimpleName(),
                node.getRange().map(Object::toString).orElse("<none>")));
        int commentIndex = 0;
        for (Comment comment : unit.getAllComments()) {
            ranges.put("comment" + (commentIndex++) + ":" + comment.getClass().getSimpleName(),
                    comment.getRange().map(Object::toString).orElse("<none>"));
        }
        return ranges;
    }

    @Test
    void methodAndTypeRangesSurviveAndTokenRangesAreEmpty(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Commented.java");
        Files.writeString(file, """
                package p;
                /** type doc */
                class Commented {
                    /** method doc */
                    void m() {}
                }
                """);

        ParsedUnit parsed = new JavaParserBackend().parse(file, LanguageLevel.JAVA_21);
        CompilationUnit unit = parsed.compilationUnit().orElseThrow();
        MethodDeclaration method = unit.getType(0).getMethods().get(0);

        assertThat(parsed.success()).isTrue();
        assertThat(method.getRange()).isPresent();
        assertThat(method.getBegin().orElseThrow().line).isGreaterThan(0);
        assertThat(method.getEnd().orElseThrow().line).isGreaterThanOrEqualTo(method.getBegin().orElseThrow().line);
        assertThat(unit.getType(0).getRange()).isPresent();
        assertThat(method.getTokenRange()).isEmpty();
        assertThat(unit.getType(0).getTokenRange()).isEmpty();
        assertThat(unit.getTokenRange()).isEmpty();
    }

    @Test
    void commentsKeepTextButDropTokenRanges(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Doc.java");
        Files.writeString(file, """
                package p;
                /** documented type */
                class Doc {
                    void m() {}
                }
                """);

        CompilationUnit unit = new JavaParserBackend().parse(file, LanguageLevel.JAVA_21)
                .compilationUnit().orElseThrow();

        assertThat(unit.getType(0).getJavadocComment()).isPresent();
        assertThat(unit.getType(0).getJavadocComment().orElseThrow().getContent())
                .contains("documented type");
        for (Comment comment : unit.getAllComments()) {
            assertThat(comment.getTokenRange())
                    .as("comment token range must be released: %s", comment)
                    .isEmpty();
            assertThat(comment.getRange()).isPresent();
        }
    }

    @Test
    void everyWalkedNodeDropsTokensAndKeepsRangeWhenItHadOne(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Walk.java");
        Files.writeString(file, """
                package p;
                class Walk {
                    int field = 1;
                    void m(String arg) { System.out.println(arg); }
                }
                """);

        CompilationUnit unit = new JavaParserBackend().parse(file, LanguageLevel.JAVA_21)
                .compilationUnit().orElseThrow();
        List<Node> walked = new ArrayList<>();
        unit.walk(walked::add);

        assertThat(walked).isNotEmpty();
        for (Node node : walked) {
            assertThat(node.getTokenRange())
                    .as("walked node %s", node.getClass().getSimpleName())
                    .isEmpty();
        }
        assertThat(walked.stream().filter(node -> node.getRange().isPresent()).count())
                .isGreaterThan(5);
    }

    @Test
    void disablingStoreTokensWouldHaveDroppedRanges(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Control.java");
        Files.writeString(file, "package p; class Control { void m() {} }");
        var configuration = new com.github.javaparser.ParserConfiguration()
                .setLanguageLevel(LanguageLevel.JAVA_21)
                .setStoreTokens(false);
        var result = new com.github.javaparser.JavaParser(configuration).parse(file);
        MethodDeclaration method = result.getResult().orElseThrow().getType(0).getMethods().get(0);

        assertThat(method.getRange()).isEmpty();
        assertThat(method.getTokenRange()).isEmpty();
    }
}
