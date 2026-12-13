package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 486 (TQ-008, tree dump; spec US2): a compacted tree reads exactly like an uncompacted one.
 * It is walked, printed, searched, cloned and compared, and every result is identical.
 *
 * <p>Before comparing, each case proves the compacted arm really is compacted and the other is not,
 * so a compactor that does nothing cannot pass (plan gate r1).
 */
class AstCompactionEquivalenceTest {

    private static final Path SOURCES = Path.of("src/main/java/io/effective/retrieval/javaparse");

    static Stream<Path> sources() {
        return Stream.of(
                Path.of("src/test/resources/compaction/AllNodeKinds.java"),
                Path.of("src/test/resources/compaction/mod/module-info.java"),
                SOURCES.resolve("ParseService.java"),
                SOURCES.resolve("JavaParserBackend.java"),
                SOURCES.resolve("ParseContext.java"));
    }

    @ParameterizedTest
    @MethodSource("sources")
    void aCompactedTreeReadsExactlyLikeAnUncompactedOne(Path file) throws IOException {
        CompilationUnit compacted = parse(file, AstCompaction.forTesting(AstCompaction.Mode.NODES));
        CompilationUnit plain = parse(file, AstCompaction.NONE);

        assertThat(sharedFields(compacted)).as("the compacted arm is compacted").isPositive();
        assertThat(sharedFields(plain)).as("the uncompacted arm is not").isZero();

        assertThat(dump(compacted)).isEqualTo(dump(plain));
        assertThat(compacted.toString()).isEqualTo(plain.toString());
        assertThat(compacted).isEqualTo(plain);
        assertThat(compacted.hashCode()).isEqualTo(plain.hashCode());
        assertThat(compacted.findAll(AnnotationExpr.class)).hasSameSizeAs(plain.findAll(AnnotationExpr.class));
        assertThat(compacted.findAll(MethodCallExpr.class)).hasSameSizeAs(plain.findAll(MethodCallExpr.class));
        assertThat(compacted.getAllContainedComments()).hasSameSizeAs(plain.getAllContainedComments());

        // A clone is not a faithful copy of comment placement even uncompacted, so it is compared with
        // the uncompacted arm's clone, not with the original.
        CompilationUnit copy = compacted.clone();
        assertThat(sharedFields(copy)).as("a clone builds fresh, uncompacted nodes").isZero();
        assertThat(dumpWithoutRanges(copy)).isEqualTo(dumpWithoutRanges(plain.clone()));
        assertThat(copy).isEqualTo(plain.clone());
    }

    private static CompilationUnit parse(Path file, AstCompaction compaction) throws IOException {
        return new JavaParserBackend(compaction).parse(file, LanguageLevel.JAVA_21, 0).compilationUnit().orElseThrow();
    }

    private static int sharedFields(CompilationUnit unit) {
        int shared = 0;
        for (Node node : NodeListFields.allNodes(unit)) {
            shared += NodeListFields.sharedCount(node);
        }
        return shared;
    }

    /** One line per node, in tree order: path, class, range, comment, orphans, observers. */
    private static List<String> dump(CompilationUnit unit) {
        List<String> lines = new ArrayList<>();
        dump(unit, "0", true, lines);
        return lines;
    }

    private static List<String> dumpWithoutRanges(CompilationUnit unit) {
        List<String> lines = new ArrayList<>();
        dump(unit, "0", false, lines);
        return lines;
    }

    private static void dump(Node node, String path, boolean ranges, List<String> lines) {
        StringBuilder line = new StringBuilder(path).append(' ').append(node.getClass().getSimpleName());
        if (ranges) {
            line.append(' ').append(node.getRange().map(Object::toString).orElse("-"));
        }
        line.append(" parent=").append(node.getParentNode().map(p -> p.getClass().getSimpleName()).orElse("-"));
        node.getComment().ifPresent(c -> line.append(" comment=").append(describe(c)));
        for (Comment orphan : node.getOrphanComments()) {
            line.append(" orphan=").append(describe(orphan));
        }
        line.append(" observers=").append(observerClasses(node));
        lines.add(line.toString());
        List<Node> children = node.getChildNodes();
        for (int i = 0; i < children.size(); i++) {
            dump(children.get(i), path + "." + i, ranges, lines);
        }
    }

    private static String describe(Comment comment) {
        return comment.getClass().getSimpleName() + ":" + comment.getContent().strip();
    }

    private static List<String> observerClasses(Node node) {
        List<String> classes = new ArrayList<>();
        for (Object observer : (List<?>) NodeListFields.values(node).get(2)) {
            classes.add(observer.getClass().getName());
        }
        return classes;
    }
}
