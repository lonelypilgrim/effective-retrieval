package io.effective.retrieval.tests.incremental;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T029, FR-010, FR-011, SC-005): every probe a {@code references_type} resolution makes is recorded,
 * so an edit to ANOTHER file that changes what a name in the unchanged {@code u/U.java} means re-links it on the
 * bounded path, and the incremental graph equals a fresh full index of the edited tree.
 *
 * <p>The incremental path covers one modified file (an added or deleted file is a full rebuild by design), so a
 * type appears, vanishes or is renamed by editing the file that declares it. Each case asserts: run 2 took
 * {@code INCREMENTAL_REINDEX}; the bounded re-link ran, except where the edit adds a simple name an existing type
 * already has, for which the coordinator deliberately re-links all ({@code colliding_added_simple_name}); the link set
 * equals the full rebuild; and {@code U}'s outgoing {@code references_type} links changed between the seed and the
 * edit, so the equality cannot pass on a fixture whose edit never reached {@code U}.
 *
 * <p>Feature 492 (T025, FR-009): the links come from the type {@code java.class:u.U}, and the summary adds
 * {@code count}, {@code members} and {@code defaultWalk}, so a re-link that kept the sites but lost a member, or
 * the reverse, is visible. The last four cases edit {@code U} itself: a member losing its last site, a member
 * gaining its first, and the type's only site removed.
 */
class ReferencesTypeIncrementalTest {

    private static final String SRC = "src/main/java/";
    private static final String U = SRC + "u/U.java";

    @TempDir
    Path workA;

    @TempDir
    Path workB;

    private static List<RetrievalPlugin> plugins() {
        return List.of(new JavaSourceRetrievalPlugin());
    }

    @FunctionalInterface
    private interface Edit {
        void apply(Path project) throws IOException;
    }

