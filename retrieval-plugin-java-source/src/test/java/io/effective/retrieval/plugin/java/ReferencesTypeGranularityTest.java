package io.effective.retrieval.plugin.java;

import static io.effective.retrieval.plugin.java.ReferencesTypeFixtures.TARGET;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 492 (FR-001, FR-002, research R1/R2): the source of a {@code references_type} link is the innermost named,
 * non-local type; its sites fold into one link per (type, target) and the members that held them are the
 * {@code members} facet. The per-kind, per-tier and import cases live in the 490 tests, re-expressed; this one holds
 * the cases granularity itself decides.
 */
class ReferencesTypeGranularityTest {

    private static final String OTHER = "package p;\n\npublic class Other {\n}\n";

    /** Two methods and a field, one on-demand (INFERRED) site and two qualified (EXACT) ones. */
    private static final String FOLD = """
            package g;

            import p.*;

            public class Fold {
                Other z;

                void b(p.Other o) { }

                p.Other a() { return null; }
            }
            """;

    private static final String HOST = """
            package g;

            public class Host {
                static class Inner {
                    t.Target held;
                }

                Object anon() {
                    return new Object() {
                        t.Target inside() { return null; }
                    };
                }

                void local() {
                    class L {
                        t.Target x;
                    }
                }
            }
            """;

    private static final String MIXED = """
            package g;

            public class Mixed extends java.util.ArrayList<t.Target> {
                t.Target held;
            }
            """;

    private static final String MULTI = "package g;\n\npublic class Multi {\n    t.Target a, b;\n}\n";

    /** A site in a multi-variable field's annotation: in the modifiers, so it types every variable. */
    private static final String ANNOTATED = "package g;\n\npublic class Annotated {\n    @Mark(t.Target.CONST) Object p, q;\n}\n";

    private static final String MARK = "package g;\n\npublic @interface Mark {\n    int value();\n}\n";

    private static final String ONLY = "package g;\n\npublic class Only {\n    Object x, y = t.Target.of();\n}\n";

    /** A qualified reference does not use the single-type import, so the import is unused and folds in. */
    private static final String BOTH = """
            package g;

            import t.Target;

            public class Both {
                t.Target held;
            }
            """;

    static ReferencesTypeFixtures.Result fixture(Path project) throws Exception {
        return ReferencesTypeFixtures.on(project,
                "p/Other.java", OTHER,
                "g/Fold.java", FOLD,
                "g/Host.java", HOST,
                "g/Mixed.java", MIXED,
                "g/Multi.java", MULTI,
                "g/Only.java", ONLY,
                "g/Annotated.java", ANNOTATED,
                "g/Mark.java", MARK,
                "g/Both.java", BOTH);
    }

    @Test
    void eachTypeGetsOneLinkPerTargetWithItsMembersAndTheLeafMarking(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);

        assertThat(result.lines()).containsExactlyInAnyOrder(
                // Three sites in a field and two methods: one link, n = 3, members in artifact-id order, the
                // evidence at the first site, EXACT because one site is (the on-demand field alone is INFERRED).
                "java.class:g.Fold -> java.class:p.Other [field, parameter, return] n=3 EXACT @6"
                        + " m=[java.field:g.Fold#z, java.method:g.Fold#a(), java.method:g.Fold#b(p.Other)] leaf",
                // A nested named type is its own source.
                "java.class:g.Host.Inner -> " + TARGET + " [field] n=1 EXACT @5 m=[java.field:g.Host.Inner#held] leaf",
                // An anonymous-class member and a local-class field climb to the enclosing method.
                "java.class:g.Host -> " + TARGET + " [field, return] n=2 EXACT @10"
                        + " m=[java.method:g.Host#anon(), java.method:g.Host#local()] leaf",
                // A header site adds a kind and a count but no member.
                "java.class:g.Mixed -> " + TARGET + " [field, supertype-arg] n=2 EXACT @3"
                        + " m=[java.field:g.Mixed#held] leaf",
                // One written type for two variables: one site, both fields.
                "java.class:g.Multi -> " + TARGET + " [field] n=1 EXACT @4"
                        + " m=[java.field:g.Multi#a, java.field:g.Multi#b] leaf",
                // A site in the modifiers of a two-variable field (the annotation and its argument): both fields.
                "java.class:g.Annotated -> " + TARGET + " [static-member] n=1 EXACT @4"
                        + " m=[java.field:g.Annotated#p, java.field:g.Annotated#q] leaf",
                "java.class:g.Annotated -> java.annotation:g.Mark [annotation] n=1 EXACT @4"
                        + " m=[java.field:g.Annotated#p, java.field:g.Annotated#q] leaf",
                // A site in one variable's initializer belongs to that variable alone.
                "java.class:g.Only -> " + TARGET + " [static-member] n=1 EXACT @4 m=[java.field:g.Only#y] leaf",
                // An unused import plus a body site: one link, not import-only, so a leaf.
                "java.class:g.Both -> " + TARGET + " [field, import-unused] n=2 EXACT @6"
                        + " m=[java.field:g.Both#held] leaf");
    }

    @Test
    void theFoldTakesTheStrongestConfidenceAndTheFirstSiteAsEvidence(@TempDir Path project) throws Exception {
        Link link = fixture(project).link("java.class:g.Fold", "java.class:p.Other");

        assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(link.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.lineStart()).isEqualTo(6);
            assertThat(evidence.snippet()).isEqualTo("Other z;");
            assertThat(evidence.reason()).isEqualTo("java-source:references_type:field");
            assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        });
        assertThat(link.id()).isEqualTo("java.class:g.Fold:references_type:java.class:p.Other");
    }

    @Test
    void noTwoLinksShareASourceAndTarget(@TempDir Path project) throws Exception {
        List<Link> links = fixture(project).links();

        assertThat(links).extracting(link -> link.sourceId() + " " + link.targetId()).doesNotHaveDuplicates();
        assertThat(links).extracting(Link::id).doesNotHaveDuplicates().isSorted();
        assertThat(links).extracting(Link::sourceId).allMatch(id -> id.startsWith("java.class:"));
    }
}
