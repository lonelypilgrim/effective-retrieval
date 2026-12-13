package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ArchitecturalRoleContractTest {
    @Test
    void commonRoleListIsClosedAndAcceptedWithoutClassifierDeclarations() {
        assertThat(ArchitecturalRole.COMMON_ROLES).containsExactlyInAnyOrder(
                "role.entry",
                "role.controller",
                "role.service",
                "role.repository",
                "role.data_store",
                "role.view",
                "role.security",
                "role.unknown");

        assertThat(ArchitecturalRole.COMMON_ROLES)
                .allSatisfy(role -> assertThat(ArchitecturalRole.requireValid(role, "role")).isEqualTo(role));
    }
}
