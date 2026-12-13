package io.effective.retrieval.javaparse;

import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.util.Optional;

/**
 * Feature 241 (FR-001, D5): reads the Maven compiler Java major that the coordinator resolved once
 * from the root pom (both {@code <properties>} and the {@code maven-compiler-plugin}
 * {@code <configuration>}, via {@code MavenProjectRootDetector.mavenCompilerMajor}) and stashed in the
 * per-run {@link ParseRunState} under a stable opaque slot. Keeping the value in {@code ParseRunState}
 * avoids a second pom parse and keeps core JavaParser-free.
 */
public final class MavenCompilerLevel {

    /** The opaque {@link ParseRunState} slot the coordinator stashes the Maven compiler major into. */
    public static final String SLOT = "java-parse.maven-compiler-major";

    private MavenCompilerLevel() {
    }

    /** The Maven compiler major from the run state, or empty when no compiler signal was detected. */
    public static Optional<Integer> fromRunState(ParseRunState runState) {
        if (runState == null) {
            return Optional.empty();
        }
        Integer major = runState.get(SLOT);
        return Optional.ofNullable(major);
    }

    /**
     * Back-compat seam for the {@link ProjectProfile}-only path: P1 carries the Maven signal in the run
     * state, not the profile, so this returns empty. Retained so {@link ParseService} can route through a
     * single point if the signal source changes.
     */
    public static Optional<Integer> fromProfile(ProjectProfile profile) {
        return Optional.empty();
    }
}
