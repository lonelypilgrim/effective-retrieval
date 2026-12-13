package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ArchitecturalRoleTest {
    @Test
    void acceptsSharedRoleLabelsExactly() {
        assertThat(ArchitecturalRole.requireValid("role.entry", "role")).isEqualTo("role.entry");
        assertThat(ArchitecturalRole.requireValid("role.controller", "role")).isEqualTo("role.controller");
        assertThat(ArchitecturalRole.requireValid("role.service", "role")).isEqualTo("role.service");
        assertThat(ArchitecturalRole.requireValid("role.repository", "role")).isEqualTo("role.repository");
        assertThat(ArchitecturalRole.requireValid("role.data_store", "role")).isEqualTo("role.data_store");
        assertThat(ArchitecturalRole.requireValid("role.view", "role")).isEqualTo("role.view");
        assertThat(ArchitecturalRole.requireValid("role.security", "role")).isEqualTo("role.security");
        assertThat(ArchitecturalRole.requireValid("role.unknown", "role")).isEqualTo("role.unknown");
    }

    @Test
    void rejectsInvalidAndNonRoleNamespacedValues() {
        assertThatThrownBy(() -> ArchitecturalRole.requireValid("service", "role"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("role");
        assertThatThrownBy(() -> ArchitecturalRole.requireValid("Role.Service", "role"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("lower-case");
        assertThatThrownBy(() -> ArchitecturalRole.requireValid("custom.service", "role"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("role.*");
    }

    @Test
    void identifiesSharedCommonRoles() {
        assertThat(ArchitecturalRole.isCommon("role.service")).isTrue();
        assertThat(ArchitecturalRole.isCommon("role.custom")).isFalse();
    }

    @Test
    void precedenceOrdersSecurityHighestThenEntryControllerPersistenceServiceView() {
        // Feature 116: deterministic conflict resolution across classifiers.
        assertThat(ArchitecturalRole.precedence(ArchitecturalRole.SECURITY))
                .isLessThan(ArchitecturalRole.precedence(ArchitecturalRole.ENTRY));
        assertThat(ArchitecturalRole.precedence(ArchitecturalRole.ENTRY))
                .isLessThan(ArchitecturalRole.precedence(ArchitecturalRole.CONTROLLER));
        assertThat(ArchitecturalRole.precedence(ArchitecturalRole.CONTROLLER))
                .isLessThan(ArchitecturalRole.precedence(ArchitecturalRole.DATA_STORE));
        assertThat(ArchitecturalRole.precedence(ArchitecturalRole.DATA_STORE))
                .isLessThan(ArchitecturalRole.precedence(ArchitecturalRole.REPOSITORY));
        assertThat(ArchitecturalRole.precedence(ArchitecturalRole.REPOSITORY))
                .isLessThan(ArchitecturalRole.precedence(ArchitecturalRole.SERVICE));
        assertThat(ArchitecturalRole.precedence(ArchitecturalRole.SERVICE))
                .isLessThan(ArchitecturalRole.precedence(ArchitecturalRole.VIEW));
        assertThat(ArchitecturalRole.precedence(ArchitecturalRole.VIEW))
                .isLessThan(ArchitecturalRole.precedence("role.custom"));
        assertThat(ArchitecturalRole.precedence("role.custom"))
                .isLessThan(ArchitecturalRole.precedence(ArchitecturalRole.UNKNOWN));
        assertThat(ArchitecturalRole.precedence(null)).isEqualTo(Integer.MAX_VALUE);
    }
}
