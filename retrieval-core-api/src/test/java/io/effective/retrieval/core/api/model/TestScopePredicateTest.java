package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The test-scope rule, and the two things it must NOT do.
 *
 * <p>The original predicate matched five literal path fragments — {@code /src/test/},
 * {@code /test/java/}, {@code /test-resources/}, {@code /src/integrationTest/},
 * {@code /src/testFixtures/} — which is the Maven/Gradle convention and nothing else. Measured
 * consequence on the 43 Java tasks of SWE-bench Multilingual: <b>lombok's 1,386 test files were all
 * classified PRODUCTION</b>, because its fixtures live under {@code test/transform/resource/…} and
 * its stubs under {@code test/stubs/…}. {@code --test-scope PROD} therefore removed none of the ~33
 * {@code SuperBuilder*.java} fixtures that were burying {@code HandleSuperBuilder.java}, the gold
 * file for three of the benchmark's unsolved tasks.
 *
 * <p>This is the same defect class as {@code ConventionalSourceLayout}'s source-root blindness: a
 * closed list of build-tool path conventions that silently misclassifies a project not using them.
 *
 * <p><b>The rule is now segment-wise with a source-root guard.</b> A segment naming a test scope
 * counts only when no {@code java} or {@code main} segment precedes it — otherwise a PACKAGE called
 * {@code test}/{@code tests} inside production sources would be misread as a test root. That guard
 * is not hypothetical: lucene ships
 * {@code lucene/core/src/java/org/apache/lucene/internal/tests/SegmentReaderAccess.java}, which is
 * production code, and a segment-wise rule without the guard reclassified 240 lucene files.
 *
 * <p>Blast radius, measured before the change across all six benchmark corpora: gson, druid, lucene,
 * javaparser and rxjava are UNCHANGED (0 files differ); lombok gains 1,386.
 */
class TestScopePredicateTest {

    // ── the Maven/Gradle conventions keep working, unchanged ──────────────────

    @Test
    void mavenAndGradleConventionsRemainTestScoped() {
        assertThat(TestScopePredicate.isTestSourceLocation("src/test/java/com/acme/FooTest.java")).isTrue();
        assertThat(TestScopePredicate.isTestSourceLocation("api/src/test/java/Foo.java")).isTrue();
        assertThat(TestScopePredicate.isTestSourceLocation("src/integrationTest/java/Foo.java")).isTrue();
        assertThat(TestScopePredicate.isTestSourceLocation("src/testFixtures/java/Foo.java")).isTrue();
        assertThat(TestScopePredicate.isTestSourceLocation("module/test-resources/data.java")).isTrue();
        // lucene's own convention: src/test WITHOUT a java segment.
        assertThat(TestScopePredicate.isTestSourceLocation(
                "lucene/core/src/test/org/apache/lucene/index/TestFoo.java")).isTrue();
    }

    @Test
    void productionPathsStayProduction() {
        assertThat(TestScopePredicate.isTestSourceLocation("src/main/java/com/acme/Foo.java")).isFalse();
        assertThat(TestScopePredicate.isTestSourceLocation("lucene/core/src/java/org/apache/Foo.java")).isFalse();
        assertThat(TestScopePredicate.isTestSourceLocation("src/core/lombok/javac/handlers/HandleSuperBuilder.java"))
                .isFalse();
    }

    // ── the new capability: non-Maven test roots ──────────────────────────────

    @Test
    void aTopLevelTestDirectoryIsTestScoped() {
        // lombok: the layout that made --test-scope inert.
        assertThat(TestScopePredicate.isTestSourceLocation(
                "test/transform/resource/before/SuperBuilderSingular.java")).isTrue();
        assertThat(TestScopePredicate.isTestSourceLocation(
                "test/stubs/org/eclipse/jdt/annotation/NonNull.java")).isTrue();
        assertThat(TestScopePredicate.isTestSourceLocation("tests/foo/Bar.java")).isTrue();
    }

    // ── the guard: a `test` PACKAGE inside production sources is NOT a test root ──

    @Test
    void aTestPackageInsideProductionSourcesIsNotTestScoped() {
        // Real: lucene ships this as PRODUCTION code. A segment-wise rule without the
        // source-root guard reclassified 240 lucene files on this pattern alone.
        assertThat(TestScopePredicate.isTestSourceLocation(
                "lucene/core/src/java/org/apache/lucene/internal/tests/SegmentReaderAccess.java")).isFalse();
        assertThat(TestScopePredicate.isTestSourceLocation(
                "src/main/java/com/acme/test/Harness.java")).isFalse();
    }

    @Test
    void matchingIsSegmentWiseSoSubstringsDoNotCount() {
        // `latest`, `contest`, `testing` are not `test`.
        assertThat(TestScopePredicate.isTestSourceLocation("latest/Foo.java")).isFalse();
        assertThat(TestScopePredicate.isTestSourceLocation("src/contest/java/Foo.java")).isFalse();
        assertThat(TestScopePredicate.isTestSourceLocation("attestation/Foo.java")).isFalse();
    }

    @Test
    void theFileNameItselfNeverDecidesScope() {
        // Scope is a property of the DIRECTORY, not of the class name: a production class may be
        // called Test-anything, and a `test` file at the root is not a test root.
        assertThat(TestScopePredicate.isTestSourceLocation("src/main/java/com/acme/TestHarness.java")).isFalse();
        assertThat(TestScopePredicate.isTestSourceLocation("test.java")).isFalse();
    }

    // ── admits(): the scope decision built on top ─────────────────────────────

    @Test
    void admitsAppliesTheScopeAndTreatsAnyAndNullAsNoOps() {
        String test = "test/transform/resource/before/Foo.java";
        String prod = "src/core/lombok/javac/handlers/HandleSuperBuilder.java";
        assertThat(TestScopePredicate.admits(TestScope.PROD, prod)).isTrue();
        assertThat(TestScopePredicate.admits(TestScope.PROD, test)).isFalse();
        assertThat(TestScopePredicate.admits(TestScope.TEST, test)).isTrue();
        assertThat(TestScopePredicate.admits(TestScope.TEST, prod)).isFalse();
        assertThat(TestScopePredicate.admits(TestScope.ANY, test)).isTrue();
        assertThat(TestScopePredicate.admits(null, test)).isTrue();
    }

    @Test
    void aBlankLocationIsNotTestScopedAndSurvivesProd() {
        // Absence of a location is not evidence of test scope.
        assertThat(TestScopePredicate.isTestSourceLocation(null)).isFalse();
        assertThat(TestScopePredicate.isTestSourceLocation("")).isFalse();
        assertThat(TestScopePredicate.admits(TestScope.PROD, null)).isTrue();
    }

    @Test
    void windowsSeparatorsAndLeadingSlashesAreNormalized() {
        assertThat(TestScopePredicate.isTestSourceLocation("test\\transform\\resource\\Foo.java")).isTrue();
        assertThat(TestScopePredicate.isTestSourceLocation("/src/test/java/Foo.java")).isTrue();
        assertThat(TestScopePredicate.isTestSourceLocation("./test/foo/Bar.java")).isTrue();
    }
}
