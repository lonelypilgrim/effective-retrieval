package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T015, FR-004, FR-005): a name the JLS tiers cannot decide on uniquely, or that names no in-repo
 * type, is never a link. Each case asserts that no link was emitted and the exact refusal counts. The shared target
 * contributes none: its only type name is its own (a self-reference).
 */
class ReferencesTypeRefusalTest {

    private static Map<String, Integer> counts(int ambiguous, int external, int unresolved) {
        return Map.of("ambiguous", ambiguous, "external", external, "unresolved", unresolved);
    }

    @Test
    void twoCandidatesAtTheOnDemandTierAreAmbiguous(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project,
                "a/Dup.java", "package a;\n\npublic class Dup {\n}\n",
                "b/Dup.java", "package b;\n\npublic class Dup {\n}\n",
                "u/User.java", "package u;\n\nimport a.*;\nimport b.*;\n\npublic class User {\n    Dup dup;\n}\n");

        assertThat(result.lines()).isEmpty();
        assertThat(result.refused()).isEqualTo(counts(1, 0, 0));
        assertThat(result.diagnostic(JavaTypeReferenceLinkExtractor.REFUSED).orElseThrow().details())
                .extractingByKey("samples").asList().singleElement()
                .isEqualTo(Map.of("path", "src/main/java/u/User.java", "line", 7, "name", "Dup",
                        "reason", "ambiguous"));
    }

    @Test
    void twoInheritedMemberTypesAtOneLevelAreAmbiguous(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project,
                "t/Left.java", "package t;\n\npublic interface Left {\n    class Node {\n    }\n}\n",
                "t/Right.java", "package t;\n\npublic interface Right {\n    class Node {\n    }\n}\n",
                "t/Both.java", "package t;\n\npublic class Both implements Left, Right {\n    Node node;\n}\n");

        assertThat(result.lines()).isEmpty();
        assertThat(result.refused()).isEqualTo(counts(1, 0, 0));
    }

    @Test
    void aNameOnlyTheProjectWideFallbackResolvesIsUnresolvedThoughCallsStillLinksIt(@TempDir Path project)
            throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project,
                "other/Hidden.java", "package other;\n\npublic class Hidden {\n    public void run() {\n    }\n}\n",
                "u/User.java", """
                        package u;

                        public class User {
                            void go() {
                                Hidden hidden = null;
                                hidden.run();
                            }
                        }
                        """);

        assertThat(result.lines()).isEmpty();
        assertThat(result.refused()).isEqualTo(counts(0, 0, 1));
        // The calls resolver's fallback still links the call: the refusal is this link's, not calls'.
        List<Link> calls = new JavaCallLinkExtractor().extract(result.context());
        assertThat(calls).anySatisfy(link -> {
            assertThat(link.sourceId()).isEqualTo("java.method:u.User#go()");
            assertThat(link.targetId()).isEqualTo("java.method:other.Hidden#run()");
        });
    }

    @Test
    void aSingleImportOfAnUnindexedTypeIsExternal(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project,
                "u/User.java", "package u;\n\nimport ext.Lib;\n\npublic class User {\n    Lib lib;\n}\n");

        assertThat(result.lines()).isEmpty();
        assertThat(result.refused()).isEqualTo(counts(0, 1, 0));
    }

    @Test
    void aPackageQualifiedNameOutsideTheIndexIsExternal(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project,
                "u/User.java", "package u;\n\npublic class User {\n    ext.Lib lib;\n}\n");

        assertThat(result.lines()).isEmpty();
        assertThat(result.refused()).isEqualTo(counts(0, 1, 0));
    }

    @Test
    void anUnshadowedJavaLangNameIsExternal(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project,
                "u/User.java", "package u;\n\npublic class User {\n    String name;\n}\n");

        assertThat(result.lines()).isEmpty();
        assertThat(result.refused()).isEqualTo(counts(0, 1, 0));
    }

    @Test
    void javadocCommentsAndStringsAreNoSites(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project,
                "t/Prose.java", """
                        package t;

                        /** See {@link Target} and {@code Target.CONST}. */
                        public class Prose {
                            // Target target;
                            /* new Target() */
                            int n = "Target".length();
                        }
                        """);

        assertThat(result.lines()).isEmpty();
        assertThat(result.refused()).isEqualTo(counts(0, 0, 0));
        assertThat(result.diagnostic(JavaTypeReferenceLinkExtractor.REFUSED)).isEmpty();
    }

    @Test
    void aVariableNamedLikeTheTypeObscuresItsStaticMemberAccess(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project,
                "t/Holder.java", "package t;\n\npublic class Holder {\n    protected int Target;\n}\n",
                "t/Local.java", """
                        package t;

                        public class Local {
                            int read() {
                                int Target = 0;
                                Target held = null; // @typeSite
                                return Target.CONST;
                            }
                        }
                        """,
                "t/Inherited.java", """
                        package t;

                        public class Inherited extends Holder {
                            int read() {
                                return Target.CONST;
                            }
                        }
                        """);

        // Obscuring applies to expression names only (JLS 6.4.2): a type position still names the type.
        assertThat(result.lines()).containsExactly(
                "java.class:t.Local -> " + ReferencesTypeFixtures.TARGET + " [local] n=1 EXACT @6"
                        + " m=[java.method:t.Local#read()] leaf");
        assertThat(result.obscured()).isEqualTo(2);
        assertThat(result.refused()).isEqualTo(counts(0, 0, 0));
    }

    @Test
    void aVariableNamedLikeNoTypeIsNotCountedAsObscured(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project,
                "t/Plain.java", """
                        package t;

                        public class Plain {
                            int read(int[] values) {
                                return values.length;
                            }
                        }
                        """);

        assertThat(result.lines()).isEmpty();
        assertThat(result.obscured()).isZero();
        assertThat(result.diagnostic(JavaTypeReferenceLinkExtractor.OBSCURED)).isEmpty();
    }

    @Test
    void selfReferencesIncludingNestedTypesEmitNothing(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project,
                "t/Self.java", """
                        package t;

                        public class Self {
                            Self next;
                            Self.In in;

                            static class In {
                                Self up;
                                In sibling;
                            }
                        }
                        """);

        assertThat(result.lines()).isEmpty();
        assertThat(result.refused()).isEqualTo(counts(0, 0, 0));
    }

    @Test
    void extendsAndImplementsAloneAreNoSites(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project,
                "t/Contract.java", "package t;\n\npublic interface Contract {\n}\n",
                "t/Child.java", "package t;\n\npublic class Child extends Target implements Contract {\n}\n");

        assertThat(result.lines()).isEmpty();
        assertThat(result.refused()).isEqualTo(counts(0, 0, 0));
    }
}
