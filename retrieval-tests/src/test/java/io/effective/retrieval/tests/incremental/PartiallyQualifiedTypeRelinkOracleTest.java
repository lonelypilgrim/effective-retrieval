package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 476 (US3, TQ-003): a bounded re-link must equal a full rebuild when a one-file edit adds or
 * removes the holder or the member of a partially qualified name ({@code Holder.Inner}).
 *
 * <p>Each row seeds a tree, indexes it, edits ONE existing file that is not the caller's, re-indexes on
 * the bounded path, and compares with a full index of a copy. The holder is added to (or removed from) an
 * existing {@code Extra.java} as a second top-level class, or its member is added to an existing
 * {@code Holder.java}, and every package already holds two types (no first-populate fallback). Feature 163
 * counts a type's member types as its own package, so {@code Holder} always holds a second member type,
 * {@code Other}: adding or removing {@code Inner} then never first-populates or empties it. The names
 * {@code Holder} and {@code Inner} are new before an add, so feature 163's colliding-name fallback cannot
 * pull the caller in: only its recorded probes can.
 *
 * <p>Removing the whole holder empties its member namespace, so 163 re-links everything for that edit
 * (row 5). That row checks only that the result equals a full rebuild. Row 6 edits the caller's supertype
 * instead: a new inherited field named like the holder shadows it in the static call. Row 7 adds a field
 * to the holder named like its member type, which wins over the member type in the static call.
 */
@Sequential // BoundedRelinkProbe installs a shared JUL handler on IndexingCoordinator.boundedRelink
class PartiallyQualifiedTypeRelinkOracleTest {

    private static final String SRC = "src/main/java/com/acme";
    private static final String MAKE = "java.method:com.acme.%s.Holder.Inner#make()";
    private static final String GO = "java.method:com.acme.%s.Holder.Inner#go()";

    @FunctionalInterface
    private interface TreeEdit {
        void apply(Path proj) throws IOException;
    }

    private record Result(IndexCapture seed, IndexCapture bounded, IndexCapture full) {
    }

    private static List<RetrievalPlugin> plugins() {
        return List.of(new JavaSourceRetrievalPlugin());
    }

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static Result runOracle(Path workA, Path workB, TreeEdit seed, TreeEdit edit) throws IOException {
        return runOracle(workA, workB, seed, edit, true);
    }

