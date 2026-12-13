package io.effective.retrieval.core.runtime.profile;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ProfileDiagnosticsTest {
    @Test
    void identifiesExcludedSecretLikeFiles() {
        ProjectProfileLoader loader = new ProjectProfileLoader();

        assertThat(loader.exclusionDiagnostic("src/main/resources/application-secret.properties").code())
                .isEqualTo("profile.excluded_required_file");
    }
}
