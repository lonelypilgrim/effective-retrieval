package io.effective.retrieval.core.api.model;

/**
 * The ONE definition of "is this source location test-scoped", and the ONE place a
 * {@link TestScope} is applied to a location.
 *
 * <p><b>Why it lives here.</b> The fragment list existed twice — {@code ArtifactSearchDocument
 * .isTestScope} (index side, the documented canonical copy) and {@code RetrievalService
 * .isTestSourceLocation} (the in-memory fallback, whose javadoc said it "mirrors" the other). The
 * two were byte-identical, which is exactly how a duplicated rule looks right up until it is not.
 * A third copy was about to be added for the graph appendix; instead both existing copies now
 * delegate here. This is the same lesson {@code ConventionalSourceLayout} records: two definitions
 * of one rule is one definition too many.
 */
public final class TestScopePredicate {

    private TestScopePredicate() {
    }

    /**
     * Path segments that name a test scope. Compared SEGMENT-WISE and case-insensitively, so
     * {@code latest}, {@code contest} and {@code attestation} are not tests — a substring match
     * would have made all three test-scoped.
     */
    private static final java.util.Set<String> TEST_SEGMENTS = java.util.Set.of(
            "test", "tests", "testfixtures", "integrationtest", "integrationtests",
            "test-resources", "testresources");

    /**
     * Segments that mean "a source root has already begun". A test segment BELOW one of these is a
     * package literally called {@code test}/{@code tests} inside production code, not a test root.
     */
    private static final java.util.Set<String> SOURCE_ROOT_SEGMENTS = java.util.Set.of("java", "main");

    /**
     * Whether a source location is test-scoped.
     *
     * <p>Was five literal fragments ({@code /src/test/}, {@code /test/java/},
     * {@code /test-resources/}, {@code /src/integrationTest/}, {@code /src/testFixtures/}) — the
     * Maven/Gradle convention and nothing else. Measured consequence: <b>all 1,386 of lombok's test
     * files were classified PRODUCTION</b>, because its fixtures live under
     * {@code test/transform/resource/…}. {@code --test-scope PROD} could therefore not remove the
     * ~33 {@code SuperBuilder*.java} fixtures burying {@code HandleSuperBuilder.java}, the gold file
     * for three unsolved SWE-bench tasks. Same defect class as
     * {@code ConventionalSourceLayout}'s source-root blindness: a closed list of build-tool
     * conventions that silently misclassifies a project not using them.
     *
     * <p>Now segment-wise over {@link #TEST_SEGMENTS}, guarded by {@link #SOURCE_ROOT_SEGMENTS}. The
     * guard is load-bearing, not defensive: lucene ships
     * {@code lucene/core/src/java/org/apache/lucene/internal/tests/SegmentReaderAccess.java} as
     * PRODUCTION code, and an unguarded segment rule reclassified 240 lucene files on that pattern.
     *
     * <p>The final segment is the FILE NAME and is never consulted: scope is a property of the
     * directory, so a production class may be called {@code TestHarness}.
     *
     * <p>Blast radius, measured across all six benchmark corpora before the change: gson, druid,
     * lucene, javaparser and rxjava are byte-for-byte unchanged; lombok gains 1,386.
     */
    public static boolean isTestSourceLocation(String sourceLocation) {
        if (sourceLocation == null || sourceLocation.isEmpty()) {
            return false;
        }
        String normalized = sourceLocation.replace('\\', '/');
        String[] segments = normalized.split("/");
        for (int i = 0; i < segments.length - 1; i++) {   // never the file name
            String segment = segments[i].toLowerCase(java.util.Locale.ROOT);
            if (!TEST_SEGMENTS.contains(segment)) {
                continue;
            }
            boolean insideSourceRoot = false;
            for (int j = 0; j < i; j++) {
                if (SOURCE_ROOT_SEGMENTS.contains(segments[j].toLowerCase(java.util.Locale.ROOT))) {
                    insideSourceRoot = true;
                    break;
                }
            }
            if (!insideSourceRoot) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a location survives {@code scope}.
     *
     * <p>{@link TestScope#ANY} and a null scope admit everything, so the default stays a strict
     * no-op. A blank location is NOT test-scoped and therefore survives {@code PROD}: absence of a
     * location is not evidence of test scope, and refusing it would silently drop production
     * artifacts that merely carry no coordinates.
     */
    public static boolean admits(TestScope scope, String sourceLocation) {
        if (scope == null || scope == TestScope.ANY) {
            return true;
        }
        boolean test = isTestSourceLocation(sourceLocation);
        return scope == TestScope.TEST ? test : !test;
    }
}
