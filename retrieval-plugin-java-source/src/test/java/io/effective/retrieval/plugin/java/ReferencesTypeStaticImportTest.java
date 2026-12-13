package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T017, research R4): a single static import is used iff its member name occurs as a non-variable
 * identifier; an on-demand one iff such an identifier names a member of the imported type. The member set is
 * every field, enum constant and method name, static or not: an instance member's name counts as a use (R4's
 * approximation, asserted here so a change to it is deliberate). The use folds as {@code import-used}; an unused
 * static import is {@code import-unused} on every top-level type. On-demand uses are {@code INFERRED}.
 *
 * <p>Feature 492: the link is the type's; each member whose identifier used the import is in {@code members}, and the
 * import is counted once.
 */
class ReferencesTypeStaticImportTest {

    private static final String CONSTS = """
            package p;

            public class Consts {
                public static final int MAX = 9;
                public static final int MIN = 0;

                public int size() {
                    return 0;
                }
            }
            """;

    private static final String LEVEL = "package p;\n\npublic enum Level {\n    LOW, HIGH\n}\n";

    private static String user(String name, String importLine, String body) {
        return "package u;\n\n" + importLine + "\n\npublic class " + name + " {\n" + body + "}\n";
    }

    static ReferencesTypeFixtures.Result fixture(Path project) throws Exception {
        return ReferencesTypeFixtures.on(project,
                "p/Consts.java", CONSTS,
                "p/Level.java", LEVEL,
                "u/SingleUsed.java", user("SingleUsed", "import static p.Consts.MAX;",
                        "    int a() {\n        return MAX;\n    }\n\n    int b() {\n        return MAX + 1;\n    }\n"),
                "u/SingleUnused.java", user("SingleUnused", "import static p.Consts.MAX;", ""),
                "u/SingleShadowed.java", user("SingleShadowed", "import static p.Consts.MAX;",
                        "    int a() {\n        int MAX = 1;\n        return MAX;\n    }\n"),
                "u/StarUsed.java", user("StarUsed", "import static p.Consts.*;",
                        "    int a() {\n        return MIN;\n    }\n"),
                "u/StarUnused.java", user("StarUnused", "import static p.Consts.*;",
                        "    int a() {\n        return other();\n    }\n\n    int other() {\n        return 0;\n    }\n"),
                "u/EnumStar.java", user("EnumStar", "import static p.Level.*;",
                        "    Object a() {\n        return HIGH;\n    }\n"),
                "u/InstanceStar.java", user("InstanceStar", "import static p.Consts.*;",
                        "    int a() {\n        return size();\n    }\n"));
    }

    @Test
    void staticImportsFoldAsUsedOrUnusedExactlyAsResearchR4States(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);

        assertThat(result.lines()).filteredOn(line -> line.contains(":u."))
                .containsExactlyInAnyOrder(
                        // Used in two members: one link, the import its only (and evidence) site, both members.
                        "java.class:u.SingleUsed -> java.class:p.Consts [import-used] n=1 EXACT @3"
                                + " m=[java.method:u.SingleUsed#a(), java.method:u.SingleUsed#b()] leaf",
                        "java.class:u.SingleUnused -> java.class:p.Consts [import-unused] n=1 importOnly EXACT @3"
                                + " m=[] exclude",
                        // The local MAX obscures the imported constant: the import is unused.
                        "java.class:u.SingleShadowed -> java.class:p.Consts [import-unused] n=1 importOnly EXACT @3"
                                + " m=[] exclude",
                        "java.class:u.StarUsed -> java.class:p.Consts [import-used] n=1 INFERRED @3"
                                + " m=[java.method:u.StarUsed#a()] leaf",
                        // other() is no member of Consts: the on-demand import is unused.
                        "java.class:u.StarUnused -> java.class:p.Consts [import-unused] n=1 importOnly INFERRED @3"
                                + " m=[] exclude",
                        "java.class:u.EnumStar -> java.enum:p.Level [import-used] n=1 INFERRED @3"
                                + " m=[java.method:u.EnumStar#a()] leaf",
                        // R4's approximation: an instance method's name counts as a use.
                        "java.class:u.InstanceStar -> java.class:p.Consts [import-used] n=1 INFERRED @3"
                                + " m=[java.method:u.InstanceStar#a()] leaf");
    }

    @Test
    void staticImportsRecordPerIdentifierMemberProbes(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);

        assertThat(result.keys("u/SingleUnused.java")).contains("type:p.Consts",
                JavaResolutionKeys.fieldPresence("p.Consts", "MAX"),
                JavaResolutionKeys.methodAllArity("p.Consts", "MAX"));
        // An on-demand import probes each candidate identifier, so a constant added later flips it to used.
        assertThat(result.keys("u/StarUnused.java")).contains(
                JavaResolutionKeys.fieldPresence("p.Consts", "other"),
                JavaResolutionKeys.methodAllArity("p.Consts", "other"));
        assertThat(result.keys("u/EnumStar.java")).contains(JavaResolutionKeys.fieldPresence("p.Level", "HIGH"));
    }
}
