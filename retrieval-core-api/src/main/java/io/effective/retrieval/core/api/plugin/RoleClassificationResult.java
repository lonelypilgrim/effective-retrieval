package io.effective.retrieval.core.api.plugin;

public record RoleClassificationResult(String role, String classifierId, String reason) {
    public RoleClassificationResult {
        classifierId = require(classifierId, "classifierId");
        reason = reason == null || reason.isBlank() ? null : reason.trim();
    }

    public static RoleClassificationResult noRole(String classifierId) {
        return new RoleClassificationResult(null, classifierId, null);
    }

    public static RoleClassificationResult role(String classifierId, String role) {
        return new RoleClassificationResult(role, classifierId, null);
    }

    public static RoleClassificationResult role(String classifierId, String role, String reason) {
        return new RoleClassificationResult(role, classifierId, reason);
    }

    private static String require(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
