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
 * Feature 468 (US4, TQ-003/TQ-004): the bounded re-link must stay equal to a full rebuild when a single
 * file edit changes a name that OTHER files' calls resolve through: a method's declared return type (a
 * method-chain receiver), a field's declared type, or the declaring file's imports.
 *
 * <p>Each scenario: seed, full index, edit ONE file, bounded re-index, then a fresh full index of a copy
 * of the edited tree. The two link sets must be equal, and the unchanged caller's links must actually
 * differ between the seed and the edited tree (else the equality is vacuous).
 */
@Sequential // BoundedRelinkProbe installs a shared JUL handler on IndexingCoordinator.boundedRelink
class DeclaringScopeRelinkOracleTest {

    private static final String SRC = "src/main/java/com/acme";

    private List<RetrievalPlugin> plugins() {
        return List.of(new JavaSourceRetrievalPlugin());
    }

    private static void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @FunctionalInterface
    private interface TreeEdit {
        void apply(Path proj) throws IOException;
    }

    private record Result(IndexingManifest reindex, IndexCapture seed, IndexCapture bounded, IndexCapture full) {
    }

    private Result runOracle(Path workA, Path workB, TreeEdit seed, TreeEdit edit) throws IOException {
        return runOracle(workA, workB, seed, edit, true);
    }

