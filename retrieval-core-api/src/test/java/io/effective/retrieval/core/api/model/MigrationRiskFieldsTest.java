package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MigrationRiskFieldsTest {
    @Test
    void definesStableRiskKindLinkTypeAndFields() {
        assertThat(MigrationRiskFields.KIND).isEqualTo("migration.risk");
        assertThat(MigrationRiskFields.HAS_RISK).isEqualTo("has_risk");
        assertThat(MigrationRiskFields.CATEGORY).isEqualTo("category");
        assertThat(MigrationRiskFields.SEVERITY).isEqualTo("severity");
        assertThat(MigrationRiskFields.TITLE).isEqualTo("title");
        assertThat(MigrationRiskFields.SOURCE_ARTIFACT_ID).isEqualTo("sourceArtifactId");
        assertThat(MigrationRiskFields.RULE_KEY).isEqualTo("ruleKey");
        assertThat(MigrationRiskFields.DETAIL).isEqualTo("detail");
    }

    @Test
    void definesStableCategoryAndSeverityValues() {
        assertThat(MigrationRiskFields.CATEGORY_LEGACY_FRAMEWORK).isEqualTo("LEGACY_FRAMEWORK");
        assertThat(MigrationRiskFields.CATEGORY_SECURITY_RULE).isEqualTo("SECURITY_RULE");
        assertThat(MigrationRiskFields.CATEGORY_DEPRECATED_API).isEqualTo("DEPRECATED_API");
        assertThat(MigrationRiskFields.CATEGORY_VERSION_CONSTRAINT).isEqualTo("VERSION_CONSTRAINT");
        assertThat(MigrationRiskFields.SEVERITY_LOW).isEqualTo("LOW");
        assertThat(MigrationRiskFields.SEVERITY_MEDIUM).isEqualTo("MEDIUM");
    }

    @Test
    void riskArtifactIdUsesVersionedHashInput() {
        String riskId = ArtifactIds.migrationRisk(
                MigrationRiskFields.CATEGORY_LEGACY_FRAMEWORK,
                "struts.action:src/main/resources/struts.xml:7",
                "struts.action.legacy-framework");

        assertThat(riskId).isEqualTo("migration.risk:LEGACY_FRAMEWORK:619b4bd03a601b9b");
    }

    @Test
    void riskArtifactIdChangesWhenAnySemanticInputChanges() {
        String sourceId = "struts.action:src/main/resources/struts.xml:7";
        String base = ArtifactIds.migrationRisk(
                MigrationRiskFields.CATEGORY_LEGACY_FRAMEWORK,
                sourceId,
                "struts.action.legacy-framework");

        assertThat(ArtifactIds.migrationRisk(
                MigrationRiskFields.CATEGORY_SECURITY_RULE,
                sourceId,
                "struts.action.legacy-framework")).isNotEqualTo(base);
        assertThat(ArtifactIds.migrationRisk(
                MigrationRiskFields.CATEGORY_LEGACY_FRAMEWORK,
                "struts.action:src/main/resources/other-struts.xml:7",
                "struts.action.legacy-framework")).isNotEqualTo(base);
        assertThat(ArtifactIds.migrationRisk(
                MigrationRiskFields.CATEGORY_LEGACY_FRAMEWORK,
                sourceId,
                "struts.action.other-rule")).isNotEqualTo(base);
    }

    @Test
    void riskArtifactIdPreservesCategoryButHashesLongSourceAndRuleParts() {
        String riskId = ArtifactIds.migrationRisk(
                MigrationRiskFields.CATEGORY_VERSION_CONSTRAINT,
                "config.property:maven.compiler.release",
                "properties.legacy-java-version");

        assertThat(riskId)
                .startsWith("migration.risk:VERSION_CONSTRAINT:")
                .doesNotContain("config.property", "properties.legacy-java-version");
        assertThat(riskId.substring("migration.risk:VERSION_CONSTRAINT:".length()))
                .hasSize(16)
                .matches("[0-9a-f]{16}");
    }

    @Test
    void riskLinkIdKeepsSourceAndTargetVisible() {
        String sourceId = "security.rule:src/main/resources/applicationContext-security.xml:0:12";
        String riskId = ArtifactIds.migrationRisk(
                MigrationRiskFields.CATEGORY_SECURITY_RULE,
                sourceId,
                "spring-security.rule.security-rule");

        assertThat(MigrationRiskFields.hasRiskLinkId(sourceId, riskId))
                .isEqualTo(sourceId + ":has_risk:" + riskId);
    }

    @Test
    void riskLinkIdRequiresSourceAndRiskIds() {
        String sourceId = "java.class:com.acme.Legacy";
        String riskId = ArtifactIds.migrationRisk(
                MigrationRiskFields.CATEGORY_DEPRECATED_API,
                sourceId,
                "java.deprecated-declaration");

        assertThatThrownBy(() -> MigrationRiskFields.hasRiskLinkId("", riskId))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(MigrationRiskFields.SOURCE_ARTIFACT_ID);
        assertThatThrownBy(() -> MigrationRiskFields.hasRiskLinkId(sourceId, " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("riskArtifactId");
    }

    @Test
    void riskLinkIdDoesNotNormalizeColonRichArtifactIds() {
        String sourceId = "security.rule:src/main/resources/applicationContext-security.xml:1:42";
        String riskId = "migration.risk:SECURITY_RULE:0123456789abcdef";

        assertThat(MigrationRiskFields.hasRiskLinkId(sourceId, riskId))
                .isEqualTo("security.rule:src/main/resources/applicationContext-security.xml:1:42"
                        + ":has_risk:migration.risk:SECURITY_RULE:0123456789abcdef");
    }

    @Test
    void riskIdRequiresStableInputs() {
        assertThatThrownBy(() -> ArtifactIds.migrationRisk("", "java.class:Legacy", "rule"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("category");
        assertThatThrownBy(() -> ArtifactIds.migrationRisk("DEPRECATED_API", " ", "rule"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sourceArtifactId");
        assertThatThrownBy(() -> ArtifactIds.migrationRisk("DEPRECATED_API", "java.class:Legacy", " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ruleKey");
    }
}
