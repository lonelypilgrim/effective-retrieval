package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * T008 (FND, FR-005/O-3) — {@code ArtifactIds.mavenModule} mints the deterministic
 * {@code build.maven.module:<groupId>:<artifactId>} id and NEVER a {@code :null:}/empty segment (F1).
 */
class ArtifactIdsMavenModuleTest {

    @Test
    void mintsTheGaPrefixedModuleId() {
        assertThat(ArtifactIds.mavenModule("org.example", "example-api"))
                .isEqualTo("build.maven.module:org.example:example-api");
    }

    @Test
    void trimsSurroundingWhitespaceOnEachSegment() {
        assertThat(ArtifactIds.mavenModule("  org.example  ", "  example-web "))
                .isEqualTo("build.maven.module:org.example:example-web");
    }

    @Test
    void rejectsBlankOrNullGroupId() {
        assertThatThrownBy(() -> ArtifactIds.mavenModule(null, "example-api"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ArtifactIds.mavenModule("   ", "example-api"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsBlankOrNullArtifactId() {
        assertThatThrownBy(() -> ArtifactIds.mavenModule("org.example", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ArtifactIds.mavenModule("org.example", ""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theMintedIdSatisfiesTheArtifactKindPrefixInvariant() {
        String id = ArtifactIds.mavenModule("org.example", "example");
        assertThat(ArtifactIds.kindOf(id)).isEqualTo("build.maven.module");
    }
}
