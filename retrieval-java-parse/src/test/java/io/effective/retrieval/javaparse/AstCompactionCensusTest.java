package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.metamodel.BaseNodeMetaModel;
import com.github.javaparser.metamodel.JavaParserMetaModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 486 (TQ-007, data-model invariants C1–C4): compaction over every node kind JavaParser
 * 3.28.2 builds from Java 21 source, through the real release seam.
 *
 * <ul>
 *   <li>C1: after the release, no node holds an empty list other than the shared one;
 *   <li>C2: no non-empty list is replaced, copied or reordered;
 *   <li>C4: a second compaction writes nothing;
 *   <li>observer counts per node are unchanged.
 * </ul>
 */
class AstCompactionCensusTest {

    private static final Path FIXTURES = Path.of("src/test/resources/compaction");
    private static final List<Path> FIXTURE_FILES =
            List.of(FIXTURES.resolve("AllNodeKinds.java"), FIXTURES.resolve("mod/module-info.java"));

    /**
     * Concrete node classes the fixtures cannot contain, each with its reason. Everything else
     * concrete in the metamodel must appear.
     */
    private static final Map<String, String> NEVER_BUILT_FROM_JAVA_21 = Map.of(
            "UnparsableStmt", "built only by error recovery, never from valid source",
            "MatchAllPatternExpr", "the unnamed pattern '_' is Java 22",
            "MarkdownComment", "'///' Markdown doc comments are Java 23");

    private final AstCompaction compaction = AstCompaction.forTesting(AstCompaction.Mode.NODES);

    @Test
    void theFixturesContainEveryConcreteNodeKind() throws IOException {
        Set<String> expected = new TreeSet<>();
        for (BaseNodeMetaModel model : JavaParserMetaModel.getNodeMetaModels()) {
            if (!model.isAbstract()) {
                expected.add(model.getTypeName());
            }
        }
        expected.removeAll(NEVER_BUILT_FROM_JAVA_21.keySet());

        Set<String> seen = new TreeSet<>();
        for (Path file : FIXTURE_FILES) {
            for (Node node : NodeListFields.allNodes(parseRaw(file))) {
                seen.add(node.getClass().getSimpleName());
            }
        }

        assertThat(seen).containsAll(expected);
    }

    @Test
    void afterTheReleaseNoNodeHoldsAnEmptyListOtherThanTheSharedOne() throws IOException {
        for (Path file : FIXTURE_FILES) {
            CompilationUnit unit = new JavaParserBackend(compaction).parse(file, LanguageLevel.JAVA_21, 0).compilationUnit().orElseThrow();

            assertFullyCompacted(unit, true);
        }
    }

    /** The comment-less band: a ≥ 64 KiB file parsed without comment attribution. */
    @Test
    void aLargeCommentLessUnitIsFullyCompacted(@TempDir Path dir) throws IOException {
        StringBuilder source = new StringBuilder("package big;\n/** type doc */\npublic class Big {\n");
        for (int i = 0; source.length() < 64 * 1024 + 1; i++) {
            source.append("    // comment ").append(i).append("\n    int m").append(i)
                    .append("(int a) { return a + ").append(i).append("; }\n");
        }
        source.append("}\n");
        Path file = dir.resolve("Big.java");
        Files.writeString(file, source);

        CompilationUnit unit = new JavaParserBackend(compaction).parse(file, LanguageLevel.JAVA_21, 1).compilationUnit().orElseThrow();

        assertThat(Files.size(file)).isGreaterThanOrEqualTo(64 * 1024);
        assertFullyCompacted(unit, false);
    }

    @Test
    void nonEmptyListsKeepTheirIdentityAndObserverCountsAreUnchanged() throws IOException {
        for (Path file : FIXTURE_FILES) {
            CompilationUnit unit = parseRaw(file);
            List<Node> nodes = NodeListFields.allNodes(unit);
            Map<Node, List<Object>> before = new IdentityHashMap<>();
            Map<Node, Integer> observersBefore = new IdentityHashMap<>();
            for (Node node : nodes) {
                before.put(node, NodeListFields.values(node));
                observersBefore.put(node, ((List<?>) NodeListFields.values(node).get(2)).size());
            }

            LexerStateReleaser.release(unit, compaction);

            for (Node node : nodes) {
                List<Object> was = before.get(node);
                List<Object> now = NodeListFields.values(node);
                for (int i = 0; i < was.size(); i++) {
                    if (!((List<?>) was.get(i)).isEmpty()) {
                        assertThat(now.get(i)).as(NodeListFields.NAMES.get(i) + " of " + node.getClass().getSimpleName())
                                .isSameAs(was.get(i));
                    }
                }
                assertThat(((List<?>) now.get(2)).size()).isEqualTo(observersBefore.get(node));
            }
        }
    }

    @Test
    void aSecondCompactionWritesNothing() throws IOException {
        CompilationUnit unit = new JavaParserBackend(compaction)
                .parse(FIXTURE_FILES.getFirst(), LanguageLevel.JAVA_21, 0).compilationUnit().orElseThrow();
        List<Node> nodes = NodeListFields.allNodes(unit);
        Map<Node, List<Object>> first = new IdentityHashMap<>();
        for (Node node : nodes) {
            first.put(node, NodeListFields.values(node));
        }

        for (Node node : nodes) {
            compaction.compact(node);
        }

        for (Node node : nodes) {
            List<Object> was = first.get(node);
            List<Object> now = NodeListFields.values(node);
            for (int i = 0; i < was.size(); i++) {
                assertThat(now.get(i)).isSameAs(was.get(i));
            }
        }
    }

    private static void assertFullyCompacted(CompilationUnit unit, boolean hasComments) {
        List<Node> nodes = NodeListFields.allNodes(unit);
        List<String> offenders = new ArrayList<>();
        int shared = 0;
        int comments = 0;
        for (Node node : nodes) {
            for (String field : NodeListFields.uncompactedEmpty(node)) {
                offenders.add(node.getClass().getSimpleName() + "." + field);
            }
            shared += NodeListFields.sharedCount(node);
            if (node instanceof Comment) {
                comments++;
            }
        }
        assertThat(offenders).isEmpty();
        assertThat(shared).isPositive();
        if (hasComments) {
            assertThat(comments).as("comments are visited too").isPositive();
        }
    }

    private static CompilationUnit parseRaw(Path file) throws IOException {
        return new JavaParser(new ParserConfiguration().setLanguageLevel(LanguageLevel.JAVA_21))
                .parse(file).getResult().orElseThrow();
    }
}
