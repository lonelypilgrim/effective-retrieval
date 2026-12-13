package io.effective.retrieval.core.runtime.quality;

import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver.ResolvedRoot;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 265: the two-tier source-root-aware test/production classifier in {@link FeatureLocCounter}.
 *
 * <p>Tier 1 classifies a tracked {@code .java} file by which detected {@link ResolvedRoot} it lives
 * under (test iff {@code java.test}/{@code resource.test}; most-specific root wins; equal-length
 * test/prod tie → test). Tier 2 (only when no detected root matches) is a deterministic whole-path-
 * SEGMENT fallback: test iff the project-root-relative path contains {@code src/test/} OR a whole
 * {@code test}/{@code tests} directory segment; else production.
 *
 * <p>Two seams are exercised: the disk-driven {@code count(Path)} (full pipeline, used for layout
 * fixtures) and the injectable {@code classifyTest(String rel, List&lt;ResolvedRoot&gt;)} static
 * (used for the synthetic tie-break that no real filesystem layout can produce).
 */
class FeatureLocCounterSourceRootTest {
    @TempDir
    Path tempDir;

    // =========================================================================
    // T004 — Tier-1 cases (detected source roots are the primary basis)
    // =========================================================================

    @Test
    void mavenMainSourceUnderDetectedJavaSourceRootIsProduction() throws Exception {
        // setup: a single conventional Maven module with the pom at the project ROOT (so Maven detection
        // fires and emits a java.source root over src/main/java — exercising Tier 1, not Tier 2).
        writePom(tempDir);
        writeThreeLineClass(tempDir.resolve("src/main/java/example/Foo.java"), "Foo");

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification: Tier-1 java.source → production
        assertThat(report.productionJavaLoc()).isEqualTo(3);
        assertThat(report.executableTestLoc()).isZero();
        // and the file genuinely matched a Tier-1 java.source root (not the Tier-2 fallback).
        assertThat(detectedRoots().stream()
                .anyMatch(r -> r.kind().equals(ProjectProfileRootKinds.JAVA_SOURCE)
                        && r.path().equals("src/main/java"))).isTrue();
    }

    @Test
    void mavenTestSourceUnderDetectedJavaTestRootIsTest() throws Exception {
        // setup: a Maven reactor (root pom declares module `app`) so Maven detection probes app's
        // src/main/java (java.source) AND src/test/java (java.test — only Maven emits a test root).
        writeReactorPom(tempDir, "app");
        writePom(tempDir.resolve("app"));
        writeThreeLineClass(tempDir.resolve("app/src/main/java/example/Foo.java"), "Foo");
        writeThreeLineClass(tempDir.resolve("app/src/test/java/example/FooTest.java"), "FooTest");

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification: Tier-1 java.source → production, java.test → test
        assertThat(report.productionJavaLoc()).isEqualTo(3);
        assertThat(report.executableTestLoc()).isEqualTo(3);
        assertThat(report.ratio()).isEqualTo(1.0d);
        // the java.test root is the Tier-1 basis here (not a src/test segment fallback).
        assertThat(detectedRoots().stream()
                .anyMatch(r -> r.kind().equals(ProjectProfileRootKinds.JAVA_TEST)
                        && r.origin().equals("maven-inferred"))).isTrue();
    }

    @Test
    void productionTestsNamedModuleUnderProductionRootCountsAsProduction() throws Exception {
        // setup (US1 core): a Maven reactor with a conventional module AND a *-tests-support PRODUCTION
        // module whose path and package both contain `tests`, but whose code lives under a production
        // (src/main/java) root. The root reactor pom declares both modules so Maven detection emits a
        // java.source root for each (the `tests`-named module's production root is the whole point).
        writeReactorPom(tempDir, "app", "app-tests-support");
        writePom(tempDir.resolve("app"));
        writeThreeLineClass(tempDir.resolve("app/src/main/java/example/Foo.java"), "Foo");
        writePom(tempDir.resolve("app-tests-support"));
        writeThreeLineClass(
                tempDir.resolve("app-tests-support/src/main/java/com/acme/tests/Helper.java"), "Helper");

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification: BOTH files are production (the `tests`-named module matches a java.source root in
        // Tier 1 and NEVER reaches the Tier-2 segment fallback). 0 test LOC.
        assertThat(report.productionJavaLoc()).isEqualTo(6);
        assertThat(report.executableTestLoc()).isZero();
        assertThat(report.modules()).extracting(
                FeatureLocCounter.ModuleLocCount::module,
                FeatureLocCounter.ModuleLocCount::productionJavaLoc,
                FeatureLocCounter.ModuleLocCount::executableTestLoc)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("app", 3, 0),
                        org.assertj.core.groups.Tuple.tuple("app-tests-support", 3, 0));
    }

