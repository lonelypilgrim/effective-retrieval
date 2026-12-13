package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.lucene.util.Version;
import org.junit.jupiter.api.Test;

/**
 * Feature 174 (T005, R1/R6): the {@link LuceneArtifactSearch#LUCENE_LIBRARY_VERSION} accessor exposes the
 * linked Lucene library's major.minor as a plain String so core-runtime can fold it into the persisted
 * compatibility fingerprint without importing any {@code org.apache.lucene.*} type.
 */
class LuceneLibraryVersionTest {

    @Test
    void exposesLinkedLuceneMajorMinorEqualToTenFour() {
        assertThat(LuceneArtifactSearch.LUCENE_LIBRARY_VERSION).isEqualTo("10.4");
    }

    @Test
    void isRuntimeDerivedFromVersionLatestNotAHardcodedDuplicate() {
        // Generic: the constant must equal the runtime-derived Version.LATEST major.minor, so a future
        // Lucene bump auto-updates it (this assertion would catch a stale hardcoded literal).
        String runtimeDerived = Version.LATEST.major + "." + Version.LATEST.minor;
        assertThat(LuceneArtifactSearch.LUCENE_LIBRARY_VERSION).isEqualTo(runtimeDerived);
    }
}
