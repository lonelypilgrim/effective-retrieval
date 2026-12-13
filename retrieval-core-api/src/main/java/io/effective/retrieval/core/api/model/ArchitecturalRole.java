package io.effective.retrieval.core.api.model;

import java.util.Set;

public final class ArchitecturalRole {
    public static final String FIELD = "architecturalRole";
    public static final String CLASSIFIER_FIELD = "roleClassifier";
    public static final String REASON_FIELD = "roleReason";

    public static final String ENTRY = "role.entry";
    public static final String CONTROLLER = "role.controller";
    public static final String SERVICE = "role.service";
    public static final String REPOSITORY = "role.repository";
    public static final String DATA_STORE = "role.data_store";
    public static final String VIEW = "role.view";
    public static final String SECURITY = "role.security";
    public static final String UNKNOWN = "role.unknown";

    public static final Set<String> COMMON_ROLES = Set.of(
            ENTRY,
            CONTROLLER,
            SERVICE,
            REPOSITORY,
            DATA_STORE,
            VIEW,
            SECURITY,
            UNKNOWN
    );

    private ArchitecturalRole() {
    }

    public static String requireValid(String value, String label) {
        String role = NamespacedName.requireValid(value, label);
        if (!role.startsWith("role.")) {
            throw new IllegalArgumentException(label + " must be a role.* value: " + value);
        }
        return role;
    }

    public static boolean isCommon(String value) {
        return COMMON_ROLES.contains(value);
    }

    /**
     * Feature 116 — deterministic precedence used to resolve a conflict when MULTIPLE classifiers
     * (e.g. the producing plugin's classifier and a foreign framework classifier) return DIFFERENT
     * roles for one record. Lower = higher priority. A security boundary outranks an entrypoint;
     * an entrypoint outranks a controller; a controller outranks repository/service; persistence
     * (data_store/repository) outranks plain service; service outranks view. Unknown/unlisted roles
     * sort last. This is a generic role-string ordering — it carries NO framework knowledge.
     */
    public static int precedence(String role) {
        if (role == null) {
            return Integer.MAX_VALUE;
        }
        return switch (role) {
            case SECURITY -> 0;
            case ENTRY -> 1;
            case CONTROLLER -> 2;
            case DATA_STORE -> 3;
            case REPOSITORY -> 4;
            case SERVICE -> 5;
            case VIEW -> 6;
            case UNKNOWN -> Integer.MAX_VALUE - 1;
            default -> Integer.MAX_VALUE - 2; // unlisted custom roles rank just above unknown
        };
    }
}