    private static Result runOracle(Path workA, Path workB, TreeEdit seed, TreeEdit edit, boolean bounded)
            throws IOException {
        Path projA = workA.resolve("proj");
        Files.createDirectories(projA);
        seed.apply(projA);
        IncrementalOracleHarness.index(projA, plugins());
        IndexCapture seedCapture = IncrementalOracleHarness.capture(projA);
        edit.apply(projA);
        IndexingManifest reindex;
        try (IncrementalOracleHarness.BoundedRelinkProbe probe =
                IncrementalOracleHarness.BoundedRelinkProbe.install()) {
            probe.reset();
            reindex = IncrementalOracleHarness.index(projA, plugins());
        }
        assertThat(IncrementalOracleHarness.runType(reindex))
                .as("run 2 must engage INCREMENTAL_REINDEX")
                .isEqualTo(RunType.INCREMENTAL_REINDEX);
        if (bounded) {
            assertThat(reindex.diagnostics())
                    .as("the edit must be handled on the bounded path, not by a fallback")
                    .noneMatch(d -> d.code().equals("index.bounded_relink_fallback")
                            || d.code().equals("index.bounded_relink_disabled"));
        } else {
            assertThat(reindex.diagnostics())
                    .as("emptying the holder's member namespace re-links everything (163)")
                    .anyMatch(d -> d.code().equals("index.bounded_relink_fallback")
                            && "package_empty_or_first_populated".equals(d.details().get("reason")));
        }
        IndexCapture boundedCapture = IncrementalOracleHarness.capture(projA);
        Path projB = workB.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, plugins());
        return new Result(seedCapture, boundedCapture, IncrementalOracleHarness.capture(projB));
    }

    private static Map<String, String> callerLinks(IndexCapture capture, String callerFqn) {
        Map<String, String> out = new TreeMap<>();
        capture.linksByKey().values().stream()
                .filter(l -> l.sourceId().contains(callerFqn))
                .forEach(l -> out.put(l.key(), l.confidence() + "|" + l.targetId()));
        return out;
    }

    private static boolean targets(IndexCapture capture, String callerFqn, String target) {
        return callerLinks(capture, callerFqn).values().stream().anyMatch(t -> t.endsWith("|" + target));
    }

    /** Bounded equals full, and the caller gained ({@code added}) or lost the link to {@code target}. */
    private static void assertRelinked(Result r, String target, boolean added) {
        String caller = "com.acme.b.Caller";
        assertThat(targets(r.seed(), caller, target)).as("seed index: the caller calls %s", target)
                .isEqualTo(!added);
        assertThat(targets(r.full(), caller, target)).as("full rebuild: the caller calls %s; its links %s", target,
                        callerLinks(r.full(), caller)).isEqualTo(added);
        assertThat(callerLinks(r.bounded(), caller))
                .as("bounded re-link links of the unchanged caller equal a full rebuild")
                .isEqualTo(callerLinks(r.full(), caller));
        assertThat(r.bounded().linksByKey()).isEqualTo(r.full().linksByKey());
        assertThat(r.bounded().artifactsById()).isEqualTo(r.full().artifactsById());
    }

    /** {@code Extra.java} in {@code pkg}, with a second top-level {@code Holder} holding {@code Inner}. */
    private static TreeEdit extra(String pkg, boolean withHolder) {
        return proj -> write(proj, SRC + "/" + pkg + "/Extra.java", "package com.acme." + pkg + ";\n"
                + "public class Extra { }\n"
                + (withHolder ? "class Holder { public static class Inner {"
                        + " public static Inner make() { return null; } public void go() { } }"
                        + " public static class Other { } }\n" : ""));
    }

    /** {@code Holder.java} in {@code pkg}, with or without its member type {@code Inner}. */
    private static TreeEdit holder(String pkg, boolean withInner) {
        return proj -> write(proj, SRC + "/" + pkg + "/Holder.java", "package com.acme." + pkg + ";\n"
                + "public class Holder {\n    public static class Other { }\n"
                + (withInner ? "    public static class Inner { public static Inner make() { return null; }"
                        + " public void go() { } }\n" : "")
                + "}\n");
    }

    /** Two types in each package, so an add never first-populates one. */
    private static TreeEdit packages(String... pkgs) {
        return proj -> {
            for (String pkg : pkgs) {
                extra(pkg, false).apply(proj);
                write(proj, SRC + "/" + pkg + "/Anchor.java",
                        "package com.acme." + pkg + ";\npublic class Anchor { }\n");
            }
        };
    }

    private static TreeEdit caller(String header) {
        return proj -> write(proj, SRC + "/b/Caller.java", "package com.acme.b;\n" + header
                + "public class Caller {\n"
                + "    public void statik() { Holder.Inner.make(); }\n"
                + "    public void param(Holder.Inner p) { p.go(); }\n"
                + "}\n");
    }

    /** {@code Holder.java} in {@code pkg} with {@code Inner}, and with or without a field also named {@code Inner}. */
    private static TreeEdit holderField(String pkg, boolean withField) {
        return proj -> write(proj, SRC + "/" + pkg + "/Holder.java", "package com.acme." + pkg + ";\n"
                + "public class Holder {\n    public static class Other { }\n"
                + "    public static class Inner { public static Inner make() { return null; } public void go() { } }\n"
                + (withField ? "    public static int Inner;\n" : "")
                + "}\n");
    }

    /** {@code Base.java} in package {@code a}, the caller's supertype, with or without a field {@code Holder}. */
    private static TreeEdit base(boolean withField) {
        return proj -> write(proj, SRC + "/a/Base.java", "package com.acme.a;\npublic class Base {\n"
                + (withField ? "    protected Object Holder;\n" : "") + "}\n");
    }

    private static TreeEdit subclassCaller() {
        return proj -> write(proj, SRC + "/b/Caller.java", "package com.acme.b;\nimport com.acme.a.Base;\n"
                + "public class Caller extends Base {\n"
                + "    public void statik() { Holder.Inner.make(); }\n"
                + "    public void param(Holder.Inner p) { p.go(); }\n"
                + "}\n");
    }

    private static TreeEdit tree(TreeEdit... parts) {
        return proj -> {
            packages("a", "b", "lib").apply(proj);
            for (TreeEdit part : parts) {
                part.apply(proj);
            }
        };
    }

    @Test
    void us3_1_addingTheMemberTypeLinksTheCaller(@TempDir Path a, @TempDir Path b) throws IOException {
        Result r = runOracle(a, b, tree(holder("b", false), caller("")), holder("b", true));
        assertRelinked(r, MAKE.formatted("b"), true);
        assertRelinked(r, GO.formatted("b"), true);
    }

    @Test
    void us3_2_removingTheMemberTypeUnlinksTheCaller(@TempDir Path a, @TempDir Path b) throws IOException {
        Result r = runOracle(a, b, tree(holder("b", true), caller("")), holder("b", false));
        assertRelinked(r, MAKE.formatted("b"), false);
        assertRelinked(r, GO.formatted("b"), false);
    }

    @Test
    void us3_3_addingTheHolderInTheCallersPackageLinksTheCaller(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Result r = runOracle(a, b, tree(caller("")), extra("b", true));
        assertRelinked(r, MAKE.formatted("b"), true);
        assertRelinked(r, GO.formatted("b"), true);
    }

    @Test
    void us3_4_addingTheHolderBehindAnOnDemandImportLinksTheCaller(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Result r = runOracle(a, b, tree(caller("import com.acme.lib.*;\n")), extra("lib", true));
        assertRelinked(r, MAKE.formatted("lib"), true);
        assertRelinked(r, GO.formatted("lib"), true);
    }

    /**
     * FR-005/FR-006: an inherited field named {@code Holder} makes {@code Holder.Inner} a field access
     * (JLS §6.5.2), so the static call unlinks. The parameter type is a type context and keeps its link.
     * The caller is unchanged; only its supertype's file is edited, so only the recorded inherited-field
     * probe (469) can pull it into the closure.
     */
    @Test
    void us3_6_anInheritedFieldNamedLikeTheHolderUnlinksTheStaticCall(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Result r = runOracle(a, b, tree(holder("b", true), base(false), subclassCaller()), base(true));
        assertRelinked(r, MAKE.formatted("b"), false);
        assertThat(targets(r.full(), "com.acme.b.Caller", GO.formatted("b")))
                .as("a type context is not reclassified").isTrue();
    }

    /**
     * FR-006: a field of the holder named like the member type wins (JLS §6.5.2), whatever its type, so
     * the static call unlinks; the parameter type is a type context and keeps its link. Only
     * {@code Holder.java} is edited and its member types stay, so only the caller's recorded field probe
     * can pull it into the closure.
     */
    @Test
    void us3_7_aHolderFieldNamedLikeTheMemberTypeUnlinksTheStaticCall(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Result r = runOracle(a, b, tree(holderField("b", false), caller("")), holderField("b", true));
        assertRelinked(r, MAKE.formatted("b"), false);
        assertThat(targets(r.full(), "com.acme.b.Caller", GO.formatted("b")))
                .as("a type context is not reclassified").isTrue();
    }

    @Test
    void us3_5_removingTheHolderUnlinksTheCaller(@TempDir Path a, @TempDir Path b) throws IOException {
        Result r = runOracle(a, b, tree(caller(""), extra("b", true)), extra("b", false), false);
        assertRelinked(r, MAKE.formatted("b"), false);
        assertRelinked(r, GO.formatted("b"), false);
    }
}
