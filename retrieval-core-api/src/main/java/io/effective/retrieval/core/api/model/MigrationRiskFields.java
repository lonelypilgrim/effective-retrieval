package io.effective.retrieval.core.api.model;

public final class MigrationRiskFields {
    public static final String KIND = "migration.risk";
    public static final String HAS_RISK = "has_risk";

    public static final String CATEGORY = "category";
    public static final String SEVERITY = "severity";
    public static final String TITLE = "title";
    public static final String SOURCE_ARTIFACT_ID = "sourceArtifactId";
    public static final String RULE_KEY = "ruleKey";
    public static final String DETAIL = "detail";

    public static final String CATEGORY_LEGACY_FRAMEWORK = "LEGACY_FRAMEWORK";
    public static final String CATEGORY_SECURITY_RULE = "SECURITY_RULE";
    public static final String CATEGORY_DEPRECATED_API = "DEPRECATED_API";
    public static final String CATEGORY_VERSION_CONSTRAINT = "VERSION_CONSTRAINT";

    public static final String SEVERITY_LOW = "LOW";
    public static final String SEVERITY_MEDIUM = "MEDIUM";

    private MigrationRiskFields() {
    }

    public static String hasRiskLinkId(String sourceArtifactId, String riskArtifactId) {
        return requireText(sourceArtifactId, SOURCE_ARTIFACT_ID)
                + ":" + HAS_RISK + ":"
                + requireText(riskArtifactId, "riskArtifactId");
    }

    private static String requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