    // =========================================================================
    // T005 — Tier-2 fallback matrix (only fires when no detected root matches)
    // =========================================================================

    @Test
    void erStyleNonConventionalTestSourceDirectoryUnderNoDetectedRootIsTest() throws Exception {
        // setup (FR-012 protector): mimic ER's `<testSourceDirectory>../tests`. A Maven module (root pom)
        // with a src/main/java production tree (→ java.source Tier-1 root) plus a sibling `tests/` tree the
        // Maven detector does NOT probe (it only probes src/test/java), so those files match NO root.
        writePom(tempDir);
        writeThreeLineClass(tempDir.resolve("src/main/java/example/Foo.java"), "Foo");
        writeThreeLineClass(tempDir.resolve("tests/contract/FooContractTest.java"), "FooContractTest");

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification: the production tree is production (Tier 1); the ../tests file is test via the
        // Tier-2 whole `tests` segment (it matched no detected root).
        assertThat(report.productionJavaLoc()).isEqualTo(3);
        assertThat(report.executableTestLoc()).isEqualTo(3);
    }

    @Test
    void strayRepoRootTestsDirectoryUnderNoDetectedRootIsTest() throws Exception {
        // setup: a flat repo (no pom, no src/main/java root fallback) with a stray top-level tests tree.
        writeThreeLineClass(tempDir.resolve("Main.java"), "Main");
        writeThreeLineClass(tempDir.resolve("tests/MainTest.java"), "MainTest");

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification: Main.java → production; tests/MainTest.java → test (whole `tests` segment).
        assertThat(report.productionJavaLoc()).isEqualTo(3);
        assertThat(report.executableTestLoc()).isEqualTo(3);
    }

    @Test
    void segmentPrecisionNegativesUnderProductionRootAreProduction() throws Exception {
        // setup (NEGATIVE precision): a Maven module (root pom → java.source root over src/main/java) whose
        // production tree contains directory/package names that merely CONTAIN the substring "test" but
        // are NOT whole `test`/`tests` segments. Old substring rule would have mis-bucketed these as test.
        writePom(tempDir);
        // These sit under src/main/java (a java.source root), so Tier 1 classifies them production; the
        // *name* must not trip a substring rule.
        writeThreeLineClass(tempDir.resolve("src/main/java/test-backup/A.java"), "A");
        writeThreeLineClass(tempDir.resolve("src/main/java/testing/B.java"), "B");
        writeThreeLineClass(tempDir.resolve("src/main/java/com/acme/tester/C.java"), "C");

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification: all three are production (under a java.source root in Tier 1; never reach Tier 2).
        assertThat(report.productionJavaLoc()).isEqualTo(9);
        assertThat(report.executableTestLoc()).isZero();
    }

    @Test
    void segmentPrecisionNegativesUnderNoDetectedRootAreProduction() throws Exception {
        // setup: the same precision negatives but in a flat repo with NO detected root → they fall to
        // Tier 2, which must NOT classify them as test (whole-segment match, not naive substring).
        writeThreeLineClass(tempDir.resolve("src/test-backup/A.java"), "A");
        writeThreeLineClass(tempDir.resolve("src/testing/B.java"), "B");
        writeThreeLineClass(tempDir.resolve("com/acme/tester/C.java"), "C");

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification: production — none of test-backup / testing / tester is a whole test|tests segment.
        // NB: there is no `src/main/java` at the repo root, so the resolver emits no root and Tier 2 runs.
        assertThat(report.executableTestLoc()).isZero();
        assertThat(report.productionJavaLoc()).isEqualTo(9);
    }

