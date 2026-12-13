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
 * Feature 471 (US3, TQ-003): a bounded re-link must equal a full rebuild when a one-file edit changes
 * whether a {@code java.lang} name ({@code Record}) is shadowed by a project type.
 *
 * <p>Each row seeds a tree, indexes it, edits ONE existing file that is not the caller's, re-indexes on
 * the bounded path, and compares with a full index of a copy. The bounded path takes a single-file modify
 * only, so {@code Record} is added to (or removed from) an existing {@code Extra.java} as a second
 * top-level class, and every package already holds two types (no first-populate fallback). No project
 * type is named {@code Record} before an add, so the name is new and feature 163's colliding-name fallback
 * cannot pull the caller in: only its recorded probes can.
 */
@Sequential // BoundedRelinkProbe installs a shared JUL handler on IndexingCoordinator.boundedRelink
class JavaLangShadowingRelinkOracleTest {

    private static final String SRC = "src/main/java/com/acme";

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
        assertThat(reindex.diagnostics())
                .as("the edit must be handled on the bounded path, not by a fallback")
                .noneMatch(d -> d.code().equals("index.bounded_relink_fallback")
                        || d.code().equals("index.bounded_relink_disabled"));
        IndexCapture bounded = IncrementalOracleHarness.capture(projA);
        Path projB = workB.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, plugins());
        return new Result(seedCapture, bounded, IncrementalOracleHarness.capture(projB));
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

    private static void assertWholeIndexEqual(Result r) {
        assertThat(r.bounded().linksByKey()).isEqualTo(r.full().linksByKey());
        assertThat(r.bounded().artifactsById()).isEqualTo(r.full().artifactsById());
    }

    /** Bounded equals full, and the caller gained ({@code added}) or lost the link to {@code target}. */
    private static void assertRelinked(Result r, String callerFqn, String target, boolean added) {
        assertThat(targets(r.seed(), callerFqn, target)).as("seed index: %s calls %s", callerFqn, target)
                .isEqualTo(!added);
        assertThat(targets(r.full(), callerFqn, target)).as("full rebuild: %s calls %s", callerFqn, target)
                .isEqualTo(added);
        assertThat(callerLinks(r.bounded(), callerFqn))
                .as("bounded re-link links of the unchanged caller %s equal a full rebuild", callerFqn)
                .isEqualTo(callerLinks(r.full(), callerFqn));
        assertWholeIndexEqual(r);
    }

    /** Bounded equals full, the edit took effect, and the caller's links did not change. */
    private static void assertUnchanged(Result r, String callerFqn, String addedArtifact) {
        assertThat(r.full().artifactsById()).as("the edit added %s", addedArtifact).containsKey(addedArtifact);
        assertThat(callerLinks(r.full(), callerFqn))
                .as("a homonym outside %s's scope must not change its links", callerFqn)
                .isEqualTo(callerLinks(r.seed(), callerFqn));
        assertThat(callerLinks(r.bounded(), callerFqn)).isEqualTo(callerLinks(r.full(), callerFqn));
        assertWholeIndexEqual(r);
    }

    /** {@code Extra.java} in {@code pkg}, with a second top-level {@code Record} class when asked. */
    private static TreeEdit extra(String pkg, boolean withRecord) {
        return proj -> write(proj, SRC + "/" + pkg + "/Extra.java", "package com.acme." + pkg + ";\n"
                + "public class Extra { }\n"
                + (withRecord ? "class Record { public static void make() { } public void go() { } }\n" : ""));
    }

    private static TreeEdit record(String pkg) {
        return extra(pkg, true);
    }

    /** Two types in each package, so adding {@code Record} never first-populates one. */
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
                + "public class Caller { public void run() { Record.make(); } }\n");
    }

    private static TreeEdit tree(TreeEdit... parts) {
        return proj -> {
            packages("a", "b", "lib", "z").apply(proj);
            for (TreeEdit part : parts) {
                part.apply(proj);
            }
        };
    }

    @Test
    void us3_1_aSamePackageRecordShadowsJavaLangAndLinks(@TempDir Path a, @TempDir Path b) throws IOException {
        Result r = runOracle(a, b, tree(caller("")), record("b"));
        assertRelinked(r, "com.acme.b.Caller", "java.method:com.acme.b.Record#make()", true);
    }

    @Test
    void us3_2_deletingTheShadowingRecordRemovesTheLink(@TempDir Path a, @TempDir Path b) throws IOException {
        Result r = runOracle(a, b, tree(caller(""), record("b")), extra("b", false));
        assertRelinked(r, "com.acme.b.Caller", "java.method:com.acme.b.Record#make()", false);
    }

    @Test
    void us3_3_aRecordInAnotherPackageChangesNothing(@TempDir Path a, @TempDir Path b) throws IOException {
        Result r = runOracle(a, b, tree(caller("")), record("z"));
        assertUnchanged(r, "com.acme.b.Caller", "java.class:com.acme.z.Record");
    }

    @Test
    void us3_4_anOnDemandImportedRecordShadowsJavaLangAndLinks(@TempDir Path a, @TempDir Path b)
            throws IOException {
        Result r = runOracle(a, b, tree(caller("import com.acme.lib.*;\n")), record("lib"));
        assertRelinked(r, "com.acme.b.Caller", "java.method:com.acme.lib.Record#make()", true);
    }

    @Test
    void us3_5_aRecordInTheFieldsDeclaringPackageLinks(@TempDir Path a, @TempDir Path b) throws IOException {
        TreeEdit seed = tree(
                proj -> write(proj, SRC + "/a/Base.java",
                        "package com.acme.a;\npublic class Base { protected Record rec; }\n"),
                proj -> write(proj, SRC + "/b/Sub.java", "package com.acme.b;\n"
                        + "public class Sub extends com.acme.a.Base { public void run() { rec.go(); } }\n"));
        Result r = runOracle(a, b, seed, record("a"));
        assertRelinked(r, "com.acme.b.Sub", "java.method:com.acme.a.Record#go()", true);
    }

    @Test
    void us3_5b_aRecordOutsideTheFieldsDeclaringScopeChangesNothing(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = tree(
                proj -> write(proj, SRC + "/a/Base.java",
                        "package com.acme.a;\npublic class Base { protected Record rec; }\n"),
                proj -> write(proj, SRC + "/b/Sub.java", "package com.acme.b;\n"
                        + "public class Sub extends com.acme.a.Base { public void run() { rec.go(); } }\n"));
        Result r = runOracle(a, b, seed, record("z"));
        assertUnchanged(r, "com.acme.b.Sub", "java.class:com.acme.z.Record");
    }
}
