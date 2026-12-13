package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 091a (O1): the EXACT documented test-scope fragment list. PROD/TEST is defined as "matches
 * these path fragments", so the test asserts the documented heuristic, not an idealized notion.
 */
class ArtifactSearchDocumentTestScopeTest {

    @Test
    void srcTestFragmentIsTest() {
        assertThat(ArtifactSearchDocument.isTestScope("module/src/test/java/com/A.java")).isTrue();
    }

    @Test
    void testJavaFragmentIsTest() {
        assertThat(ArtifactSearchDocument.isTestScope("module/test/java/com/A.java")).isTrue();
    }

    @Test
    void testResourcesFragmentIsTest() {
        assertThat(ArtifactSearchDocument.isTestScope("module/test-resources/data.xml")).isTrue();
    }

    @Test
    void integrationTestFragmentIsTest() {
        assertThat(ArtifactSearchDocument.isTestScope("module/src/integrationTest/java/com/A.java")).isTrue();
    }

    @Test
    void testFixturesFragmentIsTest() {
        assertThat(ArtifactSearchDocument.isTestScope("module/src/testFixtures/java/com/A.java")).isTrue();
    }

    @Test
    void srcMainFragmentIsProd() {
        assertThat(ArtifactSearchDocument.isTestScope("module/src/main/java/com/A.java")).isFalse();
    }

    @Test
    void blankAndNullAreProd() {
        assertThat(ArtifactSearchDocument.isTestScope("")).isFalse();
        assertThat(ArtifactSearchDocument.isTestScope(null)).isFalse();
    }

    @Test
    void backslashesAreNormalizedBeforeMatching() {
        assertThat(ArtifactSearchDocument.isTestScope("module\\src\\test\\java\\A.java")).isTrue();
    }
}
