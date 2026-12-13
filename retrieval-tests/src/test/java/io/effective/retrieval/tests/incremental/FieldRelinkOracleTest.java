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
 * Feature 469 (US1–US4, TQ-001): a bounded re-link must equal a full rebuild when a one-file edit changes
 * which field a name in ANOTHER file means: a field's visibility, a new or shadowing field, the declaring
 * type's kind, or a supertype list on the field walk.
 *
 * <p>Each row seeds a tree, indexes it, edits ONE file that is not the caller's, re-indexes on the bounded
 * path, and compares with a full index of a copy. No edit adds an import (the declaring file's
 * {@code scope:} key would pull the caller in) or a type simple name (feature 163's named fallback would).
 * Each row also pins the caller's link before and after, so the equality is not vacuous.
 */
@Sequential // BoundedRelinkProbe installs a shared JUL handler on IndexingCoordinator.boundedRelink
class FieldRelinkOracleTest {

    private static final String SRC = "src/main/java/com/acme";
    private static final String ALPHA_PING = "java.method:com.acme.a.Alpha#ping()";
    private static final String BETA_PING = "java.method:com.acme.a.Beta#ping()";

    @FunctionalInterface
    private interface TreeEdit {
        void apply(Path proj) throws IOException;
    }

    private record Result(IndexingManifest reindex, IndexCapture seed, IndexCapture bounded, IndexCapture full) {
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
        return new Result(reindex, seedCapture, bounded, IncrementalOracleHarness.capture(projB));
    }

    /** The {@code calls} targets of the caller's methods. */
    private static Map<String, String> callerLinks(IndexCapture capture, String callerFqn) {
        Map<String, String> out = new TreeMap<>();
        capture.linksByKey().values().stream()
                .filter(l -> l.sourceId().contains(callerFqn))
                .forEach(l -> out.put(l.key(), l.confidence() + "|" + l.targetId()));
        return out;
    }

    private static boolean targets(IndexCapture capture, String callerFqn, String targetSuffix) {
        return callerLinks(capture, callerFqn).values().stream().anyMatch(t -> t.endsWith(targetSuffix));
    }

    /**
     * Bounded equals full, and the caller's link moved from {@code before} to {@code after} (null = no such
     * link). The whole link and artifact sets are compared too, so no other file went stale either.
     */
    private static void assertRelinked(Result r, String callerFqn, String before, String after) {
        if (before != null) {
            assertThat(targets(r.seed(), callerFqn, before)).as("seed index: %s calls %s", callerFqn, before).isTrue();
        } else {
            assertThat(targets(r.seed(), callerFqn, after)).as("seed index: %s calls %s", callerFqn, after).isFalse();
        }
        if (after != null) {
            assertThat(targets(r.full(), callerFqn, after)).as("full rebuild: %s calls %s", callerFqn, after).isTrue();
        }
        if (before != null && !before.equals(after)) {
            assertThat(targets(r.full(), callerFqn, before))
                    .as("full rebuild: %s no longer calls %s", callerFqn, before).isFalse();
        }
        assertThat(callerLinks(r.full(), callerFqn))
                .as("the edit must change %s's links in a full rebuild (non-vacuous fixture)", callerFqn)
                .isNotEqualTo(callerLinks(r.seed(), callerFqn));
        assertThat(callerLinks(r.bounded(), callerFqn))
                .as("bounded re-link links of the unchanged caller %s equal a full rebuild", callerFqn)
                .isEqualTo(callerLinks(r.full(), callerFqn));
        assertThat(r.bounded().linksByKey()).isEqualTo(r.full().linksByKey());
        assertThat(r.bounded().artifactsById()).isEqualTo(r.full().artifactsById());
    }

    /** {@code Alpha} and {@code Beta} in package {@code a}, so field types resolve without an import. */
    private static void seedTargets(Path proj) throws IOException {
        write(proj, SRC + "/a/Alpha.java", "package com.acme.a;\npublic class Alpha { public void ping() { } }\n");
        write(proj, SRC + "/a/Beta.java", "package com.acme.a;\npublic class Beta { public void ping() { } }\n");
    }

    private static TreeEdit base(String body) {
        return proj -> write(proj, SRC + "/a/Base.java", "package com.acme.a;\n" + body + "\n");
    }

    /** {@code b.Sub extends a.<supertype>} with {@code run()} calling {@code <receiver>.ping()}. */
    private static void sub(Path proj, String supertype, String receiver) throws IOException {
        write(proj, SRC + "/b/Sub.java", "package com.acme.b;\n"
                + "public class Sub extends com.acme.a." + supertype + " {\n"
                + "    public void run() { " + receiver + ".ping(); }\n"
                + "}\n");
    }

    private static TreeEdit tree(TreeEdit... parts) {
        return proj -> {
            seedTargets(proj);
            for (TreeEdit part : parts) {
                part.apply(proj);
            }
        };
    }

    // --- US1: visibility ---------------------------------------------------------------------------------

    @Test
    void us1_1_narrowingAnInheritedFieldToPrivateDropsTheSeededCall(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = tree(base("public class Base { protected Alpha target; }"), p -> sub(p, "Base", "target"));
        Result r = runOracle(a, b, seed, base("public class Base { private Alpha target; }"));
        assertRelinked(r, "com.acme.b.Sub", ALPHA_PING, null);
    }

    @Test
    void us1_2_narrowingAnInheritedFieldToPrivateDropsTheFieldAccessCall(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = tree(base("public class Base { protected Alpha target; }"),
                p -> sub(p, "Base", "this.target"));
        Result r = runOracle(a, b, seed, base("public class Base { private Alpha target; }"));
        assertRelinked(r, "com.acme.b.Sub", ALPHA_PING, null);
    }

    @Test
    void us1_3_wideningAPackagePrivateFieldToPublicAddsTheCall(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = tree(base("public class Base { Alpha target; }"), p -> sub(p, "Base", "target"));
        Result r = runOracle(a, b, seed, base("public class Base { public Alpha target; }"));
        assertRelinked(r, "com.acme.b.Sub", null, ALPHA_PING);
    }

    @Test
    void us1_4_wideningAnInvisibleNearerFieldRetargetsTheCall(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // The walk passes Mid's private field (invisible from com.acme.b) and stops at Base's. Widening
        // Mid's field to protected moves the hit to Mid, even though its declared type never changes.
        TreeEdit seed = tree(base("public class Base { protected Alpha target; }"),
                p -> write(p, SRC + "/a/Mid.java", "package com.acme.a;\npublic class Mid extends Base { private Beta target; }\n"),
                p -> sub(p, "Mid", "target"));
        TreeEdit edit = p -> write(p, SRC + "/a/Mid.java",
                "package com.acme.a;\npublic class Mid extends Base { protected Beta target; }\n");
        Result r = runOracle(a, b, seed, edit);
        assertRelinked(r, "com.acme.b.Sub", ALPHA_PING, BETA_PING);
    }

    // --- US2: a new field decides what the name means ---------------------------------------------------

    @Test
    void us2_1_aNearerSupertypeGainingAShadowingFieldRetargetsTheCall(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = tree(base("public class Base { protected Alpha target; }"),
                p -> write(p, SRC + "/a/Mid.java", "package com.acme.a;\npublic class Mid extends Base { }\n"),
                p -> sub(p, "Mid", "target"));
        TreeEdit edit = p -> write(p, SRC + "/a/Mid.java",
                "package com.acme.a;\npublic class Mid extends Base { protected Beta target; }\n");
        Result r = runOracle(a, b, seed, edit);
        assertRelinked(r, "com.acme.b.Sub", ALPHA_PING, BETA_PING);
    }

    @Test
    void us2_2_aNewVisibleFieldTypesAPreviouslyUntypedName(@TempDir Path a, @TempDir Path b) throws IOException {
        TreeEdit seed = tree(base("public class Base { }"), p -> sub(p, "Base", "target"));
        Result r = runOracle(a, b, seed, base("public class Base { protected Alpha target; }"));
        assertRelinked(r, "com.acme.b.Sub", null, ALPHA_PING);
    }

    @Test
    void us2_3_theScopeTypeGainingItsOwnFieldRetargetsAnAccessedField(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = tree(
                p -> write(p, SRC + "/a/HolderBase.java",
                        "package com.acme.a;\npublic class HolderBase { public Alpha target; }\n"),
                p -> write(p, SRC + "/a/Holder.java",
                        "package com.acme.a;\npublic class Holder extends HolderBase { }\n"),
                p -> write(p, SRC + "/c/Caller.java", """
                        package com.acme.c;
                        import com.acme.a.Holder;
                        public class Caller {
                            private final Holder holder = new Holder();
                            public void run() { holder.target.ping(); }
                        }
                        """));
        TreeEdit edit = p -> write(p, SRC + "/a/Holder.java",
                "package com.acme.a;\npublic class Holder extends HolderBase { public Beta target; }\n");
        Result r = runOracle(a, b, seed, edit);
        assertRelinked(r, "com.acme.c.Caller", ALPHA_PING, BETA_PING);
    }

    /** The removal half of a rename is already keyed by {@code ftype:} (feature 468); this row pins both. */
    @Test
    void us2_4_renamingAnInheritedFieldDropsTheCall(@TempDir Path a, @TempDir Path b) throws IOException {
        TreeEdit seed = tree(base("public class Base { protected Alpha target; }"), p -> sub(p, "Base", "target"));
        Result r = runOracle(a, b, seed, base("public class Base { protected Alpha other; }"));
        assertRelinked(r, "com.acme.b.Sub", ALPHA_PING, null);
    }

    /**
     * The addition half of a rename (spec r1). On the seed path it is masked: the seed records {@code ftype:}
     * for every visible field, so removing {@code other} already pulls the caller in. The field-access walk
     * records {@code ftype:} only for the name it looks up, so nothing covered this edit before 469.
     */
    @Test
    void us2_5_renamingAFieldToTheAccessedNameAddsTheCall(@TempDir Path a, @TempDir Path b) throws IOException {
        TreeEdit seed = tree(
                p -> write(p, SRC + "/a/HolderBase.java",
                        "package com.acme.a;\npublic class HolderBase { public Alpha other; }\n"),
                p -> write(p, SRC + "/a/Holder.java",
                        "package com.acme.a;\npublic class Holder extends HolderBase { }\n"),
                p -> write(p, SRC + "/c/Caller.java", """
                        package com.acme.c;
                        import com.acme.a.Holder;
                        public class Caller {
                            private final Holder holder = new Holder();
                            public void run() { holder.target.ping(); }
                        }
                        """));
        TreeEdit edit = p -> write(p, SRC + "/a/HolderBase.java",
                "package com.acme.a;\npublic class HolderBase { public Alpha target; }\n");
        Result r = runOracle(a, b, seed, edit);
        assertRelinked(r, "com.acme.c.Caller", null, ALPHA_PING);
    }

    // --- US3: the declaring type's kind ------------------------------------------------------------------

    @Test
    void us3_1_aClassTurningIntoAnInterfaceMakesItsPackagePrivateFieldVisible(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = tree(base("public class Base { Alpha target = new Alpha(); }"),
                p -> sub(p, "Base", "target"));
        Result r = runOracle(a, b, seed, base("public interface Base { Alpha target = new Alpha(); }"));
        assertRelinked(r, "com.acme.b.Sub", null, ALPHA_PING);
    }

    @Test
    void us3_2_anInterfaceTurningIntoAClassHidesItsPackagePrivateField(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = tree(base("public interface Base { Alpha target = new Alpha(); }"),
                p -> sub(p, "Base", "target"));
        Result r = runOracle(a, b, seed, base("public class Base { Alpha target = new Alpha(); }"));
        assertRelinked(r, "com.acme.b.Sub", ALPHA_PING, null);
    }

    // --- US4: re-parenting a supertype on the field walk -------------------------------------------------

    private static void twoBases(Path proj) throws IOException {
        write(proj, SRC + "/a/BaseA.java", "package com.acme.a;\npublic class BaseA { public Alpha target; }\n");
        write(proj, SRC + "/a/BaseB.java", "package com.acme.a;\npublic class BaseB { public Beta target; }\n");
    }

    private static TreeEdit mid(String header) {
        return p -> write(p, SRC + "/a/Mid.java", "package com.acme.a;\npublic class Mid " + header + "{ }\n");
    }

    @Test
    void us4_1_reParentingAMiddleSupertypeRetargetsTheSeededCall(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = tree(FieldRelinkOracleTest::twoBases, mid("extends BaseA "), p -> sub(p, "Mid", "target"));
        Result r = runOracle(a, b, seed, mid("extends BaseB "));
        assertRelinked(r, "com.acme.b.Sub", ALPHA_PING, BETA_PING);
    }

    @Test
    void us4_2_reParentingTheScopeTypeRetargetsAnAccessedField(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = tree(FieldRelinkOracleTest::twoBases, mid("extends BaseA "),
                p -> write(p, SRC + "/c/Caller.java", """
                        package com.acme.c;
                        import com.acme.a.Mid;
                        public class Caller {
                            private final Mid mid = new Mid();
                            public void run() { mid.target.ping(); }
                        }
                        """));
        Result r = runOracle(a, b, seed, mid("extends BaseB "));
        assertRelinked(r, "com.acme.c.Caller", ALPHA_PING, BETA_PING);
    }

    /**
     * The name is already typed before the edit. If it were untyped, {@code target} would also be resolved
     * as a type name, and feature 468's inherited member-type walk would record {@code supers:Mid} by
     * coincidence; that variant was GREEN on the unchanged tree. Seeding walks supertypes nearest-first and
     * lets the nearest win, and interfaces keep their declared order, so listing {@code ConstsB} first
     * retargets the call.
     */
    @Test
    void us4_3_listingAnotherInterfaceFirstOnAMiddleSupertypeRetargetsTheCall(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = tree(
                p -> write(p, SRC + "/a/ConstsA.java",
                        "package com.acme.a;\npublic interface ConstsA { Alpha target = new Alpha(); }\n"),
                p -> write(p, SRC + "/a/ConstsB.java",
                        "package com.acme.a;\npublic interface ConstsB { Beta target = new Beta(); }\n"),
                mid("implements ConstsA "), p -> sub(p, "Mid", "target"));
        Result r = runOracle(a, b, seed, mid("implements ConstsB, ConstsA "));
        assertRelinked(r, "com.acme.b.Sub", ALPHA_PING, BETA_PING);
    }
}