    @Test
    void customGradleSourceSetUnderNoDetectedRootIsProduction() throws Exception {
        // setup (OOS-2): a custom Gradle `src/integrationTest/...` set the resolver does not detect →
        // Tier 2. Its segment is `integrationTest`, NOT `test`/`tests`, so it is production.
        writeThreeLineClass(tempDir.resolve("src/integrationTest/java/example/IT.java"), "IT");

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification: production (conservative; documented OOS-2 behavior).
        assertThat(report.productionJavaLoc()).isEqualTo(3);
        assertThat(report.executableTestLoc()).isZero();
    }

    @Test
    void bareSrcTestSegmentUnderNoDetectedRootIsTest() throws Exception {
        // setup (FR-005 (8d)): a `src/test/` file under no detected root → test via the src/test segment.
        // Flat repo, no pom → the root src/main/java fallback does not exist (tree is src/test only).
        writeThreeLineClass(tempDir.resolve("src/test/java/example/LooseTest.java"), "LooseTest");

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification: test (src/test segment in Tier-2 fallback).
        assertThat(report.executableTestLoc()).isEqualTo(3);
        assertThat(report.productionJavaLoc()).isZero();
    }

    // =========================================================================
    // T006 — (5a) FR-003a tie-break via the injectable static seam
    // =========================================================================

    @Test
    void equalLengthTestAndSourceRootTieClassifiesAsTest() {
        // setup: a hand-crafted equal-SEGMENT-LENGTH java.test + java.source pair over the SAME path.
        // No real filesystem layout can produce this tie, so use the injectable static seam directly.
        ResolvedRoot prodRoot = new ResolvedRoot(
                ProjectProfileRootKinds.JAVA_SOURCE, "java.source", "module/shared", "explicit", null, true, null);
        ResolvedRoot testRoot = new ResolvedRoot(
                ProjectProfileRootKinds.JAVA_TEST, "java.test", "module/shared", "explicit", null, true, null);

        // action + verification: the tie-break MUST resolve to TEST.
        assertThat(FeatureLocCounter.classifyTest("module/shared/Foo.java", List.of(prodRoot, testRoot)))
                .isTrue();
        // order-independence: swapping the order must not change the verdict.
        assertThat(FeatureLocCounter.classifyTest("module/shared/Foo.java", List.of(testRoot, prodRoot)))
                .isTrue();
    }

    @Test
    void mostSpecificRootWinsOverShallowerRoot() {
        // setup: a deeper java.test root nested inside a shallower java.source root → the deeper (more
        // specific) root decides. A file under module/src/test (test) vs the module (source) root.
        ResolvedRoot moduleSource = new ResolvedRoot(
                ProjectProfileRootKinds.JAVA_SOURCE, "java.source", "module", "explicit", null, true, null);
        ResolvedRoot nestedTest = new ResolvedRoot(
                ProjectProfileRootKinds.JAVA_TEST, "java.test", "module/src/test/java", "explicit", null, true, null);

        // action + verification
        assertThat(FeatureLocCounter.classifyTest("module/src/test/java/Foo.java",
                List.of(moduleSource, nestedTest))).isTrue();
        assertThat(FeatureLocCounter.classifyTest("module/src/main/java/Foo.java",
                List.of(moduleSource, nestedTest))).isFalse();
    }

    @Test
    void segmentwiseContainmentNeverMatchesAPrefixThatIsNotASegmentBoundary() {
        // setup: a root path `mod` must NOT match a sibling `module/...` file (no naive prefix match).
        ResolvedRoot testRoot = new ResolvedRoot(
                ProjectProfileRootKinds.JAVA_TEST, "java.test", "mod", "explicit", null, true, null);

        // action + verification: `module/Foo.java` does not start with the SEGMENT `mod`, so the test root
        // does not match → Tier-2 fallback (no test segment) → production (false).
        assertThat(FeatureLocCounter.classifyTest("module/Foo.java", List.of(testRoot))).isFalse();
    }

    // =========================================================================
    // T007 — resolver-union smoke (Gradle Tier-1) + FR-003b profile override
    // =========================================================================

