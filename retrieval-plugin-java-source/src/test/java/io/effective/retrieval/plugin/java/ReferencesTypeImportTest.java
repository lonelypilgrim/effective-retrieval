package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T017, contracts/link.md "Import sites"): a used single-type import folds into each link that
 * resolved a name through it, so the type itself gets no link; an unused one goes to every top-level type of the
 * unit as an {@code importOnly} link marked {@code defaultWalk: "exclude"}. {@code import p.*;} is never a site.
 *
 * <p>Feature 492: the source is the type, so a used import folds once into the type's link (one written site), every
 * non-import link is {@code defaultWalk: "leaf"}, and an import adds no member.
 */
class ReferencesTypeImportTest {

    private static final String THING = "package p;\n\npublic class Thing {\n}\n";

    private static final String USED = """
            package u;

            import p.Thing;

            public class Used {
                Thing first; // @first

                Thing second() { // @second
                    return null;
                }
            }
            """;

    private static final String UNUSED = """
            package u;

            import p.Thing;

            public class Unused {
            }

            class Companion {
            }
            """;

    private static final String OUTER = """
            package p;

            public class Outer {
                public static class Inner {
                }
            }
            """;

    private static final String NESTED = """
            package u;

            import p.Outer;

            public class Nested {
                Outer.Inner held; // @held
            }
            """;

    /** An inherited member type named {@code Outer} shadows the import (JLS 6.4.1), so the import is unused. */
    private static final String SHADOWED = """
            package u;

            import p.Outer;

            public class Shadowed extends Base {
                Outer.Inner held; // @held
            }
            """;

    private static final String BASE = """
            package u;

            public class Base {
                public static class Outer {
                    public static class Inner {
                    }
                }
            }
            """;

    static ReferencesTypeFixtures.Result fixture(Path project) throws Exception {
        return ReferencesTypeFixtures.on(project,
                "p/Thing.java", THING,
                "u/Used.java", USED,
                "u/Unused.java", UNUSED,
                "u/Star.java", "package u;\n\nimport p.*;\n\npublic class Star {\n}\n");
    }

    @Test
    void aUsedImportFoldsOnceIntoTheTypeLinkAndAddsNoMember(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);

        // Two members resolved Thing through the import: one link, the import counted once (n = 2 sites + 1).
        assertThat(result.lines()).filteredOn(line -> line.contains("u.Used")).containsExactly(
                "java.class:u.Used -> java.class:p.Thing [field, import-used, return] n=3 EXACT @"
                        + ReferencesTypeFixtures.lineOf(USED, "@first")
                        + " m=[java.field:u.Used#first, java.method:u.Used#second()] leaf");
    }

    @Test
    void anImportUsedAsTheHeadOfAQualifiedNameFoldsIntoThatLink(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = ReferencesTypeFixtures.on(project,
                "p/Outer.java", OUTER,
                "u/Nested.java", NESTED,
                "u/Shadowed.java", SHADOWED,
                "u/Base.java", BASE);

        // FR-002: the site resolved through `import p.Outer;`, so the import folds into the Outer.Inner link.
        assertThat(result.lines()).filteredOn(line -> line.contains("u.Nested")).containsExactly(
                "java.class:u.Nested -> java.class:p.Outer.Inner [field, import-used] n=2 EXACT @"
                        + ReferencesTypeFixtures.lineOf(NESTED, "@held") + " m=[java.field:u.Nested#held] leaf");
        // The shadowed head resolved to the inherited member type, not through the import, which stays unused.
        assertThat(result.lines()).filteredOn(line -> line.contains("u.Shadowed")).containsExactlyInAnyOrder(
                "java.class:u.Shadowed -> java.class:u.Base.Outer.Inner [field] n=1 EXACT @"
                        + ReferencesTypeFixtures.lineOf(SHADOWED, "@held") + " m=[java.field:u.Shadowed#held] leaf",
                "java.class:u.Shadowed -> java.class:p.Outer [import-unused] n=1 importOnly EXACT @3 m=[] exclude");
    }

    @Test
    void anUnusedImportGoesToEveryTopLevelTypeAsAnImportOnlyLink(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);

        assertThat(result.lines()).filteredOn(line -> line.contains("u.Unused") || line.contains("u.Companion"))
                .containsExactlyInAnyOrder(
                        "java.class:u.Unused -> java.class:p.Thing [import-unused] n=1 importOnly EXACT @3 m=[] exclude",
                        "java.class:u.Companion -> java.class:p.Thing [import-unused] n=1 importOnly EXACT @3 m=[] "
                                + "exclude");
        Link link = result.link("java.class:u.Companion", "java.class:p.Thing");
        assertThat(link.fields()).containsEntry("importOnly", true).containsEntry("defaultWalk", "exclude");
        assertThat(link.evidence().getFirst().snippet()).isEqualTo("import p.Thing;");
        assertThat(link.evidence().getFirst().reason()).isEqualTo("java-source:references_type:import-unused");
    }

    @Test
    void anOnDemandImportAloneIsNoSite(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);

        assertThat(result.lines()).noneMatch(line -> line.contains("u.Star"));
        assertThat(result.keys("u/Star.java")).noneMatch(key -> key.startsWith("type:p"));
    }

    @Test
    void aNonImportLinkIsALeafAndAnImportOnlyLinkIsExcluded(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);

        assertThat(result.link("java.class:u.Used", "java.class:p.Thing").fields())
                .containsEntry("importOnly", false).containsEntry("defaultWalk", "leaf");
        assertThat(result.link("java.class:u.Unused", "java.class:p.Thing").fields())
                .containsEntry("importOnly", true).containsEntry("defaultWalk", "exclude")
                .containsEntry("members", java.util.List.of());
    }

    @Test
    void everyImportRecordsItsTypeKey(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);

        // FR-010: the import's type appearing or vanishing must re-link the importer.
        assertThat(result.keys("u/Used.java")).contains("type:p.Thing");
        assertThat(result.keys("u/Unused.java")).contains("type:p.Thing");
    }
}
