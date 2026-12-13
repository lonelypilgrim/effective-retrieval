package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 349 (T005) — plan A1 exit criterion #1.
 *
 * <p><b>Why the expectations are hand-written.</b> FR-001a requires the census to <i>call</i>
 * {@code ConventionalSourceLayout}, so a test comparing the census against that predicate is a
 * tautology: both sides compute the same thing and the comparison cannot fail however wrong the
 * predicate is. The rows below are written out by hand, from the spec, and the census is checked
 * against them.
 */
class SourceRootCensusExpectedRowsTest {

    @TempDir
    Path root;

    @Test
    void acceptsExactlyTheFourConventionalShapesAndNamesTheirKinds() throws Exception {
        mkdirs("mod-a/src/main/java", "mod-a/src/test/java",
                "mod-a/src/main/resources", "mod-a/src/test/resources");

        assertThat(SourceRootCensus.scanUnpruned(root))
                .filteredOn(candidate -> candidate.refusalReason() == null)
                .extracting(SourceRootCensus.Candidate::path, SourceRootCensus.Candidate::kind)
                .containsExactlyInAnyOrder(
                        tuple("mod-a/src/main/java", "java.source"),
                        tuple("mod-a/src/test/java", "java.test"),
                        tuple("mod-a/src/main/resources", "resource.main"),
                        tuple("mod-a/src/test/resources", "resource.test"));
    }

    @Test
    void refusesEachShapeWithItsExactReasonToken() throws Exception {
        mkdirs("ok/src/main/java",
                "build/src/main/java",
                "target/src/main/java",
                ".hidden/src/main/java",
                ".effective-retrieval/src/main/java",
                "legacy/src", "legacy/test",
                "ok/src/main/java/nested/src/main/java");

        assertThat(SourceRootCensus.scanUnpruned(root))
                .extracting(SourceRootCensus.Candidate::path, SourceRootCensus.Candidate::refusalReason)
                .contains(
                        tuple("ok/src/main/java", null),
                        tuple("build/src/main/java", "generated_or_build_output"),
                        tuple("target/src/main/java", "generated_or_build_output"),
                        tuple(".hidden/src/main/java", "hidden_component"),
                        tuple(".effective-retrieval/src/main/java", "workspace_metadata"),
                        tuple("ok/src/main/java/nested/src/main/java", "nested_under_source_root"));
    }

    @Test
    void theBareLegacyLayoutIsNotACandidateAtAllRatherThanARefusedOne() throws Exception {
        // FR-016. It is not "refused" — it never qualifies, so it does not appear in the census at
        // all. Stated as its own case because "absent" and "refused with a reason" are different
        // claims, and liferay-portal/portal-impl's 2,408 Java files depend on which one is true.
        mkdirs("legacy/src", "legacy/test");

        assertThat(SourceRootCensus.scanUnpruned(root))
                .extracting(SourceRootCensus.Candidate::path)
                .doesNotContain("legacy/src", "legacy/test");
    }

    @Test
    void countsWhatProductionPrunesAwaySoTheDivergenceIsPublishedNotHidden() throws Exception {
        // FR-026b path 3: production never enumerates these; the census must, and must say how many.
        mkdirs("a/src/main/java/deep/src/test/java", "a/src/main/java/deep/src/main/resources");

        assertThat(SourceRootCensus.prunedInProduction(root)).isEqualTo(2);
    }

    private void mkdirs(String... relative) throws Exception {
        for (String path : relative) {
            Files.createDirectories(root.resolve(path));
        }
    }
}
