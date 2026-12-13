package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 (FR-001, D5): {@link MavenCompilerLevel} reads the Maven compiler major the coordinator
 * stashed into the per-run {@link ParseRunState}. Pins the slot read, the absent/null cases, and the
 * back-compat profile path that intentionally returns empty (the signal lives in the run state, not the
 * profile).
 */
class MavenCompilerLevelTest {

    @Test
    void fromRunStateReadsTheStashedMajor() {
        ParseRunState runState = ParseRunState.create();
        runState.computeIfAbsent(MavenCompilerLevel.SLOT, () -> 21);
        assertThat(MavenCompilerLevel.fromRunState(runState)).contains(21);
    }

    @Test
    void fromRunStateIsEmptyWhenNoMajorStashed() {
        assertThat(MavenCompilerLevel.fromRunState(ParseRunState.create())).isEmpty();
    }

    @Test
    void fromRunStateIsEmptyForNullRunState() {
        assertThat(MavenCompilerLevel.fromRunState(null)).isEmpty();
    }

    @Test
    void fromProfileAlwaysEmptyBecauseSignalLivesInRunState() {
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "gen");
        // Back-compat seam: P1 carries the Maven signal in the run state, not the profile.
        assertThat(MavenCompilerLevel.fromProfile(profile)).isEmpty();
        assertThat(MavenCompilerLevel.fromProfile(null)).isEmpty();
    }

    @Test
    void runStateMajorFlowsThroughToResolvedLanguageLevelInParseService() {
        // End-to-end of the MAVEN tier: a major stashed in the run state becomes the resolved level when
        // no explicit profile level is set (verifying the slot constant the coordinator writes to).
        ParseRunState runState = ParseRunState.create();
        runState.computeIfAbsent(MavenCompilerLevel.SLOT, () -> 17);
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "gen");

        ParseService service = ParseService.forRun(runState, profile,
                MavenCompilerLevel.fromRunState(runState), 25, "gen");

        assertThat(service.resolvedLevel())
                .isEqualTo(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_17);
        assertThat(service.languageLevelSource()).isEqualTo(LanguageLevelSource.MAVEN);
    }
}
