package io.effective.retrieval.core.runtime.profile;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProjectProfileValidatorTest {
    @Test
    void rejectsPatternsEscapingProjectRootAndSecretMaterial() {
        ProjectProfileLoader loader = new ProjectProfileLoader();

        assertThatThrownBy(() -> loader.validatePattern("../outside/**"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("projectRoot");
        assertThat(loader.shouldExclude("src/main/resources/application-secret.properties")).isTrue();
        assertThat(loader.shouldExclude("src/main/resources/application.properties")).isFalse();
    }

    @Test
    void computesStableProfileHashFromEffectiveSettings() {
        ProjectProfileLoader loader = new ProjectProfileLoader();

        String first = loader.profileHash("sample", "src/**", "target/**");
        String second = loader.profileHash("sample", "src/**", "target/**");

        assertThat(first).isEqualTo(second).startsWith("sha256:");
    }
}