    @Test
    void pureGradleLayoutNowClassifiesBothKindsInTierOneBecauseAJavaTestRootIsEmitted()
            throws Exception {
        // setup: a pure Gradle project (settings.gradle including subproject `app`, NO pom).
        //
        // CHANGED BY FEATURE 349 (FR-010), and this is the feature landing rather than a regression.
        // This test previously asserted that NO java.test root is emitted for a Gradle tree, and that
        // src/test/java was therefore classified by the Tier-2 path-segment fallback. That absence was
        // the defect: on ANY Gradle corpus no test root was ever inferred, so JUnit extraction fell
        // back to walking the top level alone and fineract reported testMethodCount 0 against 31
        // src/test/java directories. The detector now attaches java.test, so the same file is
        // classified in Tier 1.
        //
        // The LOC totals are deliberately asserted unchanged: the classification MOVES TIERS, it does
        // not move files. A change in the totals here would mean the LOC counter had started counting
        // something different, which is not what this feature does.
        Files.createDirectories(tempDir);
        Files.writeString(tempDir.resolve("settings.gradle"),
                "rootProject.name = 'demo'\ninclude 'app'\n");
        write(tempDir.resolve("app/build.gradle"), "plugins { id 'java' }\n");
        writeThreeLineClass(tempDir.resolve("app/src/main/java/example/Foo.java"), "Foo");
        writeThreeLineClass(tempDir.resolve("app/src/test/java/example/FooTest.java"), "FooTest");

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification: totals unchanged from before feature 349.
        assertThat(report.productionJavaLoc()).isEqualTo(3);
        assertThat(report.executableTestLoc()).isEqualTo(3);

        // diagnostic: BOTH roots are now emitted, both gradle-inferred.
        assertThat(detectedRoots().stream()
                .anyMatch(r -> r.kind().equals(ProjectProfileRootKinds.JAVA_TEST)
                        && r.origin().equals("gradle-inferred"))).isTrue();
        assertThat(detectedRoots().stream()
                .anyMatch(r -> r.kind().equals(ProjectProfileRootKinds.JAVA_SOURCE)
                        && r.origin().equals("gradle-inferred"))).isTrue();
    }

    @Test
    void profileDeclaredTestRootAtNonConventionalPathClassifiesAsTestInTierOne() throws Exception {
        // setup (FR-003b): a retrieval-profile.yml declares a java.test source root at a non-src/test path.
        // A file under that profile-declared test root must be TEST via Tier 1 even though its path has no
        // src/test segment (and would otherwise be production under Tier 2).
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), """
                sourceRoots:
                  java.source:
                    - app/code
                  java.test:
                    - app/checks
                """);
        writeThreeLineClass(tempDir.resolve("app/code/example/Foo.java"), "Foo");
        writeThreeLineClass(tempDir.resolve("app/checks/example/FooCheck.java"), "FooCheck");

        // action
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(tempDir);

        // verification: app/code → production (profile java.source Tier-1), app/checks → test
        // (profile java.test Tier-1), even though `checks` is not a test segment.
        assertThat(report.productionJavaLoc()).isEqualTo(3);
        assertThat(report.executableTestLoc()).isEqualTo(3);
    }

    // ---- fixtures ----

    /** Resolve the detected source roots for {@code tempDir} via the same union the counter uses. */
    private List<ResolvedRoot> detectedRoots() {
        return new io.effective.retrieval.core.runtime.index.ProjectProfileResolver(
                new io.effective.retrieval.core.runtime.index.MavenProjectRootDetector())
                .resolve(tempDir.toAbsolutePath().normalize(), null)
                .roots();
    }

    private static void writePom(Path moduleDir) throws Exception {
        write(moduleDir.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                </project>
                """);
    }

    /** A reactor (aggregator) root pom that declares {@code modules} so Maven detection recurses. */
    private static void writeReactorPom(Path root, String... modules) throws Exception {
        StringBuilder moduleXml = new StringBuilder();
        for (String module : modules) {
            moduleXml.append("    <module>").append(module).append("</module>\n");
        }
        write(root.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                %s  </modules>
                </project>
                """.formatted(moduleXml.toString()));
    }

    /** A class with exactly 3 executable LOC ({@code class X}, the method line, the body line). */
    private static void writeThreeLineClass(Path path, String name) throws Exception {
        write(path, """
                package example;

                class %s {
                    int value() {
                        return 1;
                    }
                }
                """.formatted(name));
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }
}