    private static Map<String, String> files(String... pathsAndBodies) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < pathsAndBodies.length; i += 2) {
            out.put(SRC + pathsAndBodies[i], pathsAndBodies[i + 1]);
        }
        return out;
    }

    private static void write(Path root, String rel, String body) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, body);
    }

    private static Edit add(String rel, String body) {
        return project -> write(project, SRC + rel, body);
    }

    private static final String PLACEHOLDER = "\n\nclass Placeholder {\n}\n";

    /** Keeps package p populated, so its last type vanishing or first appearing is not a cardinality fallback. */
    private static final String OTHER = "package p;\n\npublic class Other {\n}\n";

    /** {@code U}'s outgoing references_type links: key → target, sites, importOnly, confidence, count, members, walk. */
    private static Map<String, String> referencesOfU(IndexCapture capture) {
        Map<String, String> out = new TreeMap<>();
        capture.linksByKey().values().stream()
                .filter(link -> link.type().equals("references_type") && link.sourceId().contains(":u.U"))
                .forEach(link -> out.put(link.key(), link.targetId() + " " + link.fields().get("sites") + " "
                        + link.fields().get("importOnly") + " " + link.confidence() + " n=" + link.fields().get("count")
                        + " m=" + link.fields().get("members") + " " + link.fields().get("defaultWalk")));
        return out;
    }

    private Map<String, String> oracle(Map<String, String> seed, Edit edit) throws IOException {
        return oracle(seed, edit, false);
    }

    private Map<String, String> oracle(Map<String, String> seed, Edit edit, boolean collidingName)
            throws IOException {
        Path a = Files.createDirectories(workA.resolve("proj"));
        write(a, "pom.xml", "<project><modelVersion>4.0.0</modelVersion><groupId>u</groupId>"
                + "<artifactId>refs</artifactId><version>1</version></project>\n");
        write(a, "retrieval-profile.yml", "pluginSettings:\n  java-source:\n    referencesType: on\n");
        for (Map.Entry<String, String> file : seed.entrySet()) {
            write(a, file.getKey(), file.getValue());
        }
        IncrementalOracleHarness.index(a, plugins());
        Map<String, String> before = referencesOfU(IncrementalOracleHarness.capture(a));

        edit.apply(a);
        IndexingManifest reindex = IncrementalOracleHarness.index(a, plugins());
        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("run 2 must take the incremental path, or the comparison proves nothing")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(reindex.diagnostics().stream().filter(d -> d.code().equals("index.bounded_relink_fallback")
                        || d.code().equals("index.bounded_relink_disabled")).map(d -> d.message()).toList())
                .as("the bounded re-link ran, or re-linked all only for a colliding added simple name")
                .isEqualTo(collidingName
                        ? List.of("Bounded re-link fell back to re-link-all: colliding_added_simple_name.")
                        : List.of());
        IndexCapture incremental = IncrementalOracleHarness.capture(a);

        Path b = Files.createDirectories(workB.resolve("proj"));
        IncrementalOracleHarness.copyTreeExcludingWorkspace(a, b);
        IncrementalOracleHarness.index(b, plugins());
        IndexCapture full = IncrementalOracleHarness.capture(b);

        assertThat(incremental.linksByKey()).as("incremental links equal the full rebuild")
                .isEqualTo(full.linksByKey());
        assertThat(incremental.artifactsById()).isEqualTo(full.artifactsById());
        Map<String, String> after = referencesOfU(incremental);
        assertThat(after).as("the edit must change U's references_type links (before=%s)", before)
                .isNotEqualTo(before);
        return after;
    }

    private static String user(String imports, String body) {
        return "package u;\n\n" + imports + "\npublic class U {\n" + body + "}\n";
    }

    @Test
    void addingTheTargetLinksIt() throws IOException {
        Map<String, String> after = oracle(files("u/T.java", "package u;" + PLACEHOLDER,
                "u/U.java", user("", "    T t;\n")), add("u/T.java", "package u;\n\npublic class T {\n}\n"));
        assertThat(after.values()).containsExactly("java.class:u.T [field] false EXACT n=1 m=[java.field:u.U#t] leaf");
    }

    @Test
    void deletingTheTargetDropsIt() throws IOException {
        Map<String, String> after = oracle(files("p/Other.java", OTHER, "p/T.java",
                "package p;\n\npublic class T {\n}\n", "u/U.java", user("import p.T;\n", "    T t;\n")),
                add("p/T.java", "package p;\n"));
        assertThat(after).isEmpty();
    }

    @Test
    void renamingTheTargetDropsTheOldNameAndLeavesTheNewOneUnused() throws IOException {
        Map<String, String> after = oracle(files("p/Other.java", OTHER, "p/T.java",
                "package p;\n\npublic class T {\n}\n", "u/U.java", user("import p.*;\n", "    T t;\n")),
                add("p/T.java", "package p;\n\npublic class T2 {\n}\n"));
        assertThat(after).isEmpty();
    }

    @Test
    void anInheritedMemberTypeAddedInAnotherFileTakesOverTheEnclosingArm() throws IOException {
        Map<String, String> after = oracle(files("u/T.java", "package u;\n\npublic class T {\n}\n",
                "u/Base.java", "package u;\n\npublic class Base {\n}\n",
                "u/U.java", "package u;\n\npublic class U extends Base {\n    T t;\n}\n"),
                add("u/Base.java", "package u;\n\npublic class Base {\n    public static class T {\n    }\n}\n"),
                true);
        assertThat(after.values()).containsExactly("java.class:u.Base.T [field] false EXACT n=1 m=[java.field:u.U#t] leaf");
    }

    @Test
    void aSingleImportedTypeAppearingResolvesTheName() throws IOException {
        Map<String, String> after = oracle(files("p/Other.java", OTHER, "p/T.java", "package p;" + PLACEHOLDER,
                "u/U.java", user("import p.T;\n", "    T t;\n")),
                add("p/T.java", "package p;\n\npublic class T {\n}\n"));
        assertThat(after.values()).containsExactly("java.class:p.T [field, import-used] false EXACT n=2 m=[java.field:u.U#t] leaf");
    }

    @Test
    void aSamePackageHomonymBeatsTheOnDemandImport() throws IOException {
        Map<String, String> after = oracle(files("p/T.java", "package p;\n\npublic class T {\n}\n",
                "u/T.java", "package u;" + PLACEHOLDER, "u/U.java", user("import p.*;\n", "    T t;\n")),
                add("u/T.java", "package u;\n\npublic class T {\n}\n"), true);
        assertThat(after.values()).containsExactly("java.class:u.T [field] false EXACT n=1 m=[java.field:u.U#t] leaf");
    }

    @Test
    void anOnDemandTierBecomingAmbiguousDropsTheLink() throws IOException {
        Map<String, String> after = oracle(files("p/T.java", "package p;\n\npublic class T {\n}\n",
                "q/T.java", "package q;" + PLACEHOLDER, "u/U.java", user("import p.*;\nimport q.*;\n", "    T t;\n")),
                add("q/T.java", "package q;\n\npublic class T {\n}\n"), true);
        assertThat(after).isEmpty();
    }

    @Test
    void aFieldAddedToASupertypeObscuresTheQualifier() throws IOException {
        Map<String, String> after = oracle(files("u/T.java", "package u;\n\npublic class T {\n"
                        + "    public static final int MAX = 1;\n}\n",
                "u/Base.java", "package u;\n\npublic class Base {\n}\n",
                "u/U.java", "package u;\n\npublic class U extends Base {\n    int m() {\n        return T.MAX;\n"
                        + "    }\n}\n"),
                add("u/Base.java", "package u;\n\npublic class Base {\n    protected Object T;\n}\n"));
        assertThat(after).isEmpty();
    }

    @Test
    void aStaticConstantAddedUnderAnOnDemandStaticImportMakesItUsed() throws IOException {
        Map<String, String> after = oracle(files("p/Consts.java", "package p;\n\npublic class Consts {\n}\n",
                "u/U.java", user("import static p.Consts.*;\n", "    int m() {\n        return MAX;\n    }\n")),
                add("p/Consts.java", "package p;\n\npublic class Consts {\n    public static final int MAX = 9;\n}\n"));
        assertThat(after.values()).containsExactly("java.class:p.Consts [import-used] false INFERRED n=1 m=[java.method:u.U#m()] leaf");
    }

    @Test
    void aFieldAddedToASupertypeObscuresAStaticallyImportedName() throws IOException {
        // FR-005/FR-010: MAX now names the inherited field, so the static import is no longer used.
        Map<String, String> after = oracle(files("p/Consts.java", "package p;\n\npublic class Consts {\n"
                        + "    public static final int MAX = 9;\n}\n",
                "u/Base.java", "package u;\n\npublic class Base {\n}\n",
                "u/U.java", "package u;\n\nimport static p.Consts.*;\n\npublic class U extends Base {\n"
                        + "    int m() {\n        return MAX;\n    }\n}\n"),
                add("u/Base.java", "package u;\n\npublic class Base {\n    protected int MAX;\n}\n"));
        assertThat(after.values()).containsExactly("java.class:p.Consts [import-unused] true INFERRED n=1 m=[] exclude");
    }

    @Test
    void anEnumConstantAddedUnderAnOnDemandStaticImportMakesItUsed() throws IOException {
        Map<String, String> after = oracle(files("p/Level.java", "package p;\n\npublic enum Level {\n    LOW\n}\n",
                "u/U.java", user("import static p.Level.*;\n", "    Object m() {\n        return HIGH;\n    }\n")),
                add("p/Level.java", "package p;\n\npublic enum Level {\n    LOW, HIGH\n}\n"));
        assertThat(after.values()).containsExactly("java.enum:p.Level [import-used] false INFERRED n=1 m=[java.method:u.U#m()] leaf");
    }

    @Test
    void anImportAddedThenRemovedLeavesNoLink(@TempDir Path workC, @TempDir Path workD) throws IOException {
        Map<String, String> added = oracle(files("p/T.java", "package p;\n\npublic class T {\n}\n",
                "u/U.java", user("", "")), add("u/U.java", user("import p.T;\n", "")));
        assertThat(added.values()).containsExactly("java.class:p.T [import-unused] true EXACT n=1 m=[] exclude");

        // The second step reuses the edited tree: remove the import again, incremental vs full.
        workA = workC;
        workB = workD;
        Map<String, String> removed = oracle(files("p/T.java", "package p;\n\npublic class T {\n}\n",
                "u/U.java", user("import p.T;\n", "")), add("u/U.java", user("", "")));
        assertThat(removed).isEmpty();
    }

    private static final String SAME_PACKAGE_T = "package u;\n\npublic class T {\n}\n";

    @Test
    void aMemberLosingItsLastSiteLeavesTheMembersAndTheCount() throws IOException {
        Map<String, String> after = oracle(files("u/T.java", SAME_PACKAGE_T,
                "u/U.java", user("", "    T a;\n\n    T b() {\n        return null;\n    }\n")),
                add("u/U.java", user("", "    T a;\n\n    Object b() {\n        return null;\n    }\n")));
        assertThat(after.values()).containsExactly("java.class:u.T [field] false EXACT n=1 m=[java.field:u.U#a] leaf");
    }

    @Test
    void aMemberGainingItsFirstSiteJoinsTheMembers() throws IOException {
        Map<String, String> after = oracle(files("u/T.java", SAME_PACKAGE_T,
                "u/U.java", user("", "    T a;\n\n    void c() {\n    }\n")),
                add("u/U.java", user("", "    T a;\n\n    void c() {\n        T x = null;\n    }\n")));
        assertThat(after.values()).containsExactly(
                "java.class:u.T [field, local] false EXACT n=2 m=[java.field:u.U#a, java.method:u.U#c()] leaf");
    }

    @Test
    void theTypesOnlySiteRemovedDropsTheLink() throws IOException {
        Map<String, String> after = oracle(files("u/T.java", SAME_PACKAGE_T, "u/U.java", user("", "    T a;\n")),
                add("u/U.java", user("", "    Object a;\n")));
        assertThat(after).isEmpty();
    }

    @Test
    void renamingTheTargetDropsTheTypeLevelLink() throws IOException {
        Map<String, String> after = oracle(files("p/Other.java", OTHER, "p/T.java",
                "package p;\n\npublic class T {\n}\n", "u/U.java",
                user("import p.*;\n", "    T a;\n\n    T b() {\n        return null;\n    }\n")),
                add("p/T.java", "package p;\n\npublic class T2 {\n}\n"));
        assertThat(after).isEmpty();
    }
}
