package io.effective.retrieval.plugin.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.ParseService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (T061, TQ-008, FR-025a) — the needled path must produce the same artifacts as the
 * un-needled path for every form this extractor's recogniser accepts.
 *
 * <p><b>Measured defect, not a hypothetical.</b> The recogniser matches
 * {@code annotation.getName().getIdentifier()}, i.e. the LAST name segment, so
 * {@code @org.springframework.scheduling.annotation.Scheduled} is recognised. The source branch
 * needled on the literal {@code "@Scheduled"}, which that text does not contain. Running this
 * fixture against the branch's needle set yields <b>0</b> artifacts; against bare identifiers it
 * yields <b>1</b>. That is a silent fact loss introduced by a change whose whole premise was that it
 * changes no output.
 *
 * <p><b>Why the assertion lives here and not only in the end-to-end test.</b> The equivalent
 * assertion at index level did not discriminate when the needle set was sabotaged — the artifact
 * still appeared — so it cannot be trusted as the pin for this property. Comparing the two extractor
 * paths directly can be made to fail and therefore means something.
 */
class NeedleFormCoverageTest {

    private static final String FULLY_QUALIFIED = """
            package app;

            public class Jobs {
                @org.springframework.scheduling.annotation.Scheduled(cron = "0 0 3 * * *")
                public void nightly() {
                }
            }
            """;

    private static final String WHITESPACE_AFTER_AT = """
            package app;

            import org.springframework.scheduling.annotation.Scheduled;

            public class Jobs {
                @ Scheduled(cron = "0 0 4 * * *")
                public void nightly() {
                }
            }
            """;

    private static final String PLAIN = """
            package app;

            import org.springframework.scheduling.annotation.Scheduled;

            public class Jobs {
                @Scheduled(cron = "0 0 5 * * *")
                public void nightly() {
                }
            }
            """;

    private static final String NO_MENTION = """
            package app;

            // Deliberately named Task, not Jobs: "Job" is a needle now, so a class called Jobs would
            // MATCH and this case would silently stop being about a file the scan can skip.
            public class Task {
                public void nightly() {
                }
            }
            """;

    @Test
    void theFullyQualifiedFormSurvivesTheNeedle(@TempDir Path root) throws IOException {
        assertParity(root, FULLY_QUALIFIED, 1);
    }

    @Test
    void theWhitespaceAfterAtFormSurvivesTheNeedle(@TempDir Path root) throws IOException {
        assertParity(root, WHITESPACE_AFTER_AT, 1);
    }

    @Test
    void thePlainFormSurvivesTheNeedle(@TempDir Path root) throws IOException {
        assertParity(root, PLAIN, 1);
    }

    @Test
    void aFileWithNoMentionIsSkippedAndProducesNothingEitherWay(@TempDir Path root) throws IOException {
        // The other half: the needle must still SKIP, or it buys nothing.
        assertParity(root, NO_MENTION, 0);
    }

    private static final String NON_QUARTZ_JOB = """
            package app;

            import org.hisp.dhis.scheduling.Job;

            public class TrackerImportJob implements Job {
                @Override
                public void execute() {
                }
            }
            """;

    @Test
    void aJobFromANonQuartzPackageSurvivesTheNeedle(@TempDir Path root) throws IOException {
        // The defect the second final review found, and the same class as the JPA one it had already
        // fixed: isConcreteQuartzJob matches the LAST NAME SEGMENT `Job` of an implemented type with
        // no import requirement, so `class X implements Job` from ANY package mints a
        // scheduling.quartz_job. The needle set was {Scheduled, Schedules, QuartzJobBean, org.quartz},
        // none of which appears in such a file.
        //
        // Not hypothetical: dhis2-core has 36 files of exactly this shape (they implement
        // org.hisp.dhis.scheduling.Job) containing none of those four needles. camel and nifi have
        // zero, which is why this feature's corpus differential could not have caught it.
        assertParity(root, NON_QUARTZ_JOB, 1);
    }

    /**
     * Runs the extractor with and without the parse seam (the needled and un-needled paths) and
     * asserts they agree, and that both produce {@code expected} artifacts.
     */
    private void assertParity(Path root, String source, int expected) throws IOException {
        Path file = root.resolve("src/main/java/app/Jobs.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        ProjectProfile profile = new ProjectProfile("test", root, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "gen-1");

        List<Artifact> needled = new ScheduledMethodArtifactExtractor().extract(root, profile,
                path -> true, diagnostic -> { }, ParseService.forRun(ParseRunState.create(), profile,
                        Optional.of(17), 25, "gen-1"));
        List<Artifact> unNeedled = new ScheduledMethodArtifactExtractor().extract(root, profile, path -> true);

        assertThat(needled).extracting(Artifact::id)
                .as("needled path vs un-needled path — the byte scan is a COST optimisation and must "
                        + "never change what is emitted (FR-025)")
                .containsExactlyElementsOf(unNeedled.stream().map(Artifact::id).toList());
        assertThat(needled)
                .as("and both produce the expected artifacts for this source form")
                .hasSize(expected);
    }
}
