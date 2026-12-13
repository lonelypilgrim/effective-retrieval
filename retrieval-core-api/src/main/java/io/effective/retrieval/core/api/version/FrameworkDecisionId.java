package io.effective.retrieval.core.api.version;

/**
 * Feature 122: builds the canonical framework-decision id (FR-002a) used as the store/manifest key.
 *
 * <p>Grammar: {@code pluginId:frameworkId:axis:scopeType:scopeKey}. The four leading segments are
 * validated to contain no {@code :}, so the id parses unambiguously by the FIRST FOUR {@code :} —
 * "the rest is the scopeKey". The scopeKey itself MAY contain {@code :} (a Windows drive path); it
 * is the entire remainder after the fourth {@code :}. {@code scopeType} renders camelCase:
 * {@code project|sourceRoot|path|file}.
 *
 * <p>NOTE: {@code frameworkId} (e.g. {@code jakarta-persistence}) names the axis FAMILY id — it
 * covers BOTH the javax and jakarta bands of the persistence-API axis and is NOT itself a band id.
 *
 * <p>Mirrors the {@code ArtifactIds} static-builder style.
 */
public final class FrameworkDecisionId {
    private FrameworkDecisionId() {
    }

    public static String of(String pluginId, String frameworkId, String axis,
            VersionScope.ScopeType scopeType, String scopeKey) {
        String renderedScopeType = renderScopeType(scopeType);
        String p = requireLeadingSegment(pluginId, "pluginId");
        String f = requireLeadingSegment(frameworkId, "frameworkId");
        String a = requireLeadingSegment(axis, "axis");
        String key = requireScopeKey(scopeKey);
        return p + ":" + f + ":" + a + ":" + renderedScopeType + ":" + key;
    }

    private static String renderScopeType(VersionScope.ScopeType scopeType) {
        if (scopeType == null) {
            throw new IllegalArgumentException("scopeType is required");
        }
        return switch (scopeType) {
            case PROJECT -> "project";
            case SOURCE_ROOT -> "sourceRoot";
            case PATH -> "path";
            case FILE -> "file";
        };
    }

    private static String requireLeadingSegment(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        String trimmed = value.trim();
        if (trimmed.indexOf(':') >= 0) {
            throw new IllegalArgumentException(label + " must not contain ':'");
        }
        return trimmed;
    }

    private static String requireScopeKey(String scopeKey) {
        if (scopeKey == null || scopeKey.isBlank()) {
            throw new IllegalArgumentException("scopeKey is required");
        }
        String trimmed = scopeKey.trim();
        if (trimmed.startsWith("/")) {
            throw new IllegalArgumentException("scopeKey must be project-relative, not absolute: " + trimmed);
        }
        return trimmed;
    }
}