    /** {@code requireIncremental=false}: the run may also take the named whole-relink fallback. */
    private Result runOracle(Path workA, Path workB, TreeEdit seed, TreeEdit edit, boolean requireIncremental)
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
        if (requireIncremental) {
            assertThat(IncrementalOracleHarness.runType(reindex))
                    .as("run 2 must engage INCREMENTAL_REINDEX")
                    .isEqualTo(RunType.INCREMENTAL_REINDEX);
        }
        IndexCapture bounded = IncrementalOracleHarness.capture(projA);
        Path projB = workB.resolve("proj");
        Files.createDirectories(projB);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(projA, projB);
        IncrementalOracleHarness.index(projB, plugins());
        IndexCapture full = IncrementalOracleHarness.capture(projB);
        return new Result(reindex, seedCapture, bounded, full);
    }

    private static Map<String, String> callerLinks(IndexCapture capture, String callerFqn) {
        Map<String, String> out = new TreeMap<>();
        capture.linksByKey().values().stream()
                .filter(l -> l.sourceId().contains(callerFqn))
                .forEach(l -> out.put(l.key(), l.confidence() + "|" + l.targetId()));
        return out;
    }

    private static void assertOracleEqualAndNonVacuous(Result r, String callerFqn) {
        assertThat(callerLinks(r.full(), callerFqn))
                .as("the edit must change %s's links in a full rebuild (non-vacuous fixture)", callerFqn)
                .isNotEqualTo(callerLinks(r.seed(), callerFqn));
        assertThat(callerLinks(r.bounded(), callerFqn))
                .as("bounded re-link links of the unchanged caller %s equal a full rebuild", callerFqn)
                .isEqualTo(callerLinks(r.full(), callerFqn));
        assertThat(r.bounded().linksByKey()).isEqualTo(r.full().linksByKey());
        assertThat(r.bounded().artifactsById()).isEqualTo(r.full().artifactsById());
    }

    private static void seedTargets(Path proj) throws IOException {
        write(proj, SRC + "/Alpha.java", """
                package com.acme;
                public class Alpha { public void ping() { } }
                """);
        write(proj, SRC + "/Beta.java", """
                package com.acme;
                public class Beta { public void ping() { } }
                """);
    }

    @Test
    void returnTypeOnlyEditOfTheDeclaringFileRelinksTheChainedCaller(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = proj -> {
            seedTargets(proj);
            write(proj, SRC + "/Holder.java", """
                    package com.acme;
                    public class Holder { public Alpha get() { return null; } }
                    """);
            write(proj, SRC + "/Caller.java", """
                    package com.acme;
                    public class Caller {
                        private final Holder holder = new Holder();
                        public void run() { holder.get().ping(); }
                    }
                    """);
        };
        TreeEdit edit = proj -> write(proj, SRC + "/Holder.java", """
                package com.acme;
                public class Holder { public Beta get() { return null; } }
                """);
        Result r = runOracle(a, b, seed, edit);
        assertOracleEqualAndNonVacuous(r, "com.acme.Caller");
        assertBoundedPath(r);
    }

    @Test
    void fieldTypeOnlyEditOfTheSuperclassRelinksTheSubclassCaller(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = proj -> {
            seedTargets(proj);
            write(proj, SRC + "/Base.java", """
                    package com.acme;
                    public class Base { protected Alpha target; }
                    """);
            write(proj, SRC + "/Sub.java", """
                    package com.acme;
                    public class Sub extends Base {
                        public void run() { target.ping(); }
                    }
                    """);
        };
        TreeEdit edit = proj -> write(proj, SRC + "/Base.java", """
                package com.acme;
                public class Base { protected Beta target; }
                """);
        Result r = runOracle(a, b, seed, edit);
        assertOracleEqualAndNonVacuous(r, "com.acme.Sub");
        assertBoundedPath(r);
    }

    private static boolean fellBack(Result r) {
        return r.reindex().diagnostics().stream().anyMatch(d -> d.code().equals("index.bounded_relink_fallback")
                || d.code().equals("index.bounded_relink_disabled"));
    }

    private static void assertBoundedPath(Result r) {
        assertThat(fellBack(r)).as("the edit must be handled on the bounded path, not by a fallback").isFalse();
    }

    /** Two project `Pinger` types in different packages, so the declaring file's scope decides. */
    private static void seedPingers(Path proj) throws IOException {
        write(proj, SRC + "/a/Pinger.java", """
                package com.acme.a;
                public class Pinger { public void ping() { } }
                """);
        write(proj, SRC + "/b/Pinger.java", """
                package com.acme.b;
                public class Pinger { public void ping() { } }
                """);
    }

    private static final String DELEGATOR = SRC + "/d/Delegator.java";

    private static void delegator(Path proj, String importLine) throws IOException {
        write(proj, DELEGATOR, "package com.acme.d;\n" + importLine + "\n"
                + "public class Delegator { public Pinger pinger() { return null; } }\n");
    }

    private static void chainedCaller(Path proj) throws IOException {
        write(proj, SRC + "/c/Caller.java", """
                package com.acme.c;
                import com.acme.d.Delegator;
                public class Caller {
                    private final Delegator delegator = new Delegator();
                    public void run() { delegator.pinger().ping(); }
                }
                """);
    }

    @Test
    void us4_1_anImportOnlyEditOfTheDeclaringFileRelinksTheChainedCaller(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = proj -> {
            seedPingers(proj);
            delegator(proj, "import com.acme.a.Pinger;");
            chainedCaller(proj);
        };
        Result r = runOracle(a, b, seed, proj -> delegator(proj, "import com.acme.b.Pinger;"));
        assertOracleEqualAndNonVacuous(r, "com.acme.c.Caller");
        assertBoundedPath(r);
    }

    /**
     * Mutant 7 end to end: a type with a NEW simple name appears in a package the caller imports on demand.
     * No simple name collides, so feature 163's named fallback does not fire, and only the caller's recorded
     * on-demand probe ({@code type:com.acme.x.Widget}) and simple-name key pull it into the bounded re-link.
     * The package already holds two types, so this is not a package first-populate either (cf.
     * {@code BoundedRelinkOracleTest.kPrime_…}).
     */
    @Test
    void us4_7_aNewTypeInAnOnDemandImportedPackageRelinksTheCaller(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = proj -> {
            write(proj, SRC + "/x/Anchor.java", "package com.acme.x;\npublic class Anchor { }\n");
            write(proj, SRC + "/x/Extra.java", "package com.acme.x;\npublic class Extra { }\n");
            write(proj, SRC + "/c/User.java", """
                    package com.acme.c;
                    import com.acme.x.*;
                    public class User {
                        public void call() { Widget w = new Widget(); w.run(); }
                    }
                    """);
        };
        TreeEdit edit = proj -> write(proj, SRC + "/x/Extra.java", """
                package com.acme.x;
                public class Extra { }
                class Widget { public void run() { } }
                """);
        Result r = runOracle(a, b, seed, edit);
        assertOracleEqualAndNonVacuous(r, "com.acme.c.User");
        assertBoundedPath(r);
    }

    /**
     * Final review r1: an inherited member type (tier 1) depends on the supertype chain, which another file
     * declares. Re-parenting {@code Base} (an FQN {@code extends}, so its imports and {@code scope:} key are
     * unchanged) moves {@code Entry} from {@code Root1} to {@code Root2}; only the {@code supers:} key pulls
     * {@code Sub} into the bounded re-link.
     */
    @Test
    void us4_8_reParentingASupertypeInAnotherFileRelinksAnInheritedMemberTypeUser(@TempDir Path a,
            @TempDir Path b) throws IOException {
        TreeEdit seed = proj -> {
            write(proj, SRC + "/r1/Root1.java", """
                    package com.acme.r1;
                    public class Root1 { public static class Entry { public void x() { } } }
                    """);
            write(proj, SRC + "/r2/Root2.java", """
                    package com.acme.r2;
                    public class Root2 { public static class Entry { public void x() { } } }
                    """);
            write(proj, SRC + "/m/Base.java", "package com.acme.m;\npublic class Base extends com.acme.r1.Root1 { }\n");
            write(proj, SRC + "/c/Sub.java", """
                    package com.acme.c;
                    import com.acme.m.Base;
                    public class Sub extends Base {
                        public void r(Entry e) { e.x(); }
                    }
                    """);
        };
        TreeEdit edit = proj -> write(proj, SRC + "/m/Base.java",
                "package com.acme.m;\npublic class Base extends com.acme.r2.Root2 { }\n");
        Result r = runOracle(a, b, seed, edit);
        assertThat(callerLinks(r.full(), "com.acme.c.Sub").values())
                .anyMatch(target -> target.endsWith("java.method:com.acme.r2.Root2.Entry#x()"));
        assertOracleEqualAndNonVacuous(r, "com.acme.c.Sub");
        assertBoundedPath(r);
    }

    @Test
    void us4_9_aVisibilityOnlyEditOfAnInheritedMemberTypeRelinksItsUser(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = proj -> {
            write(proj, SRC + "/m/Base.java", """
                    package com.acme.m;
                    public class Base { public static class Entry { public void x() { } } }
                    """);
            write(proj, SRC + "/c/Entry.java", "package com.acme.c;\npublic class Entry { public void x() { } }\n");
            write(proj, SRC + "/c/Sub.java", """
                    package com.acme.c;
                    import com.acme.m.Base;
                    public class Sub extends Base {
                        public void r(Entry e) { e.x(); }
                    }
                    """);
        };
        TreeEdit edit = proj -> write(proj, SRC + "/m/Base.java", """
                package com.acme.m;
                public class Base { private static class Entry { public void x() { } } }
                """);
        Result r = runOracle(a, b, seed, edit);
        assertThat(callerLinks(r.seed(), "com.acme.c.Sub").values())
                .anyMatch(target -> target.endsWith("java.method:com.acme.m.Base.Entry#x()"));
        assertThat(callerLinks(r.full(), "com.acme.c.Sub").values())
                .anyMatch(target -> target.endsWith("java.method:com.acme.c.Entry#x()"));
        assertOracleEqualAndNonVacuous(r, "com.acme.c.Sub");
        assertBoundedPath(r);
    }

    @Test
    void us4_10_aClassToInterfaceEditOfTheDeclaringSupertypeRelinksAnInheritedMemberTypeUser(@TempDir Path a,
            @TempDir Path b) throws IOException {
        // Final review r2: a package-private member of a class is not inherited across packages, but a member
        // of an interface is implicitly public. Only Base.java changes; no type is added or removed.
        TreeEdit seed = proj -> {
            write(proj, SRC + "/a/Base.java", """
                    package com.acme.a;
                    public class Base {
                        static class Entry { public void x() { } }
                        public static class Mid extends Base { }
                    }
                    """);
            write(proj, SRC + "/b/Entry.java", "package com.acme.b;\npublic class Entry { public void x() { } }\n");
            write(proj, SRC + "/b/Sub2.java", """
                    package com.acme.b;
                    public class Sub2 extends com.acme.a.Base.Mid {
                        public void r(Entry e) { e.x(); }
                    }
                    """);
        };
        TreeEdit edit = proj -> write(proj, SRC + "/a/Base.java", """
                package com.acme.a;
                public interface Base {
                    class Entry { public void x() { } }
                    class Mid implements Base { }
                }
                """);
        Result r = runOracle(a, b, seed, edit);
        assertThat(callerLinks(r.seed(), "com.acme.b.Sub2").values())
                .anyMatch(target -> target.endsWith("java.method:com.acme.b.Entry#x()"));
        assertThat(callerLinks(r.full(), "com.acme.b.Sub2").values())
                .anyMatch(target -> target.endsWith("java.method:com.acme.a.Base.Entry#x()"));
        assertOracleEqualAndNonVacuous(r, "com.acme.b.Sub2");
        assertBoundedPath(r);
    }

    @Test
    void us4_5_anOnDemandImportEditOfTheDeclaringFileRelinksTheChainedCaller(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = proj -> {
            seedPingers(proj);
            delegator(proj, "import com.acme.a.*;");
            chainedCaller(proj);
        };
        Result r = runOracle(a, b, seed, proj -> delegator(proj, "import com.acme.b.*;"));
        assertOracleEqualAndNonVacuous(r, "com.acme.c.Caller");
        assertBoundedPath(r);
    }

    @Test
    void us4_3_anAccessedFieldsTypeOrImportEditRelinksTheCaller(@TempDir Path a, @TempDir Path b)
            throws IOException {
        TreeEdit seed = proj -> {
            seedPingers(proj);
            write(proj, SRC + "/d/Holder.java", """
                    package com.acme.d;
                    import com.acme.a.Pinger;
                    public class Holder { public Pinger pinger; }
                    """);
            write(proj, SRC + "/c/User.java", """
                    package com.acme.c;
                    import com.acme.d.Holder;
                    public class User {
                        private final Holder holder = new Holder();
                        public void run() { holder.pinger.ping(); }
                    }
                    """);
        };
        Result importEdit = runOracle(a.resolve("import"), b.resolve("import"), seed,
                proj -> write(proj, SRC + "/d/Holder.java", """
                        package com.acme.d;
                        import com.acme.b.Pinger;
                        public class Holder { public Pinger pinger; }
                        """));
        assertOracleEqualAndNonVacuous(importEdit, "com.acme.c.User");
        assertBoundedPath(importEdit);
        Result typeEdit = runOracle(a.resolve("type"), b.resolve("type"), seed,
                proj -> write(proj, SRC + "/d/Holder.java", """
                        package com.acme.d;
                        import com.acme.a.Pinger;
                        public class Holder { public com.acme.b.Pinger pinger; }
                        """));
        assertOracleEqualAndNonVacuous(typeEdit, "com.acme.c.User");
        assertBoundedPath(typeEdit);
    }

    @Test
    void us4_4_aHomonymAddedElsewhereRelinksOnlyFallbackCallers(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // US1 fixture: Importing's `Pinger` is decided by its import; Fallback's rests on the project-wide
        // fallback, so a second `Pinger` must make it ambiguous (its link drops) while Importing keeps its.
        // A colliding simple name takes the coordinator's named conservative fallback (feature 163), so
        // this scenario asserts equality with a full rebuild whichever path runs (spec US4-4).
        TreeEdit seed = proj -> {
            write(proj, SRC + "/a/Pinger.java", """
                    package com.acme.a;
                    public class Pinger { public void ping() { } }
                    """);
            write(proj, SRC + "/c/Importing.java", """
                    package com.acme.c;
                    import com.acme.a.Pinger;
                    public class Importing { public void run(Pinger p) { p.ping(); } }
                    """);
            write(proj, SRC + "/c/Fallback.java", """
                    package com.acme.c;
                    public class Fallback { public void run(Pinger p) { p.ping(); } }
                    """);
        };
        Result homonym = runOracle(a.resolve("homonym"), b.resolve("homonym"), seed,
                proj -> write(proj, SRC + "/b/Pinger.java", """
                        package com.acme.b;
                        public class Pinger { public void ping() { } }
                        """), false);
        assertOracleEqualAndNonVacuous(homonym, "com.acme.c.Fallback");
        assertThat(callerLinks(homonym.bounded(), "com.acme.c.Importing"))
                .as("an import-decided caller keeps its link when a homonym appears")
                .isEqualTo(callerLinks(homonym.seed(), "com.acme.c.Importing"));
        // Removing the single-type import (with the homonym already present) makes the name ambiguous.
        TreeEdit seedWithHomonym = proj -> {
            seed.apply(proj);
            write(proj, SRC + "/b/Pinger.java", """
                    package com.acme.b;
                    public class Pinger { public void ping() { } }
                    """);
        };
        Result unimport = runOracle(a.resolve("unimport"), b.resolve("unimport"), seedWithHomonym,
                proj -> write(proj, SRC + "/c/Importing.java", """
                        package com.acme.c;
                        public class Importing { public void run(Pinger p) { p.ping(); } }
                        """), false);
        assertOracleEqualAndNonVacuous(unimport, "com.acme.c.Importing");
    }

    @Test
    void us4_6_aPackageDeclarationEditOfTheDeclaringFileStaysExact(@TempDir Path a, @TempDir Path b)
            throws IOException {
        // Delegator resolves `Pinger` through its own package; moving the declaration (not the file) to
        // package com.acme.b changes which Pinger it means. The bounded path or a named fallback may run.
        TreeEdit seed = proj -> {
            seedPingers(proj);
            write(proj, SRC + "/a/Delegator.java", """
                    package com.acme.a;
                    public class Delegator { public Pinger pinger() { return null; } }
                    """);
            write(proj, SRC + "/c/Caller.java", """
                    package com.acme.c;
                    public class Caller {
                        private final com.acme.a.Delegator delegator = null;
                        private final com.acme.b.Delegator moved = null;
                        public void run() { delegator.pinger().ping(); }
                        public void runMoved() { moved.pinger().ping(); }
                    }
                    """);
        };
        Result r = runOracle(a, b, seed, proj -> write(proj, SRC + "/a/Delegator.java", """
                package com.acme.b;
                public class Delegator { public Pinger pinger() { return null; } }
                """));
        assertOracleEqualAndNonVacuous(r, "com.acme.c.Caller");
        if (fellBack(r)) {
            assertThat(r.reindex().diagnostics())
                    .filteredOn(d -> d.code().equals("index.bounded_relink_fallback"))
                    .allSatisfy(d -> assertThat(d.message()).isNotBlank());
        }
    }
}
