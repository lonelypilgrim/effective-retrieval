package io.effective.retrieval.core.runtime.schema;

import io.effective.retrieval.core.api.model.MigrationRiskFields;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaRegistryMigrationRiskTest {
    @Test
    void artifactKindAndLinkTypeRegistrationAreIdempotentByName() {
        SchemaRegistry registry = new SchemaRegistry();

        registry.registerArtifactKind(MigrationRiskFields.KIND);
        registry.registerArtifactKind(MigrationRiskFields.KIND);
        registry.registerLinkType(MigrationRiskFields.HAS_RISK);
        registry.registerLinkType(MigrationRiskFields.HAS_RISK);

        assertThat(registry.artifactKinds()).containsExactly(MigrationRiskFields.KIND);
        assertThat(registry.linkTypes()).containsExactly(MigrationRiskFields.HAS_RISK);
    }
}
