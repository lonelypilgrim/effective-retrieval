package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T016, FR-004, JLS 6.3): a class's own and inherited member types are in scope in its body, not in
 * its header. A header name (supertype argument, type bound, class annotation) resolves in the enclosing scope, so
 * the same simple name can mean two different types on two adjacent lines.
 */
class ReferencesTypeHeaderScopeTest {

    private static final String BASE = """
            package t;

            public class Base<X> {
                public static class Node {
                }
            }
            """;

    private static final String GRAPH = """
            package t;

            public class Graph extends Base<Node> { // @header
                Node body; // @body
            }
            """;

    private static final String TREE = """
            package t;

            public class Tree<X extends Leaf> implements Comparable<Leaf> { // @header
                static class Leaf {
                }

                Leaf leaf;

                public int compareTo(Leaf other) {
                    return 0;
                }
            }
            """;

    private static final String OWNER = """
            package t;

            public class Owner {
                public static class Nested {
                    public static final int X = 2;
                }
            }
            """;

    private static final String CHAINED = """
            package t;

            import o.Nested;

            @A(Nested.X) // @header
            public class Chained extends Owner {
                int body = Nested.X; // @body
            }
            """;

    static ReferencesTypeFixtures.Result fixture(Path project) throws Exception {
        return ReferencesTypeFixtures.on(project,
                "t/Node.java", "package t;\n\npublic class Node {\n}\n",
                "t/Leaf.java", "package t;\n\npublic class Leaf {\n}\n",
                "t/Base.java", BASE,
                "t/Graph.java", GRAPH,
                "t/Tree.java", TREE,
                "o/Nested.java", "package o;\n\npublic class Nested {\n    public static final int X = 1;\n}\n",
                "t/A.java", "package t;\n\npublic @interface A {\n    int value();\n}\n",
                "t/Owner.java", OWNER,
                "t/Chained.java", CHAINED);
    }

    @Test
    void anInheritedMemberTypeIsInScopeInTheBodyButNotInTheHeader(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);

        // Feature 492: both are Graph's links now. The header site is a type-level site (no member); the Base.Node
        // link holds the body field only, so no header site folded into it.
        assertThat(result.lines()).filteredOn(line -> line.startsWith("java.class:t.Graph ")).containsExactlyInAnyOrder(
                "java.class:t.Graph -> java.class:t.Node [supertype-arg] n=1 EXACT @3 m=[] leaf",
                "java.class:t.Graph -> java.class:t.Base.Node [field] n=1 EXACT @4 m=[java.field:t.Graph#body] leaf");
    }

    @Test
    void anOwnMemberTypeIsNotInScopeInTheHeader(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);

        // The bound and the interface argument name the top-level Leaf; in the body, Leaf is Tree.Leaf, a
        // self-reference that emits nothing.
        assertThat(result.lines()).filteredOn(line -> line.startsWith("java.") && line.contains("t.Tree"))
                .containsExactlyInAnyOrder(
                        "java.class:t.Tree -> java.class:t.Leaf [supertype-arg, type-bound] n=2 EXACT @3 m=[] leaf");
    }

    @Test
    void aHeaderChainResolvesInTheEnclosingScopeAndABodyChainSeesTheInheritedMemberType(@TempDir Path project)
            throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);

        // Feature 492 (US4, 490's leftover): the class annotation's Nested.X is a header chain, so the import wins
        // there (490 resolved it as the body would, to Owner.Nested, and called the import unused). In the body,
        // the inherited member type still shadows the import.
        assertThat(result.lines()).filteredOn(line -> line.startsWith("java.class:t.Chained ")
                && line.contains("Nested")).containsExactlyInAnyOrder(
                "java.class:t.Chained -> java.class:o.Nested [import-used, static-member] n=2 EXACT @5 m=[] leaf",
                "java.class:t.Chained -> java.class:t.Owner.Nested [static-member] n=1 EXACT @7"
                        + " m=[java.field:t.Chained#body] leaf");
    }

    @Test
    void theHeaderStillRecordsTheMemberTypeProbesItSkipped(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);

        // A member type Node added to Graph later must re-link Graph, though the header skipped it (FR-010).
        assertThat(result.keys("t/Graph.java")).contains("type:t.Graph.Node", "type:t.Base.Node", "type:t.Node");
    }
}
